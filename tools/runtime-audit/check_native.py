"""Check local NeLua APK contents. Does not verify signatures or run Android."""

import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import struct
import sys
from zipfile import BadZipFile, ZipFile
from zlib import error as ZlibError

from audit import dex_classes
from check_d8 import check_resources, check_upstream


ROOT = Path(__file__).resolve().parents[2]
PACK_LIBS = ROOT / 'ide/packager/libs'
PACK_JARS = {
    'ARSCLib-1.4.0.jar': '828d7f64ce61c9e67d2f627c3e47c5ec36a9539862f906c0c3af9cd835e04f82',
}
CORE = ROOT / 'runtime/core/src/main/resources'
RUNTIME_NOTICES = ('META-INF/LICENSE-lua.txt', 'META-INF/LICENSE-luajvm.txt',
                   'META-INF/NeLua-Platform-NOTICE.txt', 'META-INF/NeLua-Apache-2.0.txt')
MARKER = 'META-INF/nelua.runtime'
SPI = 'org.luajvm.spi.CoroutineThreads'
PROVIDER = 'org.luajvm.android.runtime.AndroidCoroutineThreads'
EMBEDDED = 'assets/nelua-template.apk'
TEMPLATES = {'lite': EMBEDDED, 'androidx': 'assets/nelua-androidx.apk', 'material': 'assets/nelua-material.apk'}
ANDROIDX = {'androidx.appcompat.app.AppCompatActivity', 'androidx.recyclerview.widget.RecyclerView'}
MATERIAL = {'com.google.android.material.button.MaterialButton'}
BASELINE = {'assets/dexopt/baseline.prof', 'assets/dexopt/baseline.profm'}
HOST = {'org.luajvm.vm.LuaPlatform', 'org.luajvm.core.LuaThread', SPI, PROVIDER,
        # User DEX links to these helpers after the template has been built.
        'org.luajvm.bind.CompiledIndex', 'org.luajvm.bind.CompiledJavaCall',
        'org.luajvm.vm.NumericFor', 'org.luajvm.vm.GenericFor', 'org.luajvm.vm.LuaArith', 'org.luajvm.vm.TableDot',
        'com.nekolaska.rules.JavaCallRules',
        'com.nekolaska.rules.JavaArity', 'com.nekolaska.layout.LayoutSpec',
        'org.luajvm.android.compat.JavaApiCompat', 'com.nekolaska.modules.LuaRuntime',
        'com.nekolaska.async.TaskScope', 'com.nekolaska.host.LuaPage', 'com.nekolaska.config.ProjectConfig'}
EMBEDDED_PAGES = {'com.nekolaska.embedded.SupportRunActivity$AndroidX',
                  'com.nekolaska.embedded.SupportRunActivity$Material'}
UI = {'com.nekolaska.ui.LuaApplication', 'com.nekolaska.ui.LuaScreenActivity',
      'com.nekolaska.ui.ViewFrame', 'com.nekolaska.ui.ViewFrame$Painter',
      'com.nekolaska.ui.ProjectPageActivity', 'com.nekolaska.ui.LuaUi'}
IDE = {'com.nekolaska.ide.ProjectsActivity', 'com.nekolaska.ide.EditorActivity',
       'com.nekolaska.io.FileMutationEngine', 'com.nekolaska.home.ProjectInventory',
       'com.nekolaska.editor.EditorCompletion',
       'com.nekolaska.ideprobe.SourcePane', 'io.github.rosemoe.sora.widget.CodeEditor',
       'com.nekolaska.runner.RunActivity', 'com.nekolaska.language.RunSnapshot'}
PACK = {'com.nekolaska.apk.NeLuaPackActivity', 'com.nekolaska.apk.PhonePack',
        'com.nekolaska.language.PhoneBundle', 'com.nekolaska.language.RunSnapshot'}
BUILDERS = ('builder', 'native_builder')
HYBRID = {'com.nekolaska.compiler.DynamicClassEmitter', 'com.nekolaska.compiler.PhoneClassCompiler',
          'com.nekolaska.compiler.PhoneDex', 'com.android.tools.r8.D8'}
