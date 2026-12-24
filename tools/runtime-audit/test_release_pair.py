from pathlib import Path
import unittest
from unittest.mock import patch

import check_release_pair as audit


SHA = 'ab' * 32
TREE = f'''E: manifest
  A: package="{audit.IDE}"
  A: android:versionCode(0x0101021b)=7
  E: application (line=12)
'''


class ReleaseTest(unittest.TestCase):
    @patch.object(audit, 'inspect')
    def test_unified_signer_and_upgrade(self, inspect):
        apk = Path(__file__)
        with self.assertRaisesRegex(ValueError, 'first release'):
            audit.check(None, apk, unified=True)
        with self.assertRaisesRegex(ValueError, 'cannot include'):
            audit.check(None, apk, unified=True, old_builder=apk)
        inspect.return_value = (1, SHA)
        self.assertEqual(2, len(audit.check(None, apk, unified=True, cert_sha256=SHA)))
        for version, cert, reason in ((1, SHA, 'increase'), (2, 'ef' * 32, 'mismatch')):
            inspect.side_effect = [(1, SHA), (version, cert)]
            with self.assertRaisesRegex(ValueError, reason):
                audit.check(None, apk, unified=True, old_ide=apk)
        inspect.side_effect = [(1, SHA), (2, SHA)]
        audit.check(None, apk, unified=True, old_ide=apk, cert_sha256=SHA)

    def test_sdk_signer_formats(self):
        for label in ('Signer #1', 'V2 Signer:', 'V3 Signer:'):
            report = f'Number of signers: 1\n{label} certificate SHA-256 digest: {SHA}\n'
            self.assertEqual(audit.certificate(report), SHA)
            with self.assertRaises(ValueError):
                audit.certificate(report.replace('signers: 1', 'signers: 2'))
            with self.assertRaises(ValueError):
                audit.certificate(report + 'V3 Signer: certificate SHA-256 digest: ' + '00' * 32)
        with self.assertRaises(ValueError):
            audit.certificate('Number of signers: 1\nSigner #1 public key SHA-256 digest: ' + SHA)

    def test_application_manifest(self):
        self.assertEqual(audit.version(TREE, audit.IDE), 7)
        with self.assertRaises(ValueError):
            audit.version(TREE, audit.BUILDER)
        for extra in ('android:debuggable(0x0101000f)=true', 'android:testOnly(0x01010272)=true',
                      'android:versionCodeMajor(0x01010576)=1', 'split="feature"'):
            with self.assertRaises(ValueError):
                audit.version(TREE + '    A: ' + extra, audit.IDE)

    @patch.object(audit, 'inspect')
    def test_pin_or_previous_pair(self, inspect):
        apk = Path(__file__)  # Real read-only bytes for the artifact hash, SDK calls are mocked.
        with self.assertRaisesRegex(ValueError, 'first release'):
            audit.check(None, apk, apk)
        with self.assertRaisesRegex(ValueError, 'both'):
            audit.check(None, apk, apk, apk, cert_sha256=SHA)
        inspect.return_value = (7, SHA)
        audit.check(None, apk, apk, cert_sha256=':'.join(['AB'] * 32))
        with self.assertRaisesRegex(ValueError, 'mismatch'):
            audit.check(None, apk, apk, cert_sha256='00' * 32)
        inspect.side_effect = [(4, SHA), (5, SHA), (9, SHA), (10, SHA)]
        audit.check(None, apk, apk, apk, apk)
        for code, digest, error in ((9, SHA, 'increase'), (8, SHA, 'increase'), (10, '12' * 32, 'mismatch')):
            inspect.side_effect = [(4, SHA), (5, SHA), (9, SHA), (code, digest)]
            with self.assertRaisesRegex(ValueError, error):
                audit.check(None, apk, apk, apk, apk)


if __name__ == '__main__':
    unittest.main()
