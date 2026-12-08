import base64
import hashlib
import http.client
import io
import json
import struct
import tempfile
import threading
import unittest
import wave
import zipfile

from station import BoundedServer, Store, handler

NOW=1760000000000
TOKEN="synthetic-fixture-credential-not-a-real-token"

class Smoke(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.start()
        self.addCleanup(self.stop)

    def start(self):
        self.server=BoundedServer(("127.0.0.1",0),handler(Store(self.tmp.name),TOKEN))
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True)
        self.thread.start()
    def stop(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()
    def request(self,method,path,body=None,auth=True,headers=None):
        c=http.client.HTTPConnection("127.0.0.1",self.server.server_port,timeout=5)
        hdr=dict(headers or {})
        if auth:
            hdr["Authorization"]="Bearer "+TOKEN
        if isinstance(body,dict):
            body=json.dumps(body).encode()
            hdr["Content-Type"]="application/json"
        try:
            c.request(method,path,body,headers=hdr)
            response=c.getresponse()
            data=response.read()
            return response.status,json.loads(data) if "application/json" in response.headers.get("Content-Type","") else data
        finally:
            c.close()
    def batch(self,*rows):
        return self.request("POST","/v1/batch",{"device_id":"device","records":list(rows)})
    def sample(self,sec=1,rev=1):
        return {"stream":"samples","id":f"9:{sec}","session_id":"9","timestamp_ms":NOW+sec*1000,"revision":rev,
          "data":{"sec":sec,"target_raw_dbfs":-42.5,"rate":48000,"n":32768,"first":34,"spectrum":base64.b64encode(struct.pack(">ff",-42.5,-60)).decode()}}
    def test_atomic_idempotent_query_restart(self):
        q="/v1/records?device_id=device&session_id=9"
        self.assertEqual(200,self.request("GET","/healthz",auth=False)[0])
        self.assertEqual(401,self.request("GET",q,auth=False)[0])
        self.assertEqual(400,self.batch(self.sample(),{"bad":True})[0])
        self.assertEqual([],self.request("GET",q)[1]["records"])
        self.assertEqual((200,{"accepted":2}),self.batch(self.sample(),self.sample()))
        self.assertEqual(200,self.batch(self.sample(rev=3),self.sample(rev=2),self.sample(sec=2))[0])
        self.stop()
        self.start()
        status, data=self.request("GET",q+f"&from_ms={NOW+1000}&to_ms={NOW+2000}")
        self.assertEqual(200,status)
        self.assertEqual([3],[r["revision"] for r in data["records"]])
        status, data=self.request("GET","/v1/export"+q[q.index("?"):]+f"&from_ms={NOW+1000}&to_ms={NOW+2000}")
        self.assertEqual(200,status)
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            self.assertEqual(1,len(z.read("records.ndjson").splitlines()))
            self.assertIn(b"-42.5;-60.0",z.read("spectrum_50_500hz.csv"))
    def test_wav_and_conflict(self):
        data=io.BytesIO()
        with wave.open(data,"wb") as w:
            w.setparams((1,2,48000,0,"NONE","not compressed"))
            w.writeframes(b"\x00\x00"*64)
        wav=data.getvalue()
        path="/v1/audio/device/9/case.wav"
        def upload(path,value,digest=None):
            return self.request("PUT",path,value,headers={"X-Content-SHA256":digest or hashlib.sha256(value).hexdigest()})
        self.assertEqual(400,upload(path,wav,"0"*64)[0])
        self.assertEqual(400,upload(path,wav[:-1])[0])
        self.assertEqual(400,upload("/v1/audio/device/../case.wav",wav)[0])
        self.assertEqual(400,upload("/v1/audio/device/9/a%2Fb.wav",wav)[0])
        self.assertEqual(200,upload(path,wav)[0])
        self.assertEqual(200,upload(path,wav)[0])
        self.assertEqual(409,upload(path,wav[:-2]+b"\x01\x00")[0])
        self.assertEqual((200,wav),self.request("GET",path))
        self.assertEqual("case.wav",self.request("GET","/v1/audio/device/9")[1]["files"][0]["name"])
    def test_zip_import_and_heartbeat(self):
        def archive(unsafe=False):
            data=io.BytesIO()
            with zipfile.ZipFile(data,"w") as z:
                z.writestr("monitor.csv","timestamp,elapsed_seconds,target_raw_dbfs\n2025-10-09T08:53:21.000Z,1,-42.5\n")
                z.writestr("events.csv","timestamp,elapsed_seconds,event,detail\n2025-10-09T08:53:21.000Z,1,marker,fixture\n")
                if unsafe:
                    z.writestr("../escaped","bad")
            return data.getvalue()
        path="/v1/import?device_id=device"
        self.assertEqual(400,self.request("POST",path,archive(True))[0])
        source=archive()
        status, data=self.request("POST",path,source)
        self.assertEqual(200,status)
        legacy=data["session_id"]
        self.assertEqual((200,data),self.request("POST",path,source))
        self.assertEqual((200,source),self.request("GET",path+"&session_id="+legacy))
        status, data=self.request("GET","/v1/export?device_id=device&session_id="+legacy)
        self.assertEqual(200,status)
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            self.assertIn(b"-42.5",z.read("monitor.csv"))
        beat={"device_id":"device","timestamp_ms":NOW,"monitoring":True}
        self.assertEqual(200,self.request("POST","/v1/heartbeat",beat)[0])
        self.assertEqual(200,self.request("POST","/v1/heartbeat",{**beat,"timestamp_ms":NOW-1,"monitoring":False})[0])
        self.assertEqual((200,{"devices":["device"]}),self.request("GET","/v1/devices"))
        self.assertEqual((200,beat),self.request("GET","/v1/heartbeat?device_id=device"))

if __name__=="__main__":
    unittest.main()
