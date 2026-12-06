# 声源排查与导出格式

## 在现场怎么用

1. 想观察规律，用长期监测；想逐点比较，用声源排查。选择 24 / 48 / 72 小时，再从可见界面开始采样。先做短测，确认麦克风输入、锁屏行为和导出可用。
2. 在点位记下准确的相对顺序，使用人工标记记录「听到」「没听到」「设备停止」等观察。相同位置的两台设备可以加同一同步参考标记。排查模式可以短时记录密集频谱；不用自动结果取代人工观察。
3. 按实际需要启用自动录音、连续原始录音或振动。录音默认关闭。留足空间，避免把应用持续运行等同于一定没有漏采，查看 `gaps.csv` 或事件说明。手机频响和增益差异大，不要未经校准横比不同手机的绝对 dBFS。
4. 优先选普通数据 ZIP，不带音频。只有明确需要且环境允许时，选完整 ZIP。自定义的点位名、备注及时间戳也可能敏感，外发前先检查。应用没有导入 ZIP 或把历史记录恢复到应用内的入口。

## ZIP 内容

不同模式、传感器状态和录音选项会影响文件是否存在或是否有记录。CSV 使用 UTC ISO 8601 时间；频谱数组用分号分隔，频率按文件中的起始频率和 bin 间距换算。

| 文件 | 内容 |
| --- | --- |
| `monitor.csv` | 每秒读数、峰值频率、平滑值、邻频与宽带强度、状态和人工标记。缺测不替换为有效读数。 |
| `spectrum_50_500hz.csv` | 实测有效秒的原生 50–500 Hz 频点。 |
| `events.csv`、`session.txt` | 会话、路由、手动标记、采样异常和配置信息。 |
| `sample_context.csv`、`spectrum_extended.csv` | 点位、背景、自动状态、约 100/96 Hz 观察值、伴随峰及 20–5000 Hz 扩展频谱。20–500 Hz 为原生频点，高段为 50 Hz 频桶。 |
| `noise_events.csv`、`transient_spectrum.csv` | 自动启停、状态、相邻间隔与边界前后的短时频谱。 |
| `locations.csv`、`markers.csv`、`sync.csv` | 点位、手动与多设备同步参考标记。 |
| `audio_index.csv`、`gaps.csv`、`vibration.csv` | 音频路径与实际保存状态、缺口及加速度采样。 |
| `metadata.json`、`README.md`、`charts/` | 参数与字段说明；有足够数据才生成对应 PNG 图。 |
| `audio/` | 只有明确选择完整导出时才附上本轮已完成的录音；普通 ZIP 和普通分享不含音频。 |

判断连续音频是否保存时，查看 `metadata.json` 的 `continuous_audio_enabled`、`audio_index.csv` 的实际状态与 ZIP 中的 `audio/`，不以兼容字段 `session.txt` 的 `continuous_pcm_saved` 为依据。

## 离线分析

仓库中的工具按需在本地运行，不要求上传原始数据：

- `./tools/reanalyse.sh capture.zip [rise_db] [fall_db]`：用已汇总的观测重算自动事件，不能重建原始音频或不存在的底层帧；需 Kotlin CLI、JDK 和 Python 3。
- `python3 tools/align-devices.py A.zip B.zip --marker`：用同步标记估算固定时钟偏移；也可用 `--offset 0.25` 给出秒偏移，不能据此校正长期漂移或反推声源位置。
- `python3 tools/listen-copy.py input.wav output.wav [--shift 300]`：生成独立试听副本，需 NumPy；不是原始证据。请保留原 WAV，勿把处理副本用于校准测量。

更多分析细节见[算法说明](ALGORITHM.md)。
