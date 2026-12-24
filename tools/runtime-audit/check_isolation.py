"""Verify IDE-only dependencies, optional probes and their Builder exports."""

import argparse
import hashlib
import json
from pathlib import Path
import re
from zipfile import ZipFile

from audit import inventory
from check_standard import IDE, WORKBENCH_ID, check_inventory, output


PROBE_ID = IDE + '.ideprobe'
SAMPLE_SCRIPTS = ('assets/SoraProbe.lua', 'assets/ProbeFile.lua')
WORKBENCH_SCRIPT = 'assets/SoraWorkbench.lua'
SHARED_SCRIPTS = ('assets/main.lua', 'assets/init.lua', 'assets/activities/home/HomeActivity.lua',
                  'assets/activities/main/MainActivity.lua', 'assets/mods/utils/EditorUtil.lua',
                  'assets/mods/editor/EditorSession.lua', 'assets/mods/editor/EditorAdapter.lua')
RULES = Path(__file__).with_name('isolation_rules.json')
NAME = r'[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)+'
PATTERNS = {
    'classes': NAME,
    'packages': NAME,
    'components': NAME,
    'permissions': NAME,
    'resourceKeys': r'[A-Za-z_][\w.]{0,126}',
    'assets': r'assets/(?:(?!\.{1,2}(?:/|$))[^/\\\x00-\x1f]+/)*(?!\.{1,2}$)[^/\\\x00-\x1f]+',
    'native': r'(?:lib/[\w.-]+/)?lib[\w.+-]+\.so',
}


def unique_keys(pairs):
    obj = dict(pairs)
    if len(obj) != len(pairs):
        raise ValueError('duplicate rule category')
    return obj


def load_rules(path=RULES, *, sora=False, workbench=False):
    rules = json.loads(Path(path).read_text(encoding='utf-8-sig'), object_pairs_hook=unique_keys)
    validate_rules(rules)
    if sora or workbench:
        if path != RULES or not {'classes', 'packages', 'assets', 'resourceKeys'} <= rules.keys():
            raise ValueError('Sora checks require the built-in fixture rules')
        rules['classes'].extend(['io.github.rosemoe.sora.widget.CodeEditor',
                                 'com.nekolaska.ideprobe.SoraPane'])
        rules['packages'].append('io.github.rosemoe.sora')
        rules['resourceKeys'].append('codeEditorStyle')
        rules['assets'].extend([WORKBENCH_SCRIPT] if workbench else SAMPLE_SCRIPTS)
        rules['assets'].extend(['assets/Sora-LICENSE.txt', 'assets/Sora-NOTICE.txt'])
        validate_rules(rules)
    return rules


def standalone_rules():
    rules = load_rules(workbench=True)
    fixtures = load_rules()
    # SoraPane shares the top-level ideprobe package with ProbeEntry. The direct
    # and leaf subpackages must be empty, including classes other than the markers.
    shared = 'com.nekolaska.ideprobe'
    fixtures['packages'].remove(shared)
    for child in ('direct', 'leaf'):
        package = f'{shared}.{child}'
        fixtures['packages'].append(package)
        rules['packages'].append(package)
    validate_rules(rules)
    forbidden = {f'{kind}:{name}' for kind, names in fixtures.items() for name in names}
    return rules, forbidden


def validate_rules(rules):
    if not isinstance(rules, dict) or not rules:
        raise ValueError('expected a non-empty object of isolation rules')
    for kind, names in rules.items():
        if kind not in PATTERNS or not isinstance(names, list) or not names:
            raise ValueError(f'unknown or empty isolation rule: {kind}')
        for name in names:
            if (not isinstance(name, str) or name != name.strip() or
                    not re.fullmatch(PATTERNS[kind], name, re.ASCII)):
                raise ValueError(f'invalid {kind} marker: {name!r}')
        if len(set(names)) != len(names):
            raise ValueError(f'duplicate {kind} marker')


def resource_key(table, key):
    # Probe a complete short ASCII string-pool entry, never a substring such as
    # "probe" inside "other_probe". This does not resolve resource IDs or types.
    size = bytes([len(key)])
    return (size + size + key.encode('ascii') + b'\0' in table or
            size + b'\0' + key.encode('utf-16le') + b'\0\0' in table)


