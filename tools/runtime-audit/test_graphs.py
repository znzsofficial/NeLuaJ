from copy import deepcopy
import unittest

from check_graphs import BASES, DIRECT, LEAF, SORA, compare


class RuntimeGraphTest(unittest.TestCase):
    def setUp(self):
        self.before = {v: {'dependencies': {':app': ['core'], 'core': []},
                           'files': {'core.jar': '0' * 64}} for v in BASES}
        self.after = deepcopy(self.before)
        probe = self.after['ideProbe'] = deepcopy(self.before['debug'])
        probe['dependencies'].update({':app': ['core', DIRECT], DIRECT: [LEAF], LEAF: []})

    def test_probe_is_the_only_delta(self):
        compare(self.before, self.after)
        self.after['ideProbe']['dependencies'][':app'].append(LEAF)
        with self.assertRaisesRegex(ValueError, 'probe-direct'):
            compare(self.before, self.after)

    def test_missing_release_or_changed_local_jar(self):
        self.after['release']['files']['core.jar'] = '1' * 64
        with self.assertRaisesRegex(ValueError, 'release'):
            compare(self.before, self.after)
        del self.after['release']
        with self.assertRaisesRegex(ValueError, 'expected'):
            compare(self.before, self.after)

    def test_shared_transitive_leak(self):
        self.after['standard']['dependencies'].update({'core': [LEAF], LEAF: []})
        with self.assertRaisesRegex(ValueError, 'standard'):
            compare(self.before, self.after)

    def sora_graph(self):
        shared = ['androidx.annotation:annotation:1.11.0', 'androidx.collection:collection:1.7.0',
                  'org.jetbrains.kotlin:kotlin-stdlib:2.5.0']
        for report in (self.before, self.after):
            for variant in report.values():
                edges = variant['dependencies']
                edges['core'] = shared.copy()
                edges.update({name: [] for name in shared})
        probe = self.after['ideProbe']['dependencies']
        probe[':app'] = sorted([*probe[':app'], SORA])
        probe[SORA] = shared
        return probe

    def test_sora_must_be_explicit_and_pinned(self):
        probe = self.sora_graph()
        compare(self.before, self.after, sora=True)
        with self.assertRaises(ValueError):
            compare(self.before, self.after)
        wrong = 'io.github.rosemoe:editor:0.24.6'
        probe[wrong] = probe.pop(SORA)
        probe[':app'] = sorted([wrong, 'core', DIRECT])
        with self.assertRaises(ValueError):
            compare(self.before, self.after, sora=True)

    def test_standalone_workbench_requires_exactly_the_editor_without_fixtures(self):
        probe = self.sora_graph()
        with self.assertRaisesRegex(ValueError, 'no fixture'):
            compare(self.before, self.after, standalone_workbench=True)
        probe[':app'].remove(DIRECT)
        del probe[DIRECT]
        with self.assertRaisesRegex(ValueError, 'no fixture'):
            compare(self.before, self.after, standalone_workbench=True)
        del probe[LEAF]
        compare(self.before, self.after, standalone_workbench=True)
        with self.assertRaisesRegex(ValueError, 'probe-direct'):
            compare(self.before, self.after, sora=True)
        self.after['ideProbe']['files']['probe.jar'] = '1' * 64
        with self.assertRaisesRegex(ValueError, 'no fixture'):
            compare(self.before, self.after, standalone_workbench=True)
        self.after['ideProbe'] = deepcopy(self.before['debug'])
        with self.assertRaisesRegex(ValueError, 'rosemoe'):
            compare(self.before, self.after, standalone_workbench=True)

    def test_sora_cannot_change_shared_versions_or_bring_extra_modules(self):
        probe = self.sora_graph()
        for name in ('androidx.collection:collection:1.8.0', 'org.example:unrelated:1.0'):
            with self.subTest(name=name):
                probe[name] = []
                probe[SORA].append(name)
                with self.assertRaises(ValueError):
                    compare(self.before, self.after, sora=True)
                probe[SORA].pop()
                del probe[name]
        probe['core'] = []
        with self.assertRaises(ValueError):
            compare(self.before, self.after, sora=True)

    def test_sora_already_in_ordinary_graph_is_rejected(self):
        self.sora_graph()
        for report in (self.before, self.after):
            edges = report['release']['dependencies']
            edges[':app'].append(SORA)
            edges[SORA] = []
        with self.assertRaisesRegex(ValueError, 'release'):
            compare(self.before, self.after, sora=True)