OLD_BUILDER = ('com.nekolaska.MainActivity', 'com.nekolaska.App', 'com.nekolaska.CrashHandler',
               'com.nekolaska.adapter.', 'com.nekolaska.fragments.', 'com.nekolaska.dialog.',
               'com.nekolaska.data.BuildOptions', 'com.nekolaska.data.ProjectItem',
               'com.nekolaska.data.InitConfig', 'com.nekolaska.utils.CompileUtil',
               'com.nekolaska.utils.Agent', 'com.nekolaska.apk.BuildPipeline',
               'com.nekolaska.apk.BuildInputs', 'com.nekolaska.apk.BuildHistory',
               'com.nekolaska.apk.Editor', 'com.nekolaska.apk.RuntimeAssets',
               'com.nekolaska.apk.Welcome', 'com.reandroid.apkeditor.', 'com.f3401pal.')
DIRECT = {'com.nekolaska.compiler.PhoneDirect', 'com.nekolaska.compiler.DirectEmitter',
          'com.nekolaska.language.PhoneBundle'}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read(apk, name, limit=4 * 1024 * 1024):
    require(0 < apk.getinfo(name).file_size <= limit, f'empty or oversized {name}')
    return apk.read(name)


def check_copy(apk, target, source):
    # Windows and CI checkouts may disagree on text line endings.
    require(read(apk, target).replace(b'\r\n', b'\n') == source.read_bytes().replace(b'\r\n', b'\n'),
            f'{target} differs from {source}')


def contract_id(data):
    require(re.fullmatch(rb'nelua-[0-9]+(?:\r?\n)?', data), f'invalid {MARKER}')
    return data.rstrip(b'\r\n')


def check_ide_assets(apk):
    assets = ROOT / 'ide/content/src/main/assets'
    check_copy(apk, 'assets/android.json', assets / 'android.json')
    guides = {f'assets/res/doc/nelua_{name}.json' for name in
              ('ai', 'language', 'layout', 'project', 'legacy', 'api')}
    require({p for p in apk.namelist() if p.startswith('assets/res/doc/') and not p.endswith('/')} == guides,
            'expected only the six native guide assets')
    for name in guides:
        check_copy(apk, name, ROOT / 'apps/ide/src/main' / name)
    for preset in ('files', 'android', 'starter', 'form', 'pages'):
        files = ['main.lua.tpl', 'layout.lua.tpl', 'README.md.tpl']
        if preset not in ('starter', 'form'):
            files.append('nelua.json.tpl')
        if preset == 'pages':
            files.extend(('detail.lua.tpl', 'detail_layout.lua.tpl'))
        for filename in files:
            name = f'templates/nelua/{preset}/{filename}'
            check_copy(apk, 'assets/' + name, assets / name)
    for name in ('Sora-LICENSE.txt', 'Sora-NOTICE.txt'):
        check_copy(apk, 'assets/' + name, ROOT / 'ide/sora/src/main/assets' / name)
    check_copy(apk, 'assets/NELUA.md', ROOT / 'docs/ai/NELUA.md')
    check_copy(apk, 'assets/nelua-api.json', ROOT / 'docs/ai/api.json')


def icon_entry(names, apk=None, reference=None):
    # Release builds shorten resource paths. Use the single Lite PNG as an independent
    # witness for the same placeholder in variants with library resources.
    paths = [name for name in names if name.startswith('res/') and name.endswith('.png')]
    if reference is not None:
        paths = [name for name in paths if apk.getinfo(name).file_size == len(reference)
                 and read(apk, name) == reference]
    require(len(paths) == 1 and '\\' not in paths[0] and
            not set(paths[0].split('/')).intersection({'', '.', '..'}), 'expected one matching template PNG')
    return paths[0]


def user_code_sha256(apk, generated):
    """Recompute PhoneBuild's code identity from a validated standalone APK, excluding its runtime."""
    digest = hashlib.sha256(b'nelua-code-v1\0')

    def entry(label, path):
        data = read(apk, path)
        digest.update(label.encode('ascii') + b'\0' + struct.pack('>I', len(data)))
        digest.update(data)

    entry('assets/modules.list', 'assets/modules.list')
    if 'assets/nelua.classes' in apk.namelist():
        entry('assets/nelua.classes', 'assets/nelua.classes')
    for path in sorted(n for n in apk.namelist() if n.endswith('.luac')):
        entry(path, path)
    if generated:
        count = sum(bool(re.fullmatch(r'classes[0-9]*\.dex', n)) for n in apk.namelist())
        entry('user.dex', f'classes{count}.dex')
    for path in sorted(n for n in apk.namelist() if n.startswith('lib/') and n.endswith('.so')):
        entry(path, path)
    return digest.hexdigest()


