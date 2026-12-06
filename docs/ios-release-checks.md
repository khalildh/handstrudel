# iOS release checks

The iOS CI job runs the unit target, seven signed-out Studio, Store and Feed
journeys, the three AI song journeys (with a fake), the two instrument-file
wheel journeys, and the remote config, AI instrument and post instrument UI
classes on a simulator (post instruments and the live remote config test skip
without their local fixtures). The shared `HandStrudel` scheme also includes the
full UI target. Some UI tests need local fixtures and deliberately skip
without them; read the `.xcresult` skip messages before calling a run complete.

## App Store Connect handoff

Before uploading, confirm that the version and build number are unused in
App Store Connect. The local candidate is **1.0.2 (43)**; check it against
the version train and TestFlight history. Use a Release archive from the
reviewed commit, not a Debug install.

- **Age rating:** The feed has user-generated content and social-media
  capabilities (public clips, comments, likes, sharing). Do not claim that
  social media is disabled for under-13 users through Apple's Declared Age
  Range API: the app does not implement that check. HandStrudel does not
  share real-world location or offer dating features. Review all answers,
  including the [November 16 descriptors](https://developer.apple.com/news/?id=yxkh08us),
  before submitting.
- **Privacy:** Check the App Store privacy answers against the archive's
  privacy manifests and the [live privacy policy](https://handstrudel.com/privacy).
  Public clips can include account-linked audio. The opt-in usage counter
  sends product interaction events for analytics without account or device
  IDs, not for tracking. Review the SDK disclosures too.
- **App Review access:** Supply working, dedicated reviewer access to all
  sign-in features. Confirm the reviewer can complete the email-code flow
  independently and can post, report, block, restore purchases, and delete
  their account. Include where each of those controls is found. Confirm the
  support inbox and report queue have an owner before submission.
- **Release notes (draft):** "Reply to any performance with your own take,
  and see every take on a sound on its new sound page. Play the daily sound
  to build a streak, learn a post's notes in Learn mode, and choose triads or
  7ths for wheel chords. Get notified when people play along, comment or
  reply, and invite friends to earn rewards."
- **Before the app:** deploy 1.0.2's migrations and Edge Functions
  (`send-push`, `grant-invite-rewards`, `moderation-media`), set their
  secrets (see `supabase/functions/.env.example`), then seed the official
  posts and daily-sound schedule (`scripts/seed-official/README.md`).

## 1.0.3 candidate

`release/1.0.3` is 1.0.2 plus the instrument work. Its candidate is
**1.0.3 (44)**, one build above 1.0.2 (43); confirm both numbers are unused
before uploading. Everything in the handoff above and the device checks
below still applies. This section lists what 1.0.3 adds.

- **What is in it:**
  - *Instrument files* (#107, #122). A playable surface is a small JSON file
    the app loads, checks and draws with its own code (`shared/instruments`).
    Format 1 is the Scale and Split wheels; format 2 adds radial, grid, keys,
    strips, pads, arc and orb surfaces. Fifteen instruments ship in the app.
    Release builds show the Instrument picker only when
    `instruments.surfaces_enabled` is on.
  - *Remote updates* (#114, `docs/remote-updates.md`). Config rows the app
    reads at launch: a feed kill switch and page size, the Pro card's copy,
    update banner and "Update required" screen, and a catalog of downloadable
    instruments. The defaults equal the build's own behaviour.
  - *Instruments on posts* (#121). A take posts with the instrument it was
    played on. Viewers can play it, save it to My instruments (kept on the
    device and in their account) or remix it, with credit and an "Allow
    remixes" switch. `.handstrudel-instrument` files open in the app.
  - *Make an instrument* (#117, `docs/ai-instruments.md`). A prompt becomes
    an instrument file through the `generate-instrument` function, with daily
    limits per plan. It writes wheel instruments only, and is behind
    `ai_instruments.enabled`, off by default.
  - *Web* (#115). The watch page plays a post's instrument in the browser,
    and `/play?v=<post>` opens the Web Studio with it. Format 1 only: a
    format 2 post falls back to the built-in wheel.
- **Release notes (draft):** "Every take now carries the instrument it was
  played on: tap it to play it yourself, save it to My instruments, or remix
  it and post your own. Try new instruments beyond the wheel: grids, keys,
  pads, arcs and floating orbs. Describe an instrument and HandStrudel makes
  it for you." Drop the second sentence if `instruments.surfaces_enabled`
  stays off at launch, and the third if `ai_instruments.enabled` does.
- **Before the app**, in this order:
  1. Finish the 1.0.2 backend steps above.
  2. Migrations: `supabase db push --dry-run`, then push
     `20261122000000_remote_config`, `20261123010000_ai_instruments` and
     `20261123020000_post_instruments`. The last one redefines
     `publish_screened_video` and `feed_videos` with 1.0.2's reply columns
     kept, so it must run after `20261121010000_video_replies`.
  3. Edge Functions: deploy `generate-instrument` (new) and redeploy
     `publish-upload` (it now stores the instrument fields next to
     `reply_to_id`).
  4. Secrets (`supabase/functions/.env.example`): `ANTHROPIC_API_KEY` for
     `generate-instrument`, optionally `ANTHROPIC_INSTRUMENT_MODEL`, and
     `REVENUECAT_SECRET_KEY` (shared with invite rewards) so Pro and
     HandStrudel+ get their higher daily limits. Without it everyone gets
     the free limit.
  5. Remote config rows (`node scripts/remote-config.mjs ... --prod`, keys
     in `shared/remote-config/keys.json`). None is needed to ship: with no
     rows the feed is on, the store shows the built-in copy, and both new
     flags are off. Add rows only to change that: `instruments.surfaces_enabled`,
     `ai_instruments.enabled`, `ai_instruments.daily_limit_free` / `_pro` /
     `_plus` (5 / 25 / 50), `store.pro_*`, `feed.*`, and after release
     `update.recommended_version` or `update.minimum_version`.
  6. Instrument catalog: the fifteen library files are bundled, so nothing
     has to be uploaded. To add one later:
     `node scripts/remote-config.mjs publish-instrument <file.json> --min 1.0.3 --prod`.
  7. Website: deploy the Pages build after step 2. The watch page reads
     `videos.instrument_spec`, which that migration adds.
- **Before turning the flags on:** run the real-model evals
  (`ANTHROPIC_API_KEY=... npm run evals:instruments`) and one generation
  against the deployed function before `ai_instruments.enabled`. So far
  the generator has only run against a mocked model. Play every format 2
  surface with hands on a device before `instruments.surfaces_enabled`.
- **Privacy and review:** prompts for "Make an instrument" go to Anthropic
  after a one-time consent card, and generated instruments are labelled
  "Made with AI". Update the App Store privacy answers for that before the
  flag goes on. Downloaded and posted instruments are data the shipped code
  renders, never code (Guideline 2.5.2, reasoning in
  `docs/remote-updates.md`).
- **On representative iPhones**, in addition to the list below:
  - Play each instrument surface by touch and by hand, with a sampled
    instrument and a Web synth, and listen: the UI tests only check which
    notes start.
  - Post a take on a wheel instrument, then from a second account play,
    save and remix it. Post a remix as a reply and check the post shows
    both the reply link and the instrument chip. Sign in on another phone
    and check My instruments arrives.
  - Open a `.handstrudel-instrument` file from Files and from AirDrop.
  - With staging rows, check the update banner and the "Update required"
    screen, and that their button opens the App Store (the Simulator
    cannot). Change the Pro card's copy and turn the feed off and on.

## On representative iPhones

Use the candidate build, a staging account for writes, and a clean install
as well as an upgrade with old drafts and presets.

- **First note:** Try both touch and air play. Deny camera access first, play
  a note and hold a chord by touch, then restore permissions. In air play,
  move between wedges, briefly occlude a pinching hand, and verify a visible
  unpinch still releases immediately.
- **Recording:** Make a normal and a half-speed performance. Stop early,
  trim, export, and play the exported clips in Photos with the sound on.
  Reopen an unshared private draft after relaunch. Check that a cancelled
  export or post does not delete it.
- **SharePlay:** Join a FaceTime call from two phones. On both ends, hold
  single notes and a four-note chord for at least three seconds and release
  deliberately. Repeat and overlap accents, test both a sampled instrument
  and a Web synth, and rejoin while the other player holds a note. Neither
  phone should hear a truncated chord or a note stuck after leaving.
- **Discovery:** Open a creator, watch and seek a clip, then play a public
  free-instrument preset. Follow, bookmark, reply, and tap a notification
  with staging accounts. Verify a shared link in Safari and from Messages,
  both with and without the app installed.
- **Commerce:** In the StoreKit sandbox, verify new purchase, restore,
  cancellation, and the separate lifetime vs managed subscription states.
  Leave App Store review prompts and production purchases out of smoke tests.
- **AI songs (1.0.2, `docs/ai-songs.md`):** On a real device with the
  feature off on the server, confirm there is no trace of it: no "AI songs"
  shortcut on the Music tab and no "Make an AI song" button in a draft. Then
  run the rehearsal with the fake provider on staging (never production):
  a take recorded with "Include microphone" off, consent, the HandStrudel+
  page with a non-member account, create, the waiting screen, the result
  labelled "AI-generated · Test song (not made by Suno)", play both
  versions, Save to Files and Share, report a version, delete, and withdraw
  permission from Privacy. Check that takes recorded with the microphone on,
  in a jam, in Learn mode or as a play-along are refused with their alerts.
  Tap both pushes ("ready" and "didn't work"); each opens the AI songs list.
  Do one pass over every AI song screen with VoiceOver and one at the
  largest Dynamic Type size; nothing may be cut off or unreachable.

Record the build, iOS versions, devices, pass/fail and unresolved evidence.
A simulator test run or an unsigned device build does not replace these
device checks or an App Store submission review.

## RevenueCat test isolation

Debug builds, simulators (including Release simulators), development/ad-hoc
device installs, XCTest hosts, UI automation, previews, CI and demo scripts
do not initialize RevenueCat.
Store screens remain usable, but live products, purchases and restore are
unavailable in those builds. Tests with injected CustomerInfo still exercise
entitlements and restore outcomes without a network connection.

Device-test signing is detected from `embedded.mobileprovision`, including
Release installs. `HANDSTRUDEL_DISABLE_REVENUECAT=1` is an additional explicit
opt-out for test launchers. There is no test-launch override to enable the
live project.

App Store and TestFlight Release builds keep real commerce enabled. A sandbox
receipt alone is not a safe reason to disable it: App Review also uses sandbox
purchases. For isolated end-to-end commerce QA, use a separate RevenueCat
project and a separately configured QA build, not another app/key in the live
project. RevenueCat's sandbox transaction switch does not identify every
test-created customer who never purchased.

Historical customer totals are not first-time App Store downloads. Exclude
known simulator/fixture records in a local audit, retain the original export,
and label remaining records as candidates rather than verified unique people.
Do not delete or merge customer records merely to clean up an analytics chart.
