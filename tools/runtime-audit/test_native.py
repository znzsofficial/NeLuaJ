import hashlib
import io
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile, ZipInfo

import check_native as audit
import check_d8


CONTRACT = audit.contract_id((audit.CORE / audit.MARKER).read_bytes())
ICON = b'\x89PNG\r\n\x1a\nplaceholder'
PROJECT = b'\x89PNG\r\n\x1a\nproject'
CLASSES = {
    b'lite': audit.HOST | audit.UI,
    b'androidx': audit.HOST | audit.UI | audit.ANDROIDX | {'kotlin.Unit'},
    b'material': audit.HOST | audit.UI | audit.ANDROIDX | audit.MATERIAL | {'kotlin.Unit'},
}


def archive(files):
    stream = io.BytesIO()
    with ZipFile(stream, 'w') as apk:
        for path, data in files.items():
            apk.writestr(ZipInfo(path), data)
    return stream.getvalue()


def shell(profile):
    files = {
        'AndroidManifest.xml': b'\x03\x00\x08\x00', 'resources.arsc': b'resources',
        'classes.dex': profile.encode(), audit.MARKER: CONTRACT, 'META-INF/services/' + audit.SPI: audit.PROVIDER,
        'res/a.png': ICON,
    }
    for path in audit.RUNTIME_NOTICES:
        files[path] = (audit.CORE / path).read_bytes()
    if profile != 'lite':
        files.update({'res/b.png': files.pop('res/a.png'), 'res/a.png': b'library'})
    return files


