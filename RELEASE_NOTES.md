# NoiseMonitor v1.2.1

首次正式开源发行。NoiseMonitor 是 Android 本机低频观测工具，可持续保存频谱与趋势，帮助分析噪声出现的规律和辅助排查。20–5000 Hz 扩展数据可导出；自动事件目前聚焦约 100 Hz。

- 下载 `NoiseMonitor-v1.2.1.apk`；对照发行附件的 SHA-256 校验值。
- Android 11 或更新系统。安装后打开应用，授予麦克风权限，再主动开始监测。录音默认关闭。
- 此 APK 使用正式签名，**不能覆盖旧 Debug 签名版**。先在旧版导出并检查需要保存的 ZIP 和 WAV，再卸载旧版并安装。软件没有历史数据导入功能；导出文件只能在应用外查看或通过离线工具分析。
- 手机麦克风未经校准，dBFS 不能当成 dB SPL 或 dB(A)。不替代专业测量设备，也不能单独证明声源。

[中文说明](https://github.com/ZCCCCCCCCCC/NoiseMonitor/blob/v1.2.1/README.md) · [English](https://github.com/ZCCCCCCCCCC/NoiseMonitor/blob/v1.2.1/README.en.md) · [更新日志](https://github.com/ZCCCCCCCCCC/NoiseMonitor/blob/v1.2.1/CHANGELOG.md)
