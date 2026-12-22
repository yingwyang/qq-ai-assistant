"""Summarize matched trials from verify.ps1. No database access. Only rounds > 0 are timed."""
import csv
import json
import math
from pathlib import Path
from statistics import mean, median
import sys


def stats(values):
    return dict(median=median(values), minimum=min(values), maximum=max(values),
                spread=max(values)-min(values))


def p95(values):
    return sorted(values)[math.ceil(.95*len(values))-1]


def check(condition, path, reason):
    if not condition:
        raise ValueError(f'{path}: {reason}')


def compare(path, directory, fingerprints, orders):
    rows = [json.loads(line) for line in path.read_text(encoding='utf-8-sig').splitlines()]
    mysql = directory / (path.stem + '-listener.csv')
    if not mysql.exists():
        mysql = directory / (path.stem + '-mysql.csv')
    with mysql.open(encoding='utf-8-sig') as f:
        samples = [(int(r['ts']), int(r['rss']), float(r['cpuMs'])) for r in csv.DictReader(f)]
    valid = bool(samples and samples[0][2] < samples[-1][2])
    meta = {r['type']:r for r in rows if 'round' not in r}
    if path.stem == 'neighbors':
        check(meta['checked']['equivalent'], path, 'citation equivalence missing')
        fingerprints.setdefault('anchors', set()).add(meta['scope']['inputHash'])
        expected = {'expand3','expand5'}
    else:
        check(meta['boundaries']['passed'], path, 'boundary tests missing')
        if 'byId' in meta['checked']:
            orders.add((meta['checked']['byId'],meta['checked']['byGroup']))
        expected = {'refresh','insert'} if path.stem == 'index' else {'refresh'}
    blocks = {}
    for r in rows:
        if r.get('round', 0) > 0:
            key = r['type'] + str(r.get('k', ''))
            by_round = blocks.setdefault(key, {}).setdefault(r['side'], {})
            check(r['round'] not in by_round, path, 'duplicate round')
            by_round[r['round']] = r

    check(set(blocks) == expected, path, 'missing measurement blocks')
    for key, sides in blocks.items():
        count = len(sides['A'])
        check(count >= 6 and set(sides['A']) == set(sides['B']) == set(range(1,count+1)),
              path, 'incomplete paired trials')
        for i in range(1,count+1):
            left, right = sides['A'][i], sides['B'][i]
            check(len(left.get('timesMs', [])) == len(right.get('timesMs', []))
                  and left.get('queries') == right.get('queries'), path, 'unequal workloads')
        hashes = {r.get('hash') for side in sides.values() for r in side.values()}
        check(key == 'insert' or (len(hashes)==1 and None not in hashes), path, 'inconsistent output')
        if key != 'insert':
            # Expansion hashes cover the whole sequence, including repeated anchor batches.
            size = len(sides['A'][1].get('timesMs', []))
            signature = key if key == 'refresh' else f'{key}-{size}'
            fingerprints.setdefault(signature,set()).update(hashes)
        summary = dict(workerSampled=valid)
        for name in ('A','B'):
            data = [sides[name][i] for i in range(1,count+1)]
            timed = [x for r in data for x in r.get('timesMs', [])]
            if key == 'insert':
                values = [p95(r['timesMs']) for r in data]
            elif key == 'refresh':
                values = [r['totalMs'] for r in data]
            else:
                values = [mean(r['timesMs']) for r in data]
            out = dict(ms=values, **stats(values))
            if timed:
                out.update(requests=len(timed), p95=p95(timed))
            for field in ('latestMs','unreadMs','rows','queries'):
                if field in data[0]:
                    out[field] = median(r[field] for r in data)
            if valid:
                series = [[s for s in samples if r['startMs'] <= s[0] <= r['endMs']] for r in data]
                out['peakMiB'] = max(s[1] for window in series for s in window)/(1024**2)
                out['cpuMsLowerBound'] = median(w[-1][2]-w[0][2] for w in series if w)
                out['samples'] = sum(map(len,series))
            summary[name] = out
        a, b = summary['A'], summary['B']
        diffs = [x-y for x,y in zip(a['ms'], b['ms'])]
        summary.update(deltaMs=diffs, improvementPct=(1-b['median']/a['median'])*100,
                       pairedMedian=median(diffs), wins=sum(v>0 for v in diffs))
        if 'p95' in a:
            summary['p95ChangePct'] = (b['p95']/a['p95']-1)*100
        print(directory.name, path.stem + '-' + key, json.dumps(summary,ensure_ascii=False))


if len(sys.argv) == 1:
    raise SystemExit('Usage: python perf/compare.py RUN_DIRECTORY [RUN_DIRECTORY ...]')

backup = None
fingerprints, orders = {}, set()
for arg in sys.argv[1:]:
    directory = Path(arg)
    env = json.loads((directory/'environment.json').read_text(encoding='utf-8-sig'))
    check(env['success'] and env['cleanup'] and env['backupVerified'], directory, 'incomplete run')
    backup = backup or env['backupSha256']
    check(backup == env['backupSha256'], directory, 'cannot combine different backups')
    targets = {'all':['groups','index','neighbors'], 'snapshot':['groups','index']}.get(env['mode'],[env['mode']])
    for target in targets:
        path = directory / (target+'.jsonl')
        compare(path, directory, fingerprints, orders)

# G1/I1 used group_id, later trials used the primary key. Accept both signatures only
# if a single restored snapshot has actually reproduced them under the two orderings.
for key, hashes in fingerprints.items():
    if len(hashes) > 1:
        if key != 'refresh' or len(orders) != 1 or set(next(iter(orders))) != hashes:
            raise ValueError('Different inputs or results across runs: ' + key)
