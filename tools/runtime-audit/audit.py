"""Read-only APK inventory. JSON on stdout, one comparison line per sample on stderr."""

import argparse
from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
from zipfile import BadZipFile, ZipFile
from zlib import error as ZlibError


PREFIXES = ('com.nekolaska.ai', 'com.nekolaska.mcp', 'com.nekolaska.io',
            'com.androlua', 'org.luaj', 'com.luajava', 'com.airbnb.lottie',
            'androidx.navigation', 'com.google.android.material', 'okhttp3',
            'coil3', 'fi.iki.elonen', 'net.lingala.zip4j')
MARKERS = {'com.nekolaska.ai.AiHttpClient', 'com.nekolaska.ai.AgentKeepAliveService',
           'com.nekolaska.mcp.McpHttpClient', 'com.nekolaska.mcp.server.McpServerHost',
           'com.nekolaska.io.FileMutationEngine', 'com.androlua.LuaActivity',
           'androidx.navigation.NavController', 'com.airbnb.lottie.LottieAnimationView',
           'org.luaj.android.saf', 'fi.iki.elonen.NanoHTTPD'}
CAPABILITIES = ('com.nekolaska.luajpp.try_loop_transfer', 'com.nekolaska.luajpp.init_return_table')
ANDROID = '{http://schemas.android.com/apk/res/android}'


def dex_classes(data):
    # class_def_item.class_idx -> type_id.descriptor_idx -> string_id -> string_data_item.
    # Never count the (much larger) set of referenced type IDs as definitions.
    def u32(offset):
        return struct.unpack_from('<I', data, offset)[0]

    def table(offset, width):
        count, start = struct.unpack_from('<II', data, offset)
        if (count and start < 112) or start % 4 or start + width * count > len(data):
            raise ValueError('invalid DEX table bounds')
        return count, start

    if not re.fullmatch(rb'dex\n(035|037|038|039|040)\x00', data[:8]):
        raise ValueError('unsupported DEX magic/version')
    if len(data) < 112 or (u32(32), u32(36), u32(40)) != (len(data), 112, 0x12345678):
        raise ValueError('invalid DEX header')
    strings, string_off = table(56, 4)
    types, type_off = table(64, 4)
    count, class_off = table(96, 32)
    for index in range(count):
        cls = u32(class_off + index * 32)
        if cls >= types:
            raise ValueError('invalid class index')
        name = u32(type_off + cls * 4)
        if name >= strings:
            raise ValueError('invalid descriptor index')
        pos = u32(string_off + name * 4)
        length = 0
        for shift in range(0, 35, 7):
            if pos >= len(data):
                raise ValueError('truncated descriptor')
            byte = data[pos]
            pos += 1
            length |= (byte & 127) << shift
            if byte < 128:
                break
        else:
            raise ValueError('invalid ULEB128 length')
        end = data.find(b'\0', pos)
        if end < pos + 3 or data[pos] != ord('L') or data[end - 1] != ord(';'):
            raise ValueError('invalid class descriptor')
        # DEX MUTF-8 encodes non-BMP characters as two UTF-16 surrogate units.
        units = data[pos:end].decode('utf-8', 'surrogatepass').encode('utf-16le', 'surrogatepass')
        if len(units) != 2 * length:
            raise ValueError('invalid descriptor length')
        yield units.decode('utf-16le')[1:-1].replace('/', '.')


def manifest(xml):
    root = ET.fromstring(xml)
    app = root.find('application')
    package = root.get('package')
    if root.tag != 'manifest' or not package or app is None:
        raise ValueError('missing manifest, package or application')

    def attrs(node, *keys):
        return {key: node.get(ANDROID + key) if node is not None else None for key in keys}

    components, requests, launchers = [], [], []
    for node in root:
        if node.tag in ('uses-permission', 'uses-permission-sdk-23', 'uses-permission-sdk-m'):
            requests.append(dict(kind=node.tag, **attrs(node, 'name', 'maxSdkVersion')))
    for node in app:
        if node.tag not in ('activity', 'activity-alias', 'service', 'receiver', 'provider'):
            continue
        entry = dict(kind=node.tag, **attrs(node, 'name', 'enabled', 'exported', 'permission', 'process'))
        for field in ('authorities', 'targetActivity', 'foregroundServiceType'):
            if ANDROID + field in node.attrib:
                entry[field] = node.get(ANDROID + field)
        components.append(entry)
        for intent in node.findall('intent-filter'):
            actions = {n.get(ANDROID + 'name') for n in intent.findall('action')}
            categories = {n.get(ANDROID + 'name') for n in intent.findall('category')}
            if ('android.intent.action.MAIN' in actions and node.tag in ('activity', 'activity-alias')
                    and categories & {'android.intent.category.LAUNCHER', 'android.intent.category.LEANBACK_LAUNCHER'}):
                launchers.append(entry['name'])
                break
    capabilities = {}
    for key in CAPABILITIES:
        values = [n.get(ANDROID + 'value') for n in app.findall('meta-data') if n.get(ANDROID + 'name') == key]
        capabilities[key] = 'absent' if not values else 'declared' if values == ['1'] else 'unknown'
    return dict(package=package, **attrs(root, 'versionCode', 'versionName'),
                sdk=attrs(root.find('uses-sdk'), 'minSdkVersion', 'targetSdkVersion'),
                application=attrs(app, 'name', 'debuggable', 'theme'), launchers=launchers,
                components=components, permissions=requests, capabilities=capabilities,
                queryPackages=[p.get(ANDROID + 'name') for p in root.findall('queries/package')],
                definedPermissions=[p.get(ANDROID + 'name') for p in root.findall('permission')])