def markers(row, table, assets, rules):
    manifest = row['manifest']
    components = set()
    for item in manifest['components']:
        name = item['name']
        if not name:
            raise ValueError('unnamed manifest component')
        if name.startswith('.'):
            name = manifest['package'] + name
        elif '.' not in name:
            name = manifest['package'] + '.' + name
        components.add(name)
    permissions = {p['name'] for p in manifest['permissions']}
    native = set(row['native'])
    native.update(p.rsplit('/', 1)[-1] for p in row['native'])
    predicates = {
        'classes': lambda key: row['markers'][key] is not None,
        'packages': lambda key: any(p == key or p.startswith(key + '.') for p in row['packages']),
        'resourceKeys': lambda key: resource_key(table, key),
        'assets': assets.__contains__,
        'native': native.__contains__,
        'components': components.__contains__,
        'permissions': permissions.__contains__,
    }
    return {f'{kind}:{name}': predicates[kind](name)
            for kind, names in rules.items() for name in names}


def workbench_scripts(apk):
    scripts = {}
    names = set(apk.namelist())
    for name in SHARED_SCRIPTS:
        if name not in names:
            raise ValueError(f'missing workbench script: {name}')
        with apk.open(name) as script:
            scripts[name] = hashlib.file_digest(script, 'sha256').hexdigest()
    return scripts


def compare_workbench(debug, workbench):
    if debug['workbenchScripts'] != workbench['workbenchScripts']:
        raise ValueError('workbench scripts differ from Debug')
    # Only AndroidX's private permission and the providers depend on applicationId.
    def remap(name):
        if name and name.startswith(IDE + '.'):
            return WORKBENCH_ID + name[len(IDE):]
        return name

    expected = debug['manifest']
    actual = workbench['manifest']
    if expected['package'] != IDE or actual['package'] != WORKBENCH_ID:
        raise ValueError('unexpected workbench or Debug package')
    permissions = [dict(p, name=remap(p['name'])) for p in expected['permissions']]
    components = [dict(c, authorities=remap(c['authorities'])) if 'authorities' in c else c
                  for c in expected['components']]
    for key, entries in [('permissions', permissions), ('components', components),
                         ('definedPermissions', list(map(remap, expected['definedPermissions']))),
                         ('queryPackages', expected['queryPackages'])]:
        if sorted(entries, key=str) != sorted(actual[key], key=str):
            raise ValueError(f'workbench manifest differs from Debug: {key}')


def verify_isolation(path, analyzer, rules, *, probe=False, control=False, workbench=False, forbidden=()):
    """Standalone membership check for an archived APK, without current host assumptions."""
    validate_rules(rules)
    path = Path(path)
    row = inventory(path, analyzer, extra_markers=rules.get('classes', ()))
    if 'error' in row:
        raise ValueError(f'{path.name}: {row["error"]}')
    with path.open('rb') as stream:
        with ZipFile(stream) as apk:
            names = {info.filename for info in apk.infolist() if not info.is_dir()}
            table = apk.read('resources.arsc') if 'resourceKeys' in rules else b''
            hits = markers(row, table, names, rules)
            if workbench:
                if names.intersection(SAMPLE_SCRIPTS + ('assets/EditorAdapter.lua', 'assets/EditorSession.lua')):
                    raise ValueError(f'{path.name}: unexpected private sample script')
                if row['manifest']['package'] in (IDE, WORKBENCH_ID):
                    row['workbenchScripts'] = workbench_scripts(apk)
        stream.seek(0)
        if hashlib.file_digest(stream, 'sha256').hexdigest() != row['sha256']:
            raise ValueError(f'{path.name}: input changed during isolation check')
    # A normal Builder export replaces project assets. A deliberately selected
    # probe still donates its DEX and resource table to the control APK.
    failures = []
    for key, present in hits.items():
        expected = key not in forbidden and (probe or (control and not key.startswith('assets:')))
        if present != expected:
            failures.append(('missing ' if expected else 'unexpected ') + key)
    if failures:
        raise ValueError(f'{path.name}: {", ".join(failures)}')
    return row


