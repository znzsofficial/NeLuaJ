"""Materialize the proposed source tree without staging, committing or copying build caches."""
import os
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]


def export(destination):
    out = Path(destination).resolve()
    if out.is_relative_to(ROOT) or out.exists():
        raise SystemExit("Choose a new directory outside the repository")
    env = os.environ.copy()

    def git(*args):
        return subprocess.check_output(["git", *args], cwd=ROOT, env=env)

    files = git("ls-files", "-co", "--exclude-standard", "-z").decode().split("\0")
    names = {}
    for name in filter(None, files):
        path = ROOT / name
        if path.is_symlink() or path.is_dir():
            raise SystemExit(f"Review link or nested repository: {name}")
        if not path.exists():
            continue
        key = name.casefold()
        if key in names and names[key] != name:
            raise SystemExit(f"Case collision: {name} and {names[key]}")
        if path.suffix.lower() in {".apk", ".aab", ".p12", ".jks", ".keystore", ".pem", ".key"} or (
                path.name.lower() in {".env", "local.properties", "key.properties"}):
            raise SystemExit(f"Review local or signing material: {name}")
        names[key] = name

    # Both Git's index and all newly written blobs live outside the user's repository.
    original = git("rev-parse", "--path-format=absolute", "--git-path", "objects").decode().strip()
    out.mkdir(parents=True)
    (out / "objects").mkdir()
    env.update(GIT_INDEX_FILE=str(out / "index"), GIT_OBJECT_DIRECTORY=str(out / "objects"),
               GIT_ALTERNATE_OBJECT_DIRECTORIES=original)
    git("read-tree", "HEAD")
    git("add", "-A", "--", ".")
    tree = git("write-tree").decode().strip()
    paths = git("ls-files", "-z").decode().split("\0")[:-1]
    if set(paths) != set(names.values()):
        raise SystemExit("Source list changed during export. Inspect before building.")
    (out / "tree.txt").write_text(tree + "\n", encoding="utf-8")
    (out / "paths.txt").write_text("\n".join(paths) + "\n", encoding="utf-8")
    git("checkout-index", "--all", "--prefix=" + (out / "src").as_posix() + "/")
    print(tree, len(paths), "files in", out / "src")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("Usage: python preview_tree.py NEW_DIRECTORY")
    export(sys.argv[1])
