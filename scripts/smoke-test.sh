#!/usr/bin/env bash
# Installs the debug APK on a running emulator, feeds it sample bank alerts, opens every screen
# and fails if the app crashes. Screenshots go to smoke/ for inspection.
set -euo pipefail
APK=${1:-app/build/outputs/apk/debug/app-debug.apk}
PKG=dev.expensetracker
mkdir -p smoke

adb install -r -g "$APK"
adb logcat -c

# Sample bank alerts, fed through a debug-only receiver (the app no longer reads SMS). Three are
# marked as old SMS imports, one as a Gmail alert, and one Gmail alert repeats an SMS payment
# (so the SMS vs Gmail screen has something in every group).
ingest() {
  adb shell am broadcast -n "$PKG/.DebugIngestReceiver" --es source "$1" --es sender "$2" --es text "\"$3\"" >/dev/null
  sleep 1
}
SWIGGY="Sent Rs.250.00 From HDFC Bank A/C *1234 To SWIGGY On 03/12/26 Ref 433812345678 Not You? Call 18002586161"
ingest SMS VM-HDFCBK "$SWIGGY"
ingest SMS AD-HDFCBK "Rs.1,499.00 spent on HDFC Bank Card x9876 at AMAZON PAY INDIA on 2026-12-02:18:22:10. Avl Lmt: Rs.85,000.00"
ingest EMAIL alerts@sbi.co.in "Dear UPI user A/C X4321 debited by 75.0 on date 02Dec26 trf to RAMESH KUMAR Refno 433698765432. If not u? call 1800111109. -SBI"
ingest SMS AX-HDFCBK "Dear Customer, Your A/c XX1234 is credited with INR 85,000.00 on 01-12-2026 by NEFT from ACME TECHNOLOGIES SALARY. Avl Bal INR 1,20,345.50"
ingest EMAIL alerts@hdfcbank.net "$SWIGGY"
adb logcat -d -s ExpenseTracker:* | grep "debug ingest" || true

# Dump the UI tree fresh; a failed dump must not leave the previous screen's file behind.
dump_ui() {
  adb shell rm -f /sdcard/ui.xml >/dev/null 2>&1 || true
  local out
  out=$(adb shell uiautomator dump /sdcard/ui.xml 2>&1 || true)
  case "$out" in *dumped*) ;; *) echo "uiautomator dump failed: $out" ;; esac
}
shot() {
  adb exec-out screencap -p > "smoke/$1.png" || true
  # Print what is on screen so the log shows each screen's content.
  echo "----- screen: $1 -----"
  dump_ui
  adb shell cat /sdcard/ui.xml 2>/dev/null | tr '>' '\n' | grep -oE '(text|content-desc)="[^"]+"' | sed -E 's/^(text|content-desc)=//' | tr '\n' '|' || true
  echo
}
alive() {
  if adb logcat -d | grep -A2 "FATAL EXCEPTION" | grep -q "Process: $PKG"; then
    echo "App crashed during: $1"; adb logcat -d | grep -A 40 "FATAL EXCEPTION" | head -80; exit 1
  fi
}

adb shell am start -W -n "$PKG/.MainActivity"
sleep 6; shot 1-summary; alive "launch"

