"""Compare ordinary runtime graphs with a fixture probe or a fixture-free Sora workbench."""

import argparse
import json
from pathlib import Path
import re


BASES = {'debug', 'standard', 'release'}
DIRECT = "project ':probe-direct'"
LEAF = "project ':probe-leaf'"
SORA = 'io.github.rosemoe:editor:0.24.7'
# The published runtime variant of editor 0.24.7 has only these three edges.
# All are already in Debug, so its transitive closure adds no other nodes.
SORA_SHARED = ('androidx.annotation:annotation', 'androidx.collection:collection',
               'org.jetbrains.kotlin:kotlin-stdlib')


def validate(name, graph):
    edges, files = graph['dependencies'], graph['files']
    if not edges.get(':app') or not files:
        raise ValueError(f'{name}: empty dependency graph or local file list')
    if not all(re.fullmatch('[0-9a-f]{64}', digest) for digest in files.values()):
        raise ValueError(f'{name}: missing local file digest')
    for children in edges.values():
        if not isinstance(children, list) or set(children) - edges.keys():
            raise ValueError(f'{name}: incomplete dependency graph')


def compare(before, after, *, sora=False, standalone_workbench=False, ide_sora=False):
    if set(before) != BASES or set(after) != (BASES if ide_sora else BASES | {'ideProbe'}):
        raise ValueError('expected debug, release, standard and only one extra ideProbe variant')
    for name in sorted(BASES):
        validate(name, before[name])
        edges = before[name]['dependencies']
        if {DIRECT, LEAF} & edges.keys() or any(node.startswith('io.github.rosemoe:editor:') for node in edges):
            raise ValueError(f'{name}: probe already present in baseline')
        if ide_sora and name != 'standard':
            check_editor_graph(before[name], after[name], sora=True, standalone_workbench=True)
        elif before[name] != after[name]:
            raise ValueError(f'{name}: changed dependency edges or local JAR digests')
    if not ide_sora:
        check_editor_graph(before['debug'], after['ideProbe'], sora=sora, standalone_workbench=standalone_workbench)


def check_editor_graph(debug, actual, *, sora, standalone_workbench):
    # Only the direct fixture sees the leaf. No probe may change a shared edge.
    expected = dict(debug['dependencies'])
    if not standalone_workbench:
        expected[':app'] = sorted([*expected[':app'], DIRECT])
        expected[DIRECT] = [LEAF]
        expected[LEAF] = []
    if sora or standalone_workbench:
        shared = []
        for module in SORA_SHARED:
            selected = [node for node in expected if node.startswith(module + ':')]
            if len(selected) != 1:
                raise ValueError(f'debug: expected one selected version of {module}')
            shared.extend(selected)
        expected[':app'] = sorted([*expected[':app'], SORA])
        expected[SORA] = sorted(shared)
    if actual != dict(dependencies=expected, files=debug['files']):
        if standalone_workbench:
            raise ValueError(f'expected only {SORA} on top of debug, no fixture or shared dependency changes')
        extra = f' and {SORA} with unchanged shared dependencies' if sora else ''
        raise ValueError(f'expected only :app -> :probe-direct -> :probe-leaf{extra} on top of debug')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('before', type=Path)
    parser.add_argument('after', type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--ide-sora', action='store_true', help='only IDE Debug and Release add the editor')
    mode.add_argument('--sora', action='store_true', help=f'also require the isolated {SORA} dependency')
    mode.add_argument('--standalone-workbench', action='store_true',
                      help=f'require only {SORA}, without the direct and leaf fixtures')
    args = parser.parse_args()
    try:
        compare(*(json.loads(path.read_text(encoding='utf-8')) for path in (args.before, args.after)),
                sora=args.sora, standalone_workbench=args.standalone_workbench, ide_sora=args.ide_sora)
    except (ValueError, KeyError, TypeError, OSError) as error:
        raise SystemExit(str(error)) from error
    delta = SORA if args.standalone_workbench else 'direct -> leaf' + (f' and {SORA}' if args.sora else '')
    if args.ide_sora:
        print(f'PASS: Standard unchanged; Debug and Release add only {SORA}')
    else:
        print(f'PASS: ordinary runtime graphs unchanged; probe adds only {delta}')
