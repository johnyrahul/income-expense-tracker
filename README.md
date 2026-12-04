# Income Expense Tracker

An Android app that tracks monthly income and expenses from bank SMS and email alerts.
All processing happens on the phone: no server, no cloud sync, and the app does not request internet access.

> Status: project skeleton and build pipeline. Features are being designed.

## Tech stack

| Area | Choice | Why |
| --- | --- | --- |
| Language | Kotlin 2.1 | Standard for modern Android |
| UI | Jetpack Compose + Material 3 | Declarative UI, less boilerplate than XML views |
| Storage | Room (SQLite) | Local, typed queries, works well with Kotlin Flows |
| Build | Gradle 8.11, AGP 8.7, version catalog (`gradle/libs.versions.toml`) | |
| Min Android | 8.0 (API 26), targets API 35 | Covers nearly all phones in use today |
| CI | GitHub Actions | Builds and tests every push, produces an installable APK |

Amounts are stored as whole paise (`Long`) to avoid rounding errors.

## Getting the app on your phone

Every push builds a debug APK in GitHub Actions. All builds are signed with the same debug key
(`app/debug.keystore`), so a new APK installs **over** the old one and keeps your data.

### Option A: download on the phone (easiest)

1. On your phone, open the repo's **Releases** page and find **Latest build**
   (`https://github.com/johnyrahul/income-expense-tracker/releases/tag/latest`). It is refreshed on every push to `main`.
2. Download `expense-tracker-latest.apk` and open it.
3. Android will ask you to allow installs from your browser (Settings > Apps > Special app access > Install unknown apps). Allow it once, then tap **Install**.
4. If Play Protect warns about an unknown developer, tap **More details > Install anyway**. This happens for any app not installed from the Play Store.

### Option B: from a branch or PR build

1. Open the **Actions** tab, pick the run for your branch or PR.
2. Under **Artifacts**, download `expense-tracker-debug-apk` (a zip; you need to be signed in to GitHub).
3. Unzip it and copy the `.apk` to your phone, or install it with adb (below).

### Option C: install with adb from a computer

1. On the phone: Settings > About phone > tap **Build number** 7 times to enable Developer options.
   Then Settings > System > Developer options > turn on **USB debugging**.
2. Connect the phone by USB and accept the "Allow USB debugging" prompt.
3. Install [platform-tools](https://developer.android.com/tools/releases/platform-tools) and run:

```bash
adb devices                      # your phone should be listed
adb install -r expense-tracker-*.apk   # -r replaces the existing app and keeps data
```

Useful while testing:

```bash
adb logcat --pid=$(adb shell pidof -s dev.expensetracker)   # app logs
adb shell pm clear dev.expensetracker                       # wipe app data and start fresh
```

## Building locally

Requires JDK 17 and the Android SDK (Android Studio installs both).

```bash
./gradlew test               # unit tests
./gradlew :app:assembleDebug # APK at app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:installDebug  # build and install on a connected phone
```

Or open the folder in Android Studio and press Run with the phone connected.

## Release builds (for Google Play)

Daily installs keep using the debug APK above. Release builds are signed with a separate
**upload key** that is never committed; GitHub Actions reads it from repository secrets.
A release APK can't install over a debug one (different key), so uninstall the debug app first
if you want to try a release build on your phone.

### One-time setup: create the upload key

On your computer (needs a JDK; Android Studio ships one):

```bash
keytool -genkeypair -v -keystore expense-tracker-upload.jks \
  -alias upload -keyalg RSA -keysize 4096 -validity 10000
```

Pick a strong password and answer the name questions. Then:

1. Back up `expense-tracker-upload.jks` and the password somewhere safe (a password manager).
   Never commit it. With Play App Signing, a lost upload key can be reset through Play support,
   but it is slow.
2. Encode it: `base64 -w0 expense-tracker-upload.jks > key.txt` (on macOS: `base64 -i expense-tracker-upload.jks -o key.txt`).
3. In GitHub, go to **Settings > Secrets and variables > Actions > New repository secret** and add:

| Secret | Value |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | contents of `key.txt` |
| `RELEASE_KEYSTORE_PASSWORD` | the keystore password |
| `RELEASE_KEY_ALIAS` | `upload` |
| `RELEASE_KEY_PASSWORD` | the key password (same as the keystore password unless you chose otherwise) |

Delete `key.txt` afterwards.

### Making a release build

Open **Actions > Release build > Run workflow**, or push a tag such as `v0.2.0`.
The run produces `expense-tracker-release` with a signed `.aab` (upload this to Play Console)
and a signed `.apk`. The workflow fails on purpose if the secrets are missing or the APK
ends up signed with the debug key.

When you first upload to Play Console, accept **Play App Signing**: Google keeps the final
app signing key and your key only proves uploads come from you.
