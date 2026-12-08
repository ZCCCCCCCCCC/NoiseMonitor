"""Private NoiseMonitor station receiver (stdlib only)."""
import csv
import hashlib
import hmac
import io
import json
import os
import re
import shutil
import sqlite3
import struct
import tempfile
import wave
import zipfile
from contextlib import closing
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import BoundedSemaphore
from urllib.parse import parse_qs, urlsplit

STREAMS = {"sessions", "samples", "events", "case_rows"}
COMPONENT = re.compile(r"[A-Za-z0-9_-][A-Za-z0-9_.-]{0,127}")
WAV = re.compile(r"[A-Za-z0-9_-][A-Za-z0-9_.-]{0,122}\.wav", re.I)
SHA = re.compile(r"[0-9a-f]{64}")
MAX_JSON = 8 << 20
MAX_WAV = 256 << 20
MAX_ZIP = 512 << 20
MAX_TIME = 253402300799999
CASE = {"sample_context", "spectrum_extended", "noise_events", "transient_spectrum",
        "locations", "markers", "vibration", "audio_index", "gaps", "sampling_gaps", "vibration_spectrum", "sync"}

class Bad(ValueError):
    pass

def require(condition, message):
    if not condition:
        raise Bad(message)

def comp(value, regex=COMPONENT):
    require(isinstance(value, str) and regex.fullmatch(value), "Invalid path component")
    require(value.split(".")[0].upper() not in {"CON", "PRN", "AUX", "NUL", *("COM"+str(i) for i in range(1,10)), *("LPT"+str(i) for i in range(1,10))} and not value.endswith("."), "Reserved path component")
    return value

def integer(value, maximum=MAX_TIME):
    require(type(value) is int and 0 <= value <= maximum, "Invalid integer")
    return value

def dump(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False)

def iso(ms):
    return datetime.fromtimestamp(ms / 1000, timezone.utc).isoformat(timespec="milliseconds").replace("+00:00","Z")

def from_iso(value):
    dt = datetime.fromisoformat(value.replace("Z","+00:00"))
    require(dt.tzinfo is not None, "Timestamp missing timezone")
    return integer(round(dt.timestamp()*1000))

def wav_check(f):
    try:
        with wave.open(f, "rb") as w:
            start = f.tell()
            first = w.readframes(1)
            require(w.getnframes() > 0 and w.getsampwidth() in (1,2,3,4) and w.getnchannels() <= 32 and
                    bool(first) and w.getnframes()*w.getnchannels()*w.getsampwidth()+start <= f.seek(0,2), "Truncated PCM WAV")
    except (wave.Error, EOFError, struct.error):
        raise Bad("Invalid PCM WAV") from None

