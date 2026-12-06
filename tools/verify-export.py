#!/usr/bin/env python3
"""Check the exported ZIP without needing an Android SDK or a spreadsheet."""
import argparse, csv, io, zipfile

p=argparse.ArgumentParser()
p.add_argument('zip')
p.add_argument('--expect-24h', action='store_true')
a=p.parse_args()

def records(archive,name):
    with archive.open(name) as f, io.TextIOWrapper(f,encoding='utf8',newline='') as txt:
        yield from csv.DictReader(txt)

with zipfile.ZipFile(a.zip) as z:
    n=good=last=gaps=0
    expected_spec=iter(records(z,'spectrum_50_500hz.csv'))
    for row in records(z,'monitor.csv'):
        sec=int(row['elapsed_seconds'])
        assert sec>last, f'Duplicate/non-increasing second {sec}'
        gaps+=sec-last-1
        last=sec
        n+=1
        if row['peak_frequency_hz']!='':
            assert row['sampling_status']=='ok'
            spec=next(expected_spec)
            assert spec['elapsed_seconds']==row['elapsed_seconds']
            assert spec['timestamp']==row['timestamp']
            from math import floor
            items=spec['levels_dbfs_ascending'].split(';')
            step=float(spec['bin_spacing_hz'])
            initial=float(spec['first_bin_hz'])
            assert len(items)==floor((500-initial)/step+1e-10)+1
            good+=1
        else:
            assert row['sampling_status']!='ok'
    assert next(expected_spec,None) is None
    events=sum(1 for _ in records(z,'events.csv'))
    print(f'Rows={n}; valid={good}; explicit missing={n-good}; skipped before last={gaps}; last_second={last}; events={events}')
    print(z.read('session.txt').decode(),end='')
    if a.expect_24h:
        assert 'status=completed\n' in z.read('session.txt').decode() and n==good==last==86400 and gaps==0
