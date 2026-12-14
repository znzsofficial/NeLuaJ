"""Regression checks against a local multi-DEX NeLuaJ+ APK; no APK is bundled."""

import argparse
import hashlib
from pathlib import Path
import tempfile
from zipfile import BadZipFile, ZipFile

from audit import ANDROID, CAPABILITIES, dex_classes, inventory, manifest


def check(apk, analyzer):
    with apk.open('rb') as stream:
        before = hashlib.file_digest(stream, 'sha256').hexdigest()
    report = inventory(apk, analyzer)
    assert 'error' not in report, report.get('error')
    assert report == inventory(apk, analyzer)
    assert report['sha256'] == before
    assert len(report['dex']) > 1
    assert report['markers']['com.androlua.LuaActivity']
    with ZipFile(apk) as source:
        primary = source.read('classes.dex')
        assert b'Ljava/lang/Object;\0' in primary
        assert 'java.lang.Object' not in dex_classes(primary)
    assert report['manifest']['launchers'] == ['com.androlua.SplashWelcome']
    if before == '3cf4478892012d3e7e85d4bef844087ac6367dc1d73276d2ac94001522a82f44':
        assert (len(report['dex']), report['classes'], report['groups']['assets']['files']) == (18, 13040, 4)
        assert report['prefixes']['com.nekolaska.ai'] == 48
        assert report['prefixes']['com.nekolaska.mcp'] == 107

    parsed = manifest(f'''<manifest package="example" xmlns:a="{ANDROID[1:-1]}">
      <application><meta-data a:name="{CAPABILITIES[0]}" a:value="future"/>
      <meta-data a:name="private" a:value="not-for-report"/></application></manifest>''')
    assert parsed['capabilities'] == {CAPABILITIES[0]: 'unknown', CAPABILITIES[1]: 'absent'}
    assert parsed['sdk']['minSdkVersion'] is None and 'not-for-report' not in str(parsed)

    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / 'broken.apk'
        for case, expected in [('missing', FileNotFoundError), ('invalid', BadZipFile), ('bad-dex', ValueError)]:
            if case == 'invalid':
                path.write_bytes(b'not an apk')
            if case == 'bad-dex':
                with ZipFile(path, 'w') as archive, ZipFile(apk) as source:
                    archive.writestr('AndroidManifest.xml', source.read('AndroidManifest.xml'))
                    archive.writestr('classes.dex', source.read('classes.dex'))
                    archive.writestr('classes2.dex', b'dex\n035\0')
            try:
                inventory(path, analyzer)
            except expected as error:
                if case == 'bad-dex':
                    assert 'classes2.dex' in str(error)
            else:
                raise AssertionError(case)
    print('PASS:', before)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    parser.add_argument('--analyzer', default='apkanalyzer')
    args = parser.parse_args()
    check(args.apk, args.analyzer)
