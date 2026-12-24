"""CI gate for the unsigned APKs, before any release identity is supplied."""

import os
from pathlib import Path
import sys
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / 'tools/runtime-audit'))
from check_release_pair import IDE, BUILDER, run, version


def verify(apk, package, aapt):
    if not apk.is_file():
        raise ValueError(f'missing release output: {apk}')
    # Reuse the same package, version, split, debuggable and testOnly policy as
    # the signed-release verifier. A failing signature check alone proves nothing.
    code = version(run(aapt, 'dump', 'xmltree', apk, '--file', 'AndroidManifest.xml'), package)
    with apk.open('rb') as stream, ZipFile(stream) as archive:
        for name in archive.namelist():
            path = name.upper()
            if path.startswith('META-INF/') and path.endswith(('.RSA', '.DSA', '.EC')):
                raise ValueError(f'unexpected JAR signature: {name}')
        # Only inspect the outer ZIP. Nested APKs can legitimately contain the same magic.
        stream.seek(archive.start_dir - 16)
        if stream.read(16) == b'APK Sig Block 42':
            raise ValueError('unexpected APK signing block')
    print(f'{apk}: {package} versionCode={code} unsigned release')


if __name__ == '__main__':
    runtime = 'com.nekolaska.nelua.standalone'
    if len(sys.argv) == 3 and sys.argv[1] == '--template':
        targets = [(sys.argv[2], runtime)]
    elif len(sys.argv) in (2, 4):
        targets = zip(sys.argv[1:], (IDE, BUILDER, runtime))
    else:
        sys.exit('usage: verify_release.py IDE.apk [Builder.apk Runtime.apk] | --template Runtime.apk')
    tools = Path(os.environ['ANDROID_HOME']) / 'build-tools/37.0.0'
    aapt = tools / ('aapt2.exe' if os.name == 'nt' else 'aapt2')
    for argument, expected in targets:
        try:
            verify(Path(argument), expected, aapt)
        except (ValueError, OSError) as error:
            sys.exit(f'::error file={argument}::{error}')