def check_application(apk, names, profile='lite', icon_path=None, backend=None):
    config = json.loads(read(apk, 'assets/nelua.json', 65536).decode('utf-8-sig'))
    require(isinstance(config, dict) and all(isinstance(config.get(key), str) and config[key].strip()
            for key in ('appName', 'packageName')), 'missing appName or packageName in assets/nelua.json')
    require(config.get('runtime', 'lite') == profile, f'expected runtime {profile} in assets/nelua.json')
    if 'icon' in config:
        icon = config['icon']
        require(isinstance(icon, str) and icon.startswith('assets/') and icon.lower().endswith('.png')
                and read(apk, icon) == read(apk, icon_path or icon_entry(names)), 'project icon not installed in template')

    # Mirror the module identity and chunk limits in PhoneBundle.compile.
    paths = read(apk, 'assets/modules.list', 128 * 289).decode('ascii').splitlines()
    selected = config.get('jvmModules', [])
    # Only a verified hybrid IDE can select modules absent from the project configuration.
    automatic = backend == 'hybrid' and 'jvmModules' not in config
    sync = config.get('experimentalSyncUi', False)
    require(isinstance(sync, bool), 'invalid experimentalSyncUi')
    require(not sync or config.get('trustedJava') is True, 'owner page requires trustedJava')
    require(isinstance(selected, list) and len(selected) <= 16 and all(isinstance(x, str) for x in selected)
            and len(set(selected)) == len(selected), 'invalid JVM selection')
    targets, chunks = {}, set()
    require(1 <= len(paths) <= 128, 'invalid module count')
    modules = set()
    has_main = False
    total = 0
    for entry in paths:
        path, sep, target = entry.partition('\t')
        require(len(path) <= 240 and not path.startswith('assets/') and
                re.fullmatch(r'[A-Za-z_][A-Za-z_0-9]*(/[A-Za-z_][A-Za-z_0-9]*)*\.lua', path),
                f'invalid module path {path!r}')
        module = path[:-4].replace('/', '.').removesuffix('.init')
        has_main |= module == 'main'
        require(module.lower() not in modules, f'duplicate module {module}')
        modules.add(module.lower())
        if sep:
            # The inventory verifies selection and isolation. Bounded execution is
            # checked against the original bound IR by AutoClassPolicy, not the APK.
            partial = target.startswith('+')
            require(backend != 'vm' and (not sync or automatic) and
                    (automatic if partial else not (automatic and module == 'main')),
                    f'expected VM module: {path}')
            if partial:
                target = target[1:]
            require(re.fullmatch(r'Chunk_[0-9a-f]{32}_Dynamic', target), 'invalid generated class')
            targets[path] = 'com.nekolaska.generated.' + target
            if not partial:
                continue
        chunks.add('assets/' + path + 'c')
        chunk = read(apk, 'assets/' + path + 'c', 131072)
        require(chunk.startswith(b'\x1bLua\x55\x00\x19\x93\r\n\x1a\n'), f'not a Lua 5.5 chunk: {path}')
        total += len(chunk)
    require(has_main and total <= 2097152, 'missing main module or bytecode budget exceeded')
    require({name for name in names if name.lower().endswith('.luac')} ==
            chunks, 'unlisted Lua bytecode in APK')
    require((automatic or set(targets) == set(selected)) and len(set(targets.values())) == len(targets) <= 16,
            'JVM module inventory differs from configuration')
    generated = set(targets.values())
    if 'assets/nelua.classes' in names:
        require(backend == 'hybrid' and config.get('trustedJava') is True,
                'Java sources require a trusted hybrid build')
        inventory = read(apk, 'assets/nelua.classes', 256 * 241).decode('ascii')
        java = inventory.split('\n')[:-1]
        require(inventory.endswith('\n') and 1 <= len(java) <= 256 and len(set(java)) == len(java),
                'invalid Java class inventory')
        for name in java:
            require(len(name) <= 240 and re.fullmatch(r'(?:[a-zA-Z_]\w*\.)+[a-zA-Z_]\w*(?:\$\w+)*', name)
                    and not name.startswith(('java.', 'javax.', 'android.', 'androidx.', 'dalvik.', 'kotlin.',
                        'kotlinx.', 'sun.', 'libcore.', 'com.android.', 'com.nekolaska.', 'com.androlua.',
                        'com.google.', 'org.luajvm.', 'org.eclipse.', 'org.xml.', 'org.xmlpull.', 'org.json.', 'org.w3c.')),
                    'invalid project class name')
        generated.update(java)
    return generated


