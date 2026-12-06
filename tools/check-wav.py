import math, pathlib, struct, sys, wave
base=pathlib.Path(sys.argv[1])
for rate in (48000,44100):
    with wave.open(str(base/f'NoiseMonitor-WAV-1-{rate}.wav')) as f:
        assert (f.getnchannels(),f.getsampwidth(),f.getframerate(),f.getnframes())==(1,2,rate,20*rate)
        values=struct.unpack(f'<{rate}h',f.readframes(rate))
        assert max(abs(x) for x in values)==1200
        assert all(abs(x-round(1200*math.sin(2*math.pi*100*i/rate)))<=1 for i,x in enumerate(values))
        print(f'{rate} Hz, 16 bit, mono, 20.000 s; 100 Hz PCM samples match the reference.')