class Store:
    def __init__(self, root):
        self.root = Path(root).resolve()
        self.root.mkdir(parents=True, exist_ok=True)
        with closing(self.db()) as db:
            db.executescript("""
                PRAGMA journal_mode=WAL;
                CREATE TABLE IF NOT EXISTS records(
                    device TEXT NOT NULL, stream TEXT NOT NULL, id TEXT NOT NULL,
                    session TEXT NOT NULL, ts INTEGER NOT NULL, revision INTEGER NOT NULL,
                    data TEXT NOT NULL, PRIMARY KEY(device,stream,id)) WITHOUT ROWID;
                CREATE INDEX IF NOT EXISTS find_records ON records(device,session,ts);
                CREATE INDEX IF NOT EXISTS find_device_time ON records(device,ts);
                CREATE TABLE IF NOT EXISTS heartbeats(device TEXT PRIMARY KEY, ts INTEGER, data TEXT);
                CREATE TABLE IF NOT EXISTS uploads(
                    device TEXT NOT NULL, session TEXT NOT NULL, name TEXT NOT NULL, sha TEXT NOT NULL,
                    size INTEGER NOT NULL, PRIMARY KEY(device,session,name)) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS imports(device TEXT, session TEXT, sha TEXT, PRIMARY KEY(device,session));
                CREATE TABLE IF NOT EXISTS headers(device TEXT, session TEXT, name TEXT, value TEXT,
                   PRIMARY KEY(device,session,name));
            """)

    def db(self):
        return sqlite3.connect(self.root / "station.sqlite3", timeout=30)

    @staticmethod
    def put_rows(db, rows):
        db.executemany("""INSERT INTO records VALUES(?,?,?,?,?,?,?)
          ON CONFLICT(device,stream,id) DO UPDATE SET session=excluded.session,ts=excluded.ts,
          revision=excluded.revision,data=excluded.data WHERE excluded.revision > records.revision""", rows)

    def batch(self, obj):
        device = comp(obj["device_id"])
        entries = obj["records"]
        require(isinstance(entries, list) and 0 < len(entries) <= 2000, "Invalid batch size")
        rows = []
        for r in entries:
            stream, eid, session = r["stream"], r["id"], comp(r["session_id"])
            require(stream in STREAMS and isinstance(eid, str) and 0 < len(eid) <= 257 and isinstance(r["data"],dict), "Invalid record")
            rows.append((device,stream,eid,session,integer(r["timestamp_ms"]),integer(r["revision"],2**63-1),dump(r["data"])))
        with closing(self.db()) as db, db:
            self.put_rows(db, rows)
        return len(rows)

    def heartbeat(self, obj):
        device, ts = comp(obj["device_id"]), integer(obj["timestamp_ms"])
        with closing(self.db()) as db, db:
            db.execute("""INSERT INTO heartbeats VALUES(?,?,?) ON CONFLICT(device)
              DO UPDATE SET ts=excluded.ts,data=excluded.data WHERE excluded.ts >= heartbeats.ts""",(device,ts,dump(obj)))

    def blob(self, sha):
        return self.root / "blobs" / sha[:2] / sha

    def keep_blob(self, f, sha):
        dest = self.blob(sha)
        dest.parent.mkdir(parents=True, exist_ok=True)
        if not dest.is_file():
            with tempfile.NamedTemporaryFile(dir=dest.parent, delete=False) as copy:
                temp = Path(copy.name)
                try:
                    f.seek(0)
                    shutil.copyfileobj(f,copy)
                    copy.flush()
                    os.fsync(copy.fileno())
                    copy.close()
                    os.replace(temp,dest)
                finally:
                    temp.unlink(missing_ok=True)

    def audio(self, device, session, name, claimed, f, size, sha):
        require(claimed and SHA.fullmatch(claimed) and hmac.compare_digest(claimed,sha),"WAV SHA-256 mismatch")
        wav_check(f)
        with closing(self.db()) as db, db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("SELECT sha FROM uploads WHERE device=? AND session=? AND name=?",(device,session,name)).fetchone()
            if row and row[0] != sha:
                return False
            self.keep_blob(f,sha)
            db.execute("INSERT OR IGNORE INTO uploads VALUES(?,?,?,?,?)",(device,session,name,sha,size))
        return True

    def history(self, device, f, sha):
        try:
            with zipfile.ZipFile(f) as z:
                files = {item.filename:item for item in z.infolist() if not item.is_dir()}
                require(len(z.infolist()) <= 8000 and len(files)==sum(not i.is_dir() for i in z.infolist()) and
                        sum(x.file_size for x in files.values()) <= 2*MAX_ZIP, "ZIP size or entry count exceeds limits")
                for member in z.infolist():
                    parts = member.filename.rstrip("/").split("/")
                    require(all(COMPONENT.fullmatch(p) for p in parts), "Unsafe ZIP member")
                require("monitor.csv" in files, "Not a NoiseMonitor ZIP: monitor.csv missing")
                legacy = "legacy-"+sha[:24]
                with closing(self.db()) as db, db:
                    db.execute("BEGIN IMMEDIATE")
                    if db.execute("SELECT 1 FROM imports WHERE device=? AND session=?",(device,legacy)).fetchone():
                        return legacy
                    meta = {}
                    if "metadata.json" in files:
                        require(files["metadata.json"].file_size <= MAX_JSON, "Metadata too large")
                        meta = json.loads(z.read("metadata.json").decode("utf-8-sig"))
                        require(isinstance(meta,dict), "Invalid metadata")
                    first_ts = None
                    accepted = {"monitor.csv", "spectrum_50_500hz.csv", "events.csv"} | {k+".csv" for k in CASE}
                    for name in sorted(accepted & files.keys(), key=lambda k:(k != "monitor.csv", k)):
                        with z.open(name) as binary, io.TextIOWrapper(binary,encoding="utf-8-sig",newline="") as reader:
                            entries = csv.DictReader(reader)
                            require(entries.fieldnames and "timestamp" in entries.fieldnames, "Invalid CSV header")
                            db.execute("INSERT INTO headers VALUES(?,?,?,?)",(device,legacy,name,dump(entries.fieldnames)))
                            stream = {"monitor.csv":"samples","events.csv":"events"}.get(name,"case_rows")
                            def rows():
                                nonlocal first_ts
                                for i,r in enumerate(entries):
                                    ts = from_iso(r["timestamp"])
                                    if name == "monitor.csv":
                                        first_ts = ts if first_ts is None else min(first_ts,ts)
                                    yield device,stream,f"{legacy}:{name}:{i}",legacy,ts,1,dump({"legacy_csv":name,"row":r})
                            self.put_rows(db,rows())
                    require(first_ts is not None or meta.get("start_utc"), "No session start")
                    ts = from_iso(meta["start_utc"]) if meta.get("start_utc") else first_ts
                    self.put_rows(db,[(device,"sessions",legacy,legacy,ts,1,dump(meta))])
                    for name, item in files.items():
                        if not name.startswith("audio/") or not name.lower().endswith(".wav"):
                            continue
                        parts=name.split("/")
                        require(len(parts)==2 or len(parts)==3 and parts[1]=="manual", "Unsupported audio location")
                        audio_name=comp(parts[-1], WAV)
                        require(0 < item.file_size <= MAX_WAV, "WAV exceeds limit")
                        with z.open(item) as source, tempfile.TemporaryFile() as payload:
                            d = copy_hash(source,payload,item.file_size)
                            wav_check(payload)
                            existing=db.execute("SELECT sha FROM uploads WHERE device=? AND session=? AND name=?",
                                                (device,legacy,audio_name)).fetchone()
                            require(not existing or existing[0]==d,"Duplicate WAV name")
                            self.keep_blob(payload,d)
                            db.execute("INSERT OR IGNORE INTO uploads VALUES(?,?,?,?,?)",(device,legacy,audio_name,d,item.file_size))
                    self.keep_blob(f,sha)
                    db.execute("INSERT INTO imports VALUES(?,?,?)",(device,legacy,sha))
                return legacy
        except (zipfile.BadZipFile, RuntimeError, UnicodeError, csv.Error):
            raise Bad("Invalid or unsupported ZIP") from None

