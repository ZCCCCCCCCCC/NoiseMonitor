#!/usr/bin/env python3
"""Reproducible test fixture, using actual recorded words (not bundled with APK)."""
import argparse, subprocess, zipfile
p=argparse.ArgumentParser()
p.add_argument('dataset_zip')
p.add_argument('output_raw')
ns=p.parse_args()
with zipfile.ZipFile(ns.dataset_zip) as z, open(ns.output_raw,'wb') as w:
    names=sorted(n for n in z.namelist() if n.startswith('mini_speech_commands/') and n.endswith('.wav'))
    for n in names[::47][:32]:
        w.write(subprocess.run(['ffmpeg','-hide_banner','-loglevel','error','-f','wav','-i','pipe:0','-ac','1','-ar','48000','-f','s16le','pipe:1'],input=z.read(n),check=True,stdout=subprocess.PIPE).stdout)
