# Android: Google Play release checklist (owner)

The code side of Play's technical requirements is done (target API 36, 16 KB pages,
`versionName` 1.0.3 / `versionCode` 4, `:app:bundleRelease` builds an `.aab`; 1.0.2 was
`versionCode` 3). Everything
below needs the owner's accounts and keys, so no agent does it. Never commit a keystore,
password or service-account JSON (`*.jks` and `*.keystore` are gitignored).

New for 1.0.2: the HandStrudel+ products and the RevenueCat changes (section 4), the `/invite`
link (section 6), push notifications through Firebase (section 8), and the backend steps
(section 9). Section 10 puts all of it in order. Nothing in 1.0.2 has been run on a device
yet; `docs/android-1.0.2-parity.md` section 6 says what is done and what is not.

New for 1.0.3: instrument files and the instrument picker, remote config with an update gate,
instruments on posts and My instruments, and "Make an instrument" (AI). Section 11 lists the
owner steps (backend, remote config rows for Android, the AI secrets and switches, Play forms
and listing); section 12 puts them in order. `docs/android-1.0.3-parity.md` section 6 says what
is done and what is not. Nothing in 1.0.3 has been run on a device yet.

## 1. Upload key and Play App Signing

1. Create the upload key once and keep it (and its passwords) in a password manager, not in git:
   ```
   keytool -genkeypair -v -keystore ~/keys/handstrudel-upload.jks -alias upload \
     -keyalg RSA -keysize 4096 -validity 10000
   ```
2. Tell Gradle where it is, in `~/.gradle/gradle.properties` (or the matching environment
   variables `HANDSTRUDEL_UPLOAD_STORE_FILE`, `..._STORE_PASSWORD`, `..._KEY_ALIAS`, `..._KEY_PASSWORD`):
   ```
   handstrudel.uploadStoreFile=/Users/<you>/keys/handstrudel-upload.jks
   handstrudel.uploadStorePassword=...
   handstrudel.uploadKeyAlias=upload
   handstrudel.uploadKeyPassword=...
   ```
   The alias defaults to `upload`. The file and both passwords are needed: with any of them
   missing no signing is set up.
3. Build: `cd android && ./gradlew --no-daemon :app:bundleRelease` →
   `android/app/build/outputs/bundle/release/app-release.aab`. The RevenueCat key, the
   Google client id and the four Firebase values (sections 4, 5 and 8) must be set as well,
   or the build stops (next part).
4. Play Console → create the app `com.handstrudel.app` → upload the first `.aab`. Accept
   **Play App Signing** (Google holds the app-signing key; yours is only the upload key).
5. Note both certificates' fingerprints (Play Console → Test and release → App integrity →
   App signing): the **app signing key** SHA-1/SHA-256 and the **upload key** SHA-1/SHA-256.
   The debug key's are `keytool -list -v -keystore ~/.android/debug.keystore -storepass android`.

### The release guard

A release built without its keys looks like any other build but cannot be shipped: it is
unsigned, its store sells nothing, it has no Google sign-in, or it never gets a push. So every
task that produces a release APK or AAB (`:app:assembleRelease`, `:app:bundleRelease`,
`:app:packageRelease`, `:app:installRelease`, and `build`/`assemble`, which include them)
checks four things before anything is built (`android/app/build.gradle.kts`, the block
`store (release config)`):

| Needed | Supplied by | Without it |
| --- | --- | --- |
| Upload keystore and its two passwords | `handstrudel.uploadStoreFile`, `handstrudel.uploadStorePassword`, `handstrudel.uploadKeyPassword` (env `HANDSTRUDEL_UPLOAD_STORE_FILE`, `HANDSTRUDEL_UPLOAD_STORE_PASSWORD`, `HANDSTRUDEL_UPLOAD_KEY_PASSWORD`) | the release is unsigned |
| RevenueCat key | `handstrudel.revenuecatApiKey` (env `REVENUECAT_ANDROID_API_KEY`) | the store says "Purchases unavailable" |
| Google client id | `handstrudel.googleWebClientId` | the Google sign-in button is hidden |
| The four Firebase values | `handstrudel.firebaseProjectId`, `handstrudel.firebaseAppId`, `handstrudel.firebaseApiKey`, `handstrudel.firebaseSenderId` (env `FIREBASE_ANDROID_PROJECT_ID`, `FIREBASE_ANDROID_APP_ID`, `FIREBASE_ANDROID_API_KEY`, `FIREBASE_ANDROID_SENDER_ID`; section 8) | no push notifications: no prompt, no token, no Notifications row in the Account menu |

