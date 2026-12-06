# Android: push notifications and crash diagnostics (owner)

What the owner has to set up for Android push (#111) and how to read Android crash reports
(#118). The code is done; every step below needs an account or a key, so no agent does it.
Never commit `google-services.json`, a service-account JSON or an API key.

Until the steps in sections 1 and 2 are done, the app builds and runs as before: it never
initialises Firebase, never asks for the notification permission, registers no token, and the
Account menu has no Notifications row.

## 1. Firebase values for the app build

The app does not use the google-services Gradle plugin and has no `google-services.json`. It
initialises Firebase itself from four values, and only when all four are present.

1. Create a Firebase project (or pick an existing one) and add an Android app with package
   `com.handstrudel.app`. Skip the "add the SDK" steps; `google-services.json` is only read
   for the values below.
2. Copy four values from Firebase console → Project settings → General:

   | Gradle property | Environment variable | Where it is |
   |---|---|---|
   | `handstrudel.firebaseProjectId` | `FIREBASE_ANDROID_PROJECT_ID` | Project ID |
   | `handstrudel.firebaseAppId` | `FIREBASE_ANDROID_APP_ID` | Your apps → the Android app → App ID (`1:…:android:…`) |
   | `handstrudel.firebaseApiKey` | `FIREBASE_ANDROID_API_KEY` | The API key Firebase made for the Android app: `current_key` in its `google-services.json` (download the file to read the value; do not add it to the repo) |
   | `handstrudel.firebaseSenderId` | `FIREBASE_ANDROID_SENDER_ID` | Cloud Messaging → Sender ID (the project number) |

3. Put them in `~/.gradle/gradle.properties` on the machine that builds releases (or set the
   environment variables; a property wins over the variable):
   ```
   handstrudel.firebaseProjectId=...
   handstrudel.firebaseAppId=1:...:android:...
   handstrudel.firebaseApiKey=...
   handstrudel.firebaseSenderId=...
   ```
   They end up in `BuildConfig` and so in the APK, like the values of a `google-services.json`
   would. They identify the project; they do not let anyone send messages.
4. In Google Cloud → APIs & Services → Credentials, restrict that API key to Android apps:
   package `com.handstrudel.app` with the SHA-1 of the Play app-signing key and of the upload
   key (and the debug key if debug builds should get pushes). See
   `docs/android-play-release.md` section 1 for where the fingerprints are. Under API
   restrictions allow at least **Firebase Installations API** and **FCM Registration API**.
   It works unrestricted; do this before release.

With one of the four missing or blank, a debug build still works and push is off. A release
build (`:app:assembleRelease`, `:app:bundleRelease`) stops at the release guard and names the
missing value, unless it is built with `-Phandstrudel.allowIncompleteRelease=true`
(`docs/android-play-release.md` section 1).

## 2. Server: FCM secrets, migrations, function

Described in `supabase/README.md` ("Push notifications" → "Android (FCM)"). In short:

1. Enable **Firebase Cloud Messaging API (V1)** for the project.
2. Create a service-account key that may send messages and set three Edge Function secrets
   from its JSON: `FCM_PROJECT_ID` (`project_id`), `FCM_CLIENT_EMAIL` (`client_email`),
   `FCM_PRIVATE_KEY` (`private_key`). Delete the JSON afterwards or keep it in a password
   manager.
3. Apply the two migrations and deploy `send-push`:
   - `20261201000000_android_push_tokens.sql`: device tokens get a `platform`, and Android
     (FCM) tokens are accepted.
   - `20261201010000_app_diagnostics_android.sql`: `app_diagnostics` accepts
     `platform = 'android'`.

Until step 3, an Android token registration fails: the app carries on, logs
`token registration failed (PostgREST <code>)` under the logcat tag `Push`, and tries again
at the next launch. The code to expect is `PGRST202` (no function with those parameters); it
has not been seen against a backend without the migration. Android diagnostics rows are refused by the table's platform check; the
app keeps them (at most 50, newest kept), logs that under the tag `Diagnostics`, and sends
them again at every launch until the migration is applied. Any other refusal still drops the
rows, as on iOS. So an app that reaches players before step 3 keeps each device's newest 50
reports for later, but nothing arrives until step 3 is done: do it first. Until step 2,
`send-push` keeps sending to iOS only.

## 3. What the app does

* **Permission.** Android 13 and later show the system prompt once, 0.8 s after the first
  moment that shows why pushes are useful: a first post or a first follow, signed in only.
  Never at launch. Account → Notifications has "Turn on notifications" for someone who has not
  been asked, and "Open Settings" once notifications are off. Android 12 and earlier have no
  prompt; notifications are on unless the user switched them off.

  "Asked" is remembered only once the user answered the prompt, as on iOS. A prompt that could
  not be shown (the app was closed during the 0.8 s, or another permission prompt was open)
  does not count, and nothing is requested when the user has left the app by then; the next
  post or follow asks. The answer is kept in
  `no_backup/push-state.json`, which Android's backup and device transfer leave out: a
  reinstall or a new phone starts without the permission and is asked again.
* **Token.** Registered with `register_device_token(p_token, 'production', 'android')` for the
  signed-in account whenever notifications are on: at sign-in, at each launch with a restored
  session, after the permission is granted, and when FCM replaces the token. FCM has no
  sandbox, so the environment is always `production`, debug builds included.
* **Sign-out** deletes this device's row from `device_tokens` before the session ends.
* **Showing.** Messages are data-only, so the app builds the notification itself, in one
  channel, **Activity** (`activity`). The channel is high importance: a sound and a banner at
  the top of the screen, which is what iOS shows for every push, with the app open too. It is
  created when push starts, so it is listed in the system settings before the first push.
  Android lets only the user change a channel's importance once it exists, so a later release
  cannot raise or lower it for existing installs. Likes on one post replace each other (the
  server's `collapse` value is the notification tag). Notifications of one kind are grouped.
  The server sets no FCM collapse key: FCM keeps only four of those per offline device and
  drops the rest, and the tag already does the replacing.
* **Tap.** Opens the link the server sent (`handstrudel://watch/<id>`, `comments/<id>` …)
  through the same routing as any deep link, or just the app when there is no link. The tap is
  counted as `notification_opened` with the push kind, when Usage Analytics is on.
* **Settings sheet.** The six switches write `notification_preferences`, the same row iOS
  uses, so a change on one device applies to the account's other devices.

Not sent on any platform today: "New take" pushes and daily-sound pushes. The server has the
functions but nothing calls them, so the `Take replies` switch has no effect yet.

## 4. Crash and hang reports

Only when the player turned on Account → Usage Analytics. Turning it off deletes whatever was
waiting on the device. No third-party SDK: rows go to `public.app_diagnostics` (insert-only
for the app, readable with the service role only), the table iOS uses.

| What happened | `kind` | How it is noticed | In the row |
|---|---|---|---|
| Uncaught exception (Kotlin/Java) | `crash` | The app's uncaught-exception handler writes the row as the process dies | Exception class names (the chain of causes), thread name, stack frames of the root cause |
| Native crash | `crash` | Android 11+: the system's exit record, read at the next launch | Reason only; no frames |
| ANR (app not responding) | `hang` | Android 11+: the system's exit record, read at the next launch | Main-thread stack from the system's trace |

Every row also has the app version and build that crashed, the Android version
(`Android 14 (API 34)`), the device model (`Google Pixel 8`) and a one-line `summary`. Rows
never carry an exception **message** (it can contain user text), an account id or a device id.
The system's ANR trace names files by their path on the device; the per-install directory
(`/data/app/~~<random>/com.handstrudel.app-<random>/`), the Android user number and an
adopted-storage volume id are removed from those paths, because they are the same in every
report of one install and would link its reports to each other.
A row is capped at 48 000 bytes; `truncated` says when frames were cut. At most 50 rows wait
on the device. They are uploaded at the next launch; a failed upload is retried at the launch
after that. "Failed" is no answer, a server error, or a backend that does not take Android
rows yet (section 2); a row the table refuses for any other reason is dropped.

Read them with the report script (see `supabase/README.md`, "Crash and hang reports"):

```sh
SUPABASE_URL=https://<project>.supabase.co SUPABASE_SERVICE_ROLE_KEY=… node scripts/diagnostics-report.mjs --platform android --version 1.0.2
```

### Keep each release's `mapping.txt`

Release builds are minified, so class and method names in a release row are shortened
(`com.handstrudel.a.b.c(SourceFile:42)`). Package names under `com.handstrudel` and line
numbers are kept, which is enough to group reports, but not to read them.

1. After every `:app:bundleRelease` that is uploaded to Play, keep
   `android/app/build/outputs/mapping/release/mapping.txt` next to the `.aab`, named after the
   version and version code (for example `mapping-1.0.2-3.txt`). A later build overwrites it,
   and a mapping from a different build does not fit.
2. To read a report, print the newest stack of each signature and run it through `retrace`
   from the Android command-line tools with the mapping of the same version and build:
   ```sh
   node scripts/diagnostics-report.mjs --platform android --version 1.0.2 --stacks > stacks.txt
   $ANDROID_HOME/cmdline-tools/latest/bin/retrace mapping-1.0.2-3.txt stacks.txt
   ```
   The `at …` lines come back with the real class, method and file names.

Debug builds are not minified; their frames read as they are.

### Trying it on a device (debug builds only)

Turn on Account → Usage Analytics first, or nothing is recorded.

```sh
adb shell am broadcast -a com.handstrudel.debug.DIAGNOSTICS -p com.handstrudel.app --es cmd crash
adb shell am broadcast -a com.handstrudel.debug.DIAGNOSTICS -p com.handstrudel.app --es cmd anr
adb shell am broadcast -a com.handstrudel.debug.DIAGNOSTICS -p com.handstrudel.app --es cmd flush
adb logcat -s DiagnosticsDebug
```

`crash` throws on the main thread. `anr` blocks the main thread for 15 s: touch the screen
while it is blocked so the system notices, then close the app from its dialog (Android 11+).
Open the app again: the row is uploaded at that launch, and
`node scripts/diagnostics-report.mjs --platform android` lists it. `flush` uploads what is
waiting without a relaunch and logs how many rows are left. The receiver does not exist in
release builds.

## 5. Store forms and policy

* **Play Data safety:** the push token (device or other IDs, linked to the account, used for
  app functionality) and crash logs and diagnostics (optional, collected only after opt-in,
  not linked to the account).
* **Privacy policy:** mention FCM push tokens and the opt-in Android crash diagnostics, next
  to what it already says about iOS.

## 6. Device checklist

Nothing in this list could be checked without a device and a Firebase project.

1. Build with the four values. Sign in, publish a first post (or follow someone): the system
   prompt appears on Android 13+. Allow it. `public.device_tokens` has a row with
   `platform = 'android'`.
2. Have a second account like, comment on and play along with the post: a notification
   arrives for each, as a banner with a sound, with the app in the foreground, in the
   background, and after a reboot. Two likes on one post within the hour leave one
   notification. Settings → Apps → HandStrudel → Notifications lists **Activity** before the
   first push arrives.
3. Tap a comment notification: the post opens with its comments. Tap a like: the post opens.
4. Account → Notifications: switch one type off, repeat the action, nothing arrives. Turn
   notifications off in system settings: the sheet shows "Notifications are off for
   HandStrudel." and "Open Settings".
5. Sign out: the `device_tokens` row is gone, and a like sends nothing to this device.
6. Android 10–12: no prompt; pushes arrive after sign-in.
7. A build without the four values: no prompt, no Notifications row, no token.
8. The three `adb` commands of section 4, with Usage Analytics on and then off. In the `anr`
   row, no `at …` line contains `~~` or `/data/user/`.
9. A release (minified) build: provoke or wait for a crash, then check that `retrace` with
   that build's `mapping.txt` gives readable frames.
10. Android 13+, fresh install: publish a first post and press Home within the 0.8 s, before
    the prompt. No prompt appears over the home screen. Open the app again and follow someone:
    the prompt appears now. The same with the app swiped away from Recents instead of Home.
11. Android 13+: allow the prompt, uninstall, install again with the Google backup restored
    (or move to another phone), sign in and publish or follow: the prompt appears again, and
    Account → Notifications offers "Turn on notifications" before that.
12. `./gradlew :app:connectedDebugAndroidTest` with a device or emulator attached (no Firebase
    project needed). `PushNotificationsInstrumentedTest` checks the tap intent, the channel,
    what is posted to the system and the preferences file diagnostics read the opt-in from.
    CI builds the test APK on every push (`:app:assembleDebugAndroidTest`); it has never run.
