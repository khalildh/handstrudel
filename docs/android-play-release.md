# Android: Google Play release checklist (owner)

The code side of Play's technical requirements is done (target API 36, 16 KB pages,
`versionName` 1.0.2 / `versionCode` 3, `:app:bundleRelease` builds an `.aab`). Everything
below needs the owner's accounts and keys, so no agent does it. Never commit a keystore,
password or service-account JSON (`*.jks` and `*.keystore` are gitignored).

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
   `android/app/build/outputs/bundle/release/app-release.aab`. The RevenueCat key and the
   Google client id (sections 4 and 5) must be set as well, or the build stops (next part).
4. Play Console → create the app `com.handstrudel.app` → upload the first `.aab`. Accept
   **Play App Signing** (Google holds the app-signing key; yours is only the upload key).
5. Note both certificates' fingerprints (Play Console → Test and release → App integrity →
   App signing): the **app signing key** SHA-1/SHA-256 and the **upload key** SHA-1/SHA-256.
   The debug key's are `keytool -list -v -keystore ~/.android/debug.keystore -storepass android`.

### The release guard

A release built without its keys looks like any other build but cannot be shipped: it is
unsigned, its store sells nothing, or it has no Google sign-in. So every task that produces a
release APK or AAB (`:app:assembleRelease`, `:app:bundleRelease`, `:app:packageRelease`,
`:app:installRelease`, and `build`/`assemble`, which include them) checks three things before
anything is built (`android/app/build.gradle.kts`, the block `store (release config)`):

| Needed | Supplied by | Without it |
| --- | --- | --- |
| Upload keystore and its two passwords | `handstrudel.uploadStoreFile`, `handstrudel.uploadStorePassword`, `handstrudel.uploadKeyPassword` (env `HANDSTRUDEL_UPLOAD_STORE_FILE`, `HANDSTRUDEL_UPLOAD_STORE_PASSWORD`, `HANDSTRUDEL_UPLOAD_KEY_PASSWORD`) | the release is unsigned |
| RevenueCat key | `handstrudel.revenuecatApiKey` (env `REVENUECAT_ANDROID_API_KEY`) | the store says "Purchases unavailable" |
| Google client id | `handstrudel.googleWebClientId` | the Google sign-in button is hidden |

If one is missing the build fails at once with `This HandStrudel release build
(:app:bundleRelease) is missing:` followed by one line per missing item naming the property.
Values are never printed.

To build a release without them on purpose (to measure its size, to check R8, to sign it by
hand with `apksigner`), add `-Phandstrudel.allowIncompleteRelease=true`: the build prints one
`WARNING: incomplete HandStrudel release, missing …` line per item and continues.

Debug builds (`:app:assembleDebug`), unit tests (`:app:testDebugUnitTest`,
`:app:testReleaseUnitTest`), lint and CI are not affected and need no key. Which task names the
guard stops is pinned by `ReleaseGuardTest` (`android/app/src/test/java/com/handstrudel/store/`),
which reads the pattern from the build script: change the two together.

## 2. Play Console forms (App content)

* **Privacy policy:** `https://handstrudel.com/privacy`. It still talks about Apple only
  (Sign in with Apple, Apple in-app purchases, SharePlay); add Google sign-in, Google Play
  Billing and an Android note before publishing.
* **Data safety:** camera frames are processed on the device and never uploaded; microphone
  audio only goes into takes the user records; account data (email, Google account if used,
  profile name/photo); user content (videos, comments) the user chooses to post; purchase
  status through RevenueCat; app activity/diagnostics only if analytics is on. Data is
  encrypted in transit; users can delete their account (next item).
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
     id (the Supabase user id in capitals); nothing to set up here.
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
   opens the store and starts playing once Pro is bought.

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

Serve `https://handstrudel.com/.well-known/assetlinks.json` (in this repo:
`public/.well-known/assetlinks.json`, next to `apple-app-site-association`) as
`application/json`, no redirect:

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
