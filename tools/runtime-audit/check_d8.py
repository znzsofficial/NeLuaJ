"""Offline input and packaged resource checks for the full IDE's phone D8."""

import argparse
import hashlib
import json
import re
from pathlib import Path
import sys
from xml.etree import ElementTree
from zipfile import BadZipFile, ZipFile


REVISION = '37.0.0'
PIN = Path(__file__).resolve().parents[2] / 'gradle/phone-r8.properties'
UPSTREAM = dict(line.split('=', 1) for line in PIN.read_text(encoding='ascii').splitlines()
                if line and not line.startswith('#'))
UPSTREAM_VERSION = UPSTREAM['version']
if not re.fullmatch(r'\d+\.\d+\.\d+(?:-[a-z0-9]+)?', UPSTREAM_VERSION):
    raise ValueError('invalid phone R8 version')
JAR_SHA256 = 'a26ee56252adcff6752c379ae255a0ad538ebec60189e078ec6855487107637d'
NOTICE = 'assets/D8-LICENSE.txt'
# AGP packages the last two JAR entries as resources. The IDE stages LICENSE separately.
RESOURCES = {
    NOTICE: UPSTREAM['license'],
    'r8-version.properties': UPSTREAM['metadata'],
    'resources/new_api_database.ser': UPSTREAM['database'],
}


def check_resources(archive, hybrid, *, jar=False):
    names = archive.namelist()
    for path, expected in RESOURCES.items():
        name = 'LICENSE' if jar and path == NOTICE else path
        if not hybrid:
            if name in names:
                raise ValueError(f'unexpected D8 resource: {name}')
            continue
        if names.count(name) != 1 or archive.getinfo(name).file_size > 8 << 20:
            raise ValueError(f'missing, duplicate or oversized D8 resource: {name}')
        with archive.open(name) as entry:
            if hashlib.file_digest(entry, 'sha256').hexdigest() != expected:
                raise ValueError(f'D8 resource SHA-256 mismatch: {name}')


def check_build_inventory():
    """Cross-check upstream build inputs. SPDX does not identify retained bytecode."""
    data = PIN.with_name('phone-r8.spdx.json').read_bytes()
    if hashlib.sha256(data).hexdigest() != UPSTREAM['spdx']:
        raise ValueError('upstream r8.spdx.json SHA-256 mismatch')
    inventory = json.loads(data)
    revision = UPSTREAM['revision']
    source = f'git+https://r8.googlesource.com/r8/@{revision}#r8[:]'
    packages = inventory['packages']
    roots = [item for item in packages if item['name'] == 'r8']
    if inventory['dataLicense'] != 'CC0-1.0' or not roots or any(
            item['versionInfo'] != UPSTREAM_VERSION or item['sourceInfo'] != source for item in roots):
        raise ValueError('R8 SPDX license, version or source revision differs from pinned input')
    print(f'R8 SPDX: {len(roots)} project entries, {len(packages) - len(roots)} dependency entries, '
          f'source {revision} (build inputs only)')