def check_classes(classes, role, profile='lite', backend=None):
    builder = role in BUILDERS or role == 'unified'
    required = HOST | (PACK if role in BUILDERS else UI)
    if role in ('ide', 'unified'):
        required |= IDE
    if role == 'unified':
        require(not any(c.startswith(('org.spongycastle.', 'com.android.apksigner.',
                                      'com.android.apksig.JKS')) for c in classes),
                'legacy signing dependency in unified IDE')
        require(not any(c.startswith('com.android.tools.r8wrappers.') for c in classes),
                'unexpected SDK r8wrappers in unified IDE')
        required |= PACK | EMBEDDED_PAGES | {'com.nekolaska.compiler.PhoneBuild', 'com.android.apksig.ApkSigner',
                            'com.android.apksig.ApkVerifier'}
        if backend == 'hybrid':
            required |= HYBRID | {'com.nekolaska.compiler.AutoClassPolicy'}
        elif backend == 'vm':
            require(not classes.intersection(HYBRID | {'com.nekolaska.compiler.AutoClassPolicy'}),
                    'hybrid compiler in VM-only IDE')
    if role == 'ide' or builder:
        required |= DIRECT
    if role in ('native_builder', 'unified'):
        required |= {'com.nekolaska.compiler.MixedPack', 'com.nekolaska.apk.PhoneSigning'}
    elif role == 'builder':
        required |= {'com.nekolaska.MainActivity', 'com.nekolaska.App', 'org.luaj.LuaClosure'}
    if role in ('template', 'application'):
        require(not classes.intersection(EMBEDDED_PAGES), 'embedded runner in standalone runtime')
        require(profile in TEMPLATES, f'unknown runtime profile: {profile}')
        if profile != 'lite':
            required |= ANDROIDX
        if profile == 'material':
            required |= MATERIAL
    missing = sorted(required - classes)
    require(not missing, 'missing DEX definitions: ' + ', '.join(missing))

    forbidden = ('com.nekolaska.runtime.JvmCoroutineThreads', 'org.luajvm.rewriter.', 'org.luajvm.tools.',
                 'com.nekolaska.compiler.JvmClassBackend', 'com.nekolaska.compiler.CompilerCli',
                 'com.nekolaska.io.MutationTestHook')
    if not builder:
        forbidden += ('com.nekolaska.compiler.DynamicClassEmitter', 'com.nekolaska.compiler.PhoneClassCompiler',
                      'org.eclipse.jdt.', 'com.nekolaska.compiler.ProjectJavaCompiler',
                      # AGP also emits Desugar* and RecordTag helpers in this package.
                      'com.android.tools.r8.D8', 'com.android.tools.r8.R8', 'com.android.tools.r8.internal.')
    elif classes & HYBRID:
        require(HYBRID <= classes, 'incomplete hybrid Builder')
    elif role in ('native_builder', 'unified'):
        forbidden += ('com.android.tools.r8.R8', 'com.android.tools.r8.internal.', 'org.objectweb.asm.')
    if role not in ('ide', 'unified'):
        forbidden += ('com.nekolaska.ide.', 'com.nekolaska.ideprobe.', 'com.nekolaska.editor.',
                      'com.nekolaska.home.', 'com.nekolaska.runner.', 'io.github.rosemoe.sora.')
    # Only the old combined Builder ships LuaJ++ and the legacy project workflow.
    if role != 'builder':
        forbidden += ('org.luaj.', 'com.luajava.', 'com.androlua.LuaActivity',
                      'com.androlua.LuaApplication', 'com.nekolaska.ai.', 'com.nekolaska.mcp.')
        if role == 'unified':
            # The IDE owns InitConfigContract and InitConfigDocument for legacy migration.
            forbidden += tuple(p for p in OLD_BUILDER if p != 'com.nekolaska.data.InitConfig')
            require('com.nekolaska.data.InitConfig' not in classes, 'legacy Builder config in IDE')
        elif role == 'native_builder':
            forbidden += OLD_BUILDER + ('com.androlua.', 'com.nekolaska.ui.LuaScreenActivity',
                                        'com.nekolaska.ui.LuaApplication', 'com.nekolaska.ui.ProjectPageActivity')
        else:
            forbidden += ('org.objectweb.asm.', 'com.nekolaska.apk.')
    if role in ('template', 'application'):
        forbidden += ('com.nekolaska.host.VmDebugger', 'com.nekolaska.embedded.ScriptDebugSession',
                      'com.nekolaska.ide.ScriptDebugService')
        forbidden += ('com.androlua.', 'com.nekolaska.language.', 'com.nekolaska.compiler.',
                      'com.nekolaska.io.', 'com.reandroid.', 'com.android.apksig.', 'com.android.apksigner.',
                      'org.bouncycastle.', 'org.spongycastle.')
        if profile != 'material':
            forbidden += ('com.google.android.material.',)
        if profile == 'lite':
            forbidden += ('androidx.appcompat.', 'androidx.recyclerview.')
    # The shared frontend has five compiler-only types in the historical editor package.
    frontend = {'LuaAst', 'LuaAstBindings', 'LuaAstIndex', 'LuaAstParser', 'LuaLocalLowering'}
    def shared(name):
        return builder and name.startswith('com.nekolaska.editor.') and \
            name.split('$', 1)[0].removeprefix('com.nekolaska.editor.') in frontend
    leaked = sorted(name for name in classes if name.startswith(forbidden) and not shared(name))
    require(not leaked, 'unexpected DEX definitions: ' + ', '.join(leaked[:5]))


