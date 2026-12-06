#!/usr/bin/env python3
"""Optional separate playback copy; never overwrite source. Requires numpy."""
import argparse,pathlib,wave,numpy as np
p=argparse.ArgumentParser()
p.add_argument('original');p.add_argument('copy')
p.add_argument('--shift',type=int,default=0,choices=[0,300],help='300 aids small speakers; pitch-shifted playback is not evidence')
a=p.parse_args()
src=pathlib.Path(a.original).resolve(); out=pathlib.Path(a.copy).resolve()
assert src!=out and not out.exists()
with wave.open(str(src),'rb') as f:
    assert f.getnchannels()==1 and f.getsampwidth()==2
    fs=f.getframerate()
    x=np.frombuffer(f.readframes(f.getnframes()),dtype='<i2').astype(float)/32768
n=x.size
assert 0<n<=fs*90
freq=np.fft.rfftfreq(n,1/fs)
X=np.fft.rfft(x); Y=np.zeros_like(X)
weight=np.clip((freq-91)/3,0,1)*np.clip((freq-111)/-3,0,1)
j=np.flatnonzero(weight)
Y[j+round(a.shift*n/fs)]=weight[j]*X[j]
y=np.fft.irfft(Y,n)
fade=min(int(fs*.25),n//2); ramp=np.linspace(0,1,fade)
y[:fade]*=ramp; y[-fade:]*=ramp[::-1]
assert np.max(np.abs(y))>1e-9, 'no measured signal in requested band'
y*=10**(-14/20)/np.max(np.abs(y))
with wave.open(str(out),'wb') as o:
    o.setparams((1,2,fs,n,'NONE','not compressed'))
    o.writeframes(np.round(y*32767).astype('<i2').tobytes())
