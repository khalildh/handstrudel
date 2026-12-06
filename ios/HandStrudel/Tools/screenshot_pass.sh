#!/bin/bash
# One pass of a UI test class on a fresh simulator: one device, one orientation.
#
#   screenshot_pass.sh <device key> <orientation> <device type> [<test class>]
#
#   device key    short name used in the published file names: iphone, ipad11, ipad13
#   orientation   portrait | landscape
#   device type   a CoreSimulator device type identifier, or one or more name prefixes separated by "|"
#                 (the newest device type whose name starts with the first prefix that matches is used)
#   test class    a class of HandStrudelUITests; ScreenshotSuite when left out. IPadSmokeTests takes no
#                 pictures and turns the device itself, so its orientation argument is only a label.
#
# Needs, from the workflow: SIMULATOR_RUNTIME, DERIVED_DATA (where build-for-testing put its products),
# SHOTS_OUT (folder for the finished JPEGs), PROJECT, SCHEME, RUNNER_TEMP, GITHUB_WORKSPACE.
# Run from ios/HandStrudel. The exit code is xcodebuild's, so a failing shot fails the step,
# but the images that were taken are collected either way.
set -u -o pipefail

key="$1"
orientation="$2"
wanted="$3"
tests="${4:-ScreenshotSuite}"
: "${SIMULATOR_RUNTIME:?}" "${DERIVED_DATA:?}" "${SHOTS_OUT:?}" "${PROJECT:?}" "${SCHEME:?}" "${RUNNER_TEMP:?}" "${GITHUB_WORKSPACE:?}"

work="$RUNNER_TEMP/$tests-$key-$orientation"
rm -rf "$work"
mkdir -p "$work/direct" "$SHOTS_OUT"
fixtures="$GITHUB_WORKSPACE/ios/HandStrudel/Tools/fixtures"
port="${FIXTURE_PORT:-8765}"

case "$wanted" in
  com.apple.CoreSimulator.SimDeviceType.*) type_id="$wanted" ;;
  *)
    type_id="$(xcrun simctl list devicetypes -j | python3 -c '
import json, sys
types = json.load(sys.stdin)["devicetypes"]
for prefix in sys.argv[1].split("|"):
    found = [t for t in types if t["name"].startswith(prefix)]
    if found:
        print(found[-1]["identifier"])
        break
' "$wanted")"
    ;;
esac
if [ -z "${type_id:-}" ]; then
  echo "No simulator device type matches: $wanted"
  xcrun simctl list devicetypes
  exit 1
fi

name="HandStrudel-$tests-$key-$orientation"
udid="$(xcrun simctl create "$name" "$type_id" "$SIMULATOR_RUNTIME")" || exit 1
echo "Simulator $name: $type_id ($udid)"
xcrun simctl bootstatus "$udid" -b
# Shots only show the software keyboard when no hardware keyboard is attached.
defaults write com.apple.iphonesimulator ConnectHardwareKeyboard -bool false || true
xcrun simctl status_bar "$udid" override --time "9:41" --batteryState charged --batteryLevel 100 --wifiBars 3 --cellularBars 4 || true

# The feed, comments and account screens talk to this local server instead of Supabase.
PORT="$port" FIXTURE_CLIP="$fixtures/phone-clip.mp4" FIXTURE_THUMBNAIL="$fixtures/phone-thumb.jpg" \
  FIXTURE_ENGAGEMENT=1 FIXTURE_REPLIES=1 FIXTURE_SOUND_PAGES=1 FIXTURE_ACCOUNT_CLIPS=1 \
  node "$GITHUB_WORKSPACE/scripts/notification-ui-fixture.mjs" > "$work/fixture.log" 2>&1 &
fixture_pid=$!
# "Today's sound" (Daily-Sound-Card) has its own stand-in server.
daily_port="$((port + 1))"
PORT="$daily_port" FIXTURE_THUMBNAIL="$fixtures/phone-thumb.jpg" \
  node "$GITHUB_WORKSPACE/scripts/daily-sound-ui-fixture.mjs" > "$work/daily-fixture.log" 2>&1 &
daily_pid=$!
sleep 1

# A screenshot test is one launch and a few taps. A smoke test may launch twice and turn the device many times.
allowance=120
maximum=180
if [ "$tests" != "ScreenshotSuite" ]; then
  allowance=300
  maximum=300
fi

status=0
TEST_RUNNER_HANDSTRUDEL_SHOT_ORIENTATION="$orientation" \
TEST_RUNNER_HANDSTRUDEL_SCREENSHOT_DIR="$work/direct" \
TEST_RUNNER_HANDSTRUDEL_FIXTURE_URL="http://127.0.0.1:$port" \
TEST_RUNNER_HANDSTRUDEL_FIXTURE_DIR="$fixtures" \
TEST_RUNNER_HANDSTRUDEL_DAILY_FIXTURE_URL="http://127.0.0.1:$daily_port" \
TEST_RUNNER_HANDSTRUDEL_DISABLE_REVENUECAT=1 \
xcodebuild test-without-building \
  -project "$PROJECT" \
  -scheme "$SCHEME" \
  -destination "platform=iOS Simulator,id=$udid" \
  -derivedDataPath "$DERIVED_DATA" \
  -only-testing:"HandStrudelUITests/$tests" \
  -parallel-testing-enabled NO \
  -test-timeouts-enabled YES \
  -default-test-execution-time-allowance "$allowance" \
  -maximum-test-execution-time-allowance "$maximum" \
  -resultBundlePath "$work/result.xcresult" \
  CODE_SIGNING_ALLOWED=NO || status=$?

kill "$fixture_pid" "$daily_pid" 2>/dev/null || true
echo "--- fixture log (last lines) ---"
tail -n 20 "$work/fixture.log" || true

if [ "$tests" = "ScreenshotSuite" ]; then
  python3 Tools/screenshot_publish.py collect --bundle "$work/result.xcresult" --direct "$work/direct" \
    --device "$key" --orientation "$orientation" --out "$SHOTS_OUT" || true
fi

xcrun simctl shutdown "$udid" || true
xcrun simctl delete "$udid" || true
echo "Pass $tests $key $orientation finished with xcodebuild exit code $status"
exit "$status"
