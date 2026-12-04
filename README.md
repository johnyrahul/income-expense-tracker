# Income Expense Tracker

An Android app that tracks monthly income and expenses from bank SMS and Gmail alerts.
All processing happens on the phone: no server, no cloud sync. The only network connections
are Google sign-in and the Gmail API (read-only), and only if you connect Gmail.

## Features

- **Bank SMS import**: reads debit/credit/UPI/card alerts from your SMS inbox (last 6 months on the
  first scan) and picks up new ones as they arrive. Messages from personal phone numbers, OTPs,
  bill reminders, offers and failed transactions are ignored.
- **Gmail import**: sign in with Google (Gmail read-only scope); the app fetches alert emails with
  the Gmail API every 6 hours and parses them on the phone. Works with Advanced Protection accounts
  (no app passwords). See [Gmail setup](#gmail-setup). The same payment reported by SMS and email is counted once.
- **Multiple accounts and credit cards**: created automatically from the bank and last digits in each alert.
  Rename them in Settings and filter the summary by account.
- **Auto-categories with you in the loop**: transactions are categorized by merchant. When the app isn't
  sure (unknown merchant, UPI to a person), it flags the transaction for review. Confirm or fix it, tick
  "Same for this merchant", and future payments to that merchant are categorized without asking.
- **Credit card bills aren't double counted**: card bill payments and self transfers are shown but left
  out of income and spending totals.
- **Monthly summary**: income, spending, net, spending by category, and every transaction by day.
  Tap one to see full details and the original message.
- **Manual entries + daily cash reminder**: a notification every evening (default 9 PM, configurable)
  asks about cash spends and opens the add screen.
- **CSV export/import**: back up everything to a CSV file, or move it to another phone. Re-importing
  the same file doesn't create duplicates.

## Project layout

| Module | What it does |
| --- | --- |
| `parser/` | Pure Kotlin, no Android: SMS/email parser, bank detection, categorizer, CSV format. Unit tested. |
| `app/` | The Android app: Room database, SMS/Gmail importers, WorkManager jobs, Compose UI. |

To improve parsing for a bank, add the message to `parser/src/test/.../TransactionParserTest.kt`
and adjust `TransactionParser.kt` until it passes.

## Tech stack

| Area | Choice | Why |
| --- | --- | --- |
| Language | Kotlin 2.1 | Standard for modern Android |
| UI | Jetpack Compose + Material 3 | Declarative UI, less boilerplate than XML views |
| Storage | Room (SQLite) | Local, typed queries, works well with Kotlin Flows |
| Build | Gradle 8.11, AGP 8.7, version catalog (`gradle/libs.versions.toml`) | |
| Min Android | 8.0 (API 26), targets API 35 | Covers nearly all phones in use today |
| Background work | WorkManager | Gmail sync and the daily reminder survive restarts |
| Email | Google Play services Authorization API + Gmail REST API | Read-only Gmail access from the phone, no server, no stored passwords |
| CI | GitHub Actions | Tests, builds an APK, and smoke-tests it on an emulator with sample bank SMS |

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

## First run on your phone

1. Open **Settings** (gear icon) > **Allow SMS access**. The app scans the last 6 months of bank SMS.
2. Optional: connect Gmail. Do the one-time [Gmail setup](#gmail-setup), then **Settings > Sign in with Google**.
3. Allow notifications when asked, for the daily cash reminder.
4. Back on the home screen, review anything flagged "Review".

To test parsing without waiting for real alerts, on an emulator run
`adb emu sms send VM-HDFCBK "Sent Rs.250.00 From HDFC Bank A/C *1234 To SWIGGY On 03/12/26 Ref 433812345678"`.

## Gmail setup

The app reads Gmail through your own Google Cloud project, so no third party is involved.
Google identifies the app by its package name and signing key (SHA-1); there is no client ID in the code.

1. [console.cloud.google.com](https://console.cloud.google.com): create a project (e.g. "Expense Tracker").
2. **APIs & Services > Library**: enable **Gmail API**.
3. **Google Auth Platform > Branding** (older UI: "OAuth consent screen"): user type **External**, fill in app name and your email.
4. **Audience**: keep publishing status **Testing**, add your Gmail address under **Test users**.
5. **Data access**: add scope `https://www.googleapis.com/auth/gmail.readonly`.
6. **Clients > Create client > Android**, package `dev.expensetracker`, one client per signing key:
   - Debug/test builds (the key in `app/debug.keystore`):
     SHA-1 `C9:59:CC:35:07:10:E0:02:50:02:C7:FE:40:AE:FC:C9:6E:B6:AE:94`
   - Release builds: SHA-1 of your upload key:
     `keytool -list -v -keystore <your-upload-key>.jks | grep SHA1`
   - If you publish on Google Play with Play App Signing, also add the **app signing key** SHA-1
     from Play Console > Setup > App signing.
7. In the app: **Settings > Sign in with Google**, pick your account, allow "Read your email".

Notes:
- In **Testing** mode Google expires the grant after about 7 days. The app then shows a
  "Gmail sign-in expired" banner; tap it and sign in again. Publishing the app (verification
  for the restricted Gmail scope) removes the weekly expiry.
- With **Advanced Protection**, Google may block sign-in to unverified apps. If so, the app shows
  Google's error; there is no workaround other than app verification.
- Errors the app explains: wrong SHA-1/package ("Google doesn't recognise this app"),
  Gmail API not enabled, not a test user.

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
