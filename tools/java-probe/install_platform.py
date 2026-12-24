"""Provision one local Android test emulator. No external-storage staging."""
import argparse
import base64
import hashlib
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import uuid
import zipfile

PACKAGE = "github.znzsofficial.neluaj.next"
PIN = "nelua-platform.sha256"
TARGET = "nelua-java-platform.jar"


def digest(stream):
    stream.seek(0)
    sha = hashlib.sha256()
    for chunk in iter(lambda: stream.read(131072), b""):
        sha.update(chunk)
    stream.seek(0)
    return sha.digest()


def install(adb, serial, apk, platform):
    if not re.fullmatch(r"emulator-\d+", serial):
        raise ValueError("Specify a local test emulator serial")
    with zipfile.ZipFile(apk) as archive:
        pins = [p for p in archive.infolist() if p.filename == PIN]
        if len(pins) != 1 or pins[0].file_size != 32:
            raise ValueError("Expected a Debug IDE APK with one binary Java platform pin")
        pin = archive.read(pins[0])
    if digest(platform) != pin:
        raise ValueError("Platform SHA-256 differs from the Debug IDE pin")
    apk_hash = digest(apk).hex()

    def call(*args, stream=None):
        # Some Windows adb builds stop at Ctrl-Z even on a redirected pipe.
        # Send ASCII over stdin and verify the decoded file before publishing.
        result = subprocess.run([adb, *args], input=base64.b64encode(stream.read()) if stream else b"",
                                stdout=subprocess.PIPE, check=True, timeout=120)
        return result.stdout.decode().strip()

    devices = call("devices", "-l").splitlines()
    ids = re.findall(rf"^{serial}\s+device\s+.*?\btransport_id:(\d+)\b",
                     "\n".join(devices), re.MULTILINE)
    if len(ids) != 1:
        raise ValueError("Expected one online emulator with a transport ID")

    def shell(*args, stream=None):
        return call("-t", ids[0], "shell", "-T", shlex.join(args), stream=stream)

    if shell("getprop", "ro.kernel.qemu") != "1":
        raise ValueError("Refusing non-emulator target")
    path = shell("pm", "path", "--user", "0", PACKAGE)
    if not re.fullmatch(r"package:/data/app/[^\r\n]+/base\.apk", path):
        raise ValueError("Install the matching single Debug IDE APK for user 0 first")
    if shell("sha256sum", path[8:]).split(" ", 1)[0] != apk_hash:
        raise ValueError("Installed IDE differs from local APK, refusing to upload")

    def private(script, stream=None):
        return shell("run-as", PACKAGE, "sh", "-c", script, stream=stream)

    state = private(f"""
        set -eu
        umask 077
        test ! -L no_backup
        mkdir -p no_backup
        cd no_backup
        test ! -L {TARGET}
        if test -e {TARGET}; then
            test -f {TARGET}
            sha256sum {TARGET}
        else
            echo absent
        fi
    """)
    if state != "absent":
        if state.split(" ", 1)[0] != pin.hex():
            raise ValueError("Different private platform already exists, refusing to replace it")
        return "Already installed"
    tmp = f".platform-{uuid.uuid4().hex}.tmp"
    # Android's run-as domain can forbid hard links. Keep the rename within
    # no_backup, refuse replacement and check whether a racing writer won.
    try:
        private(f"""
            set -euC
            umask 077
            test ! -L no_backup
            cd no_backup
            trap 'rm -f {tmp}' EXIT
            base64 -d > {tmp}
            chmod 400 {tmp}
            result=$(sha256sum {tmp})
            if test "${{result%% *}}" != {pin.hex()}; then
                echo "Platform transfer incomplete: $result" >&2
                wc -c {tmp} >&2
                exit 1
            fi
            test ! -L {TARGET}
            test ! -e {TARGET}
            mv -nT {tmp} {TARGET}
            test ! -e {tmp}
        """, platform)
    except (subprocess.SubprocessError, KeyboardInterrupt):
        private(f"test ! -L no_backup && cd no_backup && rm -f {tmp}")
        raise
    return "Installed"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--platform", type=Path, required=True)
    parser.add_argument("--adb", default=str(Path(os.environ["ANDROID_HOME"]) / "platform-tools" / "adb")
                        if os.environ.get("ANDROID_HOME") else "adb")
    args = parser.parse_args()
    try:
        with args.apk.open("rb") as apk, args.platform.open("rb") as platform:
            print(install(args.adb, args.serial, apk, platform), args.serial, PACKAGE)
    except (ValueError, zipfile.BadZipFile, OSError, subprocess.SubprocessError) as exc:
        sys.exit(str(exc))
