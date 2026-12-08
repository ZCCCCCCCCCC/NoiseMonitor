"""Render CSVs from station rows without modifying their lossless NDJSON copy."""
import base64
import csv
import io
import json
import struct

from station import iso

LEVELS = ("peak_frequency_hz","target_raw_dbfs","target_filtered_dbfs","band_90_110_dbfs",
          "adjacent_noise_dbfs","prominence_db","band_50hz_dbfs","band_150hz_dbfs","band_200hz_dbfs","broadband_dbfs")
CASE_HEADERS = {
 "sample_context":"point_id,target_state,background_dbfs,target_100_dbfs,alternate_96_dbfs,band_50_dbfs,band_100_dbfs,band_150_dbfs,band_200_dbfs,band_300_dbfs,band_400_dbfs,band_500_dbfs,peaks_hz_dbfs",
 "spectrum_extended":"point_id,sample_rate_hz,fft_size,first_bin_hz,bin_spacing_hz,levels_20_500_dbfs,high_bucket_width_hz,levels_500_5000_dbfs",
 "noise_events":"noise_event_id,start_utc,stop_utc,duration_s,previous_off_interval_s,mean_dbfs,max_dbfs,main_hz,hz_sd,companion_hz,confidence,status,start_audio,stop_audio",
 "transient_spectrum":"noise_event_id,edge,edge_relative_ms,sample_rate_hz,fft_window_samples,update_interval_ms,first_bin_hz,bin_spacing_hz,levels_20_500_dbfs,high_bucket_width_hz,levels_500_5000_dbfs,target_100_dbfs,alternate_96_dbfs,main_hz,hop_peak_dbfs,peaks_hz_dbfs",
 "locations":"point_id,point_name", "markers":"point_id,marker,notes",
 "audio_index":"noise_event_id,edge,wav_path,clip_start_utc,clip_end_utc,sample_rate_hz,input_source,status",
 "gaps":"last_known_utc,resumed_or_observed_utc,reason",
 "vibration":"point_id,rate_hz,count,x_rms_m_s2,y_rms_m_s2,z_rms_m_s2,resultant_rms_m_s2,status,hz_start,hz_step,amplitude_m_s2,amplitude_100hz_m_s2",
 "sync":"point_id,marker,notes"
}

def native_csv(z, rows):
    def write(name, header, values):
        with z.open(name,"w",force_zip64=True) as f, io.TextIOWrapper(f,encoding="utf-8",newline="") as t:
            writer=csv.writer(t)
            writer.writerow(header.split(","))
            writer.writerows(values)
    def selected(stream, extra="", params=()):
        for r in rows(" AND stream=?"+extra,(stream,*params)):
            yield r[4],json.loads(r[6])
    def readings():
        for ts,d in selected("samples"):
            flags=d.get("flags")
            interference=None if flags is None else int(any(f and f!="not_distinct" for f in flags.split("|")))
            yield iso(ts),d.get("sec"),*(d.get(x) for x in LEVELS),interference,flags,None,d.get("status"),d.get("sustained")
    def spectra():
        for ts,d in selected("samples"):
            if not d.get("spectrum") or not d.get("n") or not d.get("rate") or d.get("first") is None:
                continue
            try:
                levels=";".join(f"{p[0]:.1f}" for p in struct.iter_unpack(">f",base64.b64decode(d["spectrum"],validate=True)))
            except (TypeError,ValueError,struct.error):
                continue  # Raw payload remains in records.ndjson.
            step=d["rate"]/d["n"]
            yield iso(ts),d.get("sec"),d["rate"],d["n"],step*d["first"],step,levels
    write("monitor.csv","timestamp,elapsed_seconds,"+",".join(LEVELS)+",interference_flag,interference_reasons,manual_marker,sampling_status,sustained_target",readings())
    write("spectrum_50_500hz.csv","timestamp,elapsed_seconds,sample_rate_hz,fft_size,first_bin_hz,bin_spacing_hz,levels_dbfs_ascending",spectra())
    write("events.csv","timestamp,elapsed_seconds,event,detail",((iso(ts),d.get("sec"),d.get("event"),d.get("detail")) for ts,d in selected("events")))
    for kind, header in CASE_HEADERS.items():
        def records():
            entries=selected("case_rows"," AND json_extract(data,'$.kind')=?",(kind,))
            if kind=="noise_events":
                latest={}
                for ts,d in entries:
                    key=d.get("event_no")
                    if key not in latest or d.get("rid",0) >= latest[key][1].get("rid",0):
                        latest[key]=(ts,d)
                entries=sorted(latest.values(),key=lambda x:x[0])
            for ts,d in entries:
                yield [iso(ts),d.get("ms"),*next(csv.reader(io.StringIO(d.get("payload") or "")),[])]
        write(kind+".csv","timestamp,elapsed_ms,"+header,records())
