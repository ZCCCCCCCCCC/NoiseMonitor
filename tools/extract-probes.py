#!/usr/bin/env python3
"""Deterministic signal extraction from NoiseMonitor CSV/ZIP. Does not require numpy."""
import argparse,csv,io,zipfile
p=argparse.ArgumentParser()
p.add_argument('zip')
p.add_argument('--legacy-peak',action='store_true',help='Use old strongest 90–110 Hz peak rather than tracked 100 Hz')
a=p.parse_args()
def rows(z,name):
    with z.open(name) as stream:
        yield from csv.DictReader(io.TextIOWrapper(stream,encoding='utf8'))
with zipfile.ZipFile(a.zip) as z:
    spec=iter(rows(z,'spectrum_50_500hz.csv'))
    nexts=next(spec,None)
    w=csv.writer(__import__('sys').stdout,lineterminator='\n')
    w.writerow(['sec','level','prominence','hz','loud_interference'])
    for r in rows(z,'monitor.csv'):
        sec=int(r['elapsed_seconds'])
        if not r['target_raw_dbfs']:
            w.writerow([sec,'','','',0]); continue
        noise=int('broadband_jump' in r['interference_reasons'] or 'clipping' in r['interference_reasons'])
        found=None
        if not a.legacy_peak:
            while nexts and int(nexts['elapsed_seconds'])<sec: nexts=next(spec,None)
            if nexts and int(nexts['elapsed_seconds'])==sec:
                vals=list(map(float,nexts['levels_dbfs_ascending'].split(';')))
                f=float(nexts['first_bin_hz']); step=float(nexts['bin_spacing_hz'])
                candidates=[i for i in range(max(1,int((98.5-f)/step)-1),min(len(vals)-1,int((101.5-f)/step)+2)) if 98.5<=f+i*step<=101.5]
                if candidates:
                    i=max(candidates,key=lambda k:vals[k]); l,c,r0=vals[i-1:i+2]
                    d=min(.5,max(-.5,.5*(l-r0)/(l-2*c+r0))) if l-2*c+r0<0 else 0
                    level=c-.25*(l-r0)*d
                    found=[round(level,2),round(level-float(r['adjacent_noise_dbfs']),2),round(f+(i+d)*step,3)]
        w.writerow([sec,*(found or [r['target_raw_dbfs'],r['prominence_db'],r['peak_frequency_hz']]),noise])