def check_pack_inputs(directory):
    # Check spelling even on case-insensitive developer filesystems.
    files = {file.name: file for file in directory.iterdir()}
    for name, expected in PACK_JARS.items():
        file = files.get(name)
        require(file and file.is_file() and not file.is_symlink(), f'missing local pack-ui dependency: {name}')
        with file.open('rb') as stream:
            actual = hashlib.file_digest(stream, 'sha256').hexdigest()
        require(actual == expected, f'{name} SHA-256 mismatch: expected {expected}, found {actual}')


def check_frameworks(apk, library):
    def tables(archive):
        return {n for n in archive.namelist() if n.startswith('frameworks/android/') and n.endswith('.apk')}
    expected = tables(library)
    require(expected and tables(apk) == expected, 'ARSCLib framework inventory mismatch')
    for name in sorted(expected):
        require(read(apk, name, 32 << 20) == read(library, name, 32 << 20),
                f'ARSCLib framework differs from pinned input: {name}')


def check_native_builder(apk, names, manifest, unified=False):
    # Android's binary XML string pool can use either UTF-8 or UTF-16LE. Match
    # terminated strings, independent of resource IDs, ZIP order and signing.
    def mentions(value):
        return any((value + '\0').encode(codec) in manifest for codec in ('utf-8', 'utf-16le'))
    companion = ('com.nekolaska.builder.next', 'com.nekolaska.builder.next.PACK_NELUA')
    storage = ('android.permission.MANAGE_EXTERNAL_STORAGE', 'android.permission.READ_EXTERNAL_STORAGE',
               'android.permission.WRITE_EXTERNAL_STORAGE')
    expected = (':builder', 'github.znzsofficial.neluaj.next') if unified else companion
    if unified:
        for value in (*EMBEDDED_PAGES, ':nelua'):
            require(mentions(value), f'missing embedded runner manifest entry: {value}')
    for value in (*expected, 'com.nekolaska.apk.NeLuaPackActivity', 'android.permission.REQUEST_INSTALL_PACKAGES'):
        require(mentions(value), f'missing native Builder manifest entry: {value}')
    for value in ('com.nekolaska.MainActivity', 'com.nekolaska.App', 'com.nekolaska.Builder.action.OPEN_PROJECT',
                  *(companion if unified else storage)):
        require(not mentions(value), f'legacy Builder manifest entry: {value}')
    for path in names:
        # ARSCLib carries platform resource tables in APK containers. Refuse
        # executable code or arbitrary nested archives under the same prefix.
        if re.fullmatch(r'frameworks/android/android-[0-9]+\.apk', path):
            with ZipFile(io.BytesIO(read(apk, path))) as framework:
                require(sorted(framework.namelist()) == ['AndroidManifest.xml', 'resources.arsc'],
                        f'unexpected framework contents: {path}')
            continue
        # AGP may package baseline profiles in non-debuggable variants.
        if path.endswith('/') or path in BASELINE or path == EMBEDDED or (unified and path in TEMPLATES.values()):
            continue
        name = path.lower()
        require((unified or not name.startswith('assets/')) and not name.endswith(('.apk', '.jar', '.apks', '.aab')),
                f'unexpected native Builder payload: {path}')
        require(name not in ('apkeditor.properties', 'strings/strings.properties',
                             'meta-inf/services/com.android.tools.lint.client.api.issueregistry')
                and not re.fullmatch(r'res/layout[^/]*/(?:activity_main|fragment_build_\w+|fragment_project_list|'
                                     r'dialog_set_base|item_build_history\w*|item_project)\.xml', name),
                f'legacy Builder resource: {path}')


