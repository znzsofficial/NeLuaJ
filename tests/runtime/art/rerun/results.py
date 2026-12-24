"""Read completed measure.py samples, verify the experiment and write CSV to stdout."""
import csv
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET


def sample(folder):
    text = (folder/'sample.txt').read_text(encoding='utf-8')
    events = re.findall(r': (\w+) t=(\d+)', text)
    times = {event: int(t) for event, t in events}
    assert len(times) == len(events), folder
    fields = dict(re.findall(r'(\w+)=(\S+)', text))
    screen = ET.fromstring((folder/'screen.xml').read_text(encoding='utf-8'))
    texts = [n.get('text') for n in screen.iter('node')]
    tag = folder.name
    if tag == 'missing':
        assert 'handoff' not in times and 'main.lua:5：缺少模块 label' in str(texts)
        return None
    assert 'DONE-' + fields['marker'] in texts and times['clicked'] > times['run_frame']
    assert fields['resource'] == ('R2' if tag == 'resource' else 'R1')
    wait = times.get('confirmed', 0) - times.get('confirm', 0)
    assert wait >= 0
    def ms(ns): return round(ns / 1e6, 4)
    def delta(a, b): return ms(times[b] - times[a])
    row = dict(tag=tag, pid=fields['pid'], marker=fields['marker'], resource=fields['resource'],
               sha=fields['codeSha256'], prompt=ms(wait), snapshot=delta('snapshot','overlays'),
               prepare=delta('prepare','prepared'), editor=ms(times['handoff'] - times['run'] - wait),
               handoff=delta('handoff','run_create'), loadToReady=delta('run_loader','ready'),
               readyToFrame=delta('ready','run_frame'), frame=ms(times['run_frame'] - times['run'] - wait),
               click=ms(times['clicked'] - times['run'] - wait), editToRun='', injectToClick='', nextFrame='')
    for key in ('vmCompiled','vmReused','whole','partial','dexBytes','d8Reused'):
        row[key] = fields.get(key, '')
    for key in ('read','build','resourceCheck','preview','lua','lookup','bind','emit','java','d8','loader'):
        row[key] = ms(int(fields[key+'Ns'])) if key+'Ns' in fields else ''
    if tag.startswith('B-') or tag in ('revert','auto3','explicit3'):
        edits = re.findall(r': edit t=(\d+)', (folder/'log.txt').read_text(encoding='utf-8'))
        row['editToRun'] = ms(times['run'] - int(edits[-1]))
    if 'uptime' in fields:
        row['injectToClick'] = ms(times['clicked'] - round(float(fields['uptime']) * 1e9))
        # A proxy only. Do not claim display presentation or identify a specific pixel.
        for line in (folder/'frames.txt').read_text().splitlines():
            if line.startswith('Flags,'):
                keys = line.split(',')
            elif line.startswith('0,'):
                frame = dict(zip(keys, line.split(',')))
                draw, end = int(frame['DrawStart']), int(frame['FrameCompleted'])
                if draw >= times['clicked']:
                    if draw <= end < 2**63 - 1:
                        row['nextFrame'] = ms(end - times['clicked'])
                    break
    memory = (folder/'memory.txt').read_text()
    row['rssKiB'] = re.search(r'\b' + fields['pid'] + r'\s+(\d+)\s+\S+:nelua\b', memory)[1]
    return row


def verify(rows):
    for first, same, draft, undo in [('first','AA1','B-vm','revert'), ('auto1','auto2','B-auto','auto3'),
                                     ('explicit1','explicit2','B-explicit','explicit3')]:
        a, aa, b, back = (rows[k] for k in (first, same, draft, undo))
        assert a['pid'] == aa['pid'] == b['pid'] == back['pid']
        assert a['sha'] == aa['sha'] == back['sha'] != b['sha']
        assert [a['marker'], aa['marker'], b['marker'], back['marker']] == list('AABA')
        assert b['vmCompiled'] == '1' and aa['vmCompiled'] == back['vmCompiled'] == '0'
        if first != 'first':
            assert a['d8Reused'] == 'false' and b['d8Reused'] == aa['d8Reused'] == 'true'
    assert rows['cold']['pid'] != rows['first']['pid']
    for key in ('AA2', 'resource', 'restored', 'cold'):
        assert rows[key]['sha'] == rows['first']['sha']
    for mode in ('auto', 'explicit'):
        key = 'C-' + mode
        assert rows[key]['sha'] != rows[key+'-back']['sha'] == rows[mode+'1']['sha']
        assert rows[key]['d8Reused'] == 'false' and rows[key+'-back']['d8Reused'] == 'true'


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Assertions must be enabled')
    root = Path(sys.argv[1])
    rows = {}
    for path in sorted(root.glob('*/sample.txt'), key=lambda p: p.stat().st_mtime_ns):
        result = sample(path.parent)
        if result:
            rows[path.parent.name] = result
    assert (root/'missing/sample.txt').is_file()
    verify(rows)
    writer = csv.DictWriter(sys.stdout, fieldnames=list(rows['first']), lineterminator='\n')
    writer.writeheader()
    writer.writerows(rows.values())