If one is missing the build fails at once with `This HandStrudel release build
(:app:bundleRelease) is missing:` followed by one line per missing item naming the property.
For Firebase the line names only the values that are missing; push needs all four, so one
missing value is enough to stop the build. Values are never printed.

To build a release without them on purpose (to measure its size, to check R8, to sign it by
hand with `apksigner`), add `-Phandstrudel.allowIncompleteRelease=true`: the build prints one
`WARNING: incomplete HandStrudel release, missing …` line per item and continues.

Debug builds (`:app:assembleDebug`), unit tests (`:app:testDebugUnitTest`,
`:app:testReleaseUnitTest`) and lint are not affected and need no key. Which task names the
guard stops, and that the Firebase values it checks are the ones the app is built with, is
pinned by `ReleaseGuardTest` (`android/app/src/test/java/com/handstrudel/store/`), which reads
both from the build script: change them together. CI (`.github/workflows/android.yml`) has no
key at all: it checks that a release task stops at the guard and names all four items, and
then builds the release with the override.

## 2. Play Console forms (App content)

* **Privacy policy:** `https://handstrudel.com/privacy`. It still talks about Apple only
  (Sign in with Apple, Apple in-app purchases, SharePlay); add Google sign-in, Google Play
  Billing and an Android note before publishing. For 1.0.2 also add: push tokens sent to
  Firebase Cloud Messaging, and the opt-in Android crash and hang reports.
* **Data safety:** camera frames are processed on the device and never uploaded; microphone
  audio only goes into takes the user records; account data (email, Google account if used,
  profile name/photo); user content (videos, comments) the user chooses to post; purchase
  status through RevenueCat; app activity/diagnostics only if analytics is on. Data is
  encrypted in transit; users can delete their account (next item). For 1.0.2 add two
  entries: the push token (device or other IDs, linked to the account, app functionality),
  and crash logs and diagnostics (optional, collected only after the user turns on Usage
  Analytics, not linked to the account).
