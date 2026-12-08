# NoiseMonitor

> 开发分支：参见 [1.3.0 驻守与私人同步测试说明](docs/STATION-SYNC.md)。正式发行仍为 v1.2.1。

**把持续的低频嗡声变成可以回看的时间线和频谱。**

[English](README.en.md) · [下载 APK](https://github.com/ZCCCCCCCCCC/NoiseMonitor/releases/download/v1.2.1/NoiseMonitor-v1.2.1.apk) · [发行说明与 SHA-256](https://github.com/ZCCCCCCCCCC/NoiseMonitor/releases/tag/v1.2.1)

NoiseMonitor 是用于长时间观测低频声音的开源 Android 工具。它把手机麦克风的读数留在本机，帮助你观察某种声音 **何时出现、持续多久、频谱如何变化**，再结合人工标记、不同点位或设备开关作排查。

**支持宽频记录；自动判读暂聚焦约 100 Hz。** 中心频率不支持编辑。 本机实时频谱为 **50–500 Hz**，扩展导出包含 **20–5000 Hz**；本版本的趋势与自动启停判读仍针对 **90–110 Hz / 约 100 Hz** 窄带信号。其他频率请查看频谱和导出数据，不要用自动事件数量代替判断。

> 手机麦克风未经专业声压校准。**dBFS 不是 dB SPL，也不是 dB(A)**。数据用于看同一设备、同一设置下的相对变化，不替代专业噪声检测仪器，不能直接判定是否超标或锁定声源。

## 实际界面

以下截图来自签名版 v1.2.1 在 Android 16 模拟器中的真实界面，无真实家庭数据。

<img src="docs/screenshots/01-home.png" width="235" alt="监测首页"> <img src="docs/screenshots/02-survey-mode.png" width="235" alt="模式与录音设置"> <img src="docs/screenshots/05-export.png" width="235" alt="导出数据界面">

## 可以做什么

| 场景 | 怎么用 |
| --- | --- |
| 长时间没法人工盯着 | 选 24 / 48 / 72 小时，开始后由麦克风前台服务采样；回看趋势、频谱和中断记录。 |
| 想比较几个点位 | 选「声源排查」，切换点位、添加人工标记、短时细采；同位置多设备对采可使用同步参考标记。 |
| 想核对某次启停 | 对约 100 Hz 的目标查看自动事件和前后频谱；仅在允许时开启自动 WAV 取样。 |
| 想把数据带走分析 | 导出 CSV、JSON、PNG 的 ZIP；普通导出不含音频，完整 ZIP 可由用户明确选择带本轮已保存录音。 |

## 安装与上手

1. 使用 **Android 11 或更新系统**。在 [GitHub Release](https://github.com/ZCCCCCCCCCC/NoiseMonitor/releases/tag/v1.2.1) 下载 APK 与同页 SHA-256 文件。打开 APK，按系统提示临时允许当前来源安装；安装完成可撤销该授权。
2. 把手机固定在同一方向与位置，不遮挡麦克风；开始监测后授予麦克风权限。Android 13+ 上若要看到前台通知，允许通知。
3. 进入「监测模式 / 录音设置」。通常用「长期监测」和默认 24 小时；排查时可添加点位、标记或开启可选的振动测量。正式观测前建议先短测一次锁屏与导出。
4. 先看时序、实时频谱和采样中断；把主观听感记为人工标记，不直接把某个峰值归因到某台设备。尽量不要在中途更换设备、位置或输入路由，否则对比条件会变。
5. 按「导出数据」，通过 Android 文件选择器保存 ZIP，也可从最近一轮导出。卸载或清除应用数据前，请把需要保留的文件导到应用目录以外。

**从旧 Debug 签名版迁移：** 本次正式签名不能覆盖安装旧 Debug 包。**先导出并核对所需数据，再卸载旧版，最后安装新版。** v1.2.1 **没有历史数据导入/恢复入口**；已导出的 ZIP、CSV 和 WAV 可留在外部查看或用离线脚本分析，不会回到应用历史中。

## 隐私、后台与录音

- Android 清单未申请网络权限。没有账号、服务器上传或后台开机自启；用于观测的麦克风 PCM 通常仅在内存处理。统计与事件在应用 SQLite 数据库保存，录音文件在应用私有目录，系统备份禁用。
- 只有用户主动开始后才运行麦克风前台服务，并持部分 WakeLock；系统或厂商仍可终止进程。应用记录可观测中断并保留已提交数据，不静默补造缺失样本，也不在被终止后偷偷重开麦克风。
- 默认不保存原始 PCM。可手动取最长 20 秒 WAV；低频启停自动录音默认关闭，启用才会尝试保存触发前 10 秒、后 20 秒；连续分段原始录音仅在排查模式可选。
- WAV 可能包含谈话。仅在允许的环境开启相关选项；需要分享时主动选择文件，并先核查内容。普通数据 ZIP 与标准分享入口不附带音频，但其时间、点位名称、备注也可能敏感。

### 校验 APK

Windows PowerShell 执行 `Get-FileHash .\NoiseMonitor-v1.2.1.apk -Algorithm SHA256`；Linux 执行 `sha256sum NoiseMonitor-v1.2.1.apk`；macOS 执行 `shasum -a 256 NoiseMonitor-v1.2.1.apk`。将结果与发行附件逐字符比对。

## 开发与数据格式

需要 **JDK 17**、**Android SDK Platform 36** 和 **Build Tools 36.0.0**；设置 `ANDROID_HOME` 或通过 Android Studio 配置 SDK。Gradle Wrapper 与依赖版本已随仓库提供，首次运行可能需访问构建依赖仓库。

```bash
git clone https://github.com/ZCCCCCCCCCC/NoiseMonitor.git
cd NoiseMonitor
./gradlew :app:assembleDebug :app:lintDebug
```

Windows 使用 `gradlew.bat`。调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`，**签名不同**，不能覆盖 GitHub 正式版。应用官方签名密钥不随源码提供。

- [频谱、自动识别与录音原理](ALGORITHM.md)
- [排查流程、数据导出格式和离线分析](SURVEY.md)
- [更新日志](CHANGELOG.md) · [MIT 许可](LICENSE) · [第三方许可说明](THIRD_PARTY_NOTICES.md)
- [发布验证记录](docs/VALIDATION.md)
