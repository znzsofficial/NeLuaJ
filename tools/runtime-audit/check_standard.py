"""Check the IDE/Standard boundary on actual APKs, including optional ordinary exports."""

import argparse
import hashlib
import json
from pathlib import Path
from zipfile import ZipFile

from audit import inventory


IDE = 'github.znzsofficial.neluaj'
WORKBENCH_ID = IDE + '.ideprobe.workbench'
IDE_PACKAGES = ('com.nekolaska.agent', 'com.nekolaska.ai', 'com.nekolaska.editor',
                'com.nekolaska.home', 'com.nekolaska.mcp')
AGENT_SERVICE = 'com.nekolaska.ai.AgentKeepAliveService'
SUFFIX_LIST = 'assets/PublicSuffixDatabase.list'


def output(variant):
    folder = Path(__file__).resolve().parents[2] / 'legacy/app/build/outputs/apk' / variant
    metadata = json.loads((folder / 'output-metadata.json').read_text(encoding='utf-8'))
    apk, = metadata['elements']
    return folder / apk['outputFile']


def check(path, analyzer, *, ide=False, exported=False):
    return check_inventory(path, inventory(path, analyzer), ide=ide, exported=exported)


def check_inventory(path, row, *, ide=False, exported=False, ide_id=IDE):
    """Reuse the base checks with an inventory that includes extra class markers."""

    def require(condition, message):
        if not condition:
            raise SystemExit(f'{path.name}: {message}')

    require('error' not in row, row.get('error'))
    manifest = row['manifest']
    package = manifest['package']
    if not exported:
        require(package == (ide_id if ide else IDE + '.standard'), 'incorrect application ID')
        require(manifest['sdk'] == {'minSdkVersion': '26', 'targetSdkVersion': '33'}, 'base SDK changed')
    require(manifest['application']['name'] == 'com.androlua.LuaApplication', 'missing host')
    require(manifest['launchers'] == ['com.androlua.SplashWelcome'], 'incorrect launcher')
    require(set(manifest['capabilities'].values()) == {'declared'}, 'missing LuaJ++ capability')
    for marker in ('com.androlua.LuaActivity', 'org.luaj.android.saf',
                   'androidx.navigation.NavController', 'com.airbnb.lottie.LottieAnimationView'):
        require(row['markers'][marker], f'missing {marker}')
    for prefix in IDE_PACKAGES:
        present = any(p == prefix or p.startswith(prefix + '.') for p in row['packages'])
        require(present == ide, f'unexpected class membership: {prefix}')
    if not ide:
        for prefix in ('com.nekolaska.compiler', 'com.nekolaska.layout', 'com.nekolaska.rules'):
            require(not any(p == prefix or p.startswith(prefix + '.') for p in row['packages']),
                    f'IDE dependency in Standard: {prefix}')
    components = manifest['components']
    services = {c['name'] for c in components if c['kind'] == 'service'}
    require((AGENT_SERVICE in services) == ide, 'incorrect Agent service registration')
    require(('com.nekolaska.Builder' in manifest['queryPackages']) == ide, 'incorrect Builder query')
    if not exported:
        require(('com.nekolaska.nelua.runner' in manifest['queryPackages']) == ide, 'incorrect Runner query')
        requested = {item['name'] for item in manifest['permissions']}
        for permission in ('com.nekolaska.nelua.runner.RUN', 'com.nekolaska.Builder.PACK_NELUA'):
            require((permission in requested) == ide, f'incorrect tool permission: {permission}')
    for component, suffix in [('androidx.core.content.FileProvider', '.fileprovider'),
                              ('androidx.startup.InitializationProvider', '.androidx-startup')]:
        require(any(c['kind'] == 'provider' and c['name'] == component and c.get('authorities') == package + suffix
                    for c in components), f'incorrect authority for {component}')
    if not ide and not exported:
        require(not any(p['name'].startswith('android.permission.') for p in manifest['permissions']),
                'Standard shell requests a platform permission')
    with ZipFile(path) as apk:
        require(SUFFIX_LIST in apk.namelist(), 'missing OkHttp public suffix list')
        with apk.open(SUFFIX_LIST) as entry:
            suffix_hash = hashlib.file_digest(entry, 'sha256').hexdigest()
        table = apk.read('resources.arsc')
        for key in ('agent_keepalive_channel', 'agent_keepalive_title', 'agent_keepalive_text', 'ic_agent_notify'):
            present = any(key.encode(encoding) in table for encoding in ('utf-8', 'utf-16le'))
            require(present == ide, f'incorrect resource membership: {key}')
        if not exported:
            assets = {n for n in apk.namelist() if n.startswith('assets/') and not n.endswith('/')}
            require({'assets/main.lua', 'assets/init.lua'} <= assets, 'missing boot script')
            if ide:
                workbench = 'assets/activities/home/HomeActivity.lua' in assets
                if ide_id in (IDE, WORKBENCH_ID):
                    require(workbench, 'missing IDE workbench')
                else:
                    require(not workbench, 'IDE workbench in isolated probe')
            else:
                # Non-debuggable Android builds can include the ART baseline profile pair.
                profiles = {'assets/dexopt/baseline.prof': b'pro\0', 'assets/dexopt/baseline.profm': b'prm\0'}
                if assets.intersection(profiles):
                    require(profiles.keys() <= assets, 'incomplete Standard baseline profile')
                    for name, magic in profiles.items():
                        with apk.open(name) as stream:
                            require(stream.read(4) == magic, f'invalid profile header: {name}')
                    assets.difference_update(profiles)
                require(assets <= {'assets/main.lua', 'assets/init.lua', SUFFIX_LIST},
                        'unexpected Standard assets')
    print(f'{path.name}: {row["classes"]} classes, {len(row["dex"])} DEX, {row["bytes"]} bytes')
    return {name: entry['sha256'] for name, entry in row['dex'].items()}, suffix_hash


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--analyzer', default='apkanalyzer')
    parser.add_argument('--ide', type=Path)
    parser.add_argument('--standard', type=Path)
    parser.add_argument('exports', type=Path, nargs='*', help='ordinary Standard output(s)')
    args = parser.parse_args()
    _, ide_suffix = check(args.ide or output('debug'), args.analyzer, ide=True)
    expected, expected_suffix = check(args.standard or output('standard'), args.analyzer)
    if ide_suffix != expected_suffix:
        raise SystemExit('IDE and Standard use different OkHttp public suffix lists')
    for apk in args.exports:
        dex, suffix = check(apk, args.analyzer, exported=True)
        if dex != expected:
            raise SystemExit(f'{apk.name}: DEX differs from Standard base')
        if suffix != expected_suffix:
            raise SystemExit(f'{apk.name}: OkHttp public suffix list differs from Standard base')
    print('PASS: IDE / Standard boundary')
