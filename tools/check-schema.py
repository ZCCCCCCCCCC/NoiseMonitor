#!/usr/bin/env python3
"""Exercise the Kotlin application's literal DB schema on host SQLite, not on Android."""
import os, pathlib, re, sqlite3, struct, subprocess, sys, tempfile
SRC=pathlib.Path(__file__).resolve().parents[1]/'app/src/main/java/com/zcc/noisemonitor/Store.kt'
text=SRC.read_text()
cols=re.findall(r'"([a-z0-9_]+)"',text.split('internal val names = listOf(')[1].split(')')[0])
schema=[s.replace('${names.joinToString(",") { "$it REAL" }}',','.join(c+' REAL' for c in cols)) for s in
        re.findall(r'db\.execSQL\("(CREATE [^\n]+)"\)',text)]
assert len(cols)==10 and len(schema)==8
blob=struct.pack('>307f',*([-80.0]*307))
if len(sys.argv)>1:
    c=sqlite3.connect(sys.argv[1])
    c.execute('PRAGMA journal_mode=WAL')
    c.execute('PRAGMA synchronous=FULL')
    for sql in schema[:5]: c.execute(sql)
    c.execute('PRAGMA user_version=1')
    c.execute("INSERT INTO sessions VALUES(1,1,'running',NULL)")
    c.executemany("INSERT INTO samples(sid,sec,time,status,target_filtered_dbfs,spectrum) VALUES(1,? ,?,'ok',-48,?)",
                  ((i,i*1000,blob) for i in range(1,86401)))
    c.execute("INSERT INTO events VALUES(1,123,122500,'noise_on','')")
    c.commit()
    for sql in schema[5:]: c.execute(sql)
    c.execute('PRAGMA user_version=2')
    c.execute("INSERT INTO case_rows(sid,sec,ms,ts,kind,event_no,payload) VALUES(1,1,1000,1000,'locations',0,'P01,mock')")
    c.commit()
    c.execute("DELETE FROM samples")
    os._exit(0)  # Deliberately skip SQLite close; noncommitted transaction must not win.
else:
    with tempfile.TemporaryDirectory() as tmp:
        p=pathlib.Path(tmp)/'test.sqlite'
        subprocess.run([sys.executable,__file__,str(p)],check=True)
        c=sqlite3.connect(p)
        assert c.execute('PRAGMA integrity_check').fetchone()==('ok',)
        assert c.execute('SELECT count(*),min(sec),max(sec),sum(length(spectrum)) FROM samples').fetchone()==(86400,1,86400,106099200)
        assert c.execute('SELECT event FROM events').fetchone()==('noise_on',)
        assert c.execute('PRAGMA user_version').fetchone()==(2,)
        assert c.execute('SELECT payload FROM case_rows').fetchone()==('P01,mock',)
        try:
            c.execute("INSERT INTO samples(sid,sec,time,status) VALUES(1,1,1,'duplicate')")
        except sqlite3.IntegrityError:
            pass
        else:
            raise AssertionError("second primary key was not enforced")
        c.close()
        print('PASS: 86,400 committed SQLite rows, 106,099,200 spectrum bytes, marker retained after unclosed transaction, no duplicate second.')
