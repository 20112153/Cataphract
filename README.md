# Cataphract

A Wear OS fitness logger, Android data hub and optional watchfaces. Export watch, training, nutrition, scale, Spotify and anomaly data to one source-labelled archive.

## Download and install v0.1

Go to [v0.1](https://github.com/20112153/Cataphract/releases/tag/v0.1). Download the phone APK and tracker APK from **the same release**. Optional watch apps are listed below.

| APK | Device | Purpose |
| --- | --- | --- |
| Cataphract-Phone.apk | Android 10+ phone | Data hub; Health Connect requires Android 14+ |
| Tracker-Cataphract.apk | Wear OS watch, API 30+ | Passive logging and export |
| Cataphract-Gym-Operations.apk | Compatible Wear OS 4+ watch | Optional gym watchface |
| Cataphract-Intelligence.apk | Wear OS watch | Optional evidence dashboard |
| Cataphract-Field.apk | Compatible Wear OS 4+ watch | Legacy optional face |

1. On the phone, open Cataphract-Phone.apk from Files. If prompted, temporarily allow installation from that source.
2. On the PC, download and extract [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools). Place watch APKs in that folder and open a terminal there.
3. On the watch, enable developer options (Settings > System > About > Versions > tap Build number seven times; menus vary), ADB debugging and wireless debugging. Keep both devices on the same trusted Wi-Fi.
4. If pairing is offered, run `adb pair WATCH_IP:PAIRING_PORT` and enter the displayed code locally. Then run `adb connect WATCH_IP:CONNECTION_PORT` using the main debugging screen. Check `adb devices -l`.
5. Replace WATCH_SERIAL with the exact authorised watch serial from the output:

```sh
adb -s WATCH_SERIAL install -r Tracker-Cataphract.apk
# Optional:
adb -s WATCH_SERIAL install -r Cataphract-Intelligence.apk
adb -s WATCH_SERIAL install -r Cataphract-Gym-Operations.apk
adb -s WATCH_SERIAL install -r Cataphract-Field.apk
```

6. Open Cataphract on the watch, grant requested activity and sensor permissions, start passive logging and optionally select a watchface. Open the phone app. Disable wireless debugging after installation.

**Early-access, debug-signed APKs.** Not Play Store or production builds. Use the same release's phone and tracker: identical package and certificate are required for Wear OS Data Layer. Verify SHA256SUMS.txt. Do not uninstall a working version to resolve a signature mismatch without exporting/backing up data first. Never expose ADB ports to the internet.

## Everyday use

In **Sources**, enable OpenGym automatic backups and choose its folder. Request official MyFitnessPal ZIP and Renpho CSV exports, then share or select them in Cataphract; approved folders are scanned automatically. Vendor confirmation is manual. Health Connect and the optional Google Health bridge only read actually published records.

In **Export**, choose a date range, wake the paired watch, keep it nearby and tap **Retrieve watch & phone data**. When the archive is saved, tap **Share last unified ZIP** or attach it from Downloads/Cataphract. Unchecking the freshness requirement explicitly permits an older verified watch snapshot if available.

In **Settings**, manage permissions, source folders, diagnostics and optional Relay setup. No continuous PC connection is required for normal exports.

## Privacy and limitations

Exports are stored locally until you explicitly share. Wear OS Data Layer may use encrypted Google Play services routing. No private vendor database access. Missing records are not zero, source overlaps must be reconciled, BIA and recovery/fatigue estimates are not clinical measurements. Android Doze can defer watch retrieval. Historical releases are for reference; prefer v0.1.

## Build from source

JDK 17, Android SDK Platform 35, Build Tools 35.0.0, Gradle 8.9.

```sh
./gradlew :app:assembleDebug :phone:assembleDebug :face:assembleDebug :gymface:assembleDebug :intelligence:assembleDebug
./gradlew :app:lintDebug :phone:lintDebug :intelligence:lintDebug
```

Use gradlew.bat on Windows. Build the watch and phone on the same computer with the same signing certificate; outputs are in each module's build/outputs/apk/debug. Current source is the latest suite. Historical tags archive original APK metadata, not necessarily complete historical source checkouts.

See [build history](docs/BUILD_HISTORY.md), [validation](docs/VALIDATION.md) and [all releases](https://github.com/20112153/Cataphract/releases). No redistribution license assigned. Do not publish personal fitness exports in issues.
