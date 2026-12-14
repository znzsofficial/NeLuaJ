"""Small synthetic fixtures for the read-only isolation gate. No SDK or APK required."""

import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from audit import manifest
from check_isolation import (SHARED_SCRIPTS, compare_workbench, load_rules, register_sample, resource_key,
                             standalone_rules, verify_isolation, workbench_scripts)
from check_standard import AGENT_SERVICE, IDE, WORKBENCH_ID


HOST = 'com.androlua.LuaActivity'


def dex_fixture(*definitions, reference):
    # Minimal tables read by audit.dex_classes, deliberately not an executable DEX.
    names = [*definitions, reference]
    strings = 112
    types = strings + 4 * len(names)
    classes = types + 4 * len(names)
    data = bytearray(classes + 32 * len(definitions))
    data[:8] = b'dex\n035\0'
    struct.pack_into('<4I', data, 56, len(names), strings, len(names), types)
    struct.pack_into('<2I', data, 96, len(definitions), classes)
    for index, name in enumerate(names):
        struct.pack_into('<I', data, strings + index * 4, len(data))
        struct.pack_into('<I', data, types + index * 4, index)
        if index < len(definitions):
            struct.pack_into('<I', data, classes + index * 32, index)
        desc = ('L' + name.replace('.', '/') + ';').encode('ascii')
        data.extend(bytes([len(desc)]) + desc + b'\0')
    struct.pack_into('<3I', data, 32, len(data), strings, 0x12345678)
    return data


class IsolationTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.apk = self.root / 'fixture.apk'
        self.manifest = manifest('''<manifest package="com.nekolaska.ai"
                xmlns:a="http://schemas.android.com/apk/res/android">
            <uses-permission a:name="android.permission.INTERNET"/>
            <application><service a:name=".AgentKeepAliveService"/></application>
        </manifest>''')
        reader = patch('audit.read_manifest', return_value=self.manifest)
        reader.start()
        self.addCleanup(reader.stop)

    def write_fixture(self, *, ide=False):
        with ZipFile(self.apk, 'w') as apk:
            apk.writestr('AndroidManifest.xml', b'fixture')
            apk.writestr('classes.dex', dex_fixture(HOST, reference=AGENT_SERVICE))
            if ide:
                apk.writestr('classes2.dex', dex_fixture(AGENT_SERVICE, reference=HOST))
            apk.writestr('assets/probe.txt', b'')
            apk.writestr('lib/arm64-v8a/libprobe.so', b'')
            apk.writestr('resources.arsc', b'\x05\x05probe\0')

    def test_default_probe_requires_both_libraries_and_entry(self):
        rules = load_rules()
        self.assertEqual(set(rules['classes']), {
            'com.nekolaska.ideprobe.ProbeEntry',
            'com.nekolaska.ideprobe.direct.DirectMarker',
            'com.nekolaska.ideprobe.leaf.LeafMarker',
        })
        for kind in ('assets', 'resourceKeys'):
            self.assertEqual(len(rules[kind]), 2)

    def test_sora_extends_both_positive_and_negative_checks(self):
        rules = load_rules(sora=True)
        original = load_rules()
        self.assertEqual(sum(map(len, rules.values())), 16)
        for kind, names in original.items():
            self.assertTrue(set(names) <= set(rules[kind]))
        editor = 'io.github.rosemoe.sora.widget.CodeEditor'
        pane = 'com.nekolaska.ideprobe.SoraPane'
        self.assertEqual(set(rules['classes']) - set(original['classes']), {editor, pane})
        self.assertIn('io.github.rosemoe.sora', rules['packages'])
        self.write_fixture()
        verify_isolation(self.apk, 'unused', rules)
        with ZipFile(self.apk, 'a') as apk:
            apk.writestr('classes2.dex', dex_fixture('io.github.rosemoe.sora.text.Content', reference=editor))
        with self.assertRaisesRegex(ValueError, 'unexpected packages:io.github.rosemoe.sora'):
            verify_isolation(self.apk, 'unused', rules)
        with self.assertRaisesRegex(ValueError, 'missing classes:' + editor):
            verify_isolation(self.apk, 'unused', rules, probe=True)

    def test_sora_files_without_classes_also_fail(self):
        rules = load_rules(sora=True)
        self.write_fixture()
        with ZipFile(self.apk, 'a') as apk:
            apk.writestr('assets/SoraProbe.lua', b'')
        with self.assertRaisesRegex(ValueError, 'unexpected assets:assets/SoraProbe.lua'):
            verify_isolation(self.apk, 'unused', rules)
        self.assertIn('codeEditorStyle', rules['resourceKeys'])
        self.assertIn('assets/Sora-LICENSE.txt', rules['assets'])
        self.assertIn('assets/Sora-NOTICE.txt', rules['assets'])
        self.assertIn('assets/ProbeFile.lua', rules['assets'])

    def test_workbench_rejects_private_sample_and_leaks(self):
        rules = load_rules(workbench=True)
        expected = set(load_rules(sora=True)['assets']) - {'assets/SoraProbe.lua', 'assets/ProbeFile.lua'}
        self.assertEqual(set(rules['assets']), expected | {'assets/SoraWorkbench.lua'})
        self.write_fixture()
        with ZipFile(self.apk, 'a') as apk:
            apk.writestr('assets/SoraWorkbench.lua', b'')
        with self.assertRaisesRegex(ValueError, 'unexpected assets:assets/SoraWorkbench.lua'):
            verify_isolation(self.apk, 'unused', rules, workbench=True)
        with ZipFile(self.apk, 'a') as apk:
            apk.writestr('assets/SoraProbe.lua', b'')
        with self.assertRaisesRegex(ValueError, 'unexpected private sample script'):
            verify_isolation(self.apk, 'unused', rules, probe=True, workbench=True)

    def write_workbench(self, *, extra=None, omit=None):
        self.manifest['package'] = WORKBENCH_ID
        classes = ['io.github.rosemoe.sora.widget.CodeEditor', 'com.nekolaska.ideprobe.SoraPane']
        keys = ['codeEditorStyle']
        assets = [*SHARED_SCRIPTS, 'assets/SoraWorkbench.lua', 'assets/Sora-LICENSE.txt', 'assets/Sora-NOTICE.txt']
        if extra:
            kind, name = extra
            {'classes': classes, 'assets': assets, 'resourceKeys': keys}[kind].append(name)
        with ZipFile(self.apk, 'w') as apk:
            apk.writestr('AndroidManifest.xml', b'fixture')
            definitions = [c for c in classes if c != omit]
            apk.writestr('classes.dex', dex_fixture(*definitions, reference=HOST))
            apk.writestr('resources.arsc', b''.join(bytes([len(k)]) * 2 + k.encode('ascii') + b'\0'
                                                   for k in keys if k != omit))
            for asset in assets:
                if asset != omit:
                    apk.writestr(asset, b'-- workbench')

    def test_standalone_requires_the_workbench_without_the_probe(self):
        rules, forbidden = standalone_rules()
        self.write_workbench()
        verify_isolation(self.apk, 'unused', rules, probe=True, workbench=True, forbidden=forbidden)
        with self.assertRaisesRegex(ValueError, 'missing classes:com.nekolaska.ideprobe.ProbeEntry'):
            verify_isolation(self.apk, 'unused', load_rules(workbench=True), probe=True, workbench=True)
        with self.assertRaisesRegex(ValueError, 'unexpected classes:io.github.rosemoe'):
            verify_isolation(self.apk, 'unused', rules, workbench=True, forbidden=forbidden)
        for name in ('com.nekolaska.ideprobe.SoraPane', 'io.github.rosemoe.sora.widget.CodeEditor',
                     'assets/SoraWorkbench.lua', 'assets/Sora-LICENSE.txt', 'assets/Sora-NOTICE.txt',
                     'codeEditorStyle'):
            self.write_workbench(omit=name)
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'missing .*' + name):
                verify_isolation(self.apk, 'unused', rules, probe=True, workbench=True, forbidden=forbidden)

    def test_standalone_rejects_each_fixture_marker(self):
        rules, forbidden = standalone_rules()
        fixtures = load_rules()
        fixtures['classes'].extend(['com.nekolaska.ideprobe.direct.Other', 'com.nekolaska.ideprobe.leaf.Other'])
        for kind in ('classes', 'assets', 'resourceKeys'):
            for name in fixtures[kind]:
                self.write_workbench(extra=(kind, name))
                with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'unexpected '):
                    verify_isolation(self.apk, 'unused', rules, probe=True, workbench=True, forbidden=forbidden)

    def test_workbench_requires_debug_scripts_and_matching_manifest(self):
        def sample(package):
            xml = f'''<manifest package="{package}" xmlns:a="http://schemas.android.com/apk/res/android">
                 <permission a:name="{package}.PRIVATE"/>
                 <uses-permission a:name="{package}.PRIVATE"/>
                 <application><provider a:name="androidx.core.content.FileProvider"
                     a:authorities="{package}.fileprovider" a:exported="false"/></application>
                 </manifest>'''
            with ZipFile(self.apk) as apk:
                return dict(manifest=manifest(xml), workbenchScripts=workbench_scripts(apk))

        with ZipFile(self.apk, 'w') as apk:
            with self.assertRaisesRegex(ValueError, 'missing workbench script'):
                workbench_scripts(apk)
            for name in SHARED_SCRIPTS:
                apk.writestr(name, b'-- same file')
        debug = sample(IDE)
        compare_workbench(debug, sample(WORKBENCH_ID))
        changed = sample(WORKBENCH_ID)
        changed['workbenchScripts']['assets/main.lua'] = 'stale'
        with self.assertRaisesRegex(ValueError, 'scripts differ'):
            compare_workbench(debug, changed)
        for key in ('permissions', 'definedPermissions', 'components'):
            changed = sample(WORKBENCH_ID)
            changed['manifest'][key] = debug['manifest'][key]
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, 'manifest differs'):
                compare_workbench(debug, changed)

    def test_empty_unknown_and_ambiguous_rules_fail(self):
        path = self.root / 'rules.json'
        for text in ('{}', '[]', '{"classes":[]}', '{"classes":"wrong"}',
                     '{"classes":[""]}', '{"class":["a.B"]}', '{"classes":["a.B","a.B"]}',
                     '{"classes":["a.B"],"classes":["a.C"]}', '{"assets":["assets/../file"]}'):
            with self.subTest(text=text), self.assertRaises(ValueError):
                path.write_text(text, encoding='utf-8')
                load_rules(path)

    def test_references_are_not_definitions_and_secondary_dex_counts(self):
        rules = {'classes': [AGENT_SERVICE], 'packages': ['com.nekolaska.ai']}
        self.write_fixture()
        row = verify_isolation(self.apk, 'unused', rules)
        self.assertEqual(row['markers'][HOST], 'classes.dex')
        self.assertIsNone(row['markers'][AGENT_SERVICE])
        with self.assertRaisesRegex(ValueError, 'missing classes:'):
            verify_isolation(self.apk, 'unused', rules, probe=True)
        self.write_fixture(ide=True)
        row = verify_isolation(self.apk, 'unused', rules, probe=True)
        self.assertEqual(row['markers'][AGENT_SERVICE], 'classes2.dex')
        with self.assertRaisesRegex(ValueError, 'unexpected classes:'):
            verify_isolation(self.apk, 'unused', rules)
        verify_isolation(self.apk, 'unused', {'packages': ['com.nekolaska.a']})

    def test_partial_matches_fail_in_both_directions(self):
        self.write_fixture()
        rules = {'classes': [HOST, AGENT_SERVICE]}
        with self.assertRaisesRegex(ValueError, AGENT_SERVICE):
            verify_isolation(self.apk, 'unused', rules, probe=True)
        with self.assertRaisesRegex(ValueError, HOST):
            verify_isolation(self.apk, 'unused', rules)

    def test_duplicate_content_and_debuggable_release_do_not_count(self):
        self.write_fixture()
        row = verify_isolation(self.apk, 'unused', {'classes': [AGENT_SERVICE]})
        seen = {}
        register_sample(self.apk, row, seen)
        with self.assertRaisesRegex(ValueError, 'duplicate APK'):
            register_sample(self.root / 'copy.apk', row, seen)
        for flag in (None, 'false'):
            row['manifest']['application']['debuggable'] = flag
            register_sample(self.apk, row, {}, release=True)
        row['manifest']['application']['debuggable'] = 'true'
        with self.assertRaisesRegex(ValueError, 'non-debuggable'):
            register_sample(self.apk, row, {}, release=True)

    def test_control_inherits_dex_and_resources_but_replaces_project_assets(self):
        rules = {'classes': [AGENT_SERVICE], 'resourceKeys': ['probe'], 'assets': ['assets/other.txt']}
        self.write_fixture()
        with self.assertRaisesRegex(ValueError, 'missing classes:'):
            verify_isolation(self.apk, 'unused', rules, control=True)
        self.write_fixture(ide=True)
        verify_isolation(self.apk, 'unused', rules, control=True)
        with self.assertRaisesRegex(ValueError, 'unexpected classes:'):
            verify_isolation(self.apk, 'unused', rules)
        rules['assets'] = ['assets/probe.txt']
        with self.assertRaisesRegex(ValueError, 'unexpected assets:'):
            verify_isolation(self.apk, 'unused', rules, control=True)

    def test_each_non_dex_marker_is_independently_enforced(self):
        self.write_fixture()
        rules = {'components': [AGENT_SERVICE], 'permissions': ['android.permission.INTERNET'],
                 'resourceKeys': ['probe'], 'assets': ['assets/probe.txt'],
                 'native': ['lib/arm64-v8a/libprobe.so', 'libprobe.so']}
        path = self.root / 'rules.json'
        path.write_text(json.dumps(rules), encoding='utf-8')
        verify_isolation(self.apk, 'unused', load_rules(path), probe=True)
        for kind, names in rules.items():
            with self.subTest(kind=kind), self.assertRaisesRegex(ValueError, 'unexpected ' + kind):
                verify_isolation(self.apk, 'unused', {kind: names})
        verify_isolation(self.apk, 'unused', {'assets': ['assets/probe'],
                         'native': ['lib/x86/libprobe.so'], 'components': [HOST]})

    def test_resource_keys_are_not_substring_matches(self):
        for table in (b'\x05\x05probe\0', b'\x05\0' + 'probe\0'.encode('utf-16le')):
            self.assertTrue(resource_key(table, 'probe'))
            self.assertFalse(resource_key(table, 'pro'))
            self.assertFalse(resource_key(table, 'robe'))


if __name__ == '__main__':
    unittest.main()