def copy_hash(source, output, length):
    digest=hashlib.sha256()
    while length:
        chunk=source.read(min(length,1<<20))
        require(chunk,"Truncated body")
        digest.update(chunk)
        output.write(chunk)
        length-=len(chunk)
    output.seek(0)
    return digest.hexdigest()

def filters(q):
    device=comp(q["device_id"][0])
    session=comp(q["session_id"][0]) if "session_id" in q else None
    start=integer(int(q.get("from_ms",["0"])[0]))
    end=integer(int(q.get("to_ms",[str(MAX_TIME)])[0]))
    require(start<end,"from must precede to")
    sql="device=? AND ts>=? AND ts<?"
    args=[device,start,end]
    if session:
        sql+=" AND session=?"
        args.append(session)
    if "stream" in q:
        stream=q["stream"][0]
        require(stream in STREAMS,"Unknown stream")
        sql+=" AND stream=?"
        args.append(stream)
    return sql,args

def row_obj(row):
    return dict(zip(("device_id","stream","id","session_id","timestamp_ms","revision","data"),(*row[:6],json.loads(row[6]))))

def make_export(db,q,output):
    sql,args=filters(q)
    session=comp(q["session_id"][0])
    device=comp(q["device_id"][0])
    def rows(extra="",extra_args=()):
        return db.execute("SELECT * FROM records WHERE "+sql+extra+" ORDER BY ts,stream,id",(*args,*extra_args))
    with zipfile.ZipFile(output,"w",zipfile.ZIP_DEFLATED) as z:
        with z.open("records.ndjson","w",force_zip64=True) as file:
            for row in rows():
                file.write((dump(row_obj(row))+"\n").encode())
        headers=dict(db.execute("SELECT name,value FROM headers WHERE device=? AND session=?",(device,session)))
        for name, header in headers.items():
            with z.open(name,"w",force_zip64=True) as file, io.TextIOWrapper(file,encoding="utf-8",newline="") as t:
                writer=csv.DictWriter(t,json.loads(header),extrasaction="ignore")
                writer.writeheader()
                for (payload,) in db.execute("SELECT data FROM records WHERE "+sql+" AND json_extract(data,'$.legacy_csv')=? ORDER BY ts,id",(*args,name)):
                    writer.writerow(json.loads(payload)["row"])
        if not headers:
            from station_csv import native_csv
            native_csv(z,rows)
        metadata=db.execute("SELECT data FROM records WHERE device=? AND session=? AND stream='sessions'",(device,session)).fetchone()
        z.writestr("metadata.json",dump({"device_id":device,"session_id":session,"session":json.loads(metadata[0]) if metadata else {},
              "from_ms":args[1],"to_ms":args[2],"level_unit":"dBFS, not calibrated SPL or dB(A)"}))
        z.writestr("README.md","Station range export. Bounds are UTC epoch milliseconds, start inclusive, end exclusive.\n"
                               "records.ndjson is lossless. Missing samples are not interpolated.\n"
                               "WAVs are not automatically included in a range export; retrieve separately from the audio endpoint.\n")