class ProfilesTest(unittest.TestCase):
    def test_candidate_cannot_select_vm_or_skip_template_checks(self):
        base = ['--ide', 'ide.apk', '--template', 'lite.apk', '--candidate', 'pinned']
        complete = base + ['--template-outputs', 'outputs']
        args = audit.parse_args(complete)
        self.assertEqual('hybrid', args.backend)
        self.assertTrue(args.unified and args.require_all_profiles)
        self.assertEqual(Path('pinned'), args.candidate)
        with patch('sys.stderr', io.StringIO()):
            for bad in [base, complete + ['--backend', 'vm'], complete + ['--native-builder', 'old.apk']]:
                with self.assertRaises(SystemExit):
                    audit.parse_args(bad)
        regression = audit.parse_args(['--ide', 'vm.apk', '--unified', '--backend', 'vm', '--template', 'lite.apk'])
        self.assertIsNone(regression.candidate)

    def test_pack_dependencies_before_build(self):
        audit.check_pack_inputs(audit.PACK_LIBS)
        with TemporaryDirectory() as scratch:
            root = Path(scratch)
            (root / 'arsclib-1.4.0.jar').write_bytes(b'wrong case')
            with self.assertRaisesRegex(ValueError, 'missing local.*ARSCLib'):
                audit.check_pack_inputs(root)
            (root / 'arsclib-1.4.0.jar').unlink()
            (root / 'ARSCLib-1.4.0.jar').write_bytes(b'not the reviewed release')
            with self.assertRaisesRegex(ValueError, 'SHA-256 mismatch'):
                audit.check_pack_inputs(root)

    def test_framework_payload_must_match_input_even_with_valid_entry_names(self):
        path = 'frameworks/android/android-36.apk'
        def data(content):
            return archive({'AndroidManifest.xml': b'xml', 'resources.arsc': content})
        with ZipFile(io.BytesIO(archive({path: data(b'original')}))) as library:
            for entries, error in [({}, 'inventory'), ({path: data(b'other')}, 'differs')]:
                with ZipFile(io.BytesIO(archive(entries))) as apk, self.assertRaisesRegex(ValueError, error):
                    audit.check_frameworks(apk, library)

    def test_all_bundled_project_presets_are_checked(self):
        root = audit.ROOT / 'ide/content/src/main/assets'
        templates = root / 'templates/nelua'
        expected = {'assets/' + file.relative_to(root).as_posix() for file in templates.rglob('*.tpl')}
        guides = {'assets/res/doc/' + f.name: f.read_bytes() for f in
                  (audit.ROOT / 'apps/ide/src/main/assets/res/doc').glob('*.json')}
        with ZipFile(io.BytesIO(archive(guides))) as apk, patch.object(audit, 'check_copy') as copy:
            audit.check_ide_assets(apk)
        with ZipFile(io.BytesIO(archive({**guides, 'assets/res/doc/doc.css': b'old'}))) as apk, \
                patch.object(audit, 'check_copy'), self.assertRaisesRegex(ValueError, 'six native guide'):
            audit.check_ide_assets(apk)
        inspected = {call.args[1] for call in copy.call_args_list if call.args[1].startswith('assets/templates/')}
        self.assertEqual(expected, inspected)

    def test_sdk_pin_and_notice_are_checked_before_build(self):
        with TemporaryDirectory() as directory:
            sdk = Path(directory)
            base = sdk / 'build-tools' / check_d8.REVISION
            (base / 'lib').mkdir(parents=True)
            package = f'<localPackage path="build-tools;{check_d8.REVISION}"/>'
            (base / 'package.xml').write_text(f'<repository>{package}</repository>')
            (base / 'source.properties').write_text(f'Pkg.Revision={check_d8.REVISION}\n')
            (base / 'lib/d8.jar').write_bytes(b'wrong compiler')
            notice = base / 'NOTICE.txt'
            notice.write_bytes(b'other')
            with self.assertRaisesRegex(ValueError, 'attribution'):
                check_d8.check_sdk(sdk)
            notice.write_bytes(b'/lib/d8.jar\nCopyright (c) 2016, the R8 project authors.')
            with self.assertRaisesRegex(ValueError, 'SHA-256 mismatch'):
                check_d8.check_sdk(sdk)

    def test_d8_resources_are_complete_and_exclusive_to_hybrid(self):
        files = {name: name.encode() for name in check_d8.RESOURCES}
        digests = {name: hashlib.sha256(data).hexdigest() for name, data in files.items()}
        def inspect(payload, hybrid=True):
            with ZipFile(io.BytesIO(archive(payload))) as apk, patch.object(check_d8, 'RESOURCES', digests):
                check_d8.check_resources(apk, hybrid)
        inspect(files)
        inspect({}, False)
        for name in files:
            with self.assertRaisesRegex(ValueError, 'missing'):
                inspect({key: data for key, data in files.items() if key != name})
            with self.assertRaisesRegex(ValueError, 'SHA-256 mismatch'):
                inspect(files | {name: b'other'})
            with self.assertRaisesRegex(ValueError, 'unexpected'):
                inspect({name: files[name]}, False)

    def inspect(self, shells, selected='lite', require_all=False, outputs=None):
        payloads = {audit.TEMPLATES[key]: archive(files) for key, files in shells.items()}
        with ZipFile(io.BytesIO(archive(payloads))) as apk, patch.object(audit, 'dex_classes', CLASSES.__getitem__), \
                patch('sys.stdout', io.StringIO()):
            return audit.inspect_templates(apk, CONTRACT, selected, require_all, outputs)

    def test_all_embedded_templates_match_build_outputs(self):
        shells = {key: shell(key) for key in audit.TEMPLATES}
        with TemporaryDirectory() as directory:
            outputs = Path(directory)
            for profile, files in shells.items():
                variant = 'release' if profile == 'lite' else profile
                (outputs / variant).mkdir()
                (outputs / variant / f'runtime-template-{variant}-unsigned.apk').write_bytes(archive(files))
            self.inspect(shells, outputs=outputs)
            shells['material']['resources.arsc'] = b'other build'
            with self.assertRaisesRegex(ValueError, 'embedded material differs'):
                self.inspect(shells, outputs=outputs)

    def test_unified_backend_and_sora(self):
        vm = audit.HOST | audit.UI | audit.IDE | audit.DIRECT | audit.PACK | audit.EMBEDDED_PAGES | {
            'com.nekolaska.compiler.PhoneBuild', 'com.nekolaska.compiler.MixedPack', 'com.nekolaska.apk.PhoneSigning',
            'com.android.apksig.ApkSigner', 'com.android.apksig.ApkVerifier'}
        for old in ('org.spongycastle.LICENSE', 'com.android.apksigner.GenerateSignKey', 'com.android.apksig.JKS'):
            with self.assertRaisesRegex(ValueError, 'legacy signing'):
                audit.check_classes(vm | {old}, 'unified', backend='vm')
        hybrid = vm | audit.HYBRID | {'com.nekolaska.compiler.AutoClassPolicy'}
        audit.check_classes(vm, 'unified', backend='vm')
        for page in audit.EMBEDDED_PAGES:
            with self.assertRaisesRegex(ValueError, 'SupportRunActivity'):
                audit.check_classes(vm - {page}, 'unified', backend='vm')
            with self.assertRaisesRegex(ValueError, 'embedded runner'):
                audit.check_classes(audit.HOST | audit.UI | {page}, 'template')
        audit.check_classes(hybrid, 'unified', backend='hybrid')
        for helper in ('bind.CompiledIndex', 'bind.CompiledJavaCall', 'vm.GenericFor'):
            for role in ('unified', 'template', 'application'):
                classes = hybrid if role == 'unified' else audit.HOST | audit.UI
                with self.assertRaisesRegex(ValueError, helper):
                    audit.check_classes(classes - {'org.luajvm.' + helper}, role, backend='hybrid')
        with self.assertRaisesRegex(ValueError, 'r8wrappers'):
            audit.check_classes(hybrid | {'com.android.tools.r8wrappers.D8Wrapper'}, 'unified', backend='hybrid')
        with self.assertRaisesRegex(ValueError, 'VM-only'):
            audit.check_classes(hybrid, 'unified', backend='vm')
        with self.assertRaisesRegex(ValueError, 'AutoClassPolicy'):
            audit.check_classes(vm, 'unified', backend='hybrid')
        with self.assertRaisesRegex(ValueError, 'CodeEditor'):
            audit.check_classes(vm - {'io.github.rosemoe.sora.widget.CodeEditor'}, 'unified', backend='vm')

    def test_single_lite_and_complete_profiles(self):
        lite = {'lite': shell('lite')}
        self.assertEqual('res/a.png', self.inspect(lite)[2])
        with self.assertRaisesRegex(ValueError, 'missing templates'):
            self.inspect(lite, require_all=True)
        with self.assertRaisesRegex(ValueError, 'missing embedded'):
            self.inspect(lite, 'material')
        all_shells = {key: shell(key) for key in audit.TEMPLATES}
        digest, inventory, icon = self.inspect(all_shells, 'androidx')
        self.assertEqual(hashlib.sha256(archive(all_shells['androidx'])).hexdigest(), digest)
        self.assertEqual(len(CLASSES[b'androidx']), inventory[1])
        self.assertEqual('res/b.png', icon)

    def test_platform_notices_must_survive_in_every_template(self):
        for profile in audit.TEMPLATES:
            for path in ('META-INF/NeLua-Platform-NOTICE.txt', 'META-INF/NeLua-Apache-2.0.txt'):
                with self.subTest(profile=profile, path=path):
                    shells = {key: shell(key) for key in audit.TEMPLATES}
                    shells[profile][path] = b'incomplete'
                    with self.assertRaisesRegex(ValueError, 'NeLua-'):
                        self.inspect(shells)

    def test_unselected_templates_are_audited(self):
        shells = {key: shell(key) for key in audit.TEMPLATES}
        shells['material']['classes.dex'] = b'androidx'
        with self.assertRaisesRegex(ValueError, 'MaterialButton'):
            self.inspect(shells)
        shells['material'] = shell('material') | {'res/c.png': ICON}
        with self.assertRaisesRegex(ValueError, 'one matching template PNG'):
            self.inspect(shells)
        shells['material'] = shell('material') | {'assets/main.luac': b'bad'}
        with self.assertRaisesRegex(ValueError, 'project assets'):
            self.inspect(shells)

    def test_profile_boundaries_and_tool_isolation(self):
        for profile in audit.TEMPLATES:
            for role in ('template', 'application'):
                for flavor, classes in CLASSES.items():
                    if flavor.decode() != profile:
                        with self.assertRaisesRegex(ValueError, 'DEX definitions'):
                            audit.check_classes(classes, role, profile)
                for tool in ('com.nekolaska.compiler.PhoneDirect', 'io.github.rosemoe.sora.widget.CodeEditor',
                             'com.nekolaska.apk.PhonePack', 'com.android.tools.r8.D8', 'org.objectweb.asm.Type'):
                    with self.assertRaisesRegex(ValueError, 'unexpected DEX'):
                        audit.check_classes(CLASSES[profile.encode()] | {tool}, role, profile)

    def test_companion_and_java_inventory(self):
        name = 'Chunk_' + 'a' * 32 + '_Dynamic'
        files = {'assets/modules.list': f'main.lua\t+{name}\n',
                 'assets/main.luac': b'\x1bLua\x55\x00\x19\x93\r\n\x1a\n',
                 'assets/nelua.classes': 'demo.Greeting\n',
                 'assets/nelua.json': json.dumps(dict(appName='App', packageName='org.demo', trustedJava=True))}
        def inspect():
            with ZipFile(io.BytesIO(archive(files))) as apk:
                return audit.check_application(apk, apk.namelist(), backend='hybrid')
        self.assertEqual({'com.nekolaska.generated.' + name, 'demo.Greeting'}, inspect())
        files['assets/nelua.classes'] = 'android.widget.Button\n'
        with self.assertRaisesRegex(ValueError, 'project class'):
            inspect()
        files['assets/nelua.classes'] = 'demo.Greeting\n'
        files['assets/nelua.json'] = json.dumps(dict(appName='App', packageName='org.demo'))
        with self.assertRaisesRegex(ValueError, 'trusted'):
            inspect()

    def test_automatic_exports_require_hybrid_and_respect_vm_controls(self):
        name = 'Chunk_' + 'a' * 32 + '_Dynamic'
        def inspect(backend, main='main.lua', **options):
            files = {
                'assets/modules.list': f'lib.lua\t{name}\n{main}\n',
                'assets/main.luac': b'\x1bLua\x55\x00\x19\x93\r\n\x1a\n',
                'assets/nelua.json': json.dumps(dict(appName='App', packageName='com.example.app', **options)),
            }
            with ZipFile(io.BytesIO(archive(files))) as apk:
                return audit.check_application(apk, apk.namelist(), backend=backend)

        expected = {'com.nekolaska.generated.' + name}
        self.assertEqual(expected, inspect('hybrid'))
        self.assertEqual(expected, inspect('hybrid', jvmModules=['lib.lua']))
        with self.assertRaisesRegex(ValueError, 'JVM module inventory'):
            inspect('hybrid', jvmModules=[])
        with self.assertRaisesRegex(ValueError, 'expected VM'):
            inspect('vm', jvmModules=['lib.lua'])
        self.assertEqual(expected, inspect('hybrid', experimentalSyncUi=True, trustedJava=True))
        with self.assertRaisesRegex(ValueError, 'trustedJava'):
            inspect('hybrid', experimentalSyncUi=True)
        for backend, fields in [('vm', {}), (None, {}), ('hybrid', {'jvmModules': []}),
                                ('hybrid', {'jvmModules': ['lib.lua']})]:
            with self.assertRaisesRegex(ValueError, 'expected VM'):
                inspect(backend, experimentalSyncUi=True, trustedJava=True, **fields)
        with self.assertRaisesRegex(ValueError, 'expected VM'):
            inspect('hybrid', main='main/init.lua\tChunk_' + 'b' * 32 + '_Dynamic')

    def test_export_must_use_the_correct_template_icon_path_and_config(self):
        config = dict(appName='App', packageName='com.example.app', icon='assets/icon.png')
        for profile in audit.TEMPLATES:
            path = 'res/a.png' if profile == 'lite' else 'res/b.png'
            files = shell(profile) | {
                'assets/modules.list': 'main.lua', 'assets/main.luac': b'\x1bLua\x55\x00\x19\x93\r\n\x1a\n',
                'assets/icon.png': PROJECT, path: PROJECT,
                'assets/nelua.json': json.dumps(config if profile == 'lite' else dict(config, runtime=profile)),
            }
            with ZipFile(io.BytesIO(archive(files))) as apk:
                self.assertEqual(set(), audit.check_application(apk, apk.namelist(), profile, path))
                if profile != 'lite':
                    with self.assertRaisesRegex(ValueError, 'expected runtime'):
                        audit.check_application(apk, apk.namelist())
                    with self.assertRaisesRegex(ValueError, 'project icon'):
                        audit.check_application(apk, apk.namelist(), profile, 'res/a.png')


if __name__ == '__main__':
    unittest.main()