def check_apk(apk, role, contract, profile='lite', icon_path=None, backend=None):
    names = set(apk.namelist())
    require(len(names) == len(apk.infolist()), 'duplicate ZIP entries')
    ecj = 'org/eclipse/jdt/internal/compiler/'
    if role == 'unified' and backend == 'hybrid':
        for path in ('nelua-notices/ASM.txt', 'nelua-notices/ECJ.txt',
                     'nelua-notices/Protobuf.txt', 'nelua-notices/R8-libraries.txt'):
            check_copy(apk, path, ROOT / 'compiler/java/src/main/resources' / path)
        for path in ('nelua-platform.zip', ecj + 'parser/parser1.rsc',
                     ecj + 'parser/readableNames.props', ecj + 'problem/messages.properties'):
            require(path in names and apk.getinfo(path).file_size, f'missing Java compiler resource: {path}')
        with ZipFile(io.BytesIO(read(apk, 'nelua-platform.zip', 2 << 20))) as platform:
            require({'java/lang/Object.class', 'android/view/View.class'} <= set(platform.namelist()),
                    'incomplete Java type archive')
    elif role in ('template', 'application') or (role == 'unified' and backend == 'vm'):
        require('nelua-platform.zip' not in names and not any(n.startswith((ecj, 'nelua-notices/')) for n in names),
                f'Java compiler resources leaked into {role}')
    manifest = read(apk, 'AndroidManifest.xml')
    require('classes.dex' in names and manifest.startswith(b'\x03\x00\x08\x00')
            and apk.getinfo('resources.arsc').file_size > 0,
            'expected a standalone Android APK')
    if role == 'template':
        allowed = BASELINE if profile != 'lite' else set()
        require(not any(n.startswith('assets/') and not n.endswith('/') and n not in allowed for n in names),
                'template contains project assets, rebuild with -PneluaBuildTemplate=true')
    classes, dex = set(), {}
    for name in sorted(names):
        if re.fullmatch(r'classes[0-9]*\.dex', name):
            data = read(apk, name, 256 * 1024 * 1024)
            dex[name] = hashlib.sha256(data).hexdigest()
            for cls in dex_classes(data):
                if cls in classes:
                    raise ValueError(f'duplicate definition of {cls} in {name}')
                classes.add(cls)
        elif role != 'builder':
            key = name.lower()
            require(not key.endswith(('.dex', '.lua')) and not key.startswith('lua/'),
                    f'unexpected script or DEX: {name}')
            if role != 'application':
                require(not key.endswith(('.luac', '.aly')) and not key.startswith(('assets/activities/', 'assets/mods/')),
                        f'unexpected legacy asset: {name}')
    require(set(dex) == {'classes.dex'} | {f'classes{i}.dex' for i in range(2, len(dex) + 1)},
            'non-contiguous multidex entries')
    check_classes(classes, role, profile, backend)
    if role == 'unified':
        check_pack_inputs(PACK_LIBS)
        with ZipFile(PACK_LIBS / 'ARSCLib-1.4.0.jar') as library:
            check_frameworks(apk, library)
        check_resources(apk, bool(classes & HYBRID))
    elif role == 'template':
        check_resources(apk, False)
    require(contract_id(read(apk, MARKER, 64)) == contract, f'expected {contract!r} in {MARKER}')
    spi = read(apk, 'META-INF/services/' + SPI, 4096).decode('utf-8').splitlines()
    require([line.strip() for line in spi if line.strip()] == [PROVIDER], 'incorrect coroutine SPI')
    for name in RUNTIME_NOTICES:
        check_copy(apk, name, CORE / name)
    require((EMBEDDED in names) == (role in BUILDERS or role == 'unified'), f'wrong placement of {EMBEDDED}')
    if role != 'unified':
        require(not (names & (set(TEMPLATES.values()) - {EMBEDDED})), 'unexpected optional template')
    generated = set()
    if role in ('ide', 'unified'):
        check_ide_assets(apk)
        if role == 'unified':
            for name in ('PackUi-NOTICE.txt', 'PackUi-Apache-2.0.txt'):
                check_copy(apk, 'assets/' + name, ROOT / 'ide/packager/src/main/assets' / name)
            license_path = 'META-INF/NeLua-OpenJDK-KeyProtector-LICENSE.txt'
            check_copy(apk, license_path, ROOT / 'ide/packager/src/main/resources' / license_path)
            check_native_builder(apk, names, manifest, unified=True)
        require(not classes.intersection({'com.androlua.MinimapViewport', 'com.nekolaska.ideprobe.SoraPane',
                                          'com.nekolaska.ideprobe.SoraViewport'}), 'legacy editor adapter in native IDE')
    elif role == 'native_builder':
        check_native_builder(apk, names, manifest)
    elif role == 'application':
        generated = check_application(apk, names, profile, icon_path, backend)
        if generated:
            extra = f'classes{len(dex)}.dex'
            require(len(dex) > 1 and set(dex_classes(read(apk, extra, 1 << 20))) == generated,
                    'unexpected class inventory in generated DEX')
    if role in ('template', 'application'):
        path = icon_entry(names) if profile == 'lite' else icon_path
        require(path and read(apk, path).startswith(b'\x89PNG\r\n\x1a\n'), 'missing standalone PNG icon')
    require('META-INF/nelua.phone' not in names, 'compiler pairing proof leaked into APK')
    return dex, len(classes), generated


