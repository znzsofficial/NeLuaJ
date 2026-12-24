"""Run only on a disposable NeLuaJ_UI emulator. Keep raw evidence outside the repo."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

out = Path(sys.argv[1])
source = Path(__file__).with_name('Project')
apk = Path('apps/ide/build/outputs/apk/debug/native-ide-debug.apk')
app = 'github.znzsofficial.neluaj.next'
name = 'NeLuaRerun'
root = 'files/Projects/' + name
temp = '/data/local/tmp/' + name
adb_path = Path(os.environ['ANDROID_HOME']) / 'platform-tools/adb.exe'


def adb(*args):
    return subprocess.check_output([adb_path, '-P', '5068', '-s', 'emulator-5576', *args], timeout=90)


def sh(command):
    return adb('shell', command).decode().replace('\r\n', '\n').strip()


def disk(path):
    return adb('exec-out', 'run-as', app, 'cat', root + '/' + path)


def tree():
    for _ in range(3):
        if 'dumped to' in sh('uiautomator dump /sdcard/nelua-rerun.xml'):
            return ET.fromstring(adb('exec-out', 'cat', '/sdcard/nelua-rerun.xml'))
    raise RuntimeError('No UI hierarchy')


def labels(ui):
    for n in ui.iter('node'):
        for key in ('content-desc', 'text'):
            if n.get(key):
                yield n.get(key), list(map(int, re.findall(r'\d+', n.get('bounds'))))


def tap(label, ui=None):
    if ui is None:
        ui = tree()
    for text, (l, t, r, b) in labels(ui):
        if label == text or text.startswith(label + '，'):
            sh(f'input tap {(l+r)//2} {(t+b)//2}')
            time.sleep(.4)
            return
    raise ValueError((label, list(labels(ui))[:16]))


def open_project():
    sh('am force-stop ' + app)
    sh('monkey -p ' + app + ' 1 2>/dev/null')
    time.sleep(1)
    tap(name)


def setup():
    out.mkdir(parents=True, exist_ok=False)
    assert not sh('pm list packages ' + app), 'Use a fresh, disposable emulator'
    assert 'Success' in adb('install', apk).decode()
    assert sh(f'run-as {app} test ! -e {root} && test ! -e {temp} && echo fresh') == 'fresh'
    adb('push', source, temp)
    sh(f'run-as {app} mkdir -p {root} && run-as {app} cp -R {temp}/. {root}/')
    hashes = {}
    for file in source.rglob('*'):
        if file.is_file():
            path = file.relative_to(source).as_posix()
            assert disk(path) == file.read_bytes()
            hashes[path] = hashlib.sha256(file.read_bytes()).hexdigest()
    for cmd in ['input keyevent 224', 'wm dismiss-keyguard', 'wm size 2240x3100',
                'settings put secure show_ime_with_hard_keyboard 0', 'settings put system screen_off_timeout 1200000',
                'setprop log.tag.NeLuaBench DEBUG']:
        sh(cmd)
    env = dict(apk=hashlib.sha256(apk.read_bytes()).hexdigest(), files=hashes,
               device=sh('getprop ro.build.fingerprint; wm size; wm density; head -3 /proc/meminfo'),
               permissions=sh('dumpsys package ' + app + ' | grep granted='))
    (out/'environment.json').write_text(json.dumps(env, indent=2), encoding='utf8')
    open_project()


def replace(path, data):
    assert path in ('label.lua', 'nelua.json', 'res/values/strings.json')
    assert disk('main.lua') == (source/'main.lua').read_bytes()
    path_copy = out / (str(time.time_ns()) + '-' + Path(path).name)
    path_copy.write_bytes(data)
    adb('push', path_copy, temp + '/change')
    sh(f'run-as {app} cp {temp}/change {root}/{path}')
    assert disk(path) == data


def logs():
    return sh('logcat -d -v brief -s NeLuaBench:D')


def mode(key):
    config = json.loads((source/'nelua.json').read_bytes())
    if key == 'auto':
        del config['jvmModules']
    elif key in ('async', 'explicit'):
        config['experimentalSyncUi'] = False
        if key == 'explicit':
            config['jvmModules'] = ['label.lua']
    else:
        assert key == 'vm'
    replace('nelua.json', json.dumps(config).encode())
    open_project()


def edit(undo):
    tap('marker.lua')
    if undo:
        tap('撤销')
    else:
        sh('input tap 1350 520; input keycombination 113 122; input keyevent 123; input text 2')
    ui = tree()
    expected = 'return 1' if undo else 'return 12'
    assert any(s.strip() == expected for s, _ in labels(ui)), list(labels(ui))[:28]
    tap('main.lua', ui)


def run(tag, marker='A', resource='R1', missing=False):
    assert re.fullmatch(r'[A-Za-z0-9-]+', tag)
    folder = out / tag
    folder.mkdir()
    assert disk('marker.lua') == (source/'marker.lua').read_bytes()
    token = 'sample' + str(time.time_ns())
    sh('log -t NeLuaBench ' + token)
    tap('运行')
    deadline = time.monotonic() + 18
    confirmed = False
    while time.monotonic() < deadline:
        data = logs().split(token)[-1]
        if ' confirm t=' in data and not confirmed:
            tap('信任并运行')
            confirmed = True
        if ' run_error ' in data or missing and time.monotonic() > deadline - 16:
            break
        if ' ready t=' in data and ' run_frame ' in data:
            sh('read uptime idle < /proc/uptime; log -t NeLuaBench "inject uptime=$uptime"; input tap 1120 1550')
            break
        time.sleep(.05)
    ui = tree()
    ET.ElementTree(ui).write(folder/'screen.xml', encoding='utf-8')
    raw = logs()
    (folder/'log.txt').write_text(raw, encoding='utf8')
    assert token in raw
    data = raw.split(token)[-1]
    (folder/'sample.txt').write_text(data, encoding='utf8')
    (folder/'memory.txt').write_text(sh('ps -A -o PID,RSS,NAME | grep neluaj.next'), encoding='utf8')
    texts = [s for s, _ in labels(ui)]
    print(tag, texts[0:1], next((s for s in data.splitlines() if ' run_build ' in s), ''), flush=True)
    assert disk('marker.lua') == (source/'marker.lua').read_bytes()
    if missing:
        assert ' handoff ' not in data and 'main.lua:5：缺少模块 label' in str(texts)
        return
    assert 'DONE-' + marker in texts and ' clicked t=' in data and f'marker={marker} resource={resource}' in data
    (folder/'frames.txt').write_text(sh('dumpsys gfxinfo ' + app + ':nelua framestats'), encoding='utf8')
    sh('input keyevent BACK')
    time.sleep(.65)


def change_selected(tag):
    original = (source/'label.lua').read_bytes()
    assert disk('label.lua') == original
    replace('label.lua', original.replace(b'"A"', b'"C"'))
    try:
        run(tag, 'C')
    finally:
        replace('label.lua', original)
    run(tag + '-back')


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Assertions must be enabled')
    assert adb('emu', 'avd', 'name').split()[0] == b'NeLuaJ_UI'
    if 'setup' not in sys.argv[2:]:
        assert (out/'environment.json').is_file()
        assert disk('main.lua') == (source/'main.lua').read_bytes()
    for step in sys.argv[2:]:
        if step == 'setup': setup()
        elif step == 'open': open_project()
        elif step == 'off':
            sh('setprop log.tag.NeLuaBench INFO')
            sh('log -t NeLuaBench disabledTest')
            tap('运行')
            time.sleep(2)
            assert list(labels(tree()))[0][0] == 'READY-A'
            sh('input tap 1120 1550')
            assert list(labels(tree()))[0][0] == 'DONE-A'
            raw = logs().split('disabledTest')[-1]
            (out/'off.txt').write_text(raw, encoding='utf8')
            assert ' run_build ' not in raw and ' handoff ' not in raw
        elif step in ('report:auto', 'report:explicit'):
            ui = tree()
            ET.ElementTree(ui).write(out/(step[7:] + '.xml'), encoding='utf-8')
            print([s[:580] for s, _ in labels(ui) if 'DEX' in s or 'VM ' in s])
        elif step.startswith('mode:'): mode(step[5:])
        elif step.startswith('C-'): change_selected(step)
        elif step in ('edit', 'undo'): edit(step == 'undo')
        elif step.startswith('B-'): run(step, 'B')
        elif step == 'resource':
            values = 'res/values/strings.json'
            replace(values, (source/values).read_bytes().replace(b'R1', b'R2'))
            try:
                run(step, resource='R2')
            finally:
                replace(values, (source/values).read_bytes())
        elif step == 'missing':
            assert disk('label.lua') == (source/'label.lua').read_bytes()
            assert sh(f'run-as {app} test ! -e files/NeLuaRerun-held && echo fresh') == 'fresh'
            sh(f'run-as {app} mv {root}/label.lua files/NeLuaRerun-held')
            try:
                run(step, missing=True)
            finally:
                sh(f'run-as {app} mv files/NeLuaRerun-held {root}/label.lua')
        elif step.startswith('tap:'): tap(step[4:])
        else: run(step)
