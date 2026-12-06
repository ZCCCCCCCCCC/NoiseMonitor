"""Extract comparison probes from either release ZIP format; no residential data in source."""
import csv, zipfile, sys, io
with zipfile.ZipFile(sys.argv[1]) as z, z.open('monitor.csv') as f:
    w=csv.writer(sys.stdout,lineterminator='\n')
    w.writerow(['sec','level','prominence','hz','loud_interference'])
    for r in csv.DictReader(io.TextIOWrapper(f,'utf-8')):
        w.writerow([r['elapsed_seconds'],r['target_raw_dbfs'],r['prominence_db'],r['peak_frequency_hz'],
                    int('broadband_jump' in r['interference_reasons'] or 'clipping' in r['interference_reasons'])])
