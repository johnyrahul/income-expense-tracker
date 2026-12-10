# Income Expense Tracker

An Android app that tracks monthly income and expenses from bank and card alert emails in Gmail.
All processing happens on the phone: no server, no cloud sync. The only network connection
is to Gmail (imap.gmail.com, read-only), and only if you connect Gmail.

## Features

- **Gmail import**: connect with your Gmail address and a Google app password. The app reads bank
  and card alert emails over IMAP (read-only, from All Mail, so filtered alerts are found too) when
  you open it and every 2 hours, and parses them on the phone. See [Gmail setup](#gmail-setup).
  OTPs, bill reminders, offers and failed transactions are ignored.
- **Gmail only**: earlier versions read bank SMS. Gmail is now the only source. On update, the
  transactions imported from SMS are removed; one that Gmail also reported becomes the email's
  transaction and keeps your changes (category, note).
- **Multiple accounts and credit cards**: created automatically from the bank and last digits in each alert.
  Rename them in Settings and filter the summary by account.
- **Auto-categories with you in the loop**: transactions are categorized by merchant. When the app isn't
  sure (unknown merchant, UPI to a person), it flags the transaction for review. Confirm or fix it, tick
  "Same for this merchant", and future payments to that merchant are categorized without asking.
- **Credit card bills aren't double counted**: card bill payments and self transfers are shown but left
  out of income and spending totals.
- **Four tabs for the month**: Overview (income, spent, invested and left over, with the change
  from last month), Categories (spending per category with each budget's status), Transactions
  (search, filter chips and every transaction by day) and Budget. Tap a transaction to see full
  details and the original email. Accounts are in Settings.
- **Budget**: a monthly limit per category, for every month or just one. This month shows spent
  against the limits with a tick for an even pace, each category as Over / Close (80%+) / On track
  with what's over or left, and the categories with spending but no limit. Last 6 months is a
  category-by-month table (orange over, green under; tap a cell for those transactions) with a
  list of where you overspent. Alerts at 80% and when a category goes over, once a month each
  (Settings > Budget alerts).
- **Credit card bills**: statement emails become bills (never transactions): total due and due date
  per card. A bill shows Paid / Partly paid / Unpaid / Overdue from the payments after its statement:
  the card's payment-received email, or a CRED or bank payment of the same amount. Tap one to see
  the payment, or mark it paid yourself. When the email has no amount (it's only in the PDF), you
  can enter it. Reminders 3 days before and on the due day (Settings). The Overview shows
  "Card bills: N paid · M due".
- **Smart suggestions (on-device AI)**: on phones with Gemini Nano (Android AICore, e.g. Galaxy
  S25, Pixel 9/10), new email income and anything over ₹25,000 is checked: an offer, loan pitch or
  reminder that was read as a payment is held out of the totals in Needs review until you tap
  "It's real" or "Not a transaction" (deleted, never re-imported). When the rules aren't sure of a
  category, the AI suggests one with one-tap Accept. "Ask AI" on any transaction runs both checks
  on demand. It only suggests; nothing is applied on its own and nothing leaves the phone. It runs
  only while the app is open, a few transactions at a time, never over old history. Settings >
  Smart suggestions turns it off and shows whether the model is ready.
- **Ask about your money** (on-device AI phones): a box on the Overview takes questions in plain
  words ("How much did I spend on food last month?", "Top 5 payees in the last 3 months"). The
  phone's AI only turns the question into a filter (kind, period, category, payee, total / average /
  top); the app finds the transactions and does every sum itself, and shows them ("See the N
  transactions"). A question it can't read gets example questions, never a made-up answer.
- **Voice entry** (Android 12+ with on-device speech): the mic on the Add screen, or "Speak" on the
  cash reminder. Speech is recognised by the phone's offline recognizer only (no online fallback),
  the phone's AI splits it into entries ("200 for vegetables and 50 for auto"), and you check and
  edit them before Save. Saved as cash spends for today.
- **Light or dark**: Settings > Appearance follows the phone's setting by default, or stays light or dark.
- **App lock**: Settings > App lock asks for your fingerprint, face or the phone's screen lock (PIN,
  pattern or password) when the app opens, and again after 1 minute away (or immediately, or 5
  minutes). Off by default. While it's on, the app's preview is hidden in recent apps. Reminder
  notifications don't show amounts on the lock screen. Background Gmail sync keeps working.
- **Manual entries + daily cash reminder**: a notification every evening (default 9 PM, configurable)
  asks about cash spends and opens the add screen. Entries you added can be edited later (pencil
  icon on the transaction).
- **Colour by category**: each transaction row is tinted with its category's colour, the same colour
  the Categories tab uses, in light and dark mode.
- **CSV export/import**: back up everything to a CSV file, or move it to another phone. Re-importing
  the same file doesn't create duplicates.

## Project layout

| Module | What it does |
| --- | --- |
| `parser/` | Pure Kotlin, no Android: alert parser, bank detection, categorizer, CSV format. Unit tested. |
| `app/` | The Android app: Room database, Gmail importer, WorkManager jobs, Compose UI. |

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
| Email | JavaMail for Android (IMAP) + Gmail app password | Read-only Gmail access from the phone, no server or Cloud project; the password is encrypted with an Android Keystore key |
| CI | GitHub Actions | Tests, builds an APK, and smoke-tests it on an emulator with sample bank alerts |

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

1. Connect Gmail: create an app password (see [Gmail setup](#gmail-setup)), then in **Settings > Gmail** enter your address and the app password and tap **Connect**.
2. Allow notifications when asked, for the daily cash reminder.
3. Back on the home screen, review anything flagged "Review".

To test parsing without waiting for real alerts, a debug build accepts alerts from adb:
`adb shell am broadcast -n dev.expensetracker/.DebugIngestReceiver --es sender alerts@hdfcbank.net --es text '"Sent Rs.250.00 From HDFC Bank A/C *1234 To SWIGGY On 03/12/26 Ref 433812345678"'`.

## Gmail setup

The app logs in to Gmail over IMAP with an **app password**, a 16-letter password Google
creates for one app. Your normal Gmail password is never used.

1. Your Google account needs **2-Step Verification** on.
2. Go to [myaccount.google.com/apppasswords](https://myaccount.google.com/apppasswords)
   (the app has a **Create an app password** button), name it e.g. "Expense Tracker", and copy the password.
3. In the app: **Settings > Gmail**, enter your Gmail address and the app password, tap **Connect**.
   The app checks the login first, then reads the last 6 months of alerts.

Notes:
- The mailbox is opened read-only: nothing is marked read, moved or deleted.
- The password is stored encrypted with a key kept in the Android Keystore, and is left out of backups.
  **Disconnect Gmail** removes it from the phone; delete it on the app passwords page to revoke it.
- If Gmail stops accepting the password (revoked or changed), the app shows a "Gmail login failed"
  banner. Enter a new app password in Settings.
- Alerts are found by subject words (debited, credited, transaction, UPI, …) or a bank / card issuer sender.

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