def read_manifest(path, analyzer):
    exe = shutil.which(analyzer)
    if not exe:
        raise ValueError('apkanalyzer not found; pass --analyzer')
    # The Windows SDK launcher is a batch file. Avoid expanding cmd metacharacters.
    if os.name == 'nt' and re.search(r'[&|<>^%!"\r\n]', exe + str(path)):
        raise ValueError('unsupported character in Windows batch path')
    result = subprocess.run([exe, 'manifest', 'print', str(path)], capture_output=True, timeout=60)
    if result.returncode:
        raise ValueError(f'apkanalyzer failed (exit {result.returncode})')
    return manifest(result.stdout)


def group(name):
    if re.fullmatch(r'classes[^/]*\.dex', name):
        return 'dex'
    if name in ('AndroidManifest.xml', 'resources.arsc'):
        return name
    if name.startswith('lib/') and name.endswith('.so'):
        return 'native'
    return next((key for key in ('assets', 'res') if name.startswith(key + '/')), 'other')


def inventory(path, analyzer, *, extra_markers=()):
    path = path.resolve(strict=True)
    groups = {key: dict(files=0, raw=0, compressed=0) for key in
              ('dex', 'resources.arsc', 'res', 'assets', 'native', 'AndroidManifest.xml', 'other')}
    dex, native, classes = {}, {}, {}
    resources = {}
    with path.open('rb') as stream:
        size = os.fstat(stream.fileno()).st_size
        sha = hashlib.file_digest(stream, 'sha256').hexdigest()
        stream.seek(0)
        with ZipFile(stream) as apk:
            names = set()
            for info in apk.infolist():
                if info.is_dir():
                    continue
                name = info.filename
                if name in names:
                    raise ValueError('duplicate ZIP entry')
                names.add(name)
                kind = group(name)
                totals = groups[kind]
                totals['files'] += 1
                totals['raw'] += info.file_size
                totals['compressed'] += info.compress_size
                if kind in ('resources.arsc', 'res'):
                    with apk.open(info) as entry:
                        resources[name] = hashlib.file_digest(entry, 'sha256').hexdigest()
                if kind == 'native':
                    native[name] = dict(raw=info.file_size, compressed=info.compress_size)
                if kind == 'dex':
                    if info.file_size > 256 * 1024**2:
                        raise ValueError(f'{name}: exceeds 256 MiB scan limit')
                    data = apk.read(info)
                    before = len(classes)
                    try:
                        for cls in dex_classes(data):
                            if cls in classes:
                                raise ValueError('duplicate class definition')
                            classes[cls] = name
                    except ValueError as error:
                        raise ValueError(f'{name}: {error}') from error
                    dex[name] = dict(sha256=hashlib.sha256(data).hexdigest(), classes=len(classes) - before,
                                     raw=info.file_size, compressed=info.compress_size)
            if 'AndroidManifest.xml' not in names:
                raise ValueError('missing AndroidManifest.xml')
            if not dex:
                raise ValueError('no root classes*.dex; expected a runtime APK')
    if 'resources.arsc' in resources:
        groups['resources.arsc']['sha256'] = resources.pop('resources.arsc')
    if resources:
        groups['res']['treeSha256'] = tree_hash(resources)
    result = dict(bytes=size, sha256=sha, groups=groups, dex=dex, native=native, classes=len(classes),
                  packages=Counter(c.rpartition('.')[0] for c in classes),
                  prefixes={p: sum(c.startswith(p + '.') for c in classes) for p in PREFIXES},
                  markers={c: classes.get(c) for c in MARKERS.union(extra_markers)})
    try:
        result['manifest'] = read_manifest(path, analyzer)
    except (OSError, ValueError, ET.ParseError, subprocess.TimeoutExpired) as error:
        result.update(manifest=None, error=f'manifest: {error}')
    with path.open('rb') as stream:
        if hashlib.file_digest(stream, 'sha256').hexdigest() != sha:
            raise ValueError('input changed during audit')
    return result


def tree_hash(files):
    digest = hashlib.sha256()
    for name, sha in sorted(files.items()):
        digest.update(f'{sha}  {name}\n'.encode())
    return digest.hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--analyzer', default='apkanalyzer', help='Android SDK apkanalyzer executable')
    parser.add_argument('samples', nargs='+', metavar='LABEL=APK')
    args = parser.parse_args()
    results = {}
    for sample in args.samples:
        label, sep, filename = sample.partition('=')
        if not sep or not label or not filename or label in results:
            parser.error('use unique LABEL=APK arguments')
        try:
            row = inventory(Path(filename), args.analyzer)
        except (OSError, ValueError, RuntimeError, BadZipFile, EOFError, struct.error, ZlibError) as error:
            row = dict(error=f'{type(error).__name__}: {error}')
        results[label] = row
        if 'error' in row:
            summary = row['error']
        else:
            groups = row['groups']
            summary = (f"{row['bytes']} B, {len(row['dex'])} DEX ({groups['dex']['compressed']} B packed), "
                       f"{row['classes']} classes, {groups['assets']['files']} assets, "
                       f"{len(row['manifest']['components'])} components")
        print(f'{label}: {summary}', file=sys.stderr)
    print(json.dumps(dict(schema=1, samples=results), indent=2, sort_keys=True))
    return int(any('error' in row for row in results.values()))


if __name__ == '__main__':
    sys.exit(main())
