# Android: Google Play release checklist (owner)

The code side of Play's technical requirements is done (target API 36, 16 KB pages,
`versionName` 1.0.1 / `versionCode` 2, `:app:bundleRelease` builds an `.aab`). Everything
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
   Without these the release APK/AAB is built unsigned (`android/app/build.gradle.kts`).
3. Build: `cd android && ./gradlew --no-daemon :app:bundleRelease` →
   `android/app/build/outputs/bundle/release/app-release.aab`. Pass the RevenueCat key and
   Google client id (sections 4 and 5) as properties for the real release build.
4. Play Console → create the app `com.handstrudel.app` → upload the first `.aab`. Accept
   **Play App Signing** (Google holds the app-signing key; yours is only the upload key).
5. Note both certificates' fingerprints (Play Console → Test and release → App integrity →
   App signing): the **app signing key** SHA-1/SHA-256 and the **upload key** SHA-1/SHA-256.
   The debug key's are `keytool -list -v -keystore ~/.android/debug.keystore -storepass android`.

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

1. Play Console → Monetize: create `com.handstrudel.pro` (one-time product) and the
   subscription `com.handstrudel.plus` with base plans `monthly` and `yearly`, prices
   matching iOS. Optional: `com.handstrudel.kit.808`, `com.handstrudel.kit.electronic`.
2. RevenueCat → the **same project as iOS** → add an Android app `com.handstrudel.app`,
   upload a Play service-account JSON with financial access, import the products and attach
   them to the entitlements `pro`, `plus_features`, `kit_808`, `kit_electronic`; add the
   packages to the current offering.
3. Pass the public SDK key (`goog_…`) to the release build:
   `-Phandstrudel.revenuecatApiKey=goog_…` or env `REVENUECAT_ANDROID_API_KEY`. Without it
   the store shows iOS's "no products" state and nothing crashes.
4. Billing only works for builds installed from a Play track; add license testers.

## 5. Google sign-in (OAuth client IDs)

1. Google Cloud console (the project behind Supabase's Google provider): create a **Web**
   OAuth client; put its id and secret in Supabase → Auth → Providers → Google.
2. Create **Android** OAuth clients for package `com.handstrudel.app` with each SHA-1 from
   section 1: the Play **app signing** key (what users install), the **upload** key, and the
   debug key (for local builds).
3. Build with `-Phandstrudel.googleWebClientId=<web client id>.apps.googleusercontent.com`.
   Without it the Google button is hidden and email codes still work.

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
