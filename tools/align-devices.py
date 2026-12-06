#!/usr/bin/env python3
"""Offline wall-clock/paired-marker alignment. Keeps original timestamps and distinct dBFS scales."""
import argparse,csv,datetime as dt,io,zipfile,sys
p=argparse.ArgumentParser()
p.add_argument('reference')
p.add_argument('rover')
p.add_argument('--offset',type=float,default=0.,help='Seconds to ADD to rover wall clock; ignored with --marker')
p.add_argument('--marker',action='store_true',help='Use first colocated reference mark from each ZIP')
a=p.parse_args()
def epoch(value): return dt.datetime.fromisoformat(value.replace('Z','+00:00')).timestamp()
def zipped(z,n):
    if n not in z.namelist(): return []
    with z.open(n) as s: return list(csv.DictReader(io.TextIOWrapper(s,'utf8')))
with zipfile.ZipFile(a.reference) as za,zipfile.ZipFile(a.rover) as zb:
    marker=lambda z: next((epoch(r['timestamp']) for r in zipped(z,'sync.csv') if r['marker']=='colocated_reference'),None)
    offset=a.offset
    if a.marker:
        ma,mb=marker(za),marker(zb)
        if ma is None or mb is None: p.error('both exports require the same physical colocated reference mark')
        offset=ma-mb
    print(f'Rover offset {offset:.3f} s; no clock drift correction; absolute dBFS across devices is not calibrated.',file=sys.stderr)
    ca={int(r['elapsed_ms'])//1000:r for r in zipped(za,'sample_context.csv')}
    cb={int(r['elapsed_ms'])//1000:r for r in zipped(zb,'sample_context.csv')}
    ra=iter(zipped(za,'monitor.csv')); rb=iter(zipped(zb,'monitor.csv')); b=next(rb,None)
    w=csv.writer(sys.stdout,lineterminator='\n')
    w.writerow(['reference_utc','rover_original_utc','residual_seconds','reference_dBFS','rover_dBFS','reference_point_ID','rover_point_ID','reference_state','rover_state'])
    for r in ra:
        t=epoch(r['timestamp'])
        while b and epoch(b['timestamp'])+offset<t-.55: b=next(rb,None)
        if not b: break
        e=epoch(b['timestamp'])+offset-t
        if abs(e)<=.55 and r['sampling_status']=='ok' and b['sampling_status']=='ok':
            x=ca.get(int(r['elapsed_seconds']),{}); y=cb.get(int(b['elapsed_seconds']),{})
            w.writerow([r['timestamp'],b['timestamp'],round(e,3),x.get('target_100_dbfs',r['target_raw_dbfs']),y.get('target_100_dbfs',b['target_raw_dbfs']),
                        x.get('point_id',''),y.get('point_id',''),x.get('target_state',''),y.get('target_state','')])
            b=next(rb,None)