def handler(store, token):
    class Handler(BaseHTTPRequestHandler):
        def setup(self):
            self.request.settimeout(90)
            super().setup()
        def log_message(self, fmt, *args):
            pass  # Do not log request paths, headers or private data.
        def json_result(self, status, obj):
            body=dump(obj).encode()
            self.send_response(status)
            self.send_header("Content-Type","application/json; charset=utf-8")
            self.send_header("Cache-Control","no-store")
            self.send_header("Content-Length",str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        def body_size(self, limit):
            require(not self.headers.get("Transfer-Encoding"),"Chunked requests unsupported")
            n=int(self.headers.get("Content-Length","0"))
            require(0 < n <= limit,"Invalid body length")
            return n
        def stream_file(self,f,size,typ,filename=None):
            self.send_response(200)
            self.send_header("Content-Type",typ)
            self.send_header("Cache-Control","no-store")
            self.send_header("Content-Length",str(size))
            if filename:
                self.send_header("Content-Disposition",f'attachment; filename="{filename}"')
            self.end_headers()
            shutil.copyfileobj(f,self.wfile)
        def route(self):
            url=urlsplit(self.path)
            path=url.path
            method=self.command
            if path=="/healthz" and method=="GET":
                return self.json_result(200,{"ok":True})
            if not hmac.compare_digest(self.headers.get("Authorization","").encode(),("Bearer "+token).encode()):
                return self.json_result(401,{"error":"Unauthorized"})
            if method=="POST" and path in ("/v1/batch","/v1/heartbeat"):
                obj=json.loads(self.rfile.read(self.body_size(MAX_JSON)))
                if path.endswith("batch"):
                    return self.json_result(200,{"accepted":store.batch(obj)})
                store.heartbeat(obj)
                return self.json_result(200,{"ok":True})
            if path.startswith("/v1/audio/"):
                parts=path.split("/")[3:]
                require(len(parts) in (2,3),"Invalid audio path")
                device,session=(comp(x) for x in parts[:2])
                if method=="PUT" and len(parts)==3:
                    name=comp(parts[2],WAV)
                    size=self.body_size(MAX_WAV)
                    with tempfile.TemporaryFile(dir=store.root) as f:
                        sha=copy_hash(self.rfile,f,size)
                        ok=store.audio(device,session,name,self.headers.get("X-Content-SHA256"),f,size,sha)
                    return self.json_result(200 if ok else 409,{"ok":True} if ok else {"error":"Name already exists with different content"})
                if method=="GET":
                    with closing(store.db()) as db:
                        if len(parts)==2:
                            found=db.execute("SELECT name,sha,size FROM uploads WHERE device=? AND session=? ORDER BY name",(device,session))
                            return self.json_result(200,{"files":[dict(zip(("name","sha256","size"),r)) for r in found]})
                        name=comp(parts[2],WAV)
                        found=db.execute("SELECT sha,size FROM uploads WHERE device=? AND session=? AND name=?",(device,session,name)).fetchone()
                        if found:
                            with store.blob(found[0]).open("rb") as f:
                                return self.stream_file(f,found[1],"audio/wav",name)
            q=parse_qs(url.query)
            if method=="POST" and path=="/v1/import":
                device=comp(q["device_id"][0])
                with tempfile.TemporaryFile(dir=store.root) as f:
                    sha=copy_hash(self.rfile,f,self.body_size(MAX_ZIP))
                    return self.json_result(200,{"session_id":store.history(device,f,sha),"sha256":sha})
            if method=="GET":
                with closing(store.db()) as db:
                    if path=="/v1/devices":
                        found=db.execute("SELECT device FROM records UNION SELECT device FROM heartbeats UNION SELECT device FROM uploads ORDER BY device")
                        return self.json_result(200,{"devices":[r[0] for r in found]})
                    if path=="/v1/records":
                        sql,args=filters(q)
                        limit=integer(int(q.get("limit",["250"])[0]),1000)
                        offset=integer(int(q.get("offset",["0"])[0]),2**31-1)
                        found=db.execute("SELECT * FROM records WHERE "+sql+" ORDER BY ts,stream,id LIMIT ? OFFSET ?",(*args,limit,offset))
                        return self.json_result(200,{"records":[row_obj(r) for r in found]})
                    if path=="/v1/heartbeat":
                        device=comp(q["device_id"][0])
                        row=db.execute("SELECT data FROM heartbeats WHERE device=?",(device,)).fetchone()
                        if row:
                            return self.json_result(200,json.loads(row[0]))
                    if path=="/v1/export":
                        with tempfile.TemporaryFile(dir=store.root) as f:
                            db.execute("BEGIN")
                            make_export(db,q,f)
                            size=f.tell()
                            f.seek(0)
                            return self.stream_file(f,size,"application/zip","NoiseMonitor-range.zip")
                    if path=="/v1/import":
                        device,session=comp(q["device_id"][0]),comp(q["session_id"][0])
                        row=db.execute("SELECT sha FROM imports WHERE device=? AND session=?",(device,session)).fetchone()
                        if row:
                            with store.blob(row[0]).open("rb") as f:
                                return self.stream_file(f,os.fstat(f.fileno()).st_size,"application/zip","NoiseMonitor-original.zip")
            return self.json_result(404,{"error":"Not found"})
        def handle_method(self):
            try:
                self.route()
            except (BrokenPipeError,ConnectionResetError,TimeoutError):
                pass
            except (ValueError,TypeError,KeyError,OverflowError) as er:
                self.json_result(400,{"error":str(er) if isinstance(er,Bad) else "Invalid request"})
            except (sqlite3.Error,OSError):
                self.json_result(503,{"error":"Storage unavailable; retry"})
        do_POST=do_PUT=do_GET=handle_method
    return Handler

class BoundedServer(ThreadingHTTPServer):
    """Keep many slow requests from exhausting receiver threads."""
    workers = BoundedSemaphore(32)
    def process_request(self, request, client_address):
        if not self.workers.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request,client_address)
        except BaseException:
            self.workers.release()
            raise

    def process_request_thread(self,request,client_address):
        try:
            super().process_request_thread(request,client_address)
        finally:
            self.workers.release()

def main():
    token_path=os.environ.get("NOISEMONITOR_TOKEN_FILE")
    token=(Path(token_path).read_text(encoding="utf-8").strip() if token_path else os.environ.get("NOISEMONITOR_TOKEN",""))
    if len(token)<32 or not token.isascii() or any(c.isspace() for c in token):
        raise SystemExit("Set a random ASCII NoiseMonitor token of at least 32 characters (no whitespace).")
    data=Store(os.environ.get("NOISEMONITOR_DATA","station-data"))
    address=os.environ.get("NOISEMONITOR_BIND","127.0.0.1")
    port=int(os.environ.get("NOISEMONITOR_PORT","8080"))
    with BoundedServer((address,port),handler(data,token)) as server:
        print(f"NoiseMonitor station listening on {address}:{port}",flush=True)
        server.serve_forever()

if __name__=="__main__":
    main()