def inspect_templates(apk, contract, selected, require_all=False, outputs=None):
    present = {profile for profile, name in TEMPLATES.items() if name in apk.namelist()}
    require(selected in present, f'missing embedded template for {selected}')
    if outputs or require_all or present != {'lite'}:
        require(present == set(TEMPLATES), f'missing templates: {sorted(set(TEMPLATES) - present)}')
    reference = None
    result = None
    for profile, name in TEMPLATES.items():
        if profile not in present:
            continue
        data = read(apk, name, 128 << 20)
        with ZipFile(io.BytesIO(data)) as shell:
            path = icon_entry(shell.namelist(), shell, reference)
            if profile == 'lite':
                reference = read(shell, path)
            inventory = check_apk(shell, 'template', contract, profile, path)
            digest = hashlib.sha256(data).hexdigest()
            if outputs:
                variant = 'release' if profile == 'lite' else profile
                path_on_disk = outputs / variant / f'runtime-template-{variant}-unsigned.apk'
                with path_on_disk.open('rb') as built:
                    require(hashlib.file_digest(built, 'sha256').hexdigest() == digest,
                            f'embedded {profile} differs from {path_on_disk}')
            if profile == selected:
                result = digest, inventory, path
            else:
                print(f'embedded {profile} {len(inventory[0])} DEX {inventory[1]} classes SHA256={digest}')
    return result


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--ide', type=Path, required=True, help='native-ide APK')
    parser.add_argument('--unified', action='store_true', help='require an internal packager and matching template')
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--backend', choices=('vm', 'hybrid'), help='internal compiler regression check')
    mode.add_argument('--candidate', type=Path, metavar='R8_DIRECTORY',
                      help='require a full IDE, three templates and pinned r8lib.jar plus mapping. Does not authorize distribution')
    parser.add_argument('--template-outputs', type=Path, help='compare all three profiles with the AGP APK output directory')
    builders = parser.add_mutually_exclusive_group()
    builders.add_argument('--builder', type=Path, help='combined legacy + NeLua Builder Debug APK')
    builders.add_argument('--native-builder', type=Path, help='standalone NeLua Builder APK (VM or hybrid)')
    parser.add_argument('--profile', choices=TEMPLATES, default='lite', help='profile of --template and --application')
    parser.add_argument('--require-all-profiles', action='store_true', help='reject Lite-only unified IDEs')
    parser.add_argument('--template', type=Path, help='empty runtime template APK for the selected profile')
    parser.add_argument('--application', type=Path, help='standalone application exported on the phone')
    parser.add_argument('--code-sha256', help='expected user code SHA-256 from the IDE run report')
    args = parser.parse_args(argv)
    if args.candidate:
        if not args.template_outputs or not args.template or args.builder or args.native_builder:
            parser.error('--candidate requires --template and --template-outputs without a companion APK')
        args.unified = args.require_all_profiles = True
        args.backend = 'hybrid'
    if args.code_sha256 is not None and not (args.application and args.unified and re.fullmatch('[a-fA-F0-9]{64}', args.code_sha256)):
        parser.error('--code-sha256 requires 64 hex digits, --unified and --application')
    if bool(args.unified or args.builder or args.native_builder) != bool(args.template):
        parser.error('pass --template with --unified, --builder or --native-builder')
    if (args.profile != 'lite' or args.require_all_profiles or args.template_outputs or args.backend) and not args.unified:
        parser.error('backend and optional template checks require --unified')
    if args.profile != 'lite' and (args.builder or args.native_builder):
        parser.error('external Builders only support Lite')
    return args


