"""Read-only preflight for the working tree used by preview_tree.py.

Default: allow proposed changes. --require-index: all inputs must already
match the index. --moves prints candidate relocation paths, not proof of
content equivalence. Never runs Gradle, imports project code or writes Git.
"""
import argparse
from collections import Counter, defaultdict
from pathlib import Path, PurePosixPath
import posixpath
import re
import subprocess
import sys
import unicodedata

ROOT = Path(__file__).resolve().parents[2]


def git(*args):
    data = subprocess.check_output(["git", "--no-optional-locks", *args], cwd=ROOT)
    return set(data.decode("utf-8").rstrip("\0").split("\0")) - {""}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--require-index", action="store_true")
    parser.add_argument("--moves", action="store_true")
    args = parser.parse_args()
    head = git("ls-tree", "-rz", "--name-only", "HEAD")
    tracked = git("ls-files", "-cz")
    missing = git("ls-files", "-dz")
    new = git("ls-files", "-oz", "--exclude-standard")
    files = (tracked - missing) | new
    errors = []
    print(f"candidate {len(files)}, new {len(new)}, removed since HEAD {len(head - files)}")
    if args.require_index and (new or git("diff", "--no-ext-diff", "--name-only", "-z")):
        errors.append("working tree differs from the index; review git status --short")
    if git("ls-files", "-uz"):
        errors.append("unresolved Git conflicts")

    # Inspect source-like inputs hidden by global, repository or per-user rules.
    ignored = git("ls-files", "-oiz", "--exclude-standard", "--",
                  "*/src/*", "*/libs/*", "*/build.gradle*", "gradle/*", ".github/*",
                  "tools/*", "docs/*", "tests/*", "samples/*", ":(exclude,glob)**/build/**",
                  ":(exclude)tests/out/", ":(exclude,glob)**/__pycache__/**")
    ignored |= git("ls-files", "-ciz", "--exclude-standard") & files
    print("ignored inputs:", dict(Counter(PurePosixPath(p).suffix for p in ignored)))
    for path in sorted(ignored):
        if path != "ide/packager/libs/apksig.jar" and not path.endswith((".bak", ".log", ".iml", ".DS_Store")):
            errors.append(f"review ignored input: {path}")

    # Include directory prefixes: Windows can merge two Linux directories
    # even when their children have distinct names.
    names = files | {str(d) for f in files for d in PurePosixPath(f).parents if d.parts}
    folded = {}
    for name in sorted(names):
        key = unicodedata.normalize("NFC", name).casefold()
        other = folded.setdefault(key, name)
        if name != other:
            errors.append(f"path case/Unicode collision: {other} and {name}")
        if "\\" in name or ":" in name or name.endswith((" ", ".")) or not name.isprintable():
            errors.append(f"nonportable path: {name!r}")
    # preview_tree.py also rejects new links before attempting its export.
    for record in git("ls-files", "-sz"):
        if record.startswith(("120000 ", "160000 ")):
            errors.append(f"review indexed symlink or submodule: {record.split(chr(9), 1)[1]}")
    for path in sorted(files):
        base = posixpath.basename(path).lower()
        if (base.endswith((".apk", ".aab", ".p12", ".pfx", ".keystore", ".jks", ".pem",
                           ".key", ".idsig", ".bak", ".log", ".class", ".pyc")) or
                base in {"local.properties", "key.properties", "keystore.properties", "signing.properties",
                         "id_rsa", "id_ed25519", "google-services.json", "credentials.json", ".env"} or
                base.startswith(".env.") or path.endswith("/")):
            errors.append(f"review private/generated input or nested repository: {path}")

    def require(path, owner):
        if path not in names:
            errors.append(f"{owner}: missing or wrong case: {path}")

    def read(path):
        require(path, "source audit")
        source = ROOT / path
        if source.is_symlink() or not source.resolve().is_relative_to(ROOT):
            errors.append(f"refusing linked build input: {path}")
            return ""
        return source.read_text(encoding="utf-8-sig") if path in files else ""

    for path in ("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar",
                 "gradle/wrapper/gradle-wrapper.properties", "gradle/libs.versions.toml",
                 ".github/workflows/android.yml", "build.gradle.kts"):
        require(path, "bootstrap")
    settings = read("settings.gradle.kts")
    projects = {name for call in re.findall(r'\binclude\(([^)]*)\)', settings)
                for name in re.findall(r'":([\w-]+)"', call)}
    aliases = dict(re.findall(r'(?:project|findProject)\(":([\w-]+)"\)\??\.projectDir\s*=\s*file\("([^"]+)"\)', settings))
    modules = {aliases.get(name, name) for name in projects}
    for module in sorted(modules):
        require(module + "/build.gradle.kts", "settings.gradle.kts")
    print("modules:", len(modules), "new build scripts:",
          ", ".join(sorted(d for d in modules if d + "/build.gradle.kts" in new)) or "none")

    # Deliberately check literal inputs only. Dynamic Gradle paths, generated
    # outputs and downloaded toolchains still require a clean CI build.
    for script in sorted(f for f in files if f.endswith("build.gradle.kts")):
        text = read(script)
        for path in re.findall(r'"((?:\.\./|src/|libs/)[^"$*\n]+)"', text):
            require(posixpath.normpath(posixpath.join(posixpath.dirname(script), path)), script)
        for path in re.findall(r'rootProject\.(?:layout\.projectDirectory\.)?(?:file|dir)\("([^"$]+)"\)', text):
            if "/build/" not in path:
                require(path, script)
    for workflow in sorted(f for f in files if f.startswith(".github/workflows/") and f.endswith((".yml", ".yaml"))):
        for path in re.findall(r'(?<![\w/])(?:\./)?((?:tools|tests|\.github)/[\w./-]+\.(?:py|ps1|sh))\b', read(workflow)):
            require(path, workflow)

    by_name = defaultdict(list)
    added = files - head
    for path in added:
        by_name[posixpath.basename(path)].append(path)
    moves = Counter()
    for old in sorted(head - files):
        candidates = by_name[posixpath.basename(old)]
        module, _, suffix = old.partition('/')
        relocated = posixpath.join(aliases.get(module, module), suffix)
        if relocated in added:
            candidates = [relocated]
        elif len(candidates) > 1:
            candidates = [p for p in candidates if p.endswith("/" + old.split("/src/")[-1])]
        if old == "app/src/main/assets/libs/PhotoView.dex":
            candidates = ["legacy/app/src/main/java/com/nekolaska/widget/ZoomImageView.kt"]
            require(candidates[0], old)
        if len(candidates) != 1:
            errors.append(f"review deletion: {old}")
        else:
            moves[candidates[0].split("/")[0]] += 1
            if args.moves:
                print(old, "->", candidates[0])
    print("possible replacements by directory:", dict(moves))
    for error in errors:
        print("ERROR", error, file=sys.stderr)
    return int(bool(errors))


if __name__ == "__main__":
    raise SystemExit(main())
