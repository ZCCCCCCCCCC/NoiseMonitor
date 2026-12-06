# NoiseMonitor

**Turn a low-frequency hum into a timeline and spectrum you can inspect.**

[简体中文](README.md) · [Download APK](https://github.com/ZCCCCCCCCCC/NoiseMonitor/releases/download/v1.2.1/NoiseMonitor-v1.2.1.apk) · [Release & SHA-256 checksum](https://github.com/ZCCCCCCCCCC/NoiseMonitor/releases/tag/v1.2.1)

NoiseMonitor is an open-source Android app for observing low-frequency noise over long periods. See when a sound appears, how long it lasts, and how its spectrum changes. Compare readings at different points, add your own markers, and export the data to investigate it outside the app.

**Frequency coverage and detector limits:** the live spectrum covers **50–500 Hz** and extended exports cover **20–5000 Hz**. The on-device trend and automated start/stop detection are focused on the **90–110 Hz band / a tone near 100 Hz**. There is no user-settable detector frequency in this release. Inspect the spectrum and exported data for other frequencies.

> Phone microphones are not calibrated sound-level meters. **dBFS is not dB SPL or dB(A).** Use the app to study relative changes with the same device and setup, not to prove a regulatory exceedance or identify a source on its own.

## Screenshots

Captured from the signed v1.2.1 build on an Android 16 emulator. No household monitoring data is shown.

<img src="docs/screenshots/01-home.png" width="235" alt="Monitor home"> <img src="docs/screenshots/02-survey-mode.png" width="235" alt="Monitoring and audio settings"> <img src="docs/screenshots/05-export.png" width="235" alt="Data export">

## What you can do

- Run a **24-, 48-, or 72-hour** session and review the trend, live spectrum, and logged gaps.
- Use survey mode for labeled observation points, manual markers, about two minutes of dense spectrum capture, and optional vibration readings.
- Use heuristic event detection and transient spectra to review a suspected near-100 Hz signal. By default, the app does **not** save raw audio.
- Export a ZIP with CSV measurements, session metadata and generated charts. Choose the explicit full export if you want to include completed recordings from that session.

## Install and use

1. On **Android 11 or later**, download the APK and SHA-256 file from the [release page](https://github.com/ZCCCCCCCCCC/NoiseMonitor/releases/tag/v1.2.1). Open the APK and temporarily allow installs from that source if prompted.
2. Fix the phone in one position with the microphone unobstructed. Start a session from the app and grant microphone access. Allow notifications if you want to see foreground-service notifications on Android 13 or later.
3. Select Long-term Monitoring or Source Survey under monitoring and recording settings. Run a short lock-screen and export test before relying on a longer session.
4. Stop the session when finished or use the selected time limit. Export important sessions to a location outside app storage before uninstalling or clearing app data.

**Upgrading from an old debug-signed build:** Android cannot install this release over the old debug signature. **Export and verify your data, uninstall the old app, then install the release.** v1.2.1 does **not** have a historical import or restore feature. Exported ZIP, CSV and WAV files can still be read or analyzed outside the app.

## Privacy and background recording

The manifest does not request Internet access. There is no account, automatic upload, or automatic reboot startup. Measurements are written to an app-local SQLite database; saved WAV files stay in app-private storage until explicitly exported. Android backup is disabled. A user-started microphone foreground service and partial wake lock support long sessions, but the OS or vendor firmware can still stop them. Committed readings remain available after an interruption; missing data are not fabricated.

The manual sample saves up to 20 seconds of WAV. If opt-in automatic recording is enabled, the app attempts to save 10 seconds before and 20 seconds after a detected edge. Optional continuous raw capture, split into approximately one-minute files, is limited to Survey mode. Audio can contain conversations. Use these options only where recording is allowed. Ordinary data ZIP exports do not contain audio, but timestamps, location labels, and notes can still reveal private details.

### Verify the APK

Compare the release checksum with `Get-FileHash .\NoiseMonitor-v1.2.1.apk -Algorithm SHA256` on Windows, `sha256sum NoiseMonitor-v1.2.1.apk` on Linux, or `shasum -a 256 NoiseMonitor-v1.2.1.apk` on macOS. The app interface in this release is in Simplified Chinese.

## Build

Install **JDK 17**, **Android SDK Platform 36**, and **Build Tools 36.0.0**. Configure the SDK in Android Studio or set `ANDROID_HOME`. First-time builds need access to the Gradle and dependency repositories.

```bash
git clone https://github.com/ZCCCCCCCCCC/NoiseMonitor.git
cd NoiseMonitor
./gradlew :app:assembleDebug :app:lintDebug
```

On Windows use `gradlew.bat`. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. It cannot replace the officially signed release. The release signing key is not part of this repository.

[Algorithm details (中文)](ALGORITHM.md) · [Export format and survey workflow (中文)](SURVEY.md) · [Changelog](CHANGELOG.md) · [MIT License](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md)
- [Release validation notes (Chinese)](docs/VALIDATION.md)