def register_sample(path, row, seen, *, release=False):
    if release and row['manifest']['application']['debuggable'] not in (None, 'false'):
        raise ValueError(f'{path.name}: expected a non-debuggable release APK')
    sha = row['sha256']
    if sha in seen:
        raise ValueError(f'{path}: duplicate APK, already checked as {seen[sha]}')
    seen[sha] = path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--analyzer', default='apkanalyzer')
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--rules', type=Path, default=RULES)
    mode.add_argument('--sora', action='store_true', help='require Sora core in addition to the local fixtures')
    mode.add_argument('--sora-workbench', action='store_true', help='require the isolated Sora workbench')
    mode.add_argument('--standalone-workbench', action='store_true',
                      help='require the Sora workbench and reject all local fixture markers')
    mode.add_argument('--ide-sora', action='store_true', help='Sora in Debug/Release IDE only, without a probe')
    parser.add_argument('--report', type=Path, help='write inventories to a new JSON file after all checks pass')
    parser.add_argument('--probe', type=Path)
    parser.add_argument('--probe-control', type=Path,
                        help='empty project exported from the local probe, using built-in rules only')
    parser.add_argument('--ide', type=Path)
    parser.add_argument('--standard', type=Path)
    parser.add_argument('--release', type=Path, help='optional ordinary IDE Release')
    parser.add_argument('--ide-export', type=Path, nargs='+', action='extend', default=[],
                        help='ordinary exports built from --ide')
    parser.add_argument('--standard-export', type=Path, nargs='+', action='extend', default=[],
                        help='ordinary exports built from --standard')
    args = parser.parse_args()
    workbench = args.sora_workbench or args.standalone_workbench
    if args.standalone_workbench or args.ide_sora:
        rules, forbidden = standalone_rules()
        if args.ide_sora:
            if args.probe or args.probe_control:
                parser.error('--ide-sora checks the production source sets without a probe')
            rules['assets'] = [WORKBENCH_SCRIPT]
    else:
        rules = load_rules(args.rules, sora=args.sora, workbench=workbench)
        forbidden = set()
    if args.probe_control and (workbench or rules != load_rules(sora=args.sora)):
        parser.error('--probe-control requires the local fixture rules')
    records = []
    seen = {}
    probe_id = WORKBENCH_ID if workbench else PROBE_ID
    workbench_samples = {}

    def verify(path, *, ide=True, probe=False, exported=False, release=False):
        editor = probe or (args.ide_sora and ide)
        row = verify_isolation(path, args.analyzer, rules,
                               probe=editor and not exported, control=editor and exported,
                               workbench=workbench or args.ide_sora, forbidden=forbidden)
        if args.ide_sora:
            with ZipFile(path) as apk:
                # Release optimizes resource file paths. Check the logical keys
                # and the exact file bytes independently of the ZIP entry names.
                table = apk.read('resources.arsc')
                for name in ('license', 'notice'):
                    key = f'sora_{name}'
                    source = RULES.parents[2] / 'ide/sora/src/main/assets' / f'Sora-{name.upper()}.txt'
                    content = source.read_bytes()
                    present = any(item.filename.startswith('res/') and item.file_size == len(content)
                                  and apk.read(item) == content for item in apk.infolist())
                    if resource_key(table, key) != ide or present != ide:
                        raise ValueError(f'{path.name}: unexpected resource key or content for {key}')
        register_sample(path, row, seen, release=release)
        if exported and row['manifest']['package'] in (IDE, IDE + '.standard', PROBE_ID, WORKBENCH_ID):
            raise ValueError(f'{path.name}: base application ID cannot serve as an export sample')
        result = check_inventory(path, row, ide=ide, exported=exported,
                                 ide_id=probe_id if probe else IDE)
        if workbench and ide and not exported and not release:
            workbench_samples[row['manifest']['package']] = row
        if args.report:
            records.append({'path': str(path), 'exported': exported, 'probe': probe, 'inventory': row})
        print(f'  {row["manifest"]["package"]} sha256={row["sha256"]}')
        return result

    bases = {True: verify(args.ide or output('debug')),
             False: verify(args.standard or output('standard'), ide=False)}
    probe = None if args.ide_sora else verify(args.probe or output('ideProbe'), probe=True)
    if workbench:
        compare_workbench(workbench_samples[IDE], workbench_samples[WORKBENCH_ID])
    if bases[True][1] != bases[False][1] or (probe and probe[1] != bases[True][1]):
        raise ValueError('different OkHttp public suffix lists across base APKs')
    if args.release and verify(args.release, release=True)[1] != bases[True][1]:
        raise ValueError('different OkHttp public suffix list in release APK')
    if args.probe_control and verify(args.probe_control, probe=True, exported=True) != probe:
        raise ValueError('control APK differs from probe DEX or OkHttp public suffix list')
    for ide, exports in ((True, args.ide_export), (False, args.standard_export)):
        for path in exports:
            if verify(path, ide=ide, exported=True) != bases[ide]:
                raise ValueError(f'{path.name}: DEX or OkHttp public suffix list differs from base')
    if args.report:
        with args.report.open('x', encoding='utf-8') as report:
            data = {'rules': rules, 'samples': records}
            if forbidden:
                data['forbiddenInProbe'] = sorted(forbidden)
            json.dump(data, report, indent=2, ensure_ascii=False)
    print(f'PASS: {sum(map(len, rules.values()))} isolation markers, '
          f'forbidden in probe={len(forbidden)}, release={bool(args.release)}, '
          f'probe control={bool(args.probe_control)}, '
          f'IDE exports={len(args.ide_export)}, '
          f'Standard exports={len(args.standard_export)}')


if __name__ == '__main__':
    try:
        main()
    except ValueError as error:
        raise SystemExit(str(error)) from error