# Settings screen (top-right gear): tap by content description via uiautomator.
tap_desc() {
  dump_ui
  local bounds
  bounds=$( (adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -E "(content-desc|text|resource-id)=\"$1\"" | head -1 | sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/') || true)
  if [ -z "$bounds" ]; then echo "Could not find '$1' on screen"; return 1; fi
  read -r x1 y1 x2 y2 <<<"$bounds"
  adb shell input tap $(( (x1 + x2) / 2 )) $(( (y1 + y2) / 2 ))
  sleep 3
}

screen_has() {
  dump_ui
  adb shell cat /sdcard/ui.xml 2>/dev/null | grep -qF "$1"
}
# Wait until text appears (retrying), or fail.
wait_for() {
  for _ in $(seq 1 15); do screen_has "$1" && return 0; sleep 2; done
  echo "Timed out waiting for '$1'"; shot timeout
  echo "--- crash / error log ---"
  adb logcat -d | grep -E -A 40 "FATAL EXCEPTION|AndroidRuntime" | head -120 || true
  adb logcat -d -s ExpenseTracker:* ExpenseTracker.Gmail:* | tail -40 || true
  adb shell dumpsys activity top | grep -E "ACTIVITY|mResumed" | head -5 || true
  local pid
  pid=$(adb shell pidof dev.expensetracker | tr -d '\r')
  echo "--- app CPU ---"; adb shell top -b -n 1 -p "$pid" | tail -3 || true
  echo "--- main thread stack ---"
  adb root >/dev/null 2>&1 || true; sleep 2
  adb shell kill -3 "$pid" || true; sleep 3
  adb shell 'cat $(ls -t /data/anr/* 2>/dev/null | head -1)' 2>/dev/null | sed -n '/^"main"/,/^$/p' | head -60 || true
  adb logcat -d | grep -E " $(adb shell pidof dev.expensetracker | tr -d '\r') .* [EW] " | tail -40 || true
  exit 1
}
# Tap, then confirm the expected screen opened (retry once: the list may shift while alerts arrive).
open_screen() {
  tap_desc "$1" || true
  if ! (for _ in 1 2 3; do screen_has "$2" && exit 0; sleep 2; done; exit 1); then
    tap_desc "$1"; wait_for "$2"
  fi
}

# All four sample alerts parsed: salary income and three expenses.
wait_for "₹85,000"
wait_for "₹1,824"

open_screen "Settings" "SMS (turned off)"; shot 2-settings; alive "settings"
# The compare button sits below the Gmail form: scroll until it is on screen.
read -r W H <<<"$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | tr x ' ')"
echo "screen ${W}x${H}"
for _ in 1 2 3 4; do
  screen_has 'resource-id="openCompare"' && break
  adb shell input swipe $((W / 2)) $((H * 3 / 4)) $((W / 2)) $((H / 4)) 500; sleep 2
done
# SMS vs Gmail: 1 in both (Swiggy), 2 only in SMS, 1 only in Gmail.
open_screen "openCompare" "compareList"; wait_for "Gmail found 1 of the 3 SMS transactions, plus 1 that SMS missed."
shot 2b-compare; alive "compare"
adb shell input keyevent KEYCODE_BACK; sleep 2
adb shell input keyevent KEYCODE_BACK; sleep 2
wait_for "Spending by category"
open_screen "Budget" "addBudget"; shot 3b-budget; alive "budget"
adb shell input keyevent KEYCODE_BACK; sleep 2
wait_for "Spending by category"
# Tapping the Spent card lists the month's spending.
open_screen "cardSpent" "overviewList"; wait_for "3 transactions, ₹1,824"; shot 3c-spent; alive "spent list"
adb shell input keyevent KEYCODE_BACK; sleep 2
wait_for "Spending by category"
open_screen "add" "Add transaction"; shot 3-add; alive "add"
adb shell input keyevent KEYCODE_BACK; sleep 2
wait_for "Spending by category"
open_screen "tabCardBills" "cardBillsTotal"; shot 3d-card-bills; alive "card bills tab"
open_screen "tabExpenses" "Spending by category"
if tap_desc "Previous month"; then shot 4-prev-month; alive "previous month"; fi
if tap_desc "Next month"; then sleep 1; fi
# Open the review queue if the banner is there, then a transaction.
if tap_desc "1 transaction needs your review" || tap_desc "2 transactions need your review" || tap_desc "3 transactions need your review"; then
  shot 5-review; alive "review"
  tap_desc "Details" && { shot 6-detail; alive "detail"; }
fi
# Fire the cash reminder notification path.
adb shell am start -n "$PKG/.MainActivity" --ez add_cash true; sleep 3; shot 7-add-from-reminder; alive "reminder intent"

adb shell dumpsys activity processes | grep -q "$PKG" || { echo "App process not running at the end"; exit 1; }
echo "Smoke test passed"