def main():
    args = parse_args()
    role = 'checkout'
    try:
        contract = contract_id((CORE / MARKER).read_bytes())
        hashes, dexes = {}, {}
        embedded_template = None
        icon_path = None
        for role in ('ide', 'template', *BUILDERS, 'application'):
            path = getattr(args, role)
            if path is None:
                continue
            with path.open('rb') as stream:
                hashes[role] = hashlib.file_digest(stream, 'sha256').hexdigest()
                if role == 'ide' and args.candidate:
                    check_upstream(args.candidate, path)
                if role == 'template' and embedded_template:
                    # The identical bytes were already audited inside the IDE.
                    digest, inventory, icon_path = embedded_template
                    require(digest == hashes[role], 'embedded template differs from --template')
                    dexes[role], count, generated = inventory
                else:
                    with ZipFile(stream) as apk:
                        kind = 'unified' if role == 'ide' and args.unified else role
                        dexes[role], count, generated = check_apk(apk, kind, contract, args.profile, icon_path, args.backend)
                        if kind == 'unified':
                            embedded_template = inspect_templates(apk, contract, args.profile, args.require_all_profiles,
                                                                  args.template_outputs)
                        if kind in BUILDERS:
                            with apk.open(EMBEDDED) as embedded:
                                require(hashlib.file_digest(embedded, 'sha256').hexdigest() == hashes['template'],
                                        'embedded template differs from --template')
                        if role == 'application' and args.template:
                            base = dexes[role].copy()
                            if generated:
                                del base[f'classes{len(base)}.dex']
                            require(base == dexes['template'], 'application DEX differs from template')
                            if args.unified:
                                code = user_code_sha256(apk, generated)
                                require(not args.code_sha256 or args.code_sha256.lower() == code,
                                        f'user code SHA-256 mismatch: {code}')
                                print(f'user code SHA256={code}')
            with path.open('rb') as stream:
                require(hashlib.file_digest(stream, 'sha256').hexdigest() == hashes[role],
                        'APK changed during inspection')
            print(f"{role} {contract.decode()} {len(dexes[role])} DEX {count} classes SHA256={hashes[role]}")
    except (OSError, ValueError, KeyError, RuntimeError, BadZipFile, EOFError, struct.error, ZlibError) as error:
        print(f'{role}: {error}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
