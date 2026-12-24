"""Read-only verification of signed Next IDE and Builder APKs. Requires Java and SDK Build Tools."""

import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys


IDE = 'github.znzsofficial.neluaj.next'
BUILDER = 'com.nekolaska.builder.next'


def fingerprint(value):
    value = value.strip().lower()
    if not re.fullmatch(r'[0-9a-f]{64}|(?:[0-9a-f]{2}:){31}[0-9a-f]{2}', value):
        raise ValueError('expected a 64-digit SHA-256 certificate fingerprint')
    return value.replace(':', '')


def certificate(report):
    # Build Tools 37 labels signers by scheme. Ignore public-key and source-stamp digests.
    if re.findall(r'^Number of signers: (.*)$', report, re.M) != ['1']:
        raise ValueError('expected exactly one verified APK signer')
    digests = re.findall(r'^(?:V\d+(?:\.\d+)? )?Signer(?: #\d+)?:? certificate SHA-256 digest: (.*)$',
                         report, re.M)
    hashes = {fingerprint(item) for item in digests}
    if len(hashes) != 1:
        raise ValueError('missing or inconsistent signing certificate across signature schemes')
    return hashes.pop()


def version(tree, package):
    # Only standalone APKs with ordinary positive versionCode are built by these two modules.
    if re.findall(r'^\s*A: package="([^"]+)"', tree, re.M) != [package]:
        raise ValueError(f'expected package {package}')
    if len(re.findall(r'^\s*E: application\b', tree, re.M)) != 1 or re.search(r'^\s*A: split=', tree, re.M):
        raise ValueError('expected one standalone application')
    if re.search(r':versionCodeMajor\(', tree):
        raise ValueError('versionCodeMajor is unsupported')
    codes = re.findall(r':versionCode\(0x0101021b\)=(\d+)$', tree, re.M)
    if len(codes) != 1 or not 0 < int(codes[0]) <= 0x7fffffff:
        raise ValueError('missing or invalid versionCode')
    for attr in ('debuggable', 'testOnly'):
        values = re.findall(rf':{attr}\([^)]*\)=(.*)$', tree, re.M)
        if values and values != ['false']:
            raise ValueError(f'android:{attr} must be absent or false')
    return int(codes[0])


def run(*args):
    result = subprocess.run(args, capture_output=True, encoding='utf-8', errors='replace', timeout=120)
    if result.returncode:
        detail = (result.stderr or result.stdout).strip()[:500]
        raise ValueError(f'{args[0]} failed ({result.returncode}) {detail}')
    return result.stdout


def inspect(tools, path, package):
    apk = path.resolve()
    if apk.suffix.lower() != '.apk' or not apk.is_file():
        raise ValueError(f'expected an APK file: {apk}')
    aapt = tools / ('aapt2.exe' if os.name == 'nt' else 'aapt2')
    try:
        # Invoke the SDK jar directly to avoid Windows batch-file argument expansion.
        digest = certificate(run('java', '-jar', tools / 'lib/apksigner.jar',
                                 'verify', '--verbose', '--print-certs', apk))
        code = version(run(aapt, 'dump', 'xmltree', apk, '--file', 'AndroidManifest.xml'), package)
    except ValueError as error:
        raise ValueError(f'{apk}: {error}') from error
    return code, digest


def check(tools, ide, builder=None, old_ide=None, old_builder=None, cert_sha256=None, unified=False):
    if unified and (builder is not None or old_builder is not None):
        raise ValueError('single IDE release cannot include a Builder')
    if not unified and builder is None:
        raise ValueError('use --unified or provide --builder')
    if not unified and (old_ide is None) != (old_builder is None):
        raise ValueError('provide both --old-ide and --old-builder or neither')
    if old_ide is None and cert_sha256 is None:
        raise ValueError('first release requires --cert-sha256')
    expected = fingerprint(cert_sha256) if cert_sha256 is not None else None
    lines = []
    releases = [(IDE, old_ide, ide)]
    if not unified:
        releases.append((BUILDER, old_builder, builder))
    for package, old, new in releases:
        previous = None
        for file in (old, new):
            if file is None:
                continue
            code, digest = inspect(tools, file, package)
            if expected is None:
                expected = digest
            if digest != expected:
                raise ValueError(f'{file}: signing certificate SHA-256 mismatch ({digest})')
            if previous is not None and code <= previous:
                raise ValueError(f'{file}: versionCode must increase ({previous} -> {code})')
            previous = code
        sha = hashlib.sha256()
        with new.open('rb') as stream:
            for block in iter(lambda: stream.read(1024 * 1024), b''):
                sha.update(block)
        lines.append(f'{package} versionCode={code} APK SHA-256={sha.hexdigest()}')
    return [f'Certificate SHA-256={expected}', *lines]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--build-tools', type=Path, required=True, dest='tools',
                        help='SDK build-tools version directory, e.g. D:/Programs/AndroidSDK/build-tools/37.0.0')
    parser.add_argument('--ide', type=Path, required=True)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--builder', type=Path)
    mode.add_argument('--unified', action='store_true', help='verify the standalone Next IDE identity')
    parser.add_argument('--old-ide', type=Path, help='trusted previous Next IDE release')
    parser.add_argument('--old-builder', type=Path, help='trusted previous Next Builder release')
    parser.add_argument('--cert-sha256', help='signing certificate fingerprint, required without trusted old pair')
    try:
        print(*check(**vars(parser.parse_args())), sep='\n')
    except (ValueError, OSError, subprocess.TimeoutExpired) as error:
        print(f'Release verification failed: {error}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