def check_upstream(directory, apk=None):
    check_build_inventory()
    for name, expected in [('r8lib.jar', UPSTREAM['jar']), ('r8lib.jar.map', UPSTREAM['mapping'])]:
        with (directory / name).open('rb') as stream:
            actual = hashlib.file_digest(stream, 'sha256').hexdigest()
        if actual != expected:
            raise ValueError(f'{name} SHA-256 mismatch: expected {expected}, found {actual}')
    with ZipFile(directory / 'r8lib.jar') as jar:
        check_resources(jar, True, jar=True)
        metadata = jar.read('r8-version.properties').decode('ascii').splitlines()
        if f'version.version={UPSTREAM_VERSION}' not in metadata or f"version.sha={UPSTREAM['revision']}" not in metadata:
            raise ValueError('phone R8 version or source revision differs from pinned archive')
        classes = {n[:-6].replace('/', '.') for n in jar.namelist() if n.endswith('.class')}
    with (directory / 'r8lib.jar.map').open(encoding='utf-8') as mapping:
        targets = set()
        families = dict.fromkeys(('com.google.protobuf.', 'com.squareup.wire.', 'okio.', 'com.google.common.',
                                  'org.objectweb.asm.', 'com.google.gson.', 'it.unimi.dsi.fastutil.',
                                  'jetbrains.kotlin.', 'jetbrains.kotlinx.coroutines.', 'androidx.collection.',
                                  'androidx.tracing.', 'perfetto.protos.', 'com.android.aapt.',
                                  'com.android.ide.', 'com.android.resources.', 'com.android.utils.'), 0)
        for line in mapping:
            if line.startswith((' ', '#')) or not line.rstrip().endswith(':') or ' -> ' not in line:
                continue
            source, target = line.rstrip()[:-1].split(' -> ', 1)
            if target not in classes:
                continue
            targets.add(target)
            source = source.removeprefix('com.android.tools.r8.')
            for family in families:
                if source.startswith(family):
                    families[family] += 1
    if classes - targets or not classes:
        raise ValueError('incomplete R8 class mapping')
    print(f'R8 {UPSTREAM_VERSION}: {len(classes)} mapped classes; archive and mapping SHA-256 verified')
    print('Mapped library classes (not an exhaustive license inventory):', families)
    if apk is not None:
        from audit import dex_classes
        with ZipFile(apk) as package:
            check_resources(package, True)
            installed = set()
            for entry in package.infolist():
                if re.fullmatch(r'classes(?:[1-9][0-9]*)?\.dex', entry.filename):
                    if not 0 < entry.file_size <= 64 << 20:
                        raise ValueError(f'invalid DEX size: {entry.filename}')
                    installed.update(c for c in dex_classes(package.read(entry))
                                     if c.startswith('com.android.tools.r8.'))
        missing = classes - installed
        if missing:
            raise ValueError(f'candidate missing {len(missing)} pinned R8 classes: {sorted(missing)[:3]}')
        print(f'{apk.name}: {len(classes & installed)} upstream names, '
              f'{len(installed - classes)} additional DEX names in R8 namespace')


def check_sdk(sdk):
    directory = sdk / 'build-tools' / REVISION
    package = ElementTree.parse(directory / 'package.xml').find('{*}localPackage')
    if package is None or package.get('path') != f'build-tools;{REVISION}':
        raise ValueError(f'expected SDK package build-tools;{REVISION}')
    props = (directory / 'source.properties').read_text(encoding='utf-8').splitlines()
    if [line for line in props if line.startswith('Pkg.Revision=')] != [f'Pkg.Revision={REVISION}']:
        raise ValueError('unexpected SDK Build Tools revision')
    notice = (directory / 'NOTICE.txt').read_bytes()
    attribution = notice.partition(b'/lib/d8.jar')[2][:1024]
    if b'Copyright (c) 2016, the R8 project authors.' not in attribution:
        raise ValueError('SDK NOTICE.txt lacks D8 attribution')
    path = directory / 'lib/d8.jar'
    with path.open('rb') as stream:
        actual = hashlib.file_digest(stream, 'sha256').hexdigest()
        if actual != JAR_SHA256:
            raise ValueError(f'{path} SHA-256 mismatch: expected {JAR_SHA256}, found {actual}')
        with ZipFile(stream) as jar:
            check_resources(jar, True, jar=True)
            version = jar.read('r8-version.properties').decode('ascii').splitlines()
    print(f'build-tools;{REVISION} lib/d8.jar SHA256={actual}')
    print(' '.join(line for line in version if line.startswith(('version.sha=', 'version.version='))))
    # The aggregate notice also covers host-specific binaries. Record, do not pin it.
    print(f'SDK NOTICE.txt SHA256={hashlib.sha256(notice).hexdigest()}')
    print(f'JAR LICENSE SHA256={RESOURCES[NOTICE]}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    inputs = parser.add_mutually_exclusive_group(required=True)
    inputs.add_argument('--url', action='store_true', help='print the pinned upstream archive directory')
    inputs.add_argument('--sdk', type=Path, help='historical SDK comparison only')
    inputs.add_argument('--upstream', type=Path, help='directory containing r8lib.jar and r8lib.jar.map')
    parser.add_argument('--apk', type=Path, help='compare the hybrid candidate DEX class inventory to --upstream')
    args = parser.parse_args()
    if args.apk and not args.upstream:
        parser.error('--apk requires --upstream')
    try:
        if args.url:
            print(f'https://storage.googleapis.com/r8-releases/raw/{UPSTREAM_VERSION}')
        elif args.upstream:
            check_upstream(args.upstream, args.apk)
        else:
            check_sdk(args.sdk)
    except (OSError, ValueError, BadZipFile, ElementTree.ParseError) as error:
        sys.exit(f'D8: {error}')