* **Store listing:** say what HandStrudel+ includes, that it renews until cancelled, and that
  it is cancelled in Google Play (Play's subscriptions policy).
* **Account deletion:** Play needs a web URL where someone can ask for deletion without the
  app. The privacy page describes in-app deletion (⋯ → Delete account) and gives
  hello@handstrudel.com; either add an explicit "Request account deletion" section there
  (what is deleted, how to ask by email) and give its URL, or add a dedicated page.
* **Foreground service declaration:** `FOREGROUND_SERVICE_MEDIA_PROJECTION` for
  `CaptureService` (stage recording). Describe it as "records the app's own stage video and
  audio while the user records a take, after the system consent dialog" and attach a short
  screen recording of: tap Record → consent → count-in → take → review.
* **Content rating** questionnaire: user-generated content with sharing (posts, comments),
  moderation and reporting exist (Sightengine screening, reports, blocking); no violence or
  gambling. Also fill **Target audience** (13+, matching the privacy policy) and **Ads** (none).
* **UGC policy:** report, block and moderation are in the app; say so in the declaration.

## 3. Closed testing before production

A personal developer account created after 13 November 2023 must run a **closed test with
at least 12 testers opted in for 14 consecutive days** before it can apply for production.
Create a closed track, add testers by email or Google Group, share the opt-in link, and
keep them opted in for the whole 14 days. (Organization accounts skip this.)

## 4. RevenueCat (Android)

From 1.0.2 the store sells two things, like iOS: **Pro** (one-time, all the music) and
**HandStrudel+** (monthly or yearly: everything in Pro plus camera filters and hand themes).
The 808 and Electronic kits are no longer sold and the app never asks Play for them.

1. Play Console → Monetize: create `com.handstrudel.pro` (one-time product, non-consumable)
   and the subscription `com.handstrudel.plus` with the base plans `monthly` and `yearly`,
   prices matching iOS. The app asks for exactly these ids; a plan with another id does not
   show. Do not create `com.handstrudel.kit.808` or `com.handstrudel.kit.electronic`. If they
   were created for 1.0.1, set them inactive: people who bought one keep it (step 2).
   * Free trial: if iOS offers one, add an offer with a free phase to the base plan (new
     customers). The Subscribe button then reads `Try 1 week free · <price>/yr`; without an
     offer it reads `Subscribe · <price>/yr`.
2. RevenueCat → the **same project as iOS** → add an Android app `com.handstrudel.app`,
   upload a Play service-account JSON with financial access, import the three products
   (`com.handstrudel.pro`, `com.handstrudel.plus:monthly`, `com.handstrudel.plus:yearly`) and
   attach them to the same entitlements as on iOS: Pro → `pro`; both HandStrudel+ plans →
   `plus_features` and `pro`. Leave the old entitlements (`kit_808`, `kit_electronic`,
   `studio_pack`, `party_pack`) and their products in place: each still unlocks its own pack.
   The app loads the products by id, so the offering does not matter to it.
   * The app works out access the same way as iOS even if the mapping is incomplete: an
     active HandStrudel+ subscription (bought on either store) gives everything, and
     `plus_features` alone includes Pro.
   * Invite rewards grant promotional `pro` and `plus_features` to the account's RevenueCat
     id (the Supabase user id in capitals). Nothing to set up in the Android app; the server
     needs the Edge Function secret `REVENUECAT_SECRET_KEY` (a RevenueCat secret key, `sk_…`),
     which iOS 1.0.2 needs too (`supabase/README.md`, invite rewards). Without it rewards
     stay queued and nobody gets the reward sheet.
   * Recommended: connect Google Play's real-time developer notifications to RevenueCat
     (RevenueCat → the Android app → Google developer notifications). Without them renewals
     and cancellations reach the app late.
3. Pass the public SDK key (`goog_…`) to the release build:
   `-Phandstrudel.revenuecatApiKey=goog_…` or env `REVENUECAT_ANDROID_API_KEY`. A release
   task fails without it (section 1, the release guard). A build without it (debug, CI)
   shows the store with "Purchases unavailable" and nothing crashes.
4. Billing only works for builds installed from a Play track; add license testers.
5. `Manage subscription` in the store opens
   `https://play.google.com/store/account/subscriptions?sku=com.handstrudel.plus&package=com.handstrudel.app`.
   Someone who subscribed on the App Store and signs in on Android is sent to the App Store's
   subscriptions page instead (the link RevenueCat gives for their subscription).
6. On a device with a licence tester, check: both cards load prices, `Unlock Pro` buys and
   the Pro card turns to `You own Pro`; a Pro owner can still subscribe; monthly and yearly
   buy and the card turns to `You're a member`; backing out of Google Play's sheet shows
   nothing; `Restore Purchases` finds them after a reinstall; a locked sound in the feed
   opens the store and starts playing once Pro is bought; a locked row in the Instrument,
   Scale or Chord Progression picker opens the store with `Unlock every sound`; a locked
   camera filter or hand theme opens it with `Make it look like you`. None of this has been
   tried: no build so far had a RevenueCat key or a Play product to load.

## 5. Google sign-in (OAuth client IDs)

1. Google Cloud console (the project behind Supabase's Google provider): create a **Web**
   OAuth client; put its id and secret in Supabase → Auth → Providers → Google.
2. Create **Android** OAuth clients for package `com.handstrudel.app` with each SHA-1 from
   section 1: the Play **app signing** key (what users install), the **upload** key, and the
   debug key (for local builds).
3. Build with `-Phandstrudel.googleWebClientId=<web client id>.apps.googleusercontent.com`.
   A release task fails without it (section 1, the release guard); in a build without it
   (debug, CI) the Google button is hidden and email codes still work.

## 6. App Links (`assetlinks.json`)

Serve `https://handstrudel.com/.well-known/assetlinks.json` as `application/json`, no
redirect. The file is not in the repo yet, because it needs the fingerprints from section 1:
create it as `public/.well-known/assetlinks.json`, next to `apple-app-site-association`.

```json
[{
  "relation": ["delegate_permission/common.handle_all_urls"],
  "target": {
    "namespace": "android_app",
    "package_name": "com.handstrudel.app",
    "sha256_cert_fingerprints": ["<Play app signing SHA-256>", "<upload key SHA-256>"]
  }
}]
```

Play Console → Deep links shows whether verification passed. Until then
`https://handstrudel.com/watch?v=…` opens the browser; `handstrudel://` links still work.

One file covers every path the app claims. In 1.0.2 those are `/watch` (posts, and challenge
links, which are watch links ending in `&reply=1`) and the new `/invite` (`/invite?c=<CODE>`).
Until the file is live, an invite or challenge link shared from Android opens the website,
so check that both pages are useful to someone without the app and link to the Play Store.

## 7. Technical requirements already met (for reference)

* `targetSdk`/`compileSdk` 36 (Android 16). The app was already edge-to-edge and uses
  AndroidX back callbacks only, so enforced edge-to-edge and predictive back need no opt-out.
* 16 KB pages: every `lib/arm64-v8a/*.so` and `lib/x86_64/*.so` has LOAD alignment ≥ 0x4000
  (TinySoundFont JNI is linked with `-z max-page-size=16384`; MediaPipe tasks-vision 0.10.26.1;
  JNA 5.17.0), and AGP stores the libraries uncompressed and 16 KB zip-aligned. Check a signed
  APK with `zipalign -c -P 16 -v 4 app.apk`. LOAD alignment alone is not enough: JNA 5.16 passes
  it but Android 16's linker on a 16 KB device rejects it, so test on a 16 KB emulator image
  (`system-images;android-36.1;google_apis_ps16k;arm64-v8a`) after changing a native dependency.
* Large screens: Android 16 ignores the portrait lock on tablets and foldables; the activity
  opts out with `PROPERTY_COMPAT_ALLOW_RESTRICTED_RESIZABILITY`, which targetSdk 37 removes.
  The stage needs a landscape/large-screen layout before the app can target 37.
* MediaPipe 0.10.26.1 contains SVE code. Emulators on Apple M4 Macs advertise SVE the CPU
  cannot run and crash with SIGILL in `mediapipe_gl_runner`; boot them with
  `-qemu -append "arm64.nosve arm64.nosme"`. Real devices are unaffected.
* MediaPipe 0.10.26.1 ships arm64-v8a and armeabi-v7a only: on x86/x86_64 devices (some
  Chromebooks) hand tracking is unavailable and the app plays by touch.

## 8. Push notifications: Firebase and FCM (new in 1.0.2)

Android push goes through Firebase Cloud Messaging. Until these steps are done the app builds
and runs as before, with push switched off. The full description, the crash-report side and
a device checklist are in `docs/android-push-diagnostics.md`; this is the short list.

For the app build:

1. Firebase console: create a project (or use an existing one) and add an Android app with
   package `com.handstrudel.app`. Do not add `google-services.json` to the repo; the app does
   not use the google-services plugin.
2. Copy four values from Project settings into `~/.gradle/gradle.properties` on the machine
   that builds releases, or set the environment variables:

   | Gradle property | Environment variable | Where it is in Firebase |
   | --- | --- | --- |
   | `handstrudel.firebaseProjectId` | `FIREBASE_ANDROID_PROJECT_ID` | General → Project ID |
   | `handstrudel.firebaseAppId` | `FIREBASE_ANDROID_APP_ID` | General → the Android app → App ID (`1:…:android:…`) |
   | `handstrudel.firebaseApiKey` | `FIREBASE_ANDROID_API_KEY` | `current_key` in the app's `google-services.json` (download it to read the value) |
   | `handstrudel.firebaseSenderId` | `FIREBASE_ANDROID_SENDER_ID` | Cloud Messaging → Sender ID |

   All four are needed. With one missing a debug build works and push is off; a release
   build stops at the release guard and names the missing value (section 1).
3. Google Cloud → APIs & Services → Credentials: restrict that API key to the Android app
   (package `com.handstrudel.app` plus the SHA-1 of the Play app-signing key and of the upload
   key from section 1), and allow at least **Firebase Installations API** and
   **FCM Registration API**. It works unrestricted; do this before release.

For the server (`supabase/README.md`, "Push notifications" → "Android (FCM)"):

4. Enable **Firebase Cloud Messaging API (V1)** for the project.
5. Create a service-account key that may send messages. Set three Edge Function secrets from
   its JSON: `FCM_PROJECT_ID` (`project_id`), `FCM_CLIENT_EMAIL` (`client_email`),
   `FCM_PRIVATE_KEY` (`private_key`). Then delete the JSON or keep it in a password manager.
   Until then `send-push` keeps sending to iOS only.
6. Apply the two Android migrations and deploy `send-push` (section 9).

No build so far had the four values, so nothing in this section has been seen working:
Firebase start-up, token registration, the permission prompt, delivery and notification taps
all wait for the device checklist in `docs/android-push-diagnostics.md` section 6.

## 9. Backend and content for 1.0.2

The Android build points at the same Supabase project as iOS. Steps 1 and 2 are shared with
the iOS 1.0.2 release; if that release is already live they are done.

1. The 1.0.2 migrations (`20261120000000_video_note_tracks.sql` to
   `20261121070000_crash_diagnostics_funnel.sql`) and the Edge Functions `publish-upload`,
   `moderation-media`, `grant-invite-rewards` and `send-push` are live. Without them the
   matching feature shows nothing or its error text: no take counts and `Couldn't load takes.`
   on sound pages, no daily card, no Learn to play, no replies, no invites.
2. The Edge Function secret `REVENUECAT_SECRET_KEY` is set (section 4).
3. Android only: apply `20261201000000_android_push_tokens.sql` (device tokens get a
   platform and Android tokens are accepted) and `20261201010000_app_diagnostics_android.sql`
   (crash reports accept `platform = 'android'`), then deploy `send-push` again. Either order
   is safe. Until then an Android token registration fails (the app ignores it and tries again
   at the next launch; the logcat tag `Push` gives PostgREST's error code, expected to be
   `PGRST202`) and Android crash reports are refused. The app keeps the refused reports, at most 50, and sends them again at each
   launch until the migration is applied (logcat tag `Diagnostics`). Still apply this step
   before the release reaches players: nothing is delivered until then.
4. The database tests have run on a real Supabase stack: `.github/workflows/database-tests.yml`
   runs on a push to an `android/**` branch that changes a migration, a database test,
   `supabase/config.toml` or the workflow itself (and on pull requests and `main`). On
   2026-12-06, for commit `aa244c3`, it applied every migration including the two Android
   ones to a fresh database and passed all 24 pgTAP files (618 tests). If a migration changes
   after that, check that the run for the commit you apply from is green; a failure there
   blocks the release. To run them yourself: `supabase db start`, then
   `supabase test db supabase/tests/database` (needs Docker).
5. Moderators: add their accounts to `moderation_internal.admins` (`docs/moderation.md`).
   Nobody sees the Moderation row in the Account menu until then.
6. Content: a daily sound must be scheduled or auto-picked for the card to show on Music home
   (`supabase/README.md`, "Daily sound"), and the seed posts give new players posts with notes
   to learn from.
7. Not sent by the backend on any platform today: "New take" pushes and daily-sound pushes.
   The `Take replies` switch in Account → Notifications has no effect until someone adds the
   triggers; that changes iOS too, so it is the owner's decision.

After every release build that is uploaded, keep
`android/app/build/outputs/mapping/release/mapping.txt` next to the `.aab`, named by version
and version code (`mapping-1.0.2-3.txt`). Without it Android crash reports from that build
cannot be read (`docs/android-push-diagnostics.md` section 4).

## 10. Order of work for 1.0.2

1. Backend: section 9, steps 1 to 5.
2. Firebase: section 8, steps 1 to 5.
3. Play Console products and RevenueCat: section 4, steps 1 and 2.
4. Upload key and Google sign-in: sections 1 and 5.
5. Put every property in `~/.gradle/gradle.properties`: the upload key (four), the RevenueCat
   key, the Google client id and the four Firebase values. Build `:app:bundleRelease`, keep
   its `mapping.txt`.
6. Upload to the internal testing track, add licence testers, install from Play.
7. `assetlinks.json` with the fingerprints Play shows after the first upload: section 6.
8. Go through the device checklists: `docs/android-1.0.2-parity.md` section 5.3 (all of
   1.0.2), section 4 step 6 of this file (store) and `docs/android-push-diagnostics.md`
   section 6 (push and crash reports), and section 13 of this file (AI songs). None of them
   has been run.
9. Play forms and the privacy page: section 2. Closed test: section 3.

## 11. Backend, remote config and store changes for 1.0.3

The backend is shared with iOS 1.0.3. If iOS 1.0.3 is live, steps 1 and 2 are done. Android
1.0.3 adds no migration and no Edge Function.

1. Migrations `20261122000000_remote_config`, `20261123010000_ai_instruments` and
   `20261123020000_post_instruments` are live. Without them the app still runs: remote config
   fetches fail and the defaults stay, feed rows have no instrument columns (no chips), uploads
   ignore the instrument fields, and My instruments stays on the device (the screen says the
   instruments are safe on this device).
2. The Edge Function `generate-instrument` is deployed and `publish-upload` is redeployed.
3. AI instrument secrets (Supabase Edge Function secrets): `ANTHROPIC_API_KEY` (required for
   the function to answer), `ANTHROPIC_INSTRUMENT_MODEL` (optional) and `REVENUECAT_SECRET_KEY`
   (so Pro and Plus buyers, Android ones included, get their limits; without it everyone gets
   the free limit). The Android products must be in the same RevenueCat project with the
   entitlements `pro` and `plus_features` (section 4).
4. Before turning AI instruments on for Android: run the real-model evals in
   `docs/ai-instruments.md` and play a few results on an Android phone.
5. Remote config rows. None are needed to ship: with no rows Android 1.0.3 behaves like 1.0.2
   plus instruments on posts and My instruments (no picker in release builds, no AI button,
   no update prompt). Write rows with
   `node scripts/remote-config.mjs set <key> <json-value> --platform android [--min 1.0.3] [--rollout N] --prod`
   and check them with `node scripts/remote-config.mjs preview --version 1.0.3 --platform android`.

   | Key | For Android |
   | --- | --- |
   | `update.minimum_version`, `update.recommended_version` | Always `--platform android`, and only after that version is live on Google Play. A row with platform `all` also prompts or blocks iOS. Android 1.0.2 and older never read remote config, so they cannot be prompted. |
   | `update.message` | Optional text for the banner and the blocking screen. |
   | `update.app_store_url` | No effect on Android: the Update buttons open the Play listing of the installed package (`com.handstrudel.app`). |
   | `instruments.surfaces_enabled` | `true --platform android` only after every starter surface was played with hands and touch on a phone. Debug builds always show the picker. |
   | `ai_instruments.enabled` | `true --platform android` only after steps 3 and 4 and the Data safety update below. |
   | `ai_instruments.daily_limit_free`, `_pro`, `_plus` | Use platform `all`. The SQL (`instrument_generation_limit`) reads only `all` and `ios` rows, so an `android` row has no effect. |
   | `feed.enabled`, `feed.page_size`, `store.pro_title`, `store.pro_features`, `store.pro_note`, `instruments.remote_enabled` | Optional. `feed.page_size` takes effect at the next launch. |

   Catalogue instruments: `node scripts/remote-config.mjs publish-instrument <file.json> [--platform android|all] --min 1.0.3 --prod`.
6. Play Console:
   * **Data safety**, before `ai_instruments.enabled` goes on: the words a player types into
     "Make an instrument" are sent to a third party (Anthropic) to design the instrument and
     are stored with the account; instruments a player saves to My instruments are stored with
     the account. Also check that Play's AI-generated content rules are met by the existing
     report and block flows on posts (generated instruments are labelled "Made with AI").
   * **Privacy policy**: add the same two points.
   * **Store listing** text and screenshots, if instruments are advertised; release notes.
   * Check that the Play listing's package is `com.handstrudel.app`: the Update buttons open the
     listing of the installed package (`market://details?id=…`, then the web listing).
7. Keep `mapping.txt` for the release as `mapping-1.0.3-4.txt` (section 9).

## 12. Order of work for 1.0.3

1. Everything in section 10 that is not done yet (1.0.3 is the first Play release if 1.0.2 was
   never uploaded; then upload 1.0.3 with `versionCode` 4 directly).
2. Backend: section 11, steps 1 and 2.
3. Build `:app:bundleRelease` with every property in `~/.gradle/gradle.properties`, keep its
   `mapping.txt`, upload to internal testing and install from Play.
4. Device checks: `docs/android-1.0.3-parity.md` section 5.3, in order (built-in wheels
   against a 1.0.2 build first). None of them has been run.
5. Remote config, only when wanted: the surfaces picker, the catalogue, then the update rows
   once a newer version is live on Play (section 11, step 5).
6. AI instruments, only when wanted: section 11, steps 3 and 4, the Data safety and privacy
   changes (step 6), then `node scripts/remote-config.mjs set ai_instruments.enabled true --platform android --prod`.

## 13. AI songs (1.0.2, `docs/ai-songs.md`)

The Android client follows contract v1 (`supabase/functions/_shared/ai-songs/contract-v1.json`).
With no backend answer, or an answer that says the feature is off, nothing about AI songs is
shown: no draft button, no Music home shortcut. The JVM tests cover the models, request shapes,
holder, tap order, create algorithm, polling, eligibility, style rule, copy, link and the WAV
arithmetic. None of the checks below has been run; they need a device and a backend with the
feature switched on (the fake provider is enough).

1. Hidden without a backend: a build with no Supabase config, and one whose `ai_song_status`
   answers `available: false, library: false`, shows no AI songs entry anywhere.
2. Source export on real devices: a take recorded with "Include microphone" off reaches
   "Starting…" with a WAV the server accepts. Try a 44.1 kHz and a 48 kHz device, a half-speed
   take, and a trimmed take near 6 s and near 60 s (MediaCodec decode to WAV runs only on a
   device).
3. Eligibility alerts: an old take (recorded before 1.0.2), a Learn take, a play-along take and
   a take with the microphone on each show their alert and never ask to sign in first.
4. First use: sign in from the button, agree on the consent page (links open in the browser),
   the HandStrudel+ page when the account has no Plus, then the create page.
5. Waiting: close the sheet while it is being made; the push opens AI songs on the Music tab,
   also from a cold start. With notifications off, the waiting text says where to find it.
6. Result: play both versions (other audio pauses), Save through the document picker,
   Share to another app (the share text is attached), report a version, delete the song.
7. Privacy: withdraw permission from the library footer; the next tap asks for consent again.
8. TalkBack: every control in the sheet, the job screen and the library is announced, the
   phase and error lines are read when they change, and the style chips read as selected.
9. Largest font and display size: the create page, the job screen and the Music home grid
   (four rows) scroll and nothing is cut off.
10. Not routed: a `handstrudel://ai-songs` link opened from a browser or another app (the
    manifest is unchanged in 1.0.2); only the push opens the library.
11. Holding the sheet while it works: during "Preparing audio…" and "Uploading…", a swipe down
    snaps the sheet back and Back acts as Cancel (the form returns, the sheet stays); during
    "Starting…" neither does anything; on the form and the job page Back closes the sheet. The
    editor behind never stops taking touches.
12. Result playback: start a version, press Home, and nothing keeps playing; a phone call pauses
    it and it resumes afterwards with the button still offering Pause; a version that cannot be
    played shows "Couldn't load this version" and offers Play again.
13. Save that fails (pick a cloud provider's folder while offline, or a full card): no empty
    file is left where you chose, and the toast says it couldn't save.
14. The library after a font-size or language change while it is closed does not open by
    itself; while it is open, it stays open.
