package com.zcc.noisemonitor

internal val csvs=linkedMapOf(
 "sample_context" to "point_id,target_state,background_dbfs,target_100_dbfs,alternate_96_dbfs,band_50_dbfs,band_100_dbfs,band_150_dbfs,band_200_dbfs,band_300_dbfs,band_400_dbfs,band_500_dbfs,peaks_hz_dbfs",
 "spectrum_extended" to "point_id,sample_rate_hz,fft_size,first_bin_hz,bin_spacing_hz,levels_20_500_dbfs,high_bucket_width_hz,levels_500_5000_dbfs",
 "noise_events" to "noise_event_id,start_utc,stop_utc,duration_s,previous_off_interval_s,mean_dbfs,max_dbfs,main_hz,hz_sd,companion_hz,confidence,status,start_audio,stop_audio",
 "transient_spectrum" to "noise_event_id,edge,edge_relative_ms,sample_rate_hz,fft_window_samples,update_interval_ms,first_bin_hz,bin_spacing_hz,levels_20_500_dbfs,high_bucket_width_hz,levels_500_5000_dbfs,target_100_dbfs,alternate_96_dbfs,main_hz,hop_peak_dbfs,peaks_hz_dbfs",
 "locations" to "point_id,point_name",
 "markers" to "point_id,marker,notes",
 "audio_index" to "noise_event_id,edge,wav_path,clip_start_utc,clip_end_utc,sample_rate_hz,input_source,status",
 "gaps" to "last_known_utc,resumed_or_observed_utc,reason",
 "vibration" to "point_id,rate_hz,count,x_rms_m_s2,y_rms_m_s2,z_rms_m_s2,resultant_rms_m_s2,status,hz_start,hz_step,amplitude_m_s2,amplitude_100hz_m_s2",
 "sync" to "point_id,marker,notes"
)
internal fun csv(vararg v:Any?):String=v.joinToString(","){x->
    val s=x?.toString().orEmpty()
    if(s.any{it==',' || it=='"' || it=='\n' || it=='\r'}) "\"${s.replace("\"","\"\"")}\"" else s
}
internal fun Float.shortDb():String {
    val v=kotlin.math.round(this*10).toInt()
    return (if(v<0) "-" else "")+"${kotlin.math.abs(v)/10}.${kotlin.math.abs(v)%10}"
}
internal fun FloatArray.levels()=joinToString(";"){it.shortDb()}
internal fun List<Pair<Float,Float>>.peakList()=joinToString(";"){"${it.first.shortDb()}:${it.second.shortDb()}"}
