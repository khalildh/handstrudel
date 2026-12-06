# HandStrudel Android 1.0.2 parity spec

Written 2026-12-03 from a local, unpushed merge of `origin/claude/android-parity-1.0.1` and
`origin/release/1.0.2` (the same content as the run's base branch `android/1.0.2`).

Paths: `iOS/` means `ios/HandStrudel/HandStrudel/`. `AND/` means
`android/app/src/main/java/com/handstrudel/`. `AT/` means `android/app/src/test/java/com/handstrudel/`.
Line numbers are for the merged tree; in `AND/` files they are from before the seams commits and can be off by a
few lines.

Revised by the Seams agent when it landed the shared stubs on `android/1.0.2`: section 3 now describes the code
as built (what changed from the first draft is listed in 3.5), and the briefs in section 2 name the files that
replaced the marked blocks. Where sections 2 and 3 disagree, section 3 wins.

Section 6 is the status after the five workstreams were merged (2026-12-06): what is done, what is partial, and
what nobody has seen run.

## 0. Rules for every implementer

- Work on `android/1.0.2-<key>` (store, stage, discovery, growth, platform). Never push to `main`,
  `release/*` or `claude/android-parity-1.0.1`. Never force-push. No pull requests, comments, reviews or merges.
- GitHub: `gh api` REST only.
- No secrets in code, logs or commits. No writes to production Supabase (`eygrtqbtbhktptphqdnn`). No accounts on
  real services. No RevenueCat, Google sign-in or Firebase keys exist here: every feature must do nothing, quietly,
  when its key is missing.
- Port from the Swift and the SQL named in each section. Copy text, limits, event names and RPC names exactly.
  Where this spec and the Swift disagree, the Swift wins; say so in your final report.
- Android keeps iOS accessibility identifiers as Compose `testTag`s (existing convention). Every id listed below
  must exist with the same name.
- User-facing strings are Kotlin literals next to the UI that shows them (the app has no `strings.xml`). Do not
  create a shared strings file.
- Only **platform** edits `supabase/`. Everyone else reads it.
- Out of scope: the 1.0.3 instrument work (#107, #114, #115, #117, #121, #122). `ChordVoicing` here is #108's.
- No emulator or device is available. Unit tests and `./gradlew :app:assembleDebug :app:testDebugUnitTest` are the
  bar; say plainly in your report what you could not check without a device (section 5 lists it).
- A file you do not own: do not edit it. Use the seam (section 3). If a seam is missing, leave
  `// TODO(<owner>): …` at your call site and report it.
- Commit messages end with exactly:
  ```
  Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01CLxaJ325xngQgKaJu54e4z
  ```

## 1. Feature specs

### 1.1 #104 Learn to play (notes saved with a post)

**What the user sees**

1. While a take is recorded, the app also records which notes were played (no UI).
2. In the post composer, with "Share playable preset" on and notes captured, the caption under the toggle reads
   `<presetDetails> · Learn to play`. With the toggle off it reads
   `Your instrument settings and notes won't be shared.` (1.0.1 text was "Your instrument settings won't be shared.").
3. A post that shared notes shows a **Learn to play** button wherever the post's sound actions are shown: the post
   detail (`learn-clip-notes`), the sound page (`learn-clip-notes`), and the saved/challenge list's source-sound
   actions (`challenge-learn-notes`).
4. Tapping it closes the sheet, opens the post's sound in the Music tab (same path as "Play this sound", including
   the unlock screen for a Pro sound), and once the session is running switches to Learn mode with the post's
   notes as the song. The lesson title is `@<username>'s part`, or `This performance` when the post has no username.
5. Errors (alert titled `HandStrudel`): `This performance doesn't have notes to learn.` (no valid track),
   `Couldn't turn this performance into a lesson.` (no playable notes after conversion). If a session is already
   running: `Close your current session, then open this sound again.` and the lesson is dropped.

**Model and limits** (`iOS/Models/NoteTrack.swift:1-192`, port to `AND/models/NoteTrack.kt`)

- `NoteCaptureRole { melody, chord, ignored }`.
- `NoteTrack { v: Int = 1, notes: [Note] }`, `Note { t: Double (start s), d: Double (duration s), m: Int (MIDI), c: Bool? (true = chord tone, omitted otherwise) }`.
  JSON keys are exactly `v`, `notes`, `t`, `d`, `m`, `c`.
- `maxNotes = 600`. `isValid`: `v == 1`, 1…600 notes, every `t` finite and 0…60, `d` finite, > 0 and ≤ 60, `m` 0…127.
- `posted(from:trimStart:trimEnd:outputScale:)`: keep notes that overlap the trim, shift to the trim start, multiply
  times by the output scale (half-speed takes), round to milliseconds, `d ≥ 0.01`, sort by `(t, m)`, keep the first
  600, return nil if the result is not valid.
- `learnSong(title:key:scale:bpm:scaleNotes:)`: tempo = `bpm` if 20…400 else 100. Use melody notes; if there are
  none, use chord roots (chord tones starting within 30 ms are one chord, lowest note is the root).
  `lane(for:in:)` folds the pitch by octaves into `[lowest lane − 6, highest lane + 6]` then picks the nearest lane.
  Drop a re-strike of the same lane when `start − last.startBeat < 0.125` beats. `durationBeats ≥ 0.25`.
  Result: emoji `"\u{1F3AC}"`, category imported, suggested key/scale from the setup. Returns nil with no notes.
- `PerformanceNoteCapture`: `start()`, `stop() -> NoteTrack?`, `noteOn(voice,midi,role)`, `slide(voice,midi)`,
  `noteOff(voice)`, `oneShot(midi,duration,role)`. Cap `maxNotes * 2` raw notes. Minimum duration 0.05 s. A one-shot's
  duration is clamped to 0.05…60, or 0.3 when not finite. `role(forVoice:)`: `.chord` when the voice id starts with
  `pad`. iOS ignores voices starting `jam-` and `studio-preview`; Android has no jam, but preview voices
  (`previewStart`/`previewNoteOn`, instrument preview on Music home) and loop playback must be ignored.
- Engine wiring (`iOS/Engine/SoundFontEngine.swift`, `StrudelBridge.swift`, `ChordMelodyModeController.swift`
  diff in release/1.0.2): every sounding path reports to the capture: sustained `noteOn`/`noteSlide`/`noteOff`,
  one-shots (`playNote`, SoundFont `oneShot`). Chord accents and auto-strum report with role chord. Saved-loop
  playback and previews report nothing.
- Recording (`iOS/App/ContentView.swift`, recording start/stop): start of recording calls `noteCapture.start()`;
  stop stores the result on the draft as `capturedNotes` (nil if empty); cancel/discard calls `stop()` and drops it.
  `RecordingDraft.postedNoteTrack` = `capturedNotes.posted(trimStart, trimEnd, outputScale)`.
  `RecordingDrafts.complete` must write the metadata again when notes exist.
- Composer (`iOS/Social/PostComposerView.swift:14-22, 89-96, 179-196`): `PostSharingOptions.sharedNotes(track, setup)`
  returns the track only when the preset is shared and the track is valid. Notes never travel without the preset.

**Backend** (read only)

- `supabase/migrations/20261120000000_video_note_tracks.sql`: `videos.note_track jsonb`, check: object, `v = 1`,
  1–600 notes, ≤ 32768 bytes. Server-side validation in `supabase/functions/_shared/note-track.ts`.
- Upload: `publish-upload` `submit` `fields.note_track` (`supabase/functions/publish-upload/index.ts:27-39`). The
  server stores it only when `sound_setup` is present. Android `VideoPostFields` gains `note_track`.
- Read: `feed_videos.has_note_track` (bool, added in `20261121010000_video_replies.sql`), also on `sound_takes`.
  The track itself: `GET rest/v1/videos?select=note_track&id=eq.<uuid>&limit=1`, used only when the viewer taps
  Learn to play; treat an invalid track as missing (`iOS/Social/FeedService.swift:118-124`).
- `Video.hasNoteTrack`: from `has_note_track`; when that key is absent and the row has a `note_track` key (rows read
  straight from `videos`), it is `note_track != null` (`iOS/Social/SocialModels.swift:139-151`).
- `LearnToPlayRequest(video)` exists only when `hasNoteTrack == true` and the post has a valid sound setup
  (`iOS/Social/SocialModels.swift:462-477`).

**Lesson start** (`iOS/App/ContentView.swift:630-651`): fetch the track; lanes =
`scaleNotes(key, scale, baseOctave = engine.gridBaseOctave, octaveRange = engine.gridOctaveRange)` using the
post's key and scale; build the song; `switchMode(learn)`; `loadLearnSong(song)`. Cancel the load if the session ends.

**Entitlement**: none of its own. The sound follows 1.2.
**Analytics**: none of its own. "Learn to play" on a locked sound produces `locked_sound_tapped` through 1.2.

### 1.2 #105 Locked feed sounds become Pro unlocks

**What the user sees**

1. A post whose sound needs something the viewer has not unlocked shows a **Pro sound** label with a lock icon
   (`pro-sound-badge`) on the post detail's sound card and on the sound page.
2. Its play button reads **Unlock & play** instead of **Play this sound** (list rows: **Unlock & play this sound**
   / **Play this sound**, with the caption `This sound uses Pro.`).
3. Tapping it no longer shows "requires a sound pack you don't own". After a 350 ms pause (so the sheet that
   started it can close) the store opens with headline `Unlock <instrument name>` (or `Unlock this sound`) and detail
   `<presetDetails>. This sound uses Pro: unlock every instrument, scale, and chord progression.`
4. When that screen closes: if the sound is now unlocked the app goes straight into it (and into the waiting
   lesson or reply). If not, the waiting lesson or reply is dropped and nothing else happens.
5. Unchanged: an invalid setup still shows `This setup is unavailable or requires a sound pack you don't own.`
   Play Along still falls back to the current sound without asking.

**Rules** (`iOS/App/ContentView.swift:573-662, 2760-2768`; `iOS/Engine/PersistenceManager.swift` `isLocked`)

- `SoundSetup.isLocked(unlocked) = isValid && !requiredPacks.allSatisfy(unlocked)`.
- `startSession(setup, useCurrentSoundAsFallback)`: if `setup != null && !fallback && isLocked` → `offerUnlock`, return.
- `offerUnlock`: record `locked_sound_tapped`; remember the offer; after 350 ms, if it is still the current offer
  and no session is running, show the paywall. The paywall auto-closes when Pro becomes unlocked (1.5).
- On close (`resumeUnlockedSound`): still locked → drop pending lesson/reply. Unlocked → record
  `locked_sound_unlocked`, then `trySharedSound(setup)`.
- `trySharedSound` keeps a pending lesson/reply while an unlock offer is outstanding; otherwise it drops them when
  the session did not start.

**Analytics**: `locked_sound_tapped`, `locked_sound_unlocked`, no detail, through `record_app_usage_event`, only when
Usage Analytics is on. There is **no** `locked_sound_events` table (audit correction):
`supabase/migrations/20261120010000_locked_sound_events.sql` only adds the two event names.

### 1.3 #106 Scale-mode note touches use the octave band

**What the user sees** (touch input, Scale mode only)

1. The notes half of the Scale wheel always draws its inner/outer octave bands, not only while a chord is held.
2. Touching a note wedge in the outer part of the band plays that note an octave up or down, the same geometry
   the chords half already uses. Only the touched band lights up.
3. Split, Radial and Zones are unchanged: a note touch plays the base note.
4. Screen reader: in Scale mode each note wedge has the actions `Play an octave lower` and `Play an octave higher`.

**Rules** (`iOS/Views/SplitTouchOverlay.swift:20-47, 73-94, 160-250`; `iOS/Views/SplitChordMelodyOverlayView.swift`
`scaleLayout`, `touchedMelodyNotes`; `iOS/App/ContentView.swift` `splitTouchEnter`)

- A note touch is `MelodySubzone(lane, octave = 0)`. `melodyOctaveBand` is true only for the Scale wheel. With it on,
  `octave = splitOctaveShift(side = melodySide, angle, radius, wedgeIndex, count = melodyCount)` (−1, 0, +1).
- Played pitch in Scale mode: `lanes[lane] + octave * 12`. Other layouts ignore `octave`.
- Overlay: `active(octave)` for a note wedge = the tracked hand is on that lane with that shift, or a touch is in
  that band.
- Android already has the hand-tracking half (Rust `current_melody_octave_shift`,
  `core/handstrudel-core/src/chord_melody_mode.rs:778-793`). The gap is touch:
  `AND/ui/studio/common/WheelGeometry.kt:74-92` (`splitZoneForPoint` returns `Zone.Melody(lane)` with no octave),
  `AND/engine/HandStrudelEngine.kt:961-981` (`wheelTouchEnterMelody` has no octave),
  `AND/engine/StudioEngineModels.kt` (`touchedMelodyLanes: Set<Int>`), and the drawing in
  `AND/ui/studio/overlays/ScaleWheelOverlay.kt` (`drawScaleMelodyHalf`).

**Tests on iOS to mirror**: `WheelTouchOctaveTests` (note bands up/base/down, chord bands, rest hole, layouts
without a band, swapped hands).

### 1.4 #108 Chord voicing: triads or 7ths

**What the user sees**

1. Music settings → Sound has a new row **Chord voicing** (icon: piano keys) directly under the **Chords** row, with
   a menu of `Triads` and `7ths`. Ids: `chord-voicing-picker`, `chord-voicing-triad`, `chord-voicing-seventh`. It is
   shown in the same modes as the Chords row (the chord+melody family).
2. Default: Scale wheel = 7ths, every other chord wheel (Split, Radial, Chord+Melody zones, SoundFont) = triads.
   That is exactly today's sound.
3. Choosing 7ths adds the 7th to: hand-tracked pads, accents and auto-strum; touch chords; wedge names (suffix `⁷`);
   the grid overlay's current chord name; Scale mode's chord-tone highlight; and the melody arc on
   Split/Radial/Zones/SoundFont, which becomes the chord's tones across 3 octaves: 9 lanes with triads, up to 12
   with 7ths (deduplicated and sorted, because on six-note scales the 7th lands on the next root).
4. The choice is per mode and survives relaunch.
5. Presets and shared sounds: the preset detail line gains ` · Triads` or ` · 7ths` only when the setup carries a
   voicing. Opening a shared sound applies its voicing (or clears the override when it has none).

**Rules** (`iOS/Models/MusicTheory.swift:274-294`; `iOS/Engine/EngineController.swift:237-240, 1421-1462`;
`iOS/Engine/PersistenceManager.swift:151-163, 385`; `iOS/App/ControlSheetView.swift:735-752`;
`iOS/Engine/ChordMelodyModeManager.swift:666-690`)

- `enum ChordVoicing: String { triad, seventh }`; `defaultFor(scaleWheel)`; `displayName` `Triads`/`7ths`;
  `chordNameSuffix` `⁷`/empty; `notes(key, scale, degree)` = `chordNotes` / `chordNotesWithSeventh`.
- `chordVoicingOverrides: [SoundSetup.Mode: ChordVoicing]`, persisted under key `chordVoicingOverrides` as a map of
  mode raw value → voicing raw value. `setChordVoicing(v, mode)`: choosing the mode default removes the entry.
  `chordVoicing` for the current mode falls back to triad when the mode has no `SoundSetup.Mode`.
- `wheelChordTones(degree)`, `wheelMelodyLanes(degree)` = distinct sorted `tones + 12*octave` for octave 0…2,
  `wheelChordName(degree)` = `chordDisplayName + suffix`.
- `SoundSetup.chordVoicing: ChordVoicing?` (JSON key `chordVoicing`, values `"triad"`/`"seventh"`). Written **only**
  when an override exists for the setup's mode; omitted otherwise, so default payloads stay byte-identical.
  `applySoundSetup` calls `setChordVoicing(setup.chordVoicing, mode)`.
- The hand-tracked melody wedge count is no longer fixed at 9. On Android that count lives in Rust:
  `core/handstrudel-core/src/chord_melody_mode.rs:756, 764, 771-772` use a literal 9 for Grid, Radial and Split.
  iOS now uses `max(1, lastMelodyTargetCount)` for all three (Grid previously used `max(chordMidi.count, 9)`).
- Android call sites that hard-code the voicing or the count: `AND/engine/modes/ChordMelodyModeController.kt:113-135,
  164` (`buildToneTables`, `melodyLaneCount … else 9`), `AND/engine/modes/SoundFontModeController.kt`,
  `AND/engine/HandStrudelEngine.kt:724, 801, 821, 948-949, 969-970`, `AND/ui/studio/common/StudioMusic.kt:83-101`,
  `AND/ui/studio/overlays/RadialWheelOverlay.kt:69, 209, 238`, `AND/ui/studio/overlays/ChordMelodyZonesOverlay.kt:65, 262`,
  `AND/ui/studio/overlays/ScaleWheelOverlay.kt:74-82`.

**Why it matters to other features**: the server's sound identity hash includes `setup->'chordVoicing'`
(`supabase/migrations/20261121020000_sound_pages.sql:16-30`). 1.0.1 Android drops the unknown key when it re-encodes a
setup, so a "Play this sound" take of a 7ths post would start a different sound. #108 must land for sound pages
(1.6) and the daily sound (1.8) to group Android takes correctly.

**Entitlement**: none. **Analytics**: none.

### 1.5 #109 Store: Pro (one-time) and HandStrudel+ (subscription)

1.0.1 Android has a store with pack rows and a paywall keyed by pack. 1.0.2 has one store screen with two cards.

**Entitlement rules** (`iOS/Models/StoreManager.swift`, whole file; these replace the 1.0.1 rules in
`AND/store/StoreManager.kt`, `Entitlements.kt`, `ProductIds.kt`, `PackInfo.kt`)

- Products on sale: Pro (`com.handstrudel.pro`, one-time) and HandStrudel+ monthly and yearly. On Play the
  subscription is one product `com.handstrudel.plus` with base plans `monthly` and `yearly`
  (`ProductIds.PLUS_MONTHLY = "com.handstrudel.plus:monthly"`, `PLUS_YEARLY`). `playFetchIds` becomes
  `[PRO, PLUS_SUBSCRIPTION]`; the kits are no longer sold.
- `Offer { pro, plus }`. `plusOnlyPackIds = ["filter_pack", "visual_pack", "theme_pack"]`.
  `offer(packId)`: those three → plus; **everything else, including unknown ids, → pro**
  (1.0.1 Android sends unknown ids to `plus_features` and maps `scale_pack` to plus: both change).
- `isUnlocked(packId)`: null → true. Plus offer → `hasPlusFeatures`. Pro offer → `hasProAccess`, or the legacy
  entitlement for that pack is active (`studio_pack`, `party_pack`, `kit_808`, `kit_electronic`).
- `hasProAccess` = entitlement `pro` active **or** `hasPlusFeatures`.
- `hasPlusFeatures` = entitlement `plus_features` active **or** `hasSubscription`.
- `hasSubscription` = an active subscription is HandStrudel+ (`ProductIds.isPlusSubscription`, which already
  accepts the Play and the iOS ids).
- `ownsPro` = the purchased product ids contain `com.handstrudel.pro` (a Plus member who never bought Pro is false).
- `isUnlocked(theme)`: not premium → true; its pack unlocked → true; else `streakThemeLoan.isActive(themeId)`
  (the 7-day streak reward, 1.8).
- Debug overrides (`StoreDebugOverrides`) keep working. The RevenueCat app user id stays the uppercase Supabase UUID
  (`StoreManager.appUserId`): invite rewards (1.9) grant promotional `plus_features` and `pro` to that id.
- Errors, verbatim: `Product unavailable: <id>`, `Purchases are unavailable in this test build.`
- Restore outcomes and messages are unchanged from 1.0.1 (`AND/store/RestoreOutcome.kt`).

**Store screen** (`iOS/Views/StoreView.swift:1-495`). Parameters: `highlight: Offer?`, `headline`, `detail`,
`unlocks: String?` (a pack/product id: the screen closes itself as soon as that becomes unlocked).

- Default headline `Play every sound`, detail `Own all the music once with Pro, or get it all with HandStrudel+.`
- Store not configured or no products: card `Purchases unavailable` / `This test build does not connect to the live store.`
- Card order: Plus first when `highlight == plus`, or when there is no highlight and the user is subscribed.
  Otherwise Pro first.
- **Pro card**: title `Pro`, tag `ONE-TIME`. Features: `128 instruments`, `Every scale, from modes to exotic`,
  `Every chord progression`, `Every preset and drum pack`.
  States: owns Pro → `You own Pro` (`store-pro-owned`); has Pro access through Plus but does not own it →
  `Included with HandStrudel+` plus a secondary button `Own it forever · <price>`; otherwise the main button
  `Unlock Pro · <price>` (`store-buy-pro`).
- **Plus card**: title `HandStrudel+`, tag `EVERYTHING IN PRO, AND MORE`. Features: `Everything in Pro`,
  `Premium camera filters`, `Premium hand themes`, `New sounds first`.
  Member → `You're a member` and `Manage subscription`. A Pro owner who is not a member sees the note
  `You already own Pro. HandStrudel+ adds the looks and gets new sounds to you first.`
  Plan tiles `Yearly` and `Monthly` (Yearly selected by default). Each shows the price with a period suffix
  (`/yr`, `/mo`, `/wk`, `/day`). Yearly also shows the per-month price `<x>/mo` and `Save N%`
  (N = floor of the saving against 12 × monthly; shown only when N ≥ 5). Monthly shows `Billed monthly`.
  A missing price shows `—`.
  Button (`store-subscribe`): `Subscribe · <price>/<period>`, or with a free trial
  `Try N week free` / `Try N weeks free` (also day(s), month(s), year(s)) followed by ` · <price>/<period>`.
  Under it: `Renews automatically until you cancel. Cancel anytime in Settings at least a day before it renews.`
- Footer: `Restore Purchases` (while running: `Restoring Purchases…`), `Terms of Use`, `Privacy Policy`
  (`https://handstrudel.com/privacy`), and `Payment is charged to your Apple Account. Packs you bought before stay unlocked.`
- Purchase failure alert title: `Purchase didn't go through`.
- **Android wording changes (the only ones allowed)**: "Cancel anytime in Settings" → `Cancel anytime in Google Play
  at least a day before it renews.`; "your Apple Account" → `Payment is charged to your Google Play account. Packs
  you bought before stay unlocked.`; `Manage subscription` opens
  `https://play.google.com/store/account/subscriptions?sku=com.handstrudel.plus&package=com.handstrudel.app`;
  `Terms of Use` keeps the URL the 1.0.1 Android store already uses.

**Paywall entry points** (`iOS/Views/PaywallOverlay.swift:1-24`)

- `proPaywall(title = "Unlock every sound", detail = "Every instrument, scale, and chord progression is yours with Pro.")`:
  store with `highlight = pro`, `unlocks = com.handstrudel.pro`.
- `upgradeSheet(packId)`: plus offer → headline `Make it look like you`, detail
  `Premium camera filters and hand themes come with HandStrudel+, along with everything in Pro.`, highlight plus.
  Pro offer → `Unlock every sound` / `This is part of Pro: every instrument, scale, progression, preset and drum pack.`,
  highlight pro. Every locked row in the control sheet opens this (replaces the 1.0.1 pack paywall). The Instrument,
  Scale and Chord Progression pickers open `proPaywall` instead, also when they are opened from the control sheet
  (`iOS/Views/StartOverlayView.swift:800, 886, 1001`). Corrected at integration: this line used to say Music home
  opens `upgradeSheet`.
- Locked camera filters and hand themes show the badge `PLUS` (was `PRO`). Hand theme tiles: id `hand-theme-<id>`,
  accessibility state `Locked` / `Unlocked`, lock decided by `isUnlocked(theme)`.

**Analytics** (only when Usage Analytics is on): `store_viewed` when the store screen appears; `purchase_started`
before a purchase and `purchase_completed` when it finished and was not cancelled, both with detail `pro`,
`plus_monthly` or `plus_yearly`; `restore_tapped` when Restore is tapped. Android product ids map as:
`com.handstrudel.pro` → `pro`, `com.handstrudel.plus:monthly` (and `com.handstrudel.plus.monthly`) → `plus_monthly`,
`com.handstrudel.plus:yearly` (and `.plus.yearly`) → `plus_yearly`; anything else sends nothing.

**Backend**: none in Supabase. RevenueCat entitlements `pro`, `plus_features` and the legacy four.

### 1.6 #110 Sound pages

**What the user sees** (`iOS/Social/SoundPageView.swift:1-469`; feed changes in `iOS/Social/FeedView.swift`)

1. Every feed post with a sound shows a sound row: `<title>` or `<title> · <key and scale> · <N takes>` joined by
   ` · `, with the take count only when it is more than 1. Accessibility label `Sound: <text>`, hint
   `Opens the sound page`, id `feed-sound-options`. Tapping it opens the sound page (this replaces the 1.0.1
   "Sound options" sheet, `AND/ui/social/feed/FeedSoundSheet.kt`).
2. On the post detail, the sound card's name is a button: label `Sound: <title>`, hint `Opens the sound page`,
   id `clip-sound-page`.
3. Sound page: title bar `Sound`, `Done`. Share button (`sound-page-share`, label `Share sound`) shares the
   reference post's watch URL with the title as subject and the message `Play this sound on HandStrudel`.
4. Header: title (`sound-page-title`), preset details, then `Original sound by @<user>` (hint
   `Plays the original post`, id `sound-page-original`) or `The original post isn't available`; the take count
   `1 take` / `<compact N> takes` (`sound-page-take-count`); the Pro sound badge when locked.
5. Actions: `Play this sound` or `Unlock & play` (`play-clip-preset`; hints `Opens this setup in the Music tab` /
   `Unlock Pro, then open this setup in the Music tab`); `Reply with a take` (`reply-with-take`, hint
   `Opens this sound and posts your next take as a reply`); `Learn to play` (`learn-clip-notes`, hint
   `Teaches the notes from this performance in Learn mode`) when the reference post has notes; `Play along`
   (`play-along`, hint `Uses this clip as a backing track`) when the reference post allows it;
   `Save preset privately` / `Preset saved` (`save-clip-preset`; saved name `<title> by @<username>`, first 40 chars).
6. `Sort takes` segmented control (`sound-take-order`): `Top`, `Recent`.
7. Grid of takes: 3 columns (2 at large font scales). Each tile: thumbnail, an `Original` chip on the original
   post, compact like count, `@user`. Accessibility: `Original by @user` or `Take by @user`, then `1 like` / `N likes`.
   Tapping a tile opens that post with the grid as its playlist.
8. Empty: `No takes to show yet.` Failure: `Couldn't load takes.` with `Try again`. Pages of 24, loading more at
   the end; a page that arrives after the sort order changed is dropped (generation counter).
9. The reference post (whose setup the buttons use) is the original if the viewer can see it, else the opened post.

**Backend** (`supabase/migrations/20261121020000_sound_pages.sql`, read only)

- `videos.sound_id uuid` assigned by trigger at insert: a play-along inherits its source's sound; otherwise the
  first post with the same `sound_identity_hash(sound_setup)` (mode, voice, key, scale, progression, custom degrees,
  chordVoicing); otherwise the post itself. Clients never write it.
- View `sound_takes` (`security_invoker`, anon + authenticated select): the `feed_videos` columns
  `id, user_id, video_key, thumb_key, caption, instrument, mode, duration_s, width, height, like_count, hidden,
  created_at, username, display_name, avatar_key, liked_by_me, sound_setup, comments_enabled, comment_count,
  backing_enabled, source_video_id, source_username, view_count, has_note_track` plus `sound_id`, `is_original`.
  Note: it does **not** expose `reply_to_id`, `reply_to_username` or `reply_count`.
- RPC `sound_summary(target_video uuid)` → rows `{sound_id, take_count, original_video_id}` (no row when the post is
  not visible; `original_video_id` null when the original is not visible).
- RPC `sound_take_counts(target_videos uuid[])` → `{video_id, sound_id, take_count}`, at most 50 ids per call.
- Takes query: `sound_takes?sound_id=eq.<id>`, limit 24. Top: order `like_count.desc,id.desc`, cursor
  `or=(like_count.lt.N,and(like_count.eq.N,id.lt.<id>))`. Recent: order `created_at.desc,id.desc`, cursor
  `or=(created_at.lt.TS,and(created_at.eq.TS,id.lt.<id>))` with the raw server timestamp.
- Feed take counts are batched: collect ids for 80 ms, call in batches of 50, cache for the session (`SoundTakeCounts`).

**Analytics**: `sound_page_opened` when the page appears; `play_this_sound_tapped` on its play button and on the
post detail's and the list's play buttons.

### 1.7 #111 Push notifications (FCM on Android)

**What the user sees** (`iOS/Social/PushNotifications.swift:1-296`)

1. The system notification prompt is asked once, 800 ms after the first of: the user's first submitted post, or
   following someone. Only when signed in and never asked before (flag `pushPermissionAsked`). On Android 12 and
   lower there is no prompt; notifications are simply on.
2. Account → menu → **Notifications** (bell icon) opens a sheet titled `Notifications` with `Done`.
   - Signed out: `Sign in to get notified about activity on your posts.`
   - System permission off: `Notifications are off for HandStrudel.` and a button `Open iPhone Settings`
     (Android: `Open Settings`, opening the app's notification settings). Not asked yet: button `Turn on notifications`.
     On: `Notifications are on`. Footer `Choose which activity sends a notification to this iPhone.`
     (Android: `…to this device.`).
   - Section `Notify me about`, six toggles (title / detail), all on by default:
     `Play-alongs` / `Someone plays along with or remixes your post`;
     `Take replies` / `Someone replies to your post with a take`;
     `Likes` / `At most one per post per hour`;
     `Comments` / `Someone comments on your post`;
     `New posts` / `Someone you follow posts`;
     `Weekly challenge` / `A new challenge starts`.
     Ids `notification-toggle-<title lowercased, spaces → dashes>` (e.g. `notification-toggle-take-replies`).
   - A toggle changes at once and reverts if saving fails, with the alert `Couldn't update notification settings` /
     `Check your connection and try again.`
3. Notification text is built by the server (`supabase/functions/_shared/apns.ts` `pushMessage`), same on both
   platforms: remix `New play-along` / `@who played along with your post.`; take_reply `New take` /
   `@who replied to your post with a take.`; like `HandStrudel` / `@u liked your post.` or
   `@u and N other(s) liked your post.` (collapse id `like-<video_id>`); comment `HandStrudel` /
   `@who commented: <first 120 chars>` or `@who commented on your post.`; following_post `HandStrudel` /
   `@who posted: <first 100 chars>` or `@who posted a new performance.`; challenge `New weekly challenge` /
   `<title, 60 chars, or "This week's challenge"> is live. Play along now.`
4. Tapping a notification opens its `link`: `handstrudel://watch/<video_id>` by default,
   `handstrudel://comments/<video_id>` for comments. A link that is not a valid performance link is ignored.
   A notification that arrives while the app is open is still shown (iOS shows banner + list + sound).
5. Signing out removes this device's token from the server first, so the next account on the device gets no
   pushes meant for the previous one.

**Backend today** (`supabase/migrations/20261121000000_push_notifications.sql`, `supabase/functions/send-push/index.ts`,
`supabase/functions/_shared/push-dispatch.ts`, `_shared/apns.ts`)

- `device_tokens(token text pk check (token ~ '^[0-9a-f]{64,200}$'), user_id, environment in ('sandbox','production'), updated_at)`.
  RLS: select and delete own rows; inserts only through the RPC.
- RPC `register_device_token(p_token text, p_environment text)`: `SIGN_IN_REQUIRED` (42501) when signed out;
  **lowercases the token**; upserts (a token moves to the current account); keeps the 10 newest tokens per account.
- `notification_preferences(user_id pk, remixes, take_replies, likes, comments, following_posts, challenges)`,
  all default true; the app selects those six columns `eq user_id` and upserts on conflict `user_id`.
- Queue table `notifications`, kinds `remix, take_reply, like, comment, following_post, challenge`.
  `claim_push_notifications(batch_size int default 100, apns_environment text default 'production')` (service role)
  returns `id, kind, actor_username, actor_count, video_id, comment_body, video_caption, challenge_title, tokens text[]`
  and only looks at tokens whose `environment` equals the argument.
- `send-push` runs every minute from `pg_cron` through `push_internal.kick_dispatcher()` (Vault secrets
  `push_dispatch_url`, `push_dispatch_secret`, header `x-push-secret`). It returns 500 unless **all** of
  `PUSH_DISPATCH_SECRET, APNS_PRIVATE_KEY, APNS_KEY_ID, APNS_TEAM_ID, APNS_BUNDLE_ID, APNS_ENV` are set.
  APNs payload: `{aps: {alert: {title, body}, sound: "default", "thread-id": kind}, link?, kind}`, expiry 24 h.

**What blocks Android** (audit correction: the client alone cannot work)

- FCM tokens are not hex and are case-sensitive: the table check rejects them and the RPC would corrupt them.
- `claim_push_notifications` returns one token list and filters by APNs environment.
- `send-push` only speaks APNs and refuses to run without APNs keys.

**Required backend change** (platform; details in 2.5): a `platform` column on `device_tokens`, a 3-argument
`register_device_token(p_token, p_environment, p_platform default 'ios')`, Android tokens returned separately by
`claim_push_notifications`, and an FCM HTTP v1 transport in `send-push`, with APNs and FCM each optional.

**Known backend gap, both platforms**: `push_internal.notify_take_reply` exists but no trigger calls it, so
take-reply pushes are never queued. The daily-sound pushes (`daily_sound_live`, `daily_streaks_at_risk`) are also
never called. Android matches iOS here; platform does not add triggers (see 4).

**Analytics**: `notification_opened` with detail = the push `kind` (`remix, take_reply, like, comment,
following_post, challenge, daily_sound, streak_at_risk`; anything else → `other`), when a notification is tapped.

### 1.8 #112 Daily sound and streaks

**What the user sees** (`iOS/Social/DailySoundCard.swift:1-359`, `iOS/Social/DailySound.swift:1-315`)

1. Music home shows a card under the title (`daily-sound-card`) when the server has a sound for today:
   - Label `TODAY'S SOUND` (sun icon). Right: `New sound in <time>` or `New sound ready` (`daily-time-left`).
     Time format: `5h 12m`, `48m`, `under a minute`. The countdown ticks every 30 s and the card refreshes at zero.
   - Title (`daily-sound-title`): the scheduled title, else the instrument name, else `Today's sound`. Optional note.
   - `by @<user>` with a play icon (`daily-sound-creator`, label `Watch @<user>'s performance`) opens the featured post.
   - Button (`daily-play-sound`): `Play today's sound`, or `Unlock & play today's sound` when locked. If the setup
     cannot be decoded by this app version: `Update HandStrudel to play today's sound.` and no button.
   - Takes (`daily-take-count`): `No takes yet today. Post the first one.` / `1 take today` / `<N> takes today`.
     Up to 4 thumbnails (`daily-takes`, each labelled `Take by @<user>`); tapping one opens it with the takes as playlist.
   - Streak, signed in: `1-day streak` / `<N>-day streak` (`daily-streak-current`), `Best <N>` (`daily-streak-best`),
     status (`daily-streak-status`): `Today's take counted. Come back tomorrow.` /
     `Post a take in the next <time> to keep your streak.` (or `Post a take today to keep your streak.` when the time
     is unknown) / `Post a take on today's sound to start a streak.`
   - Freeze line (`daily-streak-freeze`, snowflake): `Your freeze is covering <weekday>. Post today to keep your streak.` /
     `This week's freeze covered <weekday>. It's back on Monday.` /
     `1 freeze this week: one missed day won't reset your streak.` / `This week's freeze is used. It's back on Monday.`
   - Theme loan (`daily-theme-loan`): `<emoji> <theme name> hand theme unlocked until <date>` (spoken as
     `7-day reward: …`).
   - Next milestone: `1 more day to <reward>.` / `<N> more days to <reward>.` where reward is
     `the 7-day badge and a week of a HandStrudel+ hand theme` for 7, else `the <N>-day badge`. Milestones 3, 7, 30.
   - Badge row (`daily-streak-badges`): label `No streak badges yet` or `Streak badges: 3 days, 7 days`.
   - Signed out: `Post a take on today's sound to start a streak.` and a button `Sign in to keep a streak`
     (`daily-streak-sign-in`) that goes to the Account tab.
2. Profiles show a strip under the stats (`profile-daily-streak`): flame, `<N>-day streak` or `No streak today`,
   and `Best <N>` when best > 0. Nothing when the RPC returns null.
3. Composer hint (`daily-take-hint`), only when the take's setup is today's sound:
   `Uses today's sound: this take counts toward your streak.` with the preset shared, else
   `Share the playable preset for this take to count toward your streak.`
4. Reaching a 7-day streak lends one HandStrudel+ hand theme for a week: it is unlocked in the theme picker until
   the loan ends. When the loan ends and that theme is selected, the app falls back to the first theme.

**Rules**

- Refresh: on sign-in/out (`maxAge 30 s`; clear on sign-out), when the card appears (`maxAge 5 s`), when the
  countdown hits zero, and after a post is published.
- "Same sound" (`isSameDailySound`): same `useSoundFont`, same instrument (SoundFont) or waveform (synth), key, scale,
  progression, and `customDegrees` when the progression is `custom`.
- The loan clock uses the server's `server_now` against a monotonic device clock, so changing the device date
  cannot extend it.
- Decoding is lenient: an unknown or invalid `sound.setup` yields "update the app", never a crash.

**Backend** (`supabase/migrations/20261121040000_daily_sound_streaks.sql`, read only)

- RPC `daily_sound_today()` (anon + authenticated) → json or null:
  `{day, starts_at, ends_at, server_now, sound: {setup, title, note, source, video}, take_count, takes[≤12],
  streak: {current, best, posted_today, alive, freeze_covering[], freeze_available, freeze_used_on, ends_at,
  badges[], next_milestone, theme_grant: {theme_id, expires_at}}}`; `streak` is null when signed out.
- RPC `daily_streak_profile(target_username text)` → `{current, best, badges}` or null.
- A take is counted by a trigger on `videos` insert: same sound signature as today's sound, or a play-along of the
  featured post, up to 6 hours late. The client never reports a take.
- Scheduled sounds are limited to free sounds unless `p_allow_pro`: the allowlist between `-- BEGIN FREE SOUND VALUES`
  and `-- END FREE SOUND VALUES` (SoundFonts `grand_piano, electric_piano_1, nylon_guitar, clean_guitar,
  acoustic_bass, violin, strings, choir`; 38 waveforms; scales `Major, Minor, Dorian, Pentatonic, Blues`;
  progressions `free, pop, sad_pop, fifties, doo_wop, andalusian, jazz, blues, minor_vamp, custom`).
  iOS has a unit test (`DailySoundTests`) that checks this list against the app's free catalog; Android needs the same.
- Theme loan ids come from `fire_ice, purple_gold, matrix, sunset, ocean`; they must exist in
  `AND/models/HandThemes.kt` with the same ids.

**Analytics** (PR #118's table; not yet wired on iOS, see 1.11): `daily_sound_opened` when the play button is
tapped; `daily_take_posted` when a refresh for the same viewer flips `posted_today` false → true;
`streak_extended` when `current` grows between two refreshes for the same viewer.

### 1.9 #113 Invites and the intro tracker

**What the user sees** (`iOS/Social/InviteRewards.swift:1-775`; `iOS/Social/SignInView.swift:102-158`;
`iOS/Social/ProfileView.swift:273-290`)

1. **Invite card** on the signed-in profile, above the portfolio, once `my_invite` has loaded:
   - If someone introduced this account: `Introduced by @<name>` (hand-wave icon; hint
     `Only you and @<name> can see this.`), opens that creator's profile.
   - Gift icon, headline `Invite friends: you both get a week of HandStrudel+`, body
     `Free when a new friend signs up with your link and posts their first take.`
     At the reward limit: headline `Invite friends to HandStrudel`, body
     `You've earned the most invite rewards (<limit> weeks). New friends still get their own week and still count as your intros.`
   - Button `Invite` (`invite-share`) opens the system share sheet with **one text** containing the link:
     `Play music with your hands on HandStrudel. Use my invite code <CODE> when you sign up and we both get a week of HandStrudel+. https://handstrudel.com/invite?c=<CODE>`
     (at the limit: `…when you sign up to get a week of HandStrudel+. <url>`).
   - The code in monospace, selectable, spoken as `Your invite code, A B C …` (letters separated by spaces).
   - `1 friend joined` / `<N> friends joined` (nothing at 0).
2. **Intro tracker** inside the card when intros > 0: headline `You've introduced 1 person` / `You've introduced <N> people`
   (`intro-count`); badge chip `<Badge> · <N> intro(s)` (`intro-badge`); `<M> more for the <next>-intro badge`
   (milestones 1, 5, 10, 25; badge names come from the server: Spark, Bandleader, Connector, Headliner); the first
   5 people (avatar initial, `@username` or `New member`, status `Posted their first take` or `Joined`), each opening
   their profile; `Show all <N>` when there are more; footnote
   `Only you can see who joined through you. Others see your intro count and badge.`
3. **Public badge**: another creator's profile shows the chip `<Badge> · <N> intro(s)` when they have one
   (`intro_stats`). Names stay private.
4. **Sign-up** (profile setup form): a row `Did someone introduce you?` expands a section headed
   `Who introduced you?` with a segmented control `Invite code` / `@username`, footer
   `When you post your first take, you and your friend each get 7 days of HandStrudel+, free. Optional: leave it empty to skip.`
   - Code mode: field `Invite code` (typing is sanitised to A–Z and 2–9, uppercased, max 8) with a paste button.
     A code captured from a link is prefilled.
   - Username mode: field `Search @username`; after 2 characters and a 300 ms pause it lists up to 8 matches;
     picking one shows it with a `Change` button.
   - Continue first redeems (introducer id if picked, else the code). A rejection keeps the form open and shows the
     server message plus ` Clear it to continue without it.` An empty answer clears any pending code.
5. **Invite links**: `https://handstrudel.com/invite?c=<CODE>`, `handstrudel://invite/<CODE>`, and a watch link with
   `&invite=<CODE>`. Opening one stores the code (key `invite.pendingCode`).
   - Signed in with a finished profile: it is redeemed at once and an alert titled `Invite` (button `OK`) shows
     `You're in with @<x>. Post your first take and you each get 7 days of HandStrudel+.` or, when the inviter is at
     the limit, `You're in with @<x>. Post your first take to get 7 days of HandStrudel+. Your friend has already earned the most invite rewards, but you still count as their intro.`
     (without ` with @<x>` when the inviter has no username), or the rejection message.
   - Otherwise, for an invite-only link: `Invite code <CODE> saved. Create an account and post your first take: you and your friend each get 7 days of HandStrudel+.`
   - A watch link with an invite code still opens the post.
6. **Rejections**: `not_found` → `We couldn't find that invite code or account. Check it and try again.`;
   `self_invite` → `That's your own invite code. Share it with a friend instead.`; `already_redeemed` →
   `You've already used an invite code.`; `already_posted` → `Invite codes need to be entered before your first post.`;
   anything else → `Couldn't check that invite code. Try again.`; request failure →
   `Couldn't check that intro. Check your connection and try again.`
7. **Reward sheet** when a reward lands: `A week of HandStrudel+ is yours`; message
   `<@friend or "Your friend"> posted their first take. You both get 7 days of HandStrudel+.` (inviter) or
   `Your first take is live. You and <@friend or "the friend who invited you"> each get 7 days of HandStrudel+.`;
   `Free until <date, time>. It won't renew, and there's nothing to cancel.`; button `Start playing`
   (`invite-reward-done`).
8. **Sharing your own post** uses a watch URL with `&invite=<CODE>` while you are under the reward limit; other
   people's posts and limit-reached accounts share the plain watch URL.

**Rules**

- `InviteCode`: length 8, alphabet A–Z and 2–9. `normalize` trims, uppercases and validates.
- Refresh rewards: when the account changes or finishes setup, when the app returns to the foreground, 2 s after a
  post is confirmed published, and after a celebration is dismissed. A refresh calls the Edge Function
  `grant-invite-rewards` (POST, no body), then `unseen_invite_rewards`; on a row, refresh the store's customer info
  (invalidate the RevenueCat cache) before showing the sheet. Dismissing calls `mark_invite_rewards_seen`.
- Pull-to-refresh on the profile also reloads the invite summary.

**Backend** (`supabase/migrations/20261121030000_invite_rewards.sql`, `supabase/functions/grant-invite-rewards/`,
`supabase/functions/_shared/invite-rewards.ts`; read only)

- `my_invite()` → `{code, friends_joined, friends_rewarded, reward_limit}` (errors `SIGN_IN_REQUIRED` 42501,
  `PROFILE_REQUIRED` P0001). `invite_reward_limit()` = 10.
- `redeem_invite_code(invite_code text default null, introducer uuid default null)` → jsonb
  `{ok, reason?, inviter?, inviter_rewarded?}`. Send only the argument in use.
- `my_intros()` → `{user_id, username, display_name, avatar_key, joined_at, posted_first_take}`.
- `intro_stats(profile_id uuid)` (anon allowed) → `{intros, milestone, badge}`.
- `my_introducer()` → `{user_id, username, display_name, avatar_key}`.
- `unseen_invite_rewards()` → `{id, role ("inviter"|…), friend_username, expires_at}`.
  `mark_invite_rewards_seen(grant_ids uuid[])`.
- Introducer search: `profiles?select=id,username,display_name,avatar_key&username=ilike.<prefix>*&id=neq.<own id>&order=username&limit=8`
  (prefix lowercased, letters, digits and `_` only).
- Rewards are RevenueCat promotional entitlements `plus_features` and `pro`, weekly, granted to app user id =
  Supabase UUID **uppercase**. Android's `StoreManager.appUserId` already uppercases.

**Entitlement**: the reward shows up as `plus_features` + `pro` in customer info; nothing to buy.
**Analytics**: `invite_link_shared` when Invite is tapped (taps, not completed shares); `invite_code_redeemed` when
`redeem_invite_code` returns `ok` (also marks the install as invited); `invited_first_post` is automatic (1.11).

### 1.10 #116 Reply with a take, and Challenge a friend

**What the user sees** (`iOS/Social/TakeReplies.swift:1-195`; `iOS/Social/FeedView.swift` PerformanceDetail,
FeedCell, share menu; `iOS/Social/PostComposerView.swift:99-107`; `iOS/Views/RecordingDraftsView.swift` published row;
`iOS/App/ContentView.swift:364-384, 450-453, 762-771, 1293`)

1. A post with a playable sound and a username offers **Reply with a take** (`reply-with-take`) on the post detail
   and on the sound page. It closes the sheet and opens the post's sound in the Music tab (same path and unlock
   rules as Play this sound).
2. While that session runs and nothing is being recorded, a pill reads `Replying to @<user>` (`replying-to`) with an
   ✕ button (`cancel-reply`, label `Stop replying`). The reply target is cleared when the session ends.
3. A take recorded in that session remembers the target in its private draft. The composer then shows a toggle
   `Reply to @<user>` (`post-as-reply`), on by default; turning it off posts a normal take.
4. A reply shows the credit `Reply to @<user>` (`reply-credit`, hint `Opens the post this take answers`) wherever the
   post's details are shown (feed cell, post detail). Tapping it loads and opens the parent post.
5. A post with replies shows `1 take in reply` / `<N> takes in reply` on its feed cell (`feed-reply-count`, hint
   `Opens this post with its replies`) and, on the post detail, a strip (`reply-strip`) titled the same way
   (`reply-count`) with up to 30 thumbnails, newest first (`reply-clip`, label `Take by @<user>`), a spinner until
   loaded. Tapping one opens it.
6. **Challenge a friend**: the share button becomes a menu (`performance-share-menu`; the feed's is `feed-share`)
   with `Share video` and, when the post can be replied to, `Challenge a friend` (checkered-flag icon). It shares
   two items: the text `I challenge you to answer this on <instrument> with your own take on HandStrudel`
   (without ` on <instrument>` when unknown) and the link `https://handstrudel.com/watch?v=<uuid lowercase>&reply=1`.
   A completed share also calls `record_video_share`.
   In Private drafts, a published take shows `View post` and `Challenge a friend` (`draft-challenge-friend`), sharing
   `I challenge you to answer this with your own take on HandStrudel` and the same link form.
7. Opening a challenge link (`…/watch?v=<uuid>&reply=1` or `handstrudel://reply/<uuid>`) opens the post with a card
   on top (`challenge-card`): `You've been challenged` and
   `Play @<user>'s sound and post your take as a reply.` with a button `Reply with a take`
   (`challenge-reply-with-take`). If the post has no playable sound:
   `This post doesn't share a playable sound, so it can't be answered with a take.` and no button. While the card is
   shown, the ordinary Reply with a take button is hidden.

**Rules**

- `ReplyTarget { videoId, username }` (stored in the draft). `ReplyTakeRequest(video)` exists only when the post has
  a valid sound setup and a non-empty username.
- Replies list: `feed_videos?reply_to_id=eq.<id>&order=created_at.desc,id.desc&limit=30`.
- Strip count = `max(video.replyCount ?? 0, loaded.count)`.

**Backend** (`supabase/migrations/20261121010000_video_replies.sql`, read only)

- `videos.reply_to_id uuid`; trigger `validate_video_reply`; `publish_screened_video(upload_id, fields jsonb, checked_attempt)`
  stores `reply_to_id` and `note_track`.
- `feed_videos` gains `has_note_track, reply_to_id, reply_to_username, reply_count` (appended columns).
- Upload: `publish-upload` `fields.reply_to_id` (a uuid string; `supabase/functions/publish-upload/index.ts:27, 39`).

**Analytics** (PR #118's table; not yet wired on iOS): `reply_started` when a reply request is registered;
`reply_posted` when a post that was sent as a reply is confirmed published; `challenge_link_shared` when either
Challenge a friend share completes; `challenge_link_opened` when a challenge link opens its post.

### 1.11 #118 Funnel analytics and crash diagnostics

**Funnel events** (`iOS/App/Funnel.swift:1-64`, `iOS/App/AppAnalytics.swift:1-206`,
`supabase/migrations/20261121070000_crash_diagnostics_funnel.sql:1-83`)

- All events, exact names: `active_day, return_day, first_note, recording_started, recording_saved, recording_posted,
  locked_sound_tapped, locked_sound_unlocked, store_viewed, purchase_started, purchase_completed, restore_tapped,
  invite_link_shared, invite_code_redeemed, invited_first_post, reply_started, reply_posted, challenge_link_shared,
  challenge_link_opened, daily_sound_opened, daily_take_posted, streak_extended, sound_page_opened,
  play_this_sound_tapped, notification_opened, first_post_published`.
- Details: `purchase_started` / `purchase_completed` need `pro | plus_monthly | plus_yearly`; `notification_opened`
  needs `remix | take_reply | like | comment | following_post | challenge | daily_sound | streak_at_risk | other`;
  every other event must send none (the database rejects anything else with 22023).
- Request: `POST <SUPABASE_URL>/rest/v1/rpc/record_app_usage_event`, body `{"p_event": "<event>"}` plus
  `"p_detail": "<detail>"` only when there is one. Headers `apikey` and `Content-Type` only (no Authorization).
  8 s timeout, no retry, no queue. Nothing is sent unless Usage Analytics is on.
- Once-only: `recordOnce(event, key)` sets the flag `appUsageAnalyticsOnce.<key>` **even while opted out**, so opting
  in later does not count a later post as the first. Markers: `appUsageAnalyticsMarker.<key>`.
  `Funnel.postPublished()`: `recordOnce(first_post_published, "first_post_published")`, and if the marker
  `invite_code_redeemed` is set, `recordOnce(invited_first_post, "invited_first_post")`.
  `Funnel.inviteCodeRedeemed()` sets that marker, then records `invite_code_redeemed`.
- Counts are daily totals per `(day, event, detail)`. There is no platform column: Android and iOS add to the same counters.

**Where each is called**

| Event | Call site (iOS) | Wired on iOS release/1.0.2? |
|---|---|---|
| `store_viewed` | store screen appears | yes |
| `purchase_started` / `purchase_completed` | `StoreManager.purchase` | yes |
| `restore_tapped` | Restore button | yes |
| `play_this_sound_tapped` | post-detail sound card, list source-sound action, sound page play button | yes (3 sites) |
| `first_post_published`, `invited_first_post` | uploader's published branch → `Funnel.postPublished()` | yes |
| `first_note` | first note played (existing) | yes |
| `invite_link_shared`, `invite_code_redeemed` | 1.9 | no |
| `reply_started`, `reply_posted`, `challenge_link_shared`, `challenge_link_opened` | 1.10 | no |
| `daily_sound_opened`, `daily_take_posted`, `streak_extended` | 1.8 | no |
| `sound_page_opened` | 1.6 | no |
| `notification_opened` | 1.7 | no |

Audit correction: the eleven "no" rows are defined in `Funnel.swift` but never called in the merged iOS code. PR #118's
body gives the intended call sites, which are the ones listed in 1.6–1.10. **Android wires all of them**, so Android
will report these events before iOS does. Say so in the report.

**Usage Analytics text** (`iOS/App/AppAnalytics.swift` settings footer). iOS:
`Help improve HandStrudel by sharing counts of app use, first notes, recordings and posts, store visits and purchases, invites, replies, daily sounds and opened notifications, plus crash and hang reports. Crash reports include the app and iOS version, the iPhone model and where in the app the problem happened. We don't send audio, camera or gesture data, custom scale names, or account or device IDs. You can turn this off at any time.`
Android uses the same text with `the app and Android version, the device model`. It replaces the 1.0.1 text in
`AND/ui/settings/UsageAnalyticsScreen.kt:40`.

**Crash and hang diagnostics** (`iOS/App/CrashDiagnostics.swift:1-320`; table in the same migration, lines 85-123)

- iOS source is MetricKit. Android equivalent: an uncaught-exception handler (JVM crashes) and
  `ActivityManager.getHistoricalProcessExitReasons` (API 30+) for native crashes and ANRs.
- Row: `{kind, platform, app_version, build, os_version (≤64), device_model (≤64), truncated, payload (object),
  summary? (≤200)}`. `app_version` and `build` must match `^[0-9A-Za-z.\-]{1,32}$` (filter other characters out,
  keep the first 32). Kinds allowed: `crash, hang, cpu_exception, disk_write_exception, app_launch`.
- `maxPayloadBytes = 48_000` of compact JSON (the database rejects > 65536); `truncated = true` when trimmed.
  `maxPendingRows = 50`.
- Upload: `POST rest/v1/app_diagnostics`, a JSON **array** of rows, headers `apikey`, `Content-Type`,
  `Prefer: return=minimal` (the app has no select grant), no Authorization, 15 s timeout.
  2xx or 4xx → drop the pending rows. 5xx or network failure → keep them in a file (`pending-diagnostics.json`) and
  retry at next launch (`flushPending()`).
- Opt-in: nothing is uploaded or kept unless Usage Analytics is on. Turning it off deletes pending rows.
- The table check is `platform in ('ios')`. **Android rows are rejected until platform's migration allows `'android'`.**
  After the audit (6.6) that one rejection (PostgreSQL `23514` naming `app_diagnostics_platform_check`) is the
  exception to "4xx → drop": the rows are kept and sent again at the next launch.
- Privacy: no account id, no device id, no exception **message** (it can contain user text such as a custom scale
  name); class names and stack frames only.

### 1.12 #119 Admin moderation

**What the user sees** (`iOS/Social/ModerationView.swift:1-566`, `iOS/Social/ModerationService.swift:1-193`,
`iOS/Social/ProfileView.swift:117-118, 195-196, 215-218`; `docs/moderation.md`)

1. Account menu shows **Moderation** (shield icon, `profile-moderation`) only when signed in and `is_moderator()`
   is true (checked when the account changes).
2. Screen titled `Moderation`: toolbar `Audit log` (`moderation-log`) and `Done`. Intro: caption
   `HANDSTRUDEL / MODERATION`, heading `Reported content`, text
   `Three reports hide a post or comment automatically. Review it, then restore, hide or dismiss.`
3. Filter (`moderation-filter`, segmented): `Open`, `Hidden`, `All`. Sort menu (label `Sort: <title>`):
   `Newest reports`, `Most reported`. Pull to refresh. Pages of 50, loading more at the last row.
4. Row (`moderation-item-<target uuid lowercase>`): thumbnail (eye-slash placeholder when unavailable), `POST` or
   `COMMENT`, state chip (`Visible`, `Auto-hidden`, `Hidden by admin`, `Hidden by ban`), body or `No caption`,
   author `@name` or `Deleted account` plus ` · banned`, and `<n> open report(s) · <reasons>` or
   `<n> reviewed report(s) · <reasons>` (singular `report` when n is 1).
5. Empty: `Nothing to review` / `New reports on posts and comments show up here.` (Open filter), else
   `Nothing here` / `No posts or comments match this filter.` (`moderation-empty`). Failure:
   `Couldn't load the queue. Check your connection and try again.` with `Try again`.
6. Detail, titled `Reported post` or `Reported comment`: video player for posts (`moderation-player`; placeholder
   `Preview unavailable`); panel `CAPTION` / `COMMENT` with the text or `No caption` (selectable); facts
   `Author` (`@name` plus ` (banned)`), `State` (`moderation-state`), `Reports` (`<open> open of <total>`), `Posted`
   (date and time).
7. `Reports` panel: each report's reason (capitalised), reporter `@name` or `Deleted account`, relative time, and
   `Reviewed` when reviewed. Empty: `No reports. This item was moderated directly.`
8. `Actions` panel: field `Note for the audit log (optional)` (1–3 lines); after an action a line
   (`moderation-done`): `Hidden`, `Restored`, `Reports dismissed`, `Account banned`, `Account unbanned`.
   Buttons (ids `moderation-<action>`):
   - `Restore post|comment` (`restore`) when hidden; disabled while the author is banned.
   - `Hide post|comment` (`hide`, primary) unless state is admin-hidden or banned.
   - `Dismiss reports` (`dismiss`) when open reports > 0.
   - `Ban <author>` (`ban`) or `Unban <author>` (`unban`).
   - Hint when author banned and item hidden: `Unban the author to restore their posts and comments.`
9. Each action asks first (confirm button `moderation-confirm`):
   - Hide: `Hide this post?` / button `Hide` / `It leaves the feed, profiles, sound pages and counts for everyone except its author.`
   - Restore: `Restore this post?` / `Restore` / `It becomes public again and its open reports are marked reviewed.`
   - Dismiss: `Dismiss this report?` or `Dismiss these reports?` / `Dismiss` / `The reports are marked reviewed. Whether it's visible doesn't change.`
   - Ban: `Ban <author>?` / `Ban account` / `Every post and comment by this account is hidden, and it can't post or comment until unbanned.`
   - Unban: `Unban <author>?` / `Unban account` / `The account can post again, and what the ban hid comes back. Items hidden for other reasons stay hidden.`
   Hide and Ban are destructive-styled. After success the item and its reports reload.
10. Failure alert `Couldn't moderate` with: `NOT_ADMIN` → `This account isn't a moderator.`; `AUTHOR_BANNED` →
    `The author is banned. Unban them to bring their posts back.`; `CANNOT_BAN_ADMIN` → `Moderators can't be banned.`;
    `NOT_BANNED` → `This account isn't banned.`; `MODERATION_TARGET_NOT_FOUND` → `This item was deleted.`; else
    `Couldn't complete that. Check your connection and try again.`
11. Audit log, titled `Audit log`: `Every moderation action, newest first.`; rows (`moderation-log-entry`)
    `<@admin or "An admin"> <summary>` where summary is `hid|restored|dismissed reports on|banned|unbanned` +
    ` a post|comment by @x` (or ` @x` for a user target; `a deleted account` when unknown), the note, the date.
    Empty `No moderation actions yet.`; failure `Couldn't load the audit log.` Pages of 50.
12. **Banned accounts** (everyone): commenting fails with
    `Your account can't comment because it broke the community guidelines. Contact support if you think this is a mistake.`
    (`ACCOUNT_BANNED` from the comment insert). Uploading and posting fail with HTTP 403 and the server's message
    (`supabase/functions/_shared/moderation.ts` `bannedMessage`); the composer must show that message, not a generic one.

**Backend** (`supabase/migrations/20261121060000_moderation_tools.sql:208-455`, `supabase/functions/moderation-media/index.ts`; read only)

- `is_moderator()` → boolean; `my_account_banned()` → boolean (authenticated).
- `moderation_queue(queue_filter text default 'open', sort_by text default 'newest', page_size int default 50,
  page_offset int default 0)` → `target_kind ('post'|'comment'), target_id, video_id, author_id, author_username,
  author_banned, body, thumb_key, video_key, created_at, open_reports, total_reports, reasons text[],
  last_reported_at, state ('visible'|'auto_hidden'|'admin_hidden'|'banned')`. Filters `open|hidden|all`, sorts
  `newest|most`. `NOT_ADMIN` (42501) for anyone else.
- `moderation_item_reports(target_kind, target_id)` → `reporter_username, reason, created_at, reviewed_at`.
- `moderation_hide|moderation_restore|moderation_dismiss_reports(target_kind text, target_id uuid, note text default null)`.
- `moderation_ban_user|moderation_unban_user(target_user uuid, note text default null)`.
- `moderation_log(page_size int default 50, page_offset int default 0)` → `id, admin_username, action, target_kind,
  target_id, target_username, note, created_at`.
- Edge Function `moderation-media`: `POST {videoIds: uuid[1..50]}` with the admin's JWT →
  `{media: {<id>: {video, thumb}}}` signed URLs valid 15 minutes; 403 `Moderators only.` Visible items can fall back
  to the public media URLs built from `thumb_key` / `video_key`; hidden ones cannot.
- Notes are trimmed; an empty note is sent as null.

**Entitlement**: admin rows in `moderation_internal.admins` (owner-managed). **Analytics**: none.

### 1.13 #120 Seed posts

Scripts and content only (`scripts/seed-official/`, `promo/`). Nothing to port. Its posts carry `sound_setup` and
`note_track`, so they are good test data for 1.1, 1.6 and 1.8 once the owner has published them.

### 1.14 Audit corrections in one place

1. "locked_sound_events backend" is two usage events, not a table (1.2).
2. Eleven funnel events are defined on iOS but not called; Android wires them at PR #118's call sites (1.11).
3. Android push needs backend changes; the client alone cannot register a token (1.7).
4. Take-reply and daily-sound pushes are never queued on any platform (1.7).
5. `app_diagnostics` rejects `platform = 'android'` today (1.11).
6. Android 1.0.1 store rules differ from 1.0.2 in three places: unknown pack → plus (must be pro), `scale_pack` →
   plus (must be pro), `hasProAccess` ignores Plus (must include it) (1.5).
7. Chord building is Kotlin (`AND/models/MusicTheory.kt`), but the melody wedge **count** is in the Rust core and has
   a literal 9 that #108 must remove (1.4). The Rust core was not touched by any iOS PR.
8. #106's hand-tracking half already exists on Android; only touch and drawing are missing (1.3).
9. `sound_takes` has no reply columns, so sound-page tiles cannot show reply credit (iOS does not either).
10. PR #124's suspected bug (creator page Learn to play not registering the lesson) is already fixed on
    release/1.0.2 (`CreatorProfileSheet` calls `request.send()`).
11. There is no Android CI workflow in `.github/workflows/`; "CI keeps working" means the Gradle debug and unit-test
    tasks, and the database-tests workflow for `supabase/`.

## 2. Workstream briefs

Each brief lists what to create or change, the tests to write, and what only a device can prove. "Seam" names
refer to section 3.2. The stubs listed in 3.3 are on `android/1.0.2`; branch from there. Shared files are frozen
(3.1): you fill the file that carries your name, not the file that calls it. If a seam is missing, leave
`// TODO(<owner>): …` at your call site and report it.

### 2.1 store — #109, the paywall half of #105, release config

**Change**

- `AND/store/ProductIds.kt`: `playFetchIds = [PRO, PLUS_SUBSCRIPTION]`; `productId(packId)` follows the 1.0.2 offer
  (plus-only packs → `PLUS_SUBSCRIPTION`, everything else → `PRO`; legacy kit/pack ids keep their own ids for
  entitlement lookup only).
- `AND/store/Entitlements.kt`: add `enum class StoreOffer { PRO, PLUS }`, `PLUS_ONLY_PACK_IDS`, `offer(packId)`;
  unknown → PRO; remove the `scale_pack` → plus mapping.
- `AND/store/StoreManager.kt`: the rules in 1.5 (`isUnlocked`, `hasProAccess`, `hasPlusFeatures`, `hasSubscription`,
  `ownsPro`, `isThemeUnlocked`, `setStreakThemeLoan`). `refresh()` must invalidate RevenueCat's customer-info cache
  before fetching (growth relies on it after an invite reward). `purchase` calls `Funnel.purchaseStarted(productId)`
  before the purchase and `Funnel.purchaseCompleted(productId)` when it finished and was not cancelled.
- `AND/store/StoreGate.kt`: implement the new members the Seams agent declared (S4). Keep `UnconfiguredStoreGate`
  safe: nothing unlocked beyond free, no crash, store screen shows `Purchases unavailable`. Any further member
  you add to `StoreGate` needs a default body (stage's `AND/engine/debug/EngineDebugReceiver.kt` implements it).
- `AND/store/PackInfo.kt`: delete the pack copy that the new screen no longer uses.
- `AND/store/LockedSoundOffer.kt`, `AND/store/StreakThemeLoan.kt`: they exist, complete, and are yours from here.
  `LockedSoundOffer` stays a plain class (S4).
- `AND/ui/store/StoreScreen.kt`: rewrite as the two-card screen in 1.5 with parameters
  `highlight: StoreOffer?, headline: String, detail: String, unlocks: String?` (all with defaults: stage's control
  sheet calls `StoreScreen(onDismiss = …)` and must keep compiling); auto-dismiss when `unlocks` becomes
  unlocked; `Funnel.storeViewed()` once per appearance. Free-trial text comes from the RevenueCat subscription
  option's free phase; yearly per-month and `Save N%` from the two plans' prices.
- `AND/ui/store/PaywallSheet.kt`: keep the signature `PaywallSheet(packId, onDismiss, store)` (studio code calls it)
  but make it the iOS `upgradeSheet(packId)`: the store screen with the plus or pro headline.
- `AND/ui/store/StoreEntryPoints.kt` (seam S4): `ProPaywall`, `UpgradeSheet`, `LockedSoundPaywallHost`.
  (`UpgradeSheet` never got a caller and was removed after the audit, 6.6: `PaywallSheet` is the one port of
  the iOS `upgradeSheet`.)
- `AND/ui/store/RestorePurchasesButton.kt`: `Funnel.restoreTapped()` on tap; texts `Restore Purchases` /
  `Restoring Purchases…`.
- `AND/ui/store/ProBadge.kt`: add a `PLUS` variant; the lock capsules on filters and hand themes read `PLUS`
  (the capsule composables live in `AND/ui/studio/sheet/SheetComponents.kt:153-165` and
  `AND/ui/studio/common/StudioComponents.kt:176-190`, owned by stage: `fun lockBadgeText(packId: String?): String`
  exists in `AND/store/Entitlements.kt` as a stub returning `PRO`; make it return `PLUS` or `PRO`. Stage calls it).
- `AND/ui/nav/LockedSoundFlow.kt` (yours; `DefaultAppNavigator.kt` is frozen and delegates to it, S3): implement
  `offer(setup)`, the `offer` state, `hasPendingUnlock` and `onDismissed()` exactly as 1.2, keeping the four
  signatures. On close while the sound is still locked call `navigator.dropPendingAction()`; after an unlock call
  `navigator.trySharedSound(setup)`. Record
  `AppAnalyticsEvent.LOCKED_SOUND_TAPPED` / `LOCKED_SOUND_UNLOCKED` through `services.analytics.record(...)`
  (this is the "locked-sound logging helper": put the two calls in `AND/store/LockedSoundLog.kt` so tests can fake it).
- `android/app/build.gradle.kts` (you are its only editor, 3.4): `versionCode`/`versionName`, and the
  `// --- store (release config) ---` block, which exists, empty, after the `android {}` block:
  - `versionName = "1.0.2"`, `versionCode = 3`.
  - A release guard: when the task graph contains an `:app` task whose name starts with `assemble`, `bundle`,
    `package` or `install` and contains `Release`, and any of these is missing — the upload keystore
    (`handstrudel.uploadStoreFile` / `HANDSTRUDEL_UPLOAD_STORE_FILE` pointing at a file), the RevenueCat key
    (`handstrudel.revenuecatApiKey` / `REVENUECAT_ANDROID_API_KEY`), the Google client id
    (`handstrudel.googleWebClientId`) — fail with a `GradleException` that names each missing item and the property
    that supplies it, and says `-Phandstrudel.allowIncompleteRelease=true` builds anyway. Never print a value.
  - With `-Phandstrudel.allowIncompleteRelease=true`: log one warning line per missing item and continue (unsigned
    release, store unavailable, Google button hidden: today's behaviour).
  - Debug tasks, `testDebugUnitTest`, `testReleaseUnitTest`, `lint*` and `:core` tasks must not trigger the guard.
- `docs/android-play-release.md`: update sections 1 and 4 (the guard and flag; products are Pro + the Plus
  subscription only; version 1.0.2 / 3).

**Tests** (`AT/store/`)

- `EntitlementsTest`: `offer` for every known pack id, unknown id → PRO, `scale_pack` → PRO, the three plus-only ids.
- `StoreManagerTest` with `FakePurchasesBackend`: the truth table of 1.5 — nothing; `pro` only; `plus_features`
  only; active Plus subscription (Play id, base-plan id, iOS ids) without the entitlement; legacy `kit_808` only;
  invite-reward promotional `plus_features` + `pro`; `ownsPro` true only with the purchased product; theme loan
  unlocks one premium theme until expiry and not after.
- `LockedSoundTest`: `isLocked` for free, pro-scale, pro-instrument, invalid setup (invalid is never "locked").
  `LockedSoundOffer` title/detail strings for a SoundFont, a synth and an unknown instrument.
  `AT/store/StoreSeamTest.kt` already has these cases against the interface defaults; extend it for `StoreManager`.
- `PurchaseDetailTest`: product id → funnel detail mapping; cancelled purchase records started but not completed.
- Navigator, in `AT/ui/nav/LockedSoundFlowTest.kt` with `AT/ui/nav/NavigatorTestSupport.kt` (`testNavigator`,
  `FakeSessionEngine`, `PRO_SETUP`, a `StoreGate` fake you can flip to unlocked; virtual time with `advanceTimeBy`).
  Replace the test that pins the stub. Locked setup → offer after 350 ms, not shown if a session started meanwhile;
  dismiss while still locked clears the pending action (an action given to `trySharedSound(setup) { … }` never
  runs); dismiss after unlock records the event, starts the sound and runs the waiting action once; an ordinary
  Start while an offer is outstanding does not run the waiting action;
  fallback start (`useCurrentSoundAsFallback = true`) never offers (this test exists).
- Store screen logic as pure functions: card order, Pro card state, `Save N%` (floor, hidden under 5), per-month
  price, trial wording singular/plural, missing price `—`.
- Gradle guard: document in the report the four commands you ran and their results:
  `:app:assembleDebug` (passes), `:app:testDebugUnitTest` (passes), `:app:assembleRelease` with nothing set (fails
  with the message), the same with `-Phandstrudel.allowIncompleteRelease=true` (builds).

**Needs a device**: real Play billing (products load, Pro purchase, Plus monthly/yearly purchase, trial text,
restore, cancel), Manage subscription link, the store closing itself after an unlock, the unlock screen appearing
after the feed sheet closes, cross-platform entitlement (an iOS subscriber signing in on Android).

### 2.2 stage — #106, #108, the engine half of #104

**Change**

- #108
  - `AND/models/MusicTheory.kt`: `enum class ChordVoicing(val raw: String)` with `@SerialName("triad")` /
    `@SerialName("seventh")`, `defaultFor(scaleWheel)`, `displayName`, `chordNameSuffix`, `notes(key, scale, degree)`.
  - `AND/models/SoundSetup.kt`: `val chordVoicing: ChordVoicing? = null` as the **last** constructor property;
    `presetDetails` appends the display name when present. Encoding already omits nulls (`SoundSetupJson`).
  - `AND/engine/StudioEngine.kt` (interface, with defaults so fakes compile): `val chordVoicing: StateFlow<ChordVoicing>`,
    `fun setChordVoicing(voicing: ChordVoicing)`, `fun wheelChordTones(degree: Int): List<Int>`,
    `fun wheelMelodyLanes(degree: Int): List<Int>`, `fun wheelChordName(degree: Int): String`.
  - `AND/engine/HandStrudelEngine.kt`: overrides per mode, the three wheel functions, `currentSoundSetup` writes the
    override only, `applySoundSetup` sets or clears it; every site listed in 1.4 uses the wheel functions.
  - `AND/engine/persistence/EnginePersistence.kt`: key `chordVoicingOverrides` (JSON map mode raw → voicing raw).
  - `AND/engine/modes/ChordMelodyModeController.kt`, `SoundFontModeController.kt`: tone tables from the wheel
    functions; the tables cache key includes the voicing; `melodyLaneCount` = the melody table's size.
  - Rust `core/handstrudel-core/src/chord_melody_mode.rs:756-772`: Grid, Radial and Split use
    `self.last_melody_target_count.max(1)` instead of 9 (Grid drops `current_chord_midi.len().max(9)`). Add Rust
    tests for a 12-lane table. Rebuild the UniFFI bindings (`./gradlew :core:buildRustCore`); the Kotlin API does
    not change.
  - Overlays: `RadialWheelOverlay.kt` (`MELODY_COUNT`), `ChordMelodyZonesOverlay.kt` (`MELODY_LANES`),
    `ScaleWheelOverlay.kt`, `StudioMusic.kt` (`splitChordNames`, `splitMelodyMidis`, `splitChordToneLanes` take the
    voicing), grid overlay chord name with the suffix.
  - `AND/ui/studio/sheet/SoundTab.kt`: the `Chord voicing` row and menu under `Chords` (ids in 1.4).
- #106
  - `AND/ui/studio/common/WheelGeometry.kt`: `Zone.Melody(lane, octave = 0)`; `splitZoneForPoint(..., melodyOctaveBand: Boolean = false)`.
  - `AND/engine/StudioEngine.kt`: `fun scaleTouchEnterMelody(touchId: String, lane: Int, octave: Int) = scaleTouchEnterMelody(touchId, lane)`
    (default), implemented in `HandStrudelEngine` as `lanes[lane] + octave * 12`.
  - `AND/engine/StudioEngineModels.kt`: `ChordMelodyDisplay.touchedMelodyNotes: Set<MelodySubzone>` (keep
    `touchedMelodyLanes` derived from it for the other overlays).
  - `AND/ui/studio/overlays/ScaleWheelOverlay.kt`: pass `melodyOctaveBand = scaleMode`; always draw the note bands
    in Scale mode; light only the touched band; the two accessibility actions on note wedges in Scale mode.
- #104 engine half
  - `AND/models/NoteTrack.kt`: `NoteTrack`, `Note`, `NoteCaptureRole`, `posted`, `learnSong`, `lane`, all limits of 1.1.
  - `AND/engine/notes/PerformanceNoteCapture.kt`; `StudioEngine.noteCapture` (default: a no-op capture).
    Report from `AND/engine/audio/SoundFontEngine.kt` (`noteOn`, `noteOff`, `slide`, `oneShot`),
    `AND/engine/strudel/StrudelBridge.kt` (`noteOn`, `noteOff`, `noteSlide`, `playNote`) and the mode controllers
    (roles as in 1.1). Previews and saved-loop playback report nothing.
  - `StudioEngine.loadLearnSong(song: LearnSong)` (default no-op) next to the id-based one;
    `AND/models/LearnSongs.kt` gains the imported category's use and the emoji.
  - Capture: `AND/capture/drafts/RecordingDraft.kt` (`capturedNotes: NoteTrack?`, `postedNoteTrack`),
    `RecordingDrafts.kt` (`complete` rewrites metadata), `AND/capture/CaptureControllerImpl.kt` (start/stop/cancel),
    `AND/capture/upload/UploadModels.kt` (`VideoPostFields.noteTrack` as `note_track`; `PostSharingOptions.sharedNotes`),
    `AND/capture/upload/VideoUploader.kt` and `CaptureControllerImpl.post` (pass the notes),
    `AND/ui/capture/PostComposerSheet.kt` (the two caption texts in 1.1).
  - Lesson start: `AND/engine/notes/LearnFromPost.kt` — fetch the track with the app's `SupabaseRest`
    (`videos?select=note_track&id=eq.<id>&limit=1`), validate, build the song, switch to Learn, load it; the two error
    strings of 1.1. Call it from `AND/ui/nav/LearnFlow.kt` (yours; `DefaultAppNavigator.kt` is frozen and already does
    `learnToPlay(request) = trySharedSound(request.setup) { learn.begin(request) }`): `begin` starts the load in the
    flow's scope, `onSessionEnded` cancels it, errors go through
    `navigator.showError(DefaultAppNavigator.ALERT_TITLE, …)`.
- Stage also owns the files in `AND/capture/`, `AND/ui/capture/` and `AND/ui/studio/`. The slot calls the Seams agent
  placed there (reply toggle, reply pill, daily hint, daily card, the draft's challenge button) stay where they
  are; do not move or remove them. The reply plumbing of S5 is already in these files (`replyTo` in the draft,
  `reply_to_id` in the fields, `onPosted(videoId, wasReply)`, `PostEvents`, the push milestone call): add
  `noteTrack` next to it with defaults and keep `AT/capture/ReplyPostPlumbingTest.kt` green.
- Hand theme tiles (`AND/ui/studio/sheet/CaptureTab.kt`): lock from `store.isThemeUnlocked(...)`, tag
  `hand-theme-<id>`, state description `Locked` / `Unlocked`, badge text from `lockBadgeText(packId)`.

**Tests** (`AT/models/`, `AT/engine/`, `AT/ui/studio/`, `AT/capture/`; Rust tests in the crate)

- `NoteTrackTest`: validity limits (0 and 601 notes, t 60.0 vs 60.001, d 0, m 128, NaN); `posted` with trim, with
  half speed, ms rounding, minimum duration, 600 cap, ordering; JSON round trip equals the iOS shape (`c` omitted
  when false/absent); a fixture copied from the iOS unit tests if one exists (`ios/HandStrudel/HandStrudelTests`).
- `LearnSongFromTrackTest`: melody preferred; chord-root fallback with the 30 ms grouping; octave folding; re-strike
  drop under 0.125 beats; minimum 0.25 beats; bpm out of range → 100; empty → null.
- `PerformanceNoteCaptureTest`: on/slide/off durations, minimum 0.05, one-shot clamp and 0.3 fallback, `pad*` voices
  are chords, ignored role, cap at 1200 raw notes, `stop()` empty → null.
- `ChordVoicingTest`: defaults per mode; choosing the default clears the override; persistence round trip;
  `wheelMelodyLanes` sizes 9 and 12, dedup on a six-note scale; names with `⁷`; `SoundSetup` JSON omits
  `chordVoicing` by default and round-trips `"seventh"`; `presetDetails` suffix; a setup decoded with
  `chordVoicing` re-encodes with it (extend `AT/models/SoundSetupJsonTest.kt`).
- `WheelTouchOctaveTest` (port of iOS `WheelTouchOctaveTests`): note bands up/base/down, chord bands, rest hole,
  layouts without a band, swapped hands (extend `AT/ui/studio/OverlayGeometryTest.kt`).
- `DraftStoreTest` / `VideoUploaderStateTest`: `capturedNotes` survive save and reload; `note_track` is in the
  submit fields only when the preset is shared; `sharedNotes` rules.
- Rust: wedge index and lane for 12 targets in Split, Radial and Grid.
- `AT/ui/nav/LearnFlowTest.kt` (exists, with `AT/ui/nav/NavigatorTestSupport.kt`): extend it with the lesson load
  — a loaded track switches to Learn and loads the song; both error texts; a session that ends cancels the load;
  a lesson never starts when the sound did not open.

**Needs a device**: the sound of 7ths on every wheel (hand and touch); 12 melody wedges being hittable; octave band
touches in Scale mode and that only the touched band lights; TalkBack actions; a recorded take producing a note
track that a second device can learn; Learn mode timing of an imported lesson; that the Rust change builds for all
four ABIs with the installed NDK.

### 2.3 discovery — #110, #112, feed entry points for #104 and #105

Discovery is the primary owner of `AND/ui/social/feed/` and `AND/social/data/FeedService.kt`.

**Create**

- `AND/social/sound/`: `SoundModels.kt` (`SoundSummary`, `SoundTakeCount`, `SoundTakeOrder`, `SoundPageText`),
  `SoundService.kt` (`sound_summary`, `sound_take_counts`, takes paging with the two cursors),
  `SoundTakeCounts.kt` (80 ms batching, batches of 50, session cache).
- `AND/ui/social/sound/SoundPageScreen.kt` (1.6), `FeedSoundRow.kt`.
- `AND/social/daily/`: `DailySound.kt` (payload with lenient decoding, `isSameDailySound`, milestones,
  `DailySoundFormat`), `DailySoundStore.kt` (`refresh(viewer, maxAgeSeconds)`, `clear()`, `timeLeft`, `isStale`,
  `isTodaysSound(setup)`, `themeLoan: StateFlow<StreakThemeLoan?>` timed on `SystemClock.elapsedRealtime()` from
  `server_now`), `DailyStreakProfile`.
- `AND/ui/social/daily/DailySoundCard.kt`, `DailyStreakStrip.kt`, `DailyTakeHint.kt`; implement the three
  `DiscoverySlots` composables (S2) and `DiscoverySlots.RootEffects()` (refresh on account change with max age 30 s;
  refresh after `PostEvents.published`; push the theme loan into `store.setStreakThemeLoan` and reset the engine's
  hand theme to the first theme when the selected one is no longer unlocked).

**Change**

- `AND/ui/social/feed/FeedCell.kt`, `FeedTab.kt`: the sound row opens the sound page; place the growth slots
  `ReplyCredit` and `ReplyCount` (S2).
- `AND/ui/social/feed/CreatorVideoSheet.kt`: sound card name → sound page (`clip-sound-page`); `ProSoundBadge`
  (`pro-sound-badge`); button `Unlock & play` / `Play this sound` with `Funnel.playThisSoundTapped()`;
  `Learn to play` (`learn-clip-notes`) when `LearnToPlayRequest.from(video) != null`; `Play along`; place the growth
  slots `ChallengeCard` (when `challenged`), `ReplyCredit`, `ReplyWithTakeButton` (hidden when challenged),
  `ReplyStrip` (when `replyCount > 0`); share goes through `GrowthSlots.ShareMenu` (S2). The sheet already takes
  `onStart: ((PerformanceStart) -> Unit)?`, `allowsPlayAlong` and `challenged` (S3): a new action calls
  `onStart(PerformanceStart.Learn(request))` and so on, and is hidden when `onStart` is null. Keep the parameter
  list source-compatible: growth's `AccountTab.kt` calls it.
- `AND/ui/social/feed/PerformanceLibraryScreen.kt`: source-sound actions (`challenge-play-sound`, `This sound uses Pro.`,
  `challenge-learn-notes`).
- `AND/ui/social/feed/PublicCreatorScreen.kt`: place `GrowthSlots.PublicIntroBadge(userId)`. The streak strip is
  already placed in the shared profile header by the Seams agent; you only fill `DiscoverySlots.DailyStreakStrip`.
- `AND/social/data/FeedService.kt:229-237` (comment insert errors): add
  `"ACCOUNT_BANNED" -> throw SocialException("Your account can't comment because it broke the community guidelines. Contact support if you think this is a mistake.")`
  next to `COMMENT_RATE_LIMITED`, with a test in `AT/social/FeedServiceTest.kt`.
- `AND/ui/social/feed/FeedSoundSheet.kt`: delete the sheet; keep `savedName` and `SavePresetButton` (move them to the
  sound page file).
- `AND/ui/social/feed/PerformanceStart.kt`: you own it after the Seams agent adds `Learn` and `Reply`.
- `AND/ui/social/feed/VideoShareSheet.kt`: the shared URL is `GrowthSlots.shareUrl(video)`.
- Locked state everywhere in the feed: `LocalAppServices.current.store.isLocked(setup)`; it must update when the
  store state changes (collect `store.state`).
- Funnel calls: `soundPageOpened`, `playThisSoundTapped` (three sites), `dailySoundOpened`, and in
  `DailySoundStore.refresh` the two comparisons for `dailyTakePosted` and `streakExtended` (same viewer only).

**Tests** (`AT/social/`)

- `SoundPageTextTest`: `1 take`, compact counts, row text with and without key/scale and count.
- `SoundServiceTest` (fake `HttpTransport`, as `AT/social/FeedServiceTest.kt` does): RPC names and bodies; the two
  order strings; both cursor strings with a raw timestamp; ≤ 50 ids per `sound_take_counts` call.
- `SoundTakeCountsTest`: batching, cache, a failed batch does not poison later ones.
- `DailySoundDecodingTest`: full payload; null payload; signed out (no streak); unknown setup → "update" state;
  missing optional fields.
- `DailySoundRulesTest`: `isSameDailySound` (synth vs SoundFont, custom degrees), time formatting (`5h 12m`, `48m`,
  `under a minute`), status and freeze lines for each branch, milestone text for 3, 7, 30, take-count text.
- `DailySoundAllowlistTest`: read `supabase/migrations/20261121040000_daily_sound_streaks.sql` from the test's
  working directory (`../../supabase/...` from `android/app`), parse the block between the two markers, and assert
  every listed SoundFont, waveform, scale and progression exists in the Android catalog **and is free**; and that
  the five theme-loan ids exist in `HandThemes`.
- `StreakThemeLoanTest`: active until expiry on the monotonic clock; device clock changes do not extend it.
- Model: `Video` decodes `has_note_track`, a `videos` row with `note_track`, and the reply columns;
  `LearnToPlayRequest.from` needs notes and a setup, both titles. Both are already covered by
  `AT/social/VideoSeamFieldsTest.kt` (yours from here); extend it when you add fields.

**Needs a device**: sound page layout (3 vs 2 columns at large font), paging and sort switching, opening a take
with the grid as playlist, the daily card on Music home in all states, the countdown reaching zero, the theme loan
unlocking and expiring, the streak strip on profiles, the Pro badge flipping after a purchase.

### 2.4 growth — #113, #116, #119

Growth is the primary owner of `AND/ui/social/account/`, `AND/ui/social/auth/` and `AND/social/AuthManager.kt`.

**Create**

- `AND/social/invite/`: `InviteCode.kt` (normalize, sanitizeTyping, urls, `parse(url)` → `(code, inviteOnly)`),
  `InviteModels.kt` (all types and strings of 1.9), `InviteManager.kt` (state flows `summary`, `intros`, `stats`,
  `introducer`, `pendingCode`, `celebration`, `notice`; `capture`, `setPending`, `accountChanged`, `redeem`,
  `searchIntroducers`, `loadSummary`, `refreshRewards`, `finishCelebration`, `shareUrl(video)`, `postPublished`).
  Pending code is stored in the app prefs store under `invite.pendingCode`.
- `AND/ui/social/invite/`: `InviteFriendsCard.kt`, `IntroducerEntry.kt`, `InviteRewardSheet.kt`,
  `PublicIntroBadge.kt`, `InviteRootHost.kt` (the `Invite` alert, the reward sheet, refresh on foreground).
- `AND/social/replies/ReplyService.kt` (`replies(to)`), `ChallengeLink.kt` (url, message).
- `AND/ui/social/replies/`: `ReplyCreditButton.kt`, `ReplyStrip.kt`, `ChallengeCard.kt`, `ReplyingToPill.kt`,
  `PostAsReplyToggle.kt`, `ShareMenu.kt`.
- `AND/social/moderation/`: `ModerationModels.kt`, `ModerationService.kt`, `ModerationAccess.kt`.
- `AND/ui/social/moderation/`: `ModerationScreen.kt`, `ModerationDetailScreen.kt`, `ModerationLogScreen.kt`
  (Media3 player for posts; signed URLs from `moderation-media`, public URLs for visible items).
- Implement every `GrowthSlots` member (S2) by delegating to the files above.

**Change**

- `AND/ui/nav/ReplyFlow.kt` (yours; `DefaultAppNavigator.kt` is frozen and delegates to it): already complete.
  `start(request)` = `Funnel.replyStarted()` then `trySharedSound(request.setup) { target = request.target }`; the
  target is cleared when the session stops and by `cancel()`. Change it only where the Swift disagrees.
- Invite links: from `GrowthLaunch.start` (`AND/app/launch/GrowthLaunch.kt`), set `LinkHooks.inviteCapture` (S7) to a function that calls
  `InviteManager.capture(url)` and returns true for an invite-only link. `Funnel.challengeLinkOpened()` is already
  called by the navigator. You own `AND/app/DeepLinkRouter.kt` and `AND/social/model/PerformanceLink.kt` after the
  Seams agent; keep their tests complete.
- `AND/ui/social/auth/ProfileSetupSheet.kt`: `IntroducerEntry` and the redeem-before-save flow of 1.9.
- `AND/ui/social/account/AccountTab.kt`, `AccountSettings.kt`: `InviteFriendsCard`; the `Moderation` menu row
  (only when `ModerationAccess.isModerator`); pull-to-refresh also reloads the invite summary.
- The banned-commenter message (1.12 item 12) is mapped in `AND/social/data/FeedService.kt`, which is discovery's:
  discovery adds the case (2.3). You check the visible result in your device list.
- Upload ban message: confirm `AND/capture/upload/VideoUploader.kt` shows the server's `error` text for a 403 from
  `sign-upload` / `publish-upload` (it has `FunctionHttpException.detail`); if it falls back to the generic text,
  report it to stage with the exact line.
- Draft editor's published row (`AND/ui/capture/DraftEditor.kt`, stage's file): the Seams agent placed
  `GrowthSlots.DraftChallengeButton(videoId)` next to `View post`; you implement it (`draft-challenge-friend`).
- Funnel calls: `inviteLinkShared`, `inviteCodeRedeemed`, `replyPosted` (collect
  `PostEvents.published` where `wasReply`), `challengeLinkShared`. `replyStarted` and `challengeLinkOpened` are
  already called (S1).
- After a reward row arrives: `services.store.refresh()` before showing the sheet.

**Tests** (`AT/social/`, `AT/app/`)

- `InviteCodeTest`: normalize (case, spaces, length, excluded characters 0, 1), sanitizeTyping, the three link forms,
  invite-only vs watch-with-invite, a non-invite URL → null.
- `InviteTextTest`: every string in 1.9 with its singular/plural and with/without username variants; share text
  both variants ends with the URL; `nextMilestoneText` at 0, 1, 4, 5, 24, 25.
- `InviteManagerTest` (fake transport): capture when signed out (notice, pending kept), capture when ready (redeem,
  accepted and each rejection), `redeem` sends only one argument, `shareUrl` for own / other / limit-reached,
  account change clears state, the refresh sequence calls the function then the RPC then `store.refresh()`.
- `PerformanceLinkTest` (extend `AT/app/DeepLinkRouterTest.kt`): `…/watch?v=<id>&reply=1` → Challenge,
  `handstrudel://reply/<id>` → Challenge, `reply=0` → Watch, duplicate `v` still rejected, a watch link with
  `&invite=CODE` still parses as Watch. These cases are already there (`challengeLinks`, `challenge`); add only
  what is missing.
- `ReplyTakeTest`: `ReplyTakeRequest.from` rules; `ChallengeLink` url (lowercase uuid, `reply=1`) and both messages;
  strip title singular/plural and the `max` rule; draft JSON keeps `replyTo`; submit fields carry `reply_to_id` only
  when the toggle is on. Already covered, do not duplicate: `ReplyTakeRequest.from`
  (`AT/social/VideoSeamFieldsTest.kt`, discovery's) and the draft JSON and submit fields
  (`AT/capture/ReplyPostPlumbingTest.kt`, stage's).
- Navigator: reply target set only once the session runs; cleared on stop; dropped when the session cannot start;
  kept through the unlock screen. The first three are in `AT/ui/nav/ReplyFlowTest.kt` (yours). The last needs
  store's `LockedSoundFlow` and is covered by store's test of a waiting action surviving the unlock (2.1).
- `ModerationModelsTest`: decoding of queue rows (all four states), report summary strings, log summaries for all
  five actions and for user/post/comment targets, error mapping for the five codes, note trimming → null.
- `ModerationServiceTest`: RPC names and parameter names for every call; `moderation-media` body, ≤ 50 ids, dedup.

**Needs a device**: the system share sheet content for Invite and Challenge; opening each link form from another
app (and App Links, which also need the owner's `assetlinks.json`); the reward sheet after a real grant; the
introducer search while typing; moderation video playback of a hidden post through signed URLs; the reply pill
over the stage; a full reply round trip between two accounts.

### 2.5 platform — #111, #118, and everything under `supabase/`

**Backend** (two new migrations; timestamps must be unique and later than `20261121070000`, and you must re-check
against `origin/main` and `origin/release/1.0.2` just before you finish; suggested names below)

- `supabase/migrations/20261201000000_android_push_tokens.sql`
  - `alter table public.device_tokens add column platform text not null default 'ios' check (platform in ('ios','android'))`.
  - Replace the token check with a per-platform one: iOS keeps `^[0-9a-f]{64,200}$`; Android
    `^[A-Za-z0-9_:\-]{32,4096}$`.
  - Drop `register_device_token(text, text)` and create
    `register_device_token(p_token text, p_environment text, p_platform text default 'ios')` with the same body,
    except: lowercase the token only for iOS; store `platform`; Android rows always store environment
    `'production'` whatever is passed. Same grants, same 10-token cap, same `SIGN_IN_REQUIRED`. A 2-argument
    named call from an iOS client still resolves to it (the same technique `record_app_usage_event` used in
    `20261121070000`).
  - Drop and recreate `claim_push_notifications(batch_size int default 100, apns_environment text default 'production')`
    returning the existing columns **plus** `android_tokens text[]` as the last column. `tokens` holds iOS tokens for
    the given environment (unchanged); `android_tokens` holds the recipient's Android tokens regardless of the
    environment argument. A notification is skipped as "no device" only when both are empty. Check every
    "has a device" test in `push_internal.*` and include Android tokens there too. Same grants (service role only).
  - Keep column grants and RLS on `device_tokens` equivalent (select/delete own).
- `supabase/migrations/20261201010000_app_diagnostics_android.sql`
  - Replace the `platform` check on `public.app_diagnostics` with `platform in ('ios','android')`. No new kinds.
    Nothing else changes (grants, policies, sizes).
- `supabase/functions/send-push/index.ts`, `supabase/functions/_shared/push-dispatch.ts`, new
  `supabase/functions/_shared/fcm.ts` (+ `fcm_test.ts`)
  - Transports are independent. APNs is configured when all five `APNS_*` values are set; FCM when
    `FCM_PROJECT_ID`, `FCM_CLIENT_EMAIL` and `FCM_PRIVATE_KEY` are set (the three fields of a Firebase service-account
    key; accept `\n`-escaped newlines in the key). `PUSH_DISPATCH_SECRET` stays required. Neither transport
    configured → 500 as today. One configured → run with it; tokens of the other platform are left alone (not
    removed) and do not count as delivered.
  - FCM HTTP v1: access token from a service-account JWT (RS256; `iss` = `sub` = client email, `aud`
    `https://oauth2.googleapis.com/token`, scope `https://www.googleapis.com/auth/firebase.messaging`, 1 hour),
    exchanged at `https://oauth2.googleapis.com/token` (`grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer`),
    cached until 5 minutes before expiry, invalidated on a 401.
  - Send: `POST https://fcm.googleapis.com/v1/projects/<project>/messages:send` with
    `{"message": {"token": "<token>", "data": {"title", "body", "kind", "link"?, "collapse"?},
    "android": {"priority": "HIGH", "ttl": "86400s", "collapse_key"?: "<collapse id>"}}}`. Data-only on purpose: the
    app builds the notification itself, so a tap always carries the link and kind. All data values are strings.
    Title/body/link/collapse id come from the existing `pushMessage(n)`; do not duplicate the copy.
  - Outcomes: 200 → sent. 404 or `UNREGISTERED`, 400 `INVALID_ARGUMENT` naming the token, 403 `SENDER_ID_MISMATCH` →
    remove the token. 401 → refresh the access token once and retry. Anything else → failed with
    `FCM <status> <error status>`.
  - `dispatch()` delivers a notification to `tokens` through APNs and to `android_tokens` through FCM; it is
    delivered if any device accepted it. `removeTokens` deletes by token for both. A row without `android_tokens`
    (the function deployed before the migration) is treated as having none, so either deploy order is safe.
  - `supabase/functions/.env.example`: add the three `FCM_*` names with a one-line comment. No values.
  - `supabase/README.md`: push section gains the FCM setup and the new claim column.
- Tests that must keep passing and be extended:
  - `supabase/tests/database/push_notifications.test.sql` (44 tests today): keep every existing assertion; add —
    an Android token registers with mixed case preserved; an Android-shaped token is rejected for platform `ios`
    and a hex-but-short token for `android`; unknown platform rejected; the 2-argument call still works;
    `claim_push_notifications` returns Android tokens in `android_tokens` and not in `tokens`; a recipient with only
    an Android token is claimed, not skipped; sign-out delete of an Android token by its owner. Update `plan(n)`.
  - `supabase/tests/database/crash_diagnostics_funnel.test.sql` (26 today): an `android` row inserts; an unknown
    platform is rejected. Update `plan(n)`.
  - `supabase/functions/_shared/push-dispatch_test.ts` and new `fcm_test.ts` (run with
    `node --import ./supabase/functions/_shared/node-deno-test-shim.mjs --test <file>`): request shape, each outcome,
    token refresh on 401, APNs-only, FCM-only and both-configured dispatch, dead Android token removal.
  - Run `supabase test db supabase/tests/database` locally if the CLI and Docker are available; if not, say so and
    list exactly which statements you could not execute. The workflow `.github/workflows/database-tests.yml` runs
    them on any `supabase/**` change.
- `scripts/diagnostics-report.mjs`: select and print `platform`, add `--platform ios|android`, and build Android
  signatures from the Android payload (below) instead of `callStackTree`. Keep its existing tests green.

**Android: Firebase and push** (`AND/push/`)

- Gradle: already done by the seams commits (3.4). `implementation("com.google.firebase:firebase-messaging:24.1.0")`
  is in the platform block; **no** `google-services` plugin and no `google-services.json` (the build works without
  either). 24.1.0 resolves and builds with Kotlin 2.0.21 / AGP 8.7.0. `build.gradle.kts` is store's file: do not
  edit it.
- BuildConfig fields from Gradle properties (env fallbacks in brackets), all default empty; already declared:
  `FIREBASE_PROJECT_ID` (`handstrudel.firebaseProjectId`, `FIREBASE_ANDROID_PROJECT_ID`),
  `FIREBASE_APP_ID` (`handstrudel.firebaseAppId`, `FIREBASE_ANDROID_APP_ID`),
  `FIREBASE_API_KEY` (`handstrudel.firebaseApiKey`, `FIREBASE_ANDROID_API_KEY`),
  `FIREBASE_SENDER_ID` (`handstrudel.firebaseSenderId`, `FIREBASE_ANDROID_SENDER_ID`).
- `PushConfig.isConfigured` = all four non-blank. When false: never touch Firebase classes that need an app, never
  ask for the notification permission on behalf of push, `PushRegistrar` stays the no-op. No log spam, no crash.
- `FirebaseBootstrap.initIfConfigured(context)`: `FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
  .setProjectId(..).setApplicationId(..).setApiKey(..).setGcmSenderId(..).build())` once per process, called from
  `PlatformLaunch.onApplicationCreate` (`AND/app/launch/PlatformLaunch.kt`; `HandStrudelApplication` is frozen).
- Manifest: already done (3.4): the messaging service, auto-init off, `FirebaseInitProvider` removed.
  `AND/push/HandStrudelMessagingService.kt` exists as an empty service; fill it.
- `FcmPushRegistrar : PushRegistrar` (seam S6):
  - `accountChanged(userId)`: remember the account; when signed in and notifications are enabled for the app, fetch
    the FCM token and call `register_device_token` with `{p_token, p_environment: "production", p_platform: "android"}`.
  - `signingOut()`: delete `device_tokens?token=eq.<token>` with the still-valid session, then forget the token.
  - `askAfterMilestone()`: signed in, flag `pushPermissionAsked` not set → set it, wait 800 ms, and on API 33+ ask
    `POST_NOTIFICATIONS` through `AppNavigator.requestPermission`; on grant (or API < 33) register the token.
  - `HandStrudelMessagingService.onNewToken` → register again when signed in.
  - Install it as `Push.registrar` in `PlatformLaunch.start` when `PushConfig.isConfigured`, then call
    `accountChanged(services.auth.userId.value)` once: the session may have been restored before the hook ran.
    The navigator for `requestPermission` is `(app as HandStrudelApplication).navigator`, fetched at the moment of
    asking, never inside `start`.
- `HandStrudelMessagingService.onMessageReceived`: build the notification from `data` (`title`, `body`), channel id
  `activity` (name `Activity`, description `Play-alongs, replies, likes, comments, new posts and challenges`;
  Android-only strings), group by `kind`, tag = `collapse` when present (so likes on one post replace each other),
  auto-cancel, content intent = `ACTION_VIEW` on `MainActivity` with `data = link` (only when
  `PerformanceLink.parse(link) != null`; otherwise the plain launcher intent) and the extra
  `handstrudel.push.kind = kind`. Shown in the foreground too.
- `PlatformLaunch.onIntent(intent)` (`MainActivity` is frozen and calls it once for every intent it routes,
  before the link opens): when the intent carries `Push.EXTRA_KIND` (`handstrudel.push.kind`), call
  `Funnel.notificationOpened(kind)`. The normal deep-link path then opens the link.
- `AND/push/NotificationPreferences.kt` + `NotificationPreferencesService.kt` (select and upsert as in 1.7), and
  `AND/ui/settings/NotificationSettingsScreen.kt` (1.7 item 2) exposed through `PlatformSlots.NotificationSettingsSheet`;
  `PlatformSlots.notificationsAvailable` returns `PushConfig.isConfigured`: a build without Firebase values can
  never receive a push, so it does not show the row.

**Android: funnel and diagnostics**

- `AND/app/AppAnalytics.kt`: `record(event, detail: String? = null)`, `recordOnce(event, key)`, `setMarker`,
  `hasMarker` with the iOS key prefixes (`appUsageAnalyticsOnce.`, `appUsageAnalyticsMarker.`); once-flags are set
  even when opted out; `UsageEventSender.payload(event, detail)` adds `p_detail` only when non-null; the purchase and
  notification detail enums with their mapping (`AppAnalytics.PurchaseProduct`, `NotificationKind`).
- `AND/app/Funnel.kt`: it exists, complete, and is yours from here; install the real `FunnelRecorder` in
  `PlatformLaunch.start`. `AppServices` (frozen) builds analytics through
  `DefaultAppAnalytics.create(prefs, prefsStore)` in your `AppAnalytics.kt`: change the construction there (S1).
  New members on the `AppAnalytics` interface need default bodies.
- `AND/ui/settings/UsageAnalyticsScreen.kt`: the new footer text (1.11).
- `AND/diagnostics/CrashDiagnostics.kt` (+ `DiagnosticsUploader.kt`, `DiagnosticsStore.kt`):
  - `start(app)` from `PlatformLaunch.onApplicationCreate` (the first thing `HandStrudelApplication.onCreate`
    does), before anything else of ours:
    install an uncaught-exception handler that writes one pending row **synchronously to a file** and then calls the
    previous handler; on API 30+ read `getHistoricalProcessExitReasons` since the last seen timestamp (stored in
    prefs) and add rows for `REASON_CRASH_NATIVE` → kind `crash`, `REASON_ANR` → kind `hang`. Skip `REASON_CRASH`
    (the handler already recorded it). Then `flushPending()` off the main thread.
  - Row fields: `platform = "android"`; `app_version` / `build` = the version name and code of the process that
    died (the handler stamps its own; for exit reasons use the values saved at the previous launch), filtered to
    `[0-9A-Za-z.-]`, 32 chars; `os_version` = `Android <release> (API <n>)`; `device_model` =
    `<manufacturer> <model>`, 64 chars; `summary` ≤ 200, e.g. `java.lang.IllegalStateException at <top app frame>`,
    `ANR`, `native crash`.
  - Payload (object): `{"source": "uncaught_exception"|"exit_info", "reason"?, "exception"?: {"type", "causes": [type…]},
    "thread"?, "frames": ["class.method(File.kt:12)", …], "anrTrace"?: "<main thread section only>"}`.
    No exception messages. Cap at 48 000 bytes of compact JSON: drop `anrTrace` beyond the main thread, then cut
    `frames` to 64, 32, 16, then drop them; set `truncated`.
  - Opt-in, pending file, retry and discard rules exactly as 1.11. At most 50 pending rows.
  - Debug builds only (`BuildConfig.DEBUG`, registered at runtime like `AND/engine/debug/EngineDebugReceiver.kt`, no
    manifest entry): `adb shell am broadcast -a com.handstrudel.debug.DIAGNOSTICS -p com.handstrudel.app --es cmd crash`
    throws on the main thread; `--es cmd anr` blocks the main thread for 15 s. The device checklist uses them.
- Release minification: stack frames in release builds are obfuscated. Keep line numbers
  (`-keepattributes SourceFile,LineNumberTable` and `-renamesourcefileattribute SourceFile` in
  `android/app/proguard-rules.pro`) and write a new `docs/android-push-diagnostics.md` (Firebase properties, the
  `FCM_*` secrets, and that the owner must keep each release's `mapping.txt` to read crash reports).
  `docs/android-play-release.md` is store's; do not edit it.

**Tests** (`AT/app/`, `AT/push/`, `AT/diagnostics/`)

- `FunnelAllowListTest`: read `supabase/migrations/20261121070000_crash_diagnostics_funnel.sql` and assert every
  `AppAnalyticsEvent.raw` is in the SQL allow-list and vice versa, and the same for both detail lists.
- `AppAnalyticsTest` (extend): nothing sent when opted out; payload with and without `p_detail`; `recordOnce` sends
  once and sets the flag while opted out; `postPublished` with and without the invited marker; unknown push kind →
  `other`; unknown product id → nothing; every `Funnel` function maps to the expected event (table-driven).
  `AT/app/FunnelTest.kt` already has the table, both detail mappers and `postPublished` against a recording
  `FunnelRecorder`; test your recorder's own rules (opt-out, once-flags, markers, payload) on top of it.
- `PushConfigTest`: any blank value → not configured; the no-op registrar does nothing and never throws.
- `FcmPushRegistrarTest` (fake token source, fake transport, fake clock): register on sign-in when enabled; nothing
  when notifications are off; `askAfterMilestone` only once, only signed in, 800 ms; sign-out deletes then forgets;
  token refresh re-registers; RPC body has the three parameters.
- `PushNotificationContentTest`: data → title/body/tag/group; invalid link → launcher intent; kind extra present.
- `NotificationPreferencesTest`: defaults all true; column list; upsert conflict target; optimistic revert.
- `CrashDiagnosticsTest`: row building; version filtering; no message text anywhere in the payload; each capping
  stage; pending store cap 50; 2xx and 4xx clear, 5xx and IOException keep; opted out → nothing written and
  pending deleted; exit-reason mapping (inject a list; do not call the framework).

**Needs a device and the owner's Firebase project**: token registration end to end; delivery in foreground,
background and after reboot; tap → post / comments; like collapsing; the permission prompt timing on Android 13+;
sign-out stopping pushes; a real crash and a real ANR producing rows; release-build stack frames being readable
with `mapping.txt`; `send-push` against real FCM.

## 3. Ownership and seams

This section describes the code as it is on `android/1.0.2` after the seams commits. Every stub below is in the
tree, and `:app:assembleDebug` and `:app:testDebugUnitTest` pass with all of them empty. The first draft of this
section used marked blocks inside shared files; checking it against the code showed that several workstreams
would have edited the same few lines of the same files, so the design changed in one way: **wherever two
workstreams had to add to one existing file, that file now calls one file per workstream and is frozen.**
The differences from the first draft are listed in 3.5.

### 3.1 Who owns what

One owner per file. Nobody else edits it. **Frozen** means nobody edits it during this run: the seams commits put
a hook, a slot or a delegate in it, and the owner of that hook fills its own file. If a frozen file or another
owner's file blocks you, leave `// TODO(<owner>): …` at your call site and report it; do not edit the file.

| File or package | Owner | Notes |
|---|---|---|
| `AND/app/AppServices.kt`, `AND/app/HandStrudelApplication.kt`, `AND/ui/MainActivity.kt`, `AND/ui/HandStrudelApp.kt` | frozen | They already call the launch hooks and the root hosts (3.2 "Launch hooks", S2, S4). No new `AppServices` fields. |
| `AND/app/launch/PlatformLaunch.kt` | platform | Three hooks: application create, services ready, every routed intent. |
| `AND/app/launch/StoreLaunch.kt`, `StageLaunch.kt`, `DiscoveryLaunch.kt`, `GrowthLaunch.kt` | store, stage, discovery, growth | One `start(app, services)` each. |
| `AND/ui/nav/AppNavigator.kt`, `AND/ui/nav/DefaultAppNavigator.kt`, `AND/ui/nav/DestinationTabs.kt` | frozen | S3, S7. |
| `AND/ui/nav/LockedSoundFlow.kt` | store | The navigator's locked-sound half. Stub. |
| `AND/ui/nav/LearnFlow.kt` | stage | The navigator's lesson half. Stub. |
| `AND/ui/nav/ReplyFlow.kt` | growth | The navigator's reply half. Complete. |
| `AND/app/DeepLinkRouter.kt`, `AND/social/model/PerformanceLink.kt`, `AND/app/LinkHooks.kt`, `AND/social/model/ReplyTake.kt` | growth | S7. Complete; growth installs `LinkHooks.inviteCapture` from `GrowthLaunch`. |
| `AND/app/Funnel.kt`, `AND/app/AppAnalytics.kt` | platform | S1. `DefaultAppAnalytics.create` is what `AppServices` calls. |
| `AND/app/AppPrefs.kt`, `Links.kt`, `Share.kt`, `ReviewPrompt.kt`, `DebugFakeSocial.kt` | frozen | Need a stored flag? Use your own key in `SharedPrefsStore(app)` (the same file the app prefs use). |
| `android/app/build.gradle.kts` | store | Store edits `versionCode`/`versionName` and the `store (release config)` block. Platform's entries are already there (3.4). Nobody else edits the file. |
| `android/app/src/main/AndroidManifest.xml` | frozen | Link hosts and platform's push entries are already there (3.4). |
| `android/app/proguard-rules.pro` | platform | |
| `.github/workflows/**`, `CLAUDE.md`, this document | frozen | Report disagreements with this document; do not edit it. |
| Strings | the owner of the file that shows them | Kotlin literals; no shared strings file. |
| Feed composables `AND/ui/social/feed/**` | discovery | Discovery places growth's feed slots in these files itself. |
| `AND/social/data/**` (`FeedService.kt`, feed ranking, navigation, playback, `ProfileImageStore.kt`), `AND/social/SocialEntryPoints.kt` | discovery | Except `SupabaseRest.kt` (frozen). The push call in `FeedService.setFollowing` stays. Growth's and platform's services are new files in their own packages. |
| `AND/social/model/**` | discovery | Except `ReplyTake.kt` and `PerformanceLink.kt` (growth). |
| `AND/capture/**`, `AND/ui/capture/**` | stage | `AND/capture/PostEvents.kt` is frozen. Slot calls in the composer, the stage overlay and the draft editor stay where they are. |
| Account screens `AND/ui/social/account/**`, `AND/ui/social/auth/**`, `AND/social/AuthManager.kt` | growth | The `Notifications` row, its sheet call, the streak-strip slot and the push calls in `AuthManager` stay. |
| `AND/ui/studio/**` (control sheet, Music home, Stage, overlays) | stage | The daily-card slot on Music home stays. |
| `AND/engine/**`, `AND/models/**`, `core/**`, `android/core/**` | stage | |
| `AND/store/**`, `AND/ui/store/**`, `docs/android-play-release.md` | store | |
| `AND/push/**`, new `AND/diagnostics/**`, `AND/ui/settings/**`, `supabase/**`, `scripts/diagnostics-report.mjs`, new `docs/android-push-diagnostics.md` | platform | |
| `AND/ui/slots/DiscoverySlots.kt` | discovery | Signatures frozen (S2). |
| `AND/ui/slots/GrowthSlots.kt` | growth | Signatures frozen. |
| `AND/ui/slots/PlatformSlots.kt` | platform | Signatures frozen. |
| `AND/ui/store/StoreEntryPoints.kt` | store | Signatures frozen (S4). |
| New `AND/social/sound/**`, `AND/social/daily/**`, `AND/ui/social/sound/**`, `AND/ui/social/daily/**` | discovery | |
| New `AND/social/invite/**`, `AND/social/replies/**`, `AND/social/moderation/**`, `AND/ui/social/invite/**`, `AND/ui/social/replies/**`, `AND/ui/social/moderation/**` | growth | |
| `AND/social/SupabaseProvider.kt`, `AND/social/data/SupabaseRest.kt`, `AND/social/AuthSession.kt`, `AND/social/SocialConfig.kt`, `AND/common/**`, `AND/ui/common/**`, `AND/ui/theme/**`, `AND/ui/social/comments/**`, `AND/ui/social/SocialUi.kt` | frozen | `SupabaseRest.Query` already has `ilike` and `upsert`; `Serializers.kt` already has `JsonPresenceSerializer`. |
| Tests `AT/**` | same owner as the code under test | See the test table below. |

**Tests.** Prefer a new file, in the test package that mirrors your code's package.

| Test file | Owner | Notes |
|---|---|---|
| `AT/ui/nav/NavigatorTestSupport.kt` | frozen | `FakeSessionEngine`, `FREE_SETUP`, `PRO_SETUP`, `INVALID_SETUP`, `navigatorServices(...)`, `TestScope.testNavigator(...)`. Use it for navigator tests. |
| `AT/ui/nav/NavigatorSessionSeamTest.kt` | frozen | The pending action, link routing, interface defaults. |
| `AT/ui/nav/LockedSoundFlowTest.kt` | store | Its first test pins the stub (the 1.0.1 error); store replaces it with the real flow. |
| `AT/ui/nav/LearnFlowTest.kt` | stage | |
| `AT/ui/nav/ReplyFlowTest.kt` | growth | |
| `AT/app/FunnelTest.kt`, `AT/app/AppAnalyticsTest.kt` | platform | `FunnelTest` already covers every function, both detail mappers and `postPublished`. |
| `AT/app/DeepLinkRouterTest.kt` | growth | Already covers the challenge link forms. |
| `AT/store/**` | store | `StoreSeamTest` covers the `StoreGate` defaults, the offer texts and the loan clock. |
| `AT/capture/**`, `AT/engine/**`, `AT/models/**`, `AT/ui/studio/**` | stage | `AT/capture/ReplyPostPlumbingTest.kt` covers the reply target in the draft and the submit fields. |
| `AT/social/VideoSeamFieldsTest.kt`, `AT/social/SocialModelSeamTest.kt`, `AT/social/SocialLogicTest.kt`, `AT/social/FeedServiceTest.kt`, `AT/ui/social/feed/**` | discovery | `VideoSeamFieldsTest` covers the new `Video` fields and both request builders. |
| `AT/social/AuthSessionExpiryTest.kt` | growth | It tests `AuthManager`'s session rule. |
| `AT/social/SocialTestSupport.kt`, `AT/social/SupabaseRestQueryTest.kt`, `AT/app/CreatorReviewMilestonesTest.kt`, `AT/ui/social/RelativeTimeTest.kt`, `AT/ui/theme/**` | frozen | `fakeRest` lives in `SocialTestSupport.kt`; add helpers in your own support file. |

**Services.** Do not add fields to `AppServices` or `SocialServices`. Each workstream that needs long-lived objects
creates one holder in its own package (`DiscoveryServices`, `GrowthServices`, `PlatformServices`, `StoreServices` if
needed), built lazily from `SocialServices.current` (null when social is not configured: the feature then shows
nothing) and `LocalAppServices`. If it must run at launch, start it from your launch hook.

**Shared interfaces.** A member you add to an interface that other code implements must have a default body, or
another owner's file stops compiling after the merge. Implementations outside the owner's package today:
`StoreGate` in `AND/engine/debug/EngineDebugReceiver.kt` (stage) and in tests; `AppNavigator` in tests;
`StudioEngine` through the reflection proxy in `NavigatorTestSupport.kt` (unknown members answer null, false or 0).

**Signatures other owners already call.** Keep them source-compatible (add parameters only with defaults, after
the existing ones or by name):

| Signature | Owner | Called from |
|---|---|---|
| `StoreScreen(onDismiss = …)` | store | stage's `AND/ui/studio/sheet/ControlSheet.kt` |
| `PaywallSheet(packId = …, onDismiss = …)` | store | stage's `AND/ui/studio/common/StudioComponents.kt` |
| `StoreManager.create(app)`, `DefaultAppAnalytics.create(prefs, prefsStore)`, `HandStrudelEngine(app)`, `CaptureControllerImpl(app, prefs, engine, store, auth, analytics, reviewPrompt)` | store, platform, stage, stage | the frozen `AppServices.create` |
| `UsageAnalyticsScreen(onDismiss = …)` | platform | growth's `AccountTab.kt`, the frozen `HandStrudelApp.kt` |
| `CreatorVideoSheet(video, onDismiss, onStart, allowsPlayAlong, challenged, allowsSharing, playlist, notification, onNotificationRead)` | discovery | growth's `AccountTab.kt`, `SocialEntryPoints` |
| `CreatorProfileHeader(...)` | growth | discovery's `PublicCreatorScreen.kt` |
| `CaptureControllerImpl.post(...)`, `VideoUploader.post(...)`, `RecordingDrafts.begin(...)` | stage | tests in `AT/capture/**` call them by name; add `noteTrack` after `replyTo` with a default |

### 3.2 Seams

Every seam below exists with the default shown, so every branch compiles and behaves like 1.0.1 until the owner
fills it in. "Owner" implements; "callers" only call.

#### Launch hooks — one file per workstream; callers are three frozen files

`AND/app/launch/`

```kotlin
object PlatformLaunch {
    /** `HandStrudelApplication.onCreate`, before anything else of ours. Crash handler, Firebase init.
     *  Do not touch `app.services` or `app.navigator` here: both are lazy. */
    fun onApplicationCreate(app: Application) = Unit
    /** End of `AppServices.create`, first of the five. `Funnel.recorder`, `Push.registrar`. */
    fun start(app: Context, services: AppServices) = Unit
    /** `MainActivity`, once for every intent it routes (launch and `onNewIntent`), before its link is opened.
     *  `Push.EXTRA_KIND` → `Funnel.notificationOpened(kind)`. */
    fun onIntent(intent: Intent?) = Unit
}
object StoreLaunch     { fun start(app: Context, services: AppServices) = Unit }
object StageLaunch     { fun start(app: Context, services: AppServices) = Unit }
object DiscoveryLaunch { fun start(app: Context, services: AppServices) = Unit }
object GrowthLaunch    { fun start(app: Context, services: AppServices) = Unit }
```

- Order in `AppServices.create`: platform, store, stage, discovery, growth, once per process,
  with the finished `AppServices`. Platform is first so the funnel recorder is installed before anyone records.
- The navigator does not exist yet during `start` (`HandStrudelApplication.navigator` is lazy and needs the
  services). Reach it later, from inside a callback, as `(app as HandStrudelApplication).navigator`.
- `SocialServices` is created earlier in `AppServices.create`, so a restored session may already have called
  `Push.registrar.accountChanged` on the no-op registrar. Platform: after installing the real registrar, call
  `accountChanged(services.auth.userId.value)` once yourself.
- Keep `start` cheap: no network and no disk on the calling thread.
- `MainActivity.handleDeepLink` is now
  `PlatformLaunch.onIntent(intent); DeepLinkRouter.urlFrom(intent)?.let(navigator::openLink)`.
  It runs for the launch intent only on a fresh start (`savedInstanceState == null`) and for every new intent.

#### S1 Funnel — owner platform; callers everyone

`AND/app/Funnel.kt` (complete, pure Kotlin)

```kotlin
package com.handstrudel.app

interface FunnelRecorder {
    fun record(event: AppAnalyticsEvent, detail: String? = null) = Unit
    fun recordOnce(event: AppAnalyticsEvent, key: String) = Unit
    fun setMarker(key: String) = Unit
    fun hasMarker(key: String): Boolean = false
    object None : FunnelRecorder
}

/** One function per iOS `Funnel` function (`iOS/App/Funnel.swift`). Safe to call from any thread, before
 *  the recorder is installed, and when Usage Analytics is off. */
object Funnel {
    @Volatile var recorder: FunnelRecorder = FunnelRecorder.None

    fun storeViewed()                               // store_viewed
    fun purchaseStarted(productId: String)          // purchase_started + detail; unknown id sends nothing
    fun purchaseCompleted(productId: String)        // purchase_completed + detail
    fun restoreTapped()                             // restore_tapped
    fun inviteLinkShared()                          // invite_link_shared
    fun inviteCodeRedeemed()                        // setMarker("invite_code_redeemed"), then invite_code_redeemed
    fun replyStarted()                              // reply_started
    fun replyPosted()                               // reply_posted
    fun challengeLinkShared()                       // challenge_link_shared
    fun challengeLinkOpened()                       // challenge_link_opened
    fun dailySoundOpened()                          // daily_sound_opened
    fun dailyTakePosted()                           // daily_take_posted
    fun streakExtended()                            // streak_extended
    fun soundPageOpened()                           // sound_page_opened
    fun playThisSoundTapped()                       // play_this_sound_tapped
    fun notificationOpened(pushType: String?)       // notification_opened + detail (unknown or null → "other")
    fun firstNotePlayed()                           // first_note (parity only; see below)
    fun postPublished()                             // recordOnce(first_post_published, "first_post_published");
                                                    // if hasMarker("invite_code_redeemed"):
                                                    // recordOnce(invited_first_post, "invited_first_post")

    fun purchaseDetail(productId: String): String?  // mapping in 1.5; null for anything else
    fun notificationDetail(pushType: String?): String // allow-list in 1.7; else "other"
}
```

- `AppAnalyticsEvent` in `AND/app/AppAnalytics.kt` has the 20 new entries, in the iOS order: `locked_sound_tapped,
  locked_sound_unlocked, store_viewed, purchase_started, purchase_completed, restore_tapped, invite_link_shared,
  invite_code_redeemed, invited_first_post, reply_started, reply_posted, challenge_link_shared,
  challenge_link_opened, daily_sound_opened, daily_take_posted, streak_extended, sound_page_opened,
  play_this_sound_tapped, notification_opened, first_post_published`.
- Platform implements `FunnelRecorder` (detail, once-flags, markers, 2.5) and sets `Funnel.recorder` in
  `PlatformLaunch.start`. `AppServices` builds analytics with `DefaultAppAnalytics.create(prefs, prefsStore)`, which
  lives in platform's `AppAnalytics.kt`: change what it builds there (for example a sender that takes a detail, or
  `DefaultAppAnalytics` implementing `FunnelRecorder`, so the hook is
  `Funnel.recorder = services.analytics as? FunnelRecorder ?: FunnelRecorder.None`).
- `first_note` stays on its existing path (`engine.onFirstNote` → `analytics.record(FIRST_NOTE)` with the existing
  once-flag). `Funnel.firstNotePlayed()` is not called on Android.
- The two locked-sound events have no `Funnel` function on iOS either: store records them with
  `services.analytics.record(AppAnalyticsEvent.LOCKED_SOUND_TAPPED / LOCKED_SOUND_UNLOCKED)`.

| Function | Called by | Where |
|---|---|---|
| `storeViewed`, `purchaseStarted`, `purchaseCompleted`, `restoreTapped` | store | 2.1 |
| `soundPageOpened`, `playThisSoundTapped`, `dailySoundOpened`, `dailyTakePosted`, `streakExtended` | discovery | 2.3 |
| `inviteLinkShared`, `inviteCodeRedeemed`, `replyPosted`, `challengeLinkShared` | growth | 2.4 |
| `replyStarted` | already called, in `ReplyFlow.start` | S3 |
| `challengeLinkOpened` | already called, in `DefaultAppNavigator.openPerformance` | S7 |
| `postPublished` | already called, next to `RECORDING_POSTED` | S5 |
| `notificationOpened` | platform, in `PlatformLaunch.onIntent` | 2.5 |

#### S2 Slots — composables with empty defaults

`AND/ui/slots/DiscoverySlots.kt` — owner discovery

```kotlin
package com.handstrudel.ui.slots

object DiscoverySlots {
    /** Music home, between the title block and the hero card (`AND/ui/studio/home/MusicHome.kt`), like iOS.
     *  Caller: stage's file; already placed. */
    @Composable fun DailySoundCard(modifier: Modifier = Modifier) {}

    /** Profile header, under the stats (`AND/ui/social/account/CreatorProfileHeader.kt`; used by the own and the
     *  public profile). Caller: growth's file; already placed. */
    @Composable fun DailyStreakStrip(username: String?, modifier: Modifier = Modifier) {}

    /** Post composer, under the "Share playable preset" caption. [sharesPreset] is the toggle's value.
     *  Caller: stage's file; already placed. */
    @Composable fun DailyTakeHint(setup: SoundSetup?, sharesPreset: Boolean, modifier: Modifier = Modifier) {}

    /** Root of `HandStrudelApp`: daily refresh on account change and after a post; the theme loan. */
    @Composable fun RootEffects() {}
}
```

`AND/ui/slots/GrowthSlots.kt` — owner growth

```kotlin
object GrowthSlots {
    // Replies and challenges (#116). Callers: discovery's feed files and sound page; discovery places them.
    /** "Reply to @user" credit; nothing when the post is not a reply. Loads the parent, then [onOpenParent]. */
    @Composable fun ReplyCredit(video: Video, modifier: Modifier = Modifier, onOpenParent: (Video) -> Unit) {}
    /** "N takes in reply" on a feed cell; nothing at 0. */
    @Composable fun ReplyCount(video: Video, modifier: Modifier = Modifier, onOpen: () -> Unit) {}
    /** "Reply with a take"; nothing when `ReplyTakeRequest.from(video)` is null. Calls
     *  [onStart] with `PerformanceStart.Reply`; the caller closes its sheet and starts it. */
    @Composable fun ReplyWithTakeButton(video: Video, modifier: Modifier = Modifier, onStart: (PerformanceStart) -> Unit) {}
    /** Strip of replies on the post detail. [onOpen] gets the tapped reply and the loaded list. */
    @Composable fun ReplyStrip(video: Video, modifier: Modifier = Modifier, onOpen: (Video, List<Video>) -> Unit) {}
    /** "You've been challenged" card. */
    @Composable fun ChallengeCard(video: Video, modifier: Modifier = Modifier, onStart: (PerformanceStart) -> Unit) {}
    /** Wraps a share control. Default: [anchor] gets [onShareVideo] as its click (1.0.1 behaviour).
     *  Growth: the click opens a menu with "Share video" and, when the post can be replied to,
     *  "Challenge a friend". [tag] is `feed-share` or `performance-share-menu`. */
    @Composable fun ShareMenu(video: Video, tag: String, onShareVideo: () -> Unit,
                              anchor: @Composable (onClick: () -> Unit) -> Unit) { anchor(onShareVideo) }
    /** URL used by "Share video". Growth adds `&invite=<CODE>` for the viewer's own posts under the limit. */
    fun shareUrl(video: Video): String = video.watchUrl
    /** Public profile: the intro badge chip. Caller: discovery's `PublicCreatorScreen.kt`. */
    @Composable fun PublicIntroBadge(userId: UUID, modifier: Modifier = Modifier) {}

    // Callers: stage's files; already placed.
    /** Composer toggle "Reply to @user"; nothing when [replyTo] is null. */
    @Composable fun PostAsReplyToggle(replyTo: ReplyTarget?, checked: Boolean, enabled: Boolean,
                                      onChange: (Boolean) -> Unit) {}
    /** Stage overlay pill "Replying to @user" with its cancel button (`AND/ui/capture/StageOverlays.kt`).
     *  Reads `LocalAppNavigator.current.replyTarget`; cancel calls `cancelReply()`. */
    @Composable fun ReplyingToPill(modifier: Modifier = Modifier) {}
    /** Private drafts, published row, right after "View post" (`AND/ui/capture/DraftEditor.kt`, `PostAction`). */
    @Composable fun DraftChallengeButton(videoId: UUID, modifier: Modifier = Modifier) {}

    /** Root of `HandStrudelApp`: the Invite alert, the reward sheet, refresh on foreground, moderator check. */
    @Composable fun RootHost() {}
}
```

`AND/ui/slots/PlatformSlots.kt` — owner platform

```kotlin
object PlatformSlots {
    /** The account menu shows "Notifications" only when true. */
    val notificationsAvailable: Boolean get() = false
    /** The Notifications settings sheet (1.7 item 2). Caller: growth's `AccountTab.kt`; already placed. */
    @Composable fun NotificationSettingsSheet(onDismiss: () -> Unit) {}
}
```

Rules: a slot renders nothing when it has nothing to show, reads what it needs from `LocalAppServices` /
`LocalAppNavigator` / its own holder, and never throws. Callers do not wrap it in conditions other than the ones
written above. Slots inside feed files are placed by discovery; every other slot is already placed and must not be
moved.

Where the placed slots sit:

| Slot | File | Position |
|---|---|---|
| `DiscoverySlots.DailySoundCard()` | `AND/ui/studio/home/MusicHome.kt` | In the home column, after the title block, before the hero card. |
| `DiscoverySlots.DailyStreakStrip(username)` | `AND/ui/social/account/CreatorProfileHeader.kt` | After the stats row, before the actions row. |
| `DiscoverySlots.DailyTakeHint(draft.soundSetup, sharing.sharePlayablePreset)` | `AND/ui/capture/PostComposerSheet.kt` | After the preset block, before the reply toggle. |
| `GrowthSlots.PostAsReplyToggle(draft.replyTo, postAsReply, !locked) { postAsReply = it }` | `AND/ui/capture/PostComposerSheet.kt` | Before "Allow comments". |
| `GrowthSlots.ReplyingToPill()` | `AND/ui/capture/StageOverlays.kt` | In a top-centre column under the backing controls; shown while nothing is counted in, recorded or saved. |
| `GrowthSlots.DraftChallengeButton(submission.id)` | `AND/ui/capture/DraftEditor.kt` | In `PostAction`, published case, after "View post". |
| `PlatformSlots.notificationsAvailable` / `NotificationSettingsSheet` | `AND/ui/social/account/AccountSettings.kt`, `AccountTab.kt` | Menu row `Notifications` (bell, tag `profile-notifications`, Android-only tag) after "Usage Analytics"; `AccountSheet.NOTIFICATIONS`. Growth adds `MODERATION` itself. |
| `StoreEntryPoints.LockedSoundPaywallHost(navigator)`, `DiscoverySlots.RootEffects()`, `GrowthSlots.RootHost()` | `AND/ui/HandStrudelApp.kt` | In this order, after `ErrorAlertHost`. |

#### S3 Session start with a pending action — core frozen; one file each for store, stage, growth

`AND/ui/nav/AppNavigator.kt` additions (all with defaults, so fakes keep compiling):

```kotlin
/** "Play this sound", then run [onRunning] once when that session is running. Dropped when the session
 *  does not start (already running, setup unavailable, engine error, watchdog), unless the sound's unlock
 *  screen is up (S4): then it waits for the unlock. */
fun trySharedSound(setup: SoundSetup, onRunning: () -> Unit) = trySharedSound(setup)
/** #104. Default: just opens the sound. */
fun learnToPlay(request: LearnToPlayRequest) = trySharedSound(request.setup)
/** #116. Default: just opens the sound. */
fun replyWithTake(request: ReplyTakeRequest) = trySharedSound(request.setup)
/** The post the running session answers, or null. */
val replyTarget: StateFlow<ReplyTarget?> get() = NO_REPLY_TARGET
fun cancelReply() = Unit
/** iOS `openSocialLink`: invite capture first, then a performance link. True when the URL was one of ours. */
fun openLink(url: String): Boolean = false
```

`AND/ui/social/feed/PerformanceStart.kt` (discovery's file; complete):

```kotlin
sealed interface PerformanceStart {
    data class Backing(val video: Video) : PerformanceStart
    data class Preset(val sound: SoundSetup) : PerformanceStart
    data class Learn(val request: LearnToPlayRequest) : PerformanceStart
    data class Reply(val request: ReplyTakeRequest) : PerformanceStart
}
fun AppNavigator.start(start: PerformanceStart) = when (start) {
    is PerformanceStart.Backing -> prepareBacking(start.video)
    is PerformanceStart.Preset -> trySharedSound(start.sound)
    is PerformanceStart.Learn -> learnToPlay(start.request)
    is PerformanceStart.Reply -> replyWithTake(start.request)
}
```

The post sheet takes one start callback instead of one per action, so `Learn` and `Reply` reach the navigator
through every screen that already forwards a `PerformanceStart`:

```kotlin
// AND/ui/social/feed/CreatorVideoSheet.kt (discovery's file)
@Composable fun CreatorVideoSheet(video: Video, onDismiss: () -> Unit,
    onStart: ((PerformanceStart) -> Unit)? = null,   // null hides Play this sound / Play along / Learn / Reply
    allowsPlayAlong: Boolean = true,                 // false: the activity inbox and a challenge link
    challenged: Boolean = false,                     // opened from a "Challenge a friend" link
    allowsSharing: Boolean = true, playlist: List<Video> = emptyList(),
    notification: CreatorActivity? = null, onNotificationRead: () -> Unit = {})
// PerformanceDetail(...) has the same three parameters; `challenged` is not used yet.
```

All seven callers are already on `onStart` (`SocialEntryPoints`, `FeedTab`, `PerformanceLibraryScreen`,
`PublicCreatorScreen`, `PostSearchScreen`, `ActivityInboxScreen`, and growth's `AccountTab`). A new action inside
the sheet is `onStart(PerformanceStart.Learn(request))` and needs no caller to change.

Seam types (complete):

```kotlin
// AND/social/model/LearnToPlayRequest.kt — owner discovery; the lesson itself is stage's LearnFlow
data class LearnToPlayRequest(val videoId: UUID, val setup: SoundSetup, val title: String) {
    companion object {
        /** Null unless the post has notes and a valid setup. Title "@<username>'s part" or "This performance". */
        fun from(video: Video): LearnToPlayRequest?
    }
}

// AND/social/model/ReplyTake.kt — owner growth
@Serializable data class ReplyTarget(@Serializable(with = UuidSerializer::class) val videoId: UUID, val username: String)
data class ReplyTakeRequest(val target: ReplyTarget, val setup: SoundSetup) {
    companion object {
        /** Null unless the post has a valid setup and a non-empty username. */
        fun from(video: Video): ReplyTakeRequest?
    }
}

// AND/social/model/Video.kt — new fields, all optional
@SerialName("has_note_track") val hasNoteTrack: Boolean? = null
@SerialName("note_track") @Serializable(with = JsonPresenceSerializer::class) val noteTrackPresent: Boolean? = null
@SerialName("reply_to_id") @Serializable(with = UuidSerializer::class) val replyToId: UUID? = null
@SerialName("reply_to_username") val replyToUsername: String? = null
@SerialName("reply_count") val replyCount: Int? = null
val hasNotes: Boolean get() = hasNoteTrack ?: (noteTrackPresent == true)
```

`noteTrackPresent` is true when the row has a non-null `note_track` value, false when it is JSON null, and null
when the key is absent; the track itself is never kept on `Video`. (`JsonPresenceSerializer` has a nullable
descriptor on purpose: `RestJson` coerces nulls, and a non-nullable one would never see the JSON null.)

`DefaultAppNavigator` (frozen) does this:

- It keeps one waiting action (iOS `pendingLearn` and `pendingReply` as one closure).
  `trySharedSound(setup, onRunning)` stores it and calls `trySharedSound(setup)`.
- `trySharedSound(setup)`: a session is running or starting → the existing `CLOSE_SESSION_FIRST` error and nothing
  waits. Otherwise `startSession(setup)`; afterwards the action is dropped if the session is neither starting nor
  running and `lockedSounds.hasPendingUnlock` is false.
- The action runs once, and is cleared, when `engine.isRunning` becomes true. It is dropped when the start ends
  without a session (engine error status, the 20 s watchdog) and when a session is started any other way than
  through `trySharedSound` (Start on Music home, a retake). iOS does not drop it on an engine error; this draft
  asked for it and it is the safer behaviour.
- When `engine.isRunning` becomes false: `replies.onSessionEnded()`, `learn.onSessionEnded()`, then the existing
  `capture.onSessionEnded()`.
- `startSession`, before applying a setup:
  `if (setup != null && !useCurrentSoundAsFallback && services.store.isLocked(setup)) { lockedSounds.offer(setup); return }`.
- `learnToPlay(request) = trySharedSound(request.setup) { learn.begin(request) }`;
  `replyWithTake(request) = replies.start(request)`; `cancelReply() = replies.cancel()`;
  `replyTarget = replies.target`; `lockedSound = lockedSounds.offer`;
  `onLockedSoundDismissed() = lockedSounds.onDismissed()`.

The three files it delegates to. Each has the constructor
`(navigator: DefaultAppNavigator, services: AppServices, scope: CoroutineScope)` (the navigator's main-thread
scope) and its members' signatures are fixed:

```kotlin
// AND/ui/nav/LockedSoundFlow.kt — owner store. Stub: the 1.0.1 error, nothing is ever offered.
class LockedSoundFlow(...) {
    val offer: StateFlow<LockedSoundOffer?>            // always null in the stub
    val hasPendingUnlock: Boolean                      // false in the stub; iOS `lastLockedSound != nil`
    fun offer(setup: SoundSetup)                       // stub: navigator.showError(ALERT_TITLE, SETUP_UNAVAILABLE)
    fun onDismissed()                                  // stub: nothing
}
// Store implements 1.2: `offer` records LOCKED_SOUND_TAPPED, remembers the offer, and publishes it after 350 ms
// unless it was replaced or a session is running; `onDismissed` forgets it and, if the sound is still locked,
// calls navigator.dropPendingAction(), else records LOCKED_SOUND_UNLOCKED and calls navigator.trySharedSound(setup)
// (the plain one: it keeps a waiting lesson or reply).

// AND/ui/nav/LearnFlow.kt — owner stage. Stub: nothing, so "Learn to play" just opens the post's sound.
class LearnFlow(...) {
    fun begin(request: LearnToPlayRequest)             // the session is running: load the notes, teach them
    fun onSessionEnded()                               // cancel a load that is still running
}

// AND/ui/nav/ReplyFlow.kt — owner growth. Complete.
class ReplyFlow(...) {
    val target: StateFlow<ReplyTarget?>
    fun start(request: ReplyTakeRequest)               // Funnel.replyStarted(); trySharedSound(setup) { target = request.target }
    fun cancel()
    fun onSessionEnded()                               // target = null
}
```

What the navigator offers these files (all `internal` or public on `DefaultAppNavigator`): `trySharedSound` (both
forms), `showError`, `showNotice`, `dropPendingAction()`, `isStartingSession`, the constants `ALERT_TITLE`,
`SETUP_UNAVAILABLE`, `CLOSE_SESSION_FIRST`.

Callers: discovery (`onStart(PerformanceStart.Learn/Reply/Preset)` from feed sheets, the sound page, the daily
card), growth (challenge card and reply buttons through `onStart`), stage (capture reads `replyTarget` when a
recording starts; already wired, S5).

#### S4 Store — owner store; callers discovery, stage, growth

`AND/store/StoreGate.kt` additions (defaults keep fakes and `UnconfiguredStoreGate` compiling):

```kotlin
/** iOS `SoundSetup.isLocked`: a valid setup that needs something not unlocked. Invalid is never "locked". */
fun isLocked(setup: SoundSetup): Boolean = setup.isValid && !setup.requiredPacks.all { isUnlocked(it) }
/** True only when the Pro product itself was bought. */
val ownsPro: Boolean get() = false
/** iOS `isUnlocked(theme)`: free, or its pack is unlocked, or the 7-day streak loan covers it.
 *  A premium theme without a pack is not free (iOS returns false for it). */
fun isThemeUnlocked(themeId: String, isPremium: Boolean, packId: String?): Boolean =
    !isPremium || (packId != null && isUnlocked(packId))
/** Discovery hands over the streak reward; null clears it. */
fun setStreakThemeLoan(loan: StreakThemeLoan?) = Unit
```

```kotlin
// AND/store/StreakThemeLoan.kt
/** [expiresAtElapsedMs] is on `SystemClock.elapsedRealtime()`, computed by discovery from `server_now`. */
data class StreakThemeLoan(val themeId: String, val expiresAtElapsedMs: Long) {
    fun isActive(themeId: String, nowElapsedMs: Long): Boolean =
        themeId == this.themeId && nowElapsedMs < expiresAtElapsedMs
}

// AND/store/LockedSoundOffer.kt — a plain class on purpose: iOS gives every offer its own id, so two offers
// of the same sound are different and offering it again shows the screen again.
class LockedSoundOffer(val setup: SoundSetup) {
    val title: String   // "Unlock <instrument name>" or "Unlock this sound"
    val detail: String  // "<presetDetails>. This sound uses Pro: unlock every instrument, scale, and chord progression."
}

// AND/store/Entitlements.kt
/** Badge on a locked row: "PLUS" for plus-only packs, else "PRO". Stub returns "PRO". Caller: stage. */
fun lockBadgeText(packId: String?): String

// AND/ui/store/StoreEntryPoints.kt
object StoreEntryPoints {
    @Composable fun ProPaywall(title: String = "Unlock every sound",
        detail: String = "Every instrument, scale, and chord progression is yours with Pro.", onDismiss: () -> Unit) {}
    @Composable fun UpgradeSheet(packId: String?, onDismiss: () -> Unit) {}   // removed after the audit (6.6)
    /** Root of `HandStrudelApp`: shows the unlock screen for `navigator.lockedSound`, and calls
     *  `navigator.onLockedSoundDismissed()` when it closes. */
    @Composable fun LockedSoundPaywallHost(navigator: DefaultAppNavigator) {}
}
```

- `PaywallSheet(packId, onDismiss, store)` and `StoreScreen(onDismiss, store)` keep working as called today
  (3.1 "Signatures other owners already call"); the new store-screen parameters get defaults.
- Callers: discovery (`store.isLocked(setup)` for the badge and button text; `store.setStreakThemeLoan`), stage
  (`store.isThemeUnlocked`, `lockBadgeText`), growth (`store.refresh()` after an invite reward), the navigator
  through `LockedSoundFlow`.
- Nobody outside store opens a paywall directly. A locked sound is always started through the navigator, which
  hands it to `LockedSoundFlow`.

#### S5 Post plumbing — owner stage (files); already wired end to end; callers growth, discovery, platform

```kotlin
// AND/capture/drafts/RecordingDraft.kt
val replyTo: ReplyTarget? = null                       // after postSubmissions; omitted from draft.json when null
// AND/capture/drafts/RecordingDrafts.kt
fun begin(instrument: String?, mode: String?, soundSetup: SoundSetup? = null, backingCredit: BackingCredit? = null,
          halfSpeed: Boolean = false, replyTo: ReplyTarget? = null): RecordingDraft
// AND/capture/upload/UploadModels.kt — VideoPostFields, after sourceVideoId
@SerialName("reply_to_id") @Serializable(with = UuidSerializer::class) val replyToId: UUID? = null
// AND/capture/upload/VideoUploader.kt
suspend fun post(/* existing parameters */, backingCredit: BackingCredit?, replyTo: ReplyTarget? = null,
                 onScreeningStarted: () -> Unit = {}): Boolean
private val onPosted: (videoId: UUID, wasReply: Boolean) -> Unit = { _, _ -> }
// AND/capture/CaptureControllerImpl.kt
fun post(draft: RecordingDraft, clip: DraftExport, caption: String, soundSetup: SoundSetup?, commentsEnabled: Boolean,
         backingEnabled: Boolean, replyTo: ReplyTarget? = null, onLeave: () -> Unit)

// AND/capture/PostEvents.kt (frozen)
object PostEvents {
    data class Published(val draftId: UUID, val videoId: UUID, val wasReply: Boolean)
    val published: SharedFlow<Published>               // no replay, extraBufferCapacity = 16
    fun emit(event: Published)                         // capture only
}
```

How it is wired:

- `CaptureControllerImpl.startRecording` passes `replyTo = navigator?.replyTarget?.value` to `drafts.begin`.
- `PostComposerSheet`: `var postAsReply by remember { mutableStateOf(true) }` (iOS `postAsReply = true`; it only
  matters for a draft with a `replyTo`); the two slots of S2; `replyTo = draft.replyTo.takeIf { postAsReply }`.
- `VideoUploader` puts `reply_to_id` in the submit fields. When a submission becomes published, `wasReply` is read
  from the **persisted** submission's `reply_to_id`, so it is also right when the server's check finishes after a
  relaunch (the first draft accepted an undercount here; that limit is gone). The controller's `onPosted` then
  does three things: the existing `analytics.record(RECORDING_POSTED)`, `Funnel.postPublished()`,
  `PostEvents.emit(Published(draftId, videoId, wasReply))`.
- Stage adds its own `noteTrack` parameter and field after these (2.2), with defaults.

Collectors of `PostEvents.published`: growth (invite reward refresh 2 s later; `Funnel.replyPosted()` when
`wasReply`), discovery (daily sound refresh). Collect from a long-lived scope started in your launch hook or root
host; the flow has no replay.

#### S6 Push registration — owner platform; callers are fixed call sites

`AND/push/PushRegistrar.kt`

```kotlin
package com.handstrudel.push

interface PushRegistrar {
    /** The signed-in account changed (null = signed out). Called on every session change. */
    fun accountChanged(userId: UUID?) = Unit
    /** Called at the start of sign-out, while the session is still valid: remove this device's token. */
    suspend fun signingOut() = Unit
    /** A moment worth asking for notifications: a submitted post, or a follow. */
    fun askAfterMilestone() = Unit
    object None : PushRegistrar
}
object Push {
    @Volatile var registrar: PushRegistrar = PushRegistrar.None
    /** Intent extra on a notification tap: the push kind, for `Funnel.notificationOpened`. */
    const val EXTRA_KIND = "handstrudel.push.kind"
}
```

`AND/push/HandStrudelMessagingService.kt` exists as an empty `FirebaseMessagingService` (the manifest names it).

Call sites, already in place:

| Call | Where |
|---|---|
| `Push.registrar.accountChanged(userId)` | `AND/social/AuthManager.kt` `apply(session)`, both branches |
| `Push.registrar.signingOut()` | first statement of `AuthManager.signOut()`, inside `runCatching` |
| `Push.registrar.askAfterMilestone()` | `AND/social/data/FeedService.kt` `setFollowing`, after a successful follow |
| `Push.registrar.askAfterMilestone()` | `AND/capture/CaptureControllerImpl.kt` `post`, at the end of `leaveComposer()` (iOS calls it in `leaveComposer`, so it runs on both ways out of the composer) |

Platform sets `Push.registrar` in `PlatformLaunch.start`, only when `PushConfig.isConfigured`, and then reports
the current account once (see "Launch hooks").

#### S7 Deep-link routes — owner growth; complete; callers MainActivity, platform's notification intent

```kotlin
// AND/social/model/PerformanceLink.kt
data class Challenge(override val videoId: UUID) : PerformanceLink
// parse(): https://handstrudel.com/watch?v=<uuid>&reply=1 → Challenge (exactly the query item "reply=1", in any
//          position; anything else → Watch); handstrudel://reply/<uuid> → Challenge.
//          Other query items (e.g. invite=CODE) are ignored as before.

// AND/app/DeepLinkRouter.kt
data class ShowChallenge(val video: Video) : Outcome
// resolve(): Challenge → video?.let(Outcome::ShowChallenge) ?: Outcome.Error(POST_UNAVAILABLE)
fun urlFrom(intent: Intent?): String?   // the data string of a VIEW intent

// AND/app/LinkHooks.kt
object LinkHooks {
    /** Growth installs it. Stores or redeems an invite code found in [url] and returns true when the URL was an
     *  invite-only link (nothing else to open). Default: not an invite link. */
    @Volatile var inviteCapture: (url: String) -> Boolean = { false }
}

// AND/ui/nav/DefaultAppNavigator.kt (frozen)
data class Challenge(val video: Video) : Sheet
override fun openLink(url: String): Boolean {
    if (LinkHooks.inviteCapture(url)) return true
    val link = PerformanceLink.parse(url) ?: return false
    openPerformance(link); return true
}
// openPerformance(): ShowChallenge → _sheet.value = Sheet.Challenge(video); Funnel.challengeLinkOpened()

// AND/social/SocialEntryPoints.kt
@Composable fun CreatorVideoSheet(video: Video, onDismiss: () -> Unit, challenged: Boolean = false)
// passes onStart = { onDismiss(); navigator.start(it) }, allowsPlayAlong = !challenged, challenged
```

- `HandStrudelApp` renders `Sheet.Challenge` as `SocialEntryPoints.CreatorVideoSheet(video, dismiss, challenged = true)`.
- Routes: `handstrudel://watch|comments|sound|play|reply/<uuid>`, `handstrudel://invite/<CODE>`,
  `https://handstrudel.com/watch?v=<uuid>[&reply=1][&invite=<CODE>]`, `https://handstrudel.com/invite?c=<CODE>`
  (the manifest accepts `/invite` and `/invite/`).
- Until growth installs `LinkHooks.inviteCapture`, an invite link opens the app and does nothing, and a challenge
  link opens the post without "Play along" and without the challenge card (discovery places the card, growth
  draws it).
- `inviteCapture` runs on the main thread and must return at once: store the code and start the redeem in your
  own scope.
- Platform's notification tap uses the same path: a VIEW intent to `MainActivity` with the push `link` as data.

### 3.3 What the seams commits landed

**New files**

1. `AND/app/Funnel.kt` — `FunnelRecorder`, `Funnel` (all 18 functions and the two mappers, real bodies).
2. `AND/app/LinkHooks.kt` — `LinkHooks.inviteCapture`.
3. `AND/app/launch/PlatformLaunch.kt`, `StoreLaunch.kt`, `StageLaunch.kt`, `DiscoveryLaunch.kt`, `GrowthLaunch.kt`.
4. `AND/push/PushRegistrar.kt` — `PushRegistrar`, `Push`; `AND/push/HandStrudelMessagingService.kt` — empty service.
5. `AND/capture/PostEvents.kt` — `PostEvents`.
6. `AND/social/model/LearnToPlayRequest.kt` — with `from(video)` implemented.
7. `AND/social/model/ReplyTake.kt` — `ReplyTarget`, `ReplyTakeRequest` with `from(video)` implemented.
8. `AND/store/StreakThemeLoan.kt`, `AND/store/LockedSoundOffer.kt` (title and detail implemented).
9. `AND/ui/store/StoreEntryPoints.kt` — three empty composables.
10. `AND/ui/slots/DiscoverySlots.kt`, `AND/ui/slots/GrowthSlots.kt`, `AND/ui/slots/PlatformSlots.kt`.
11. `AND/ui/nav/LockedSoundFlow.kt` (stub), `LearnFlow.kt` (stub), `ReplyFlow.kt` (complete).

**Changed files**

12. `AND/common/Serializers.kt` — `JsonPresenceSerializer`.
13. `AND/app/AppAnalytics.kt` — the 20 enum entries; `DefaultAppAnalytics.create` (moved from `AppServices`).
14. `AND/ui/nav/AppNavigator.kt` — the six additions of S3.
15. `AND/ui/nav/DefaultAppNavigator.kt` — the waiting action, the three delegates, `Sheet.Challenge`, `openLink`,
    `ShowChallenge` handling.
16. `AND/ui/social/feed/PerformanceStart.kt` — `Learn`, `Reply`, routing.
17. `AND/ui/social/feed/CreatorVideoSheet.kt` and its callers (`FeedTab`, `PerformanceLibraryScreen`,
    `PublicCreatorScreen`, `PostSearchScreen`, `ActivityInboxScreen`, `AccountTab`, `SocialEntryPoints`) — one
    `onStart` callback, `allowsPlayAlong`, `challenged`.
18. `AND/social/model/PerformanceLink.kt`, `AND/app/DeepLinkRouter.kt` — S7.
19. `AND/social/model/Video.kt` — the fields of S3.
20. `AND/social/data/SupabaseRest.kt` — two additions to `Query`:
    `fun ilike(column: String, pattern: String): Query` (`column=ilike.<pattern>`) and
    `fun upsert(json: JsonElement, onConflict: String, returnMinimal: Boolean = true): Query`
    (POST with `on_conflict=<columns>` and `Prefer: resolution=merge-duplicates,return=minimal|representation`).
21. `AND/store/StoreGate.kt` — the four defaults of S4. `AND/store/Entitlements.kt` — `lockBadgeText` stub.
22. `AND/capture/drafts/RecordingDraft.kt`, `RecordingDrafts.kt`, `AND/capture/upload/UploadModels.kt`,
    `VideoUploader.kt`, `AND/capture/CaptureControllerImpl.kt`, `AND/ui/capture/PostComposerSheet.kt` — S5.
23. Slot placements (table in S2): `MusicHome.kt`, `CreatorProfileHeader.kt`, `StageOverlays.kt`, `DraftEditor.kt`,
    `PostComposerSheet.kt`, `AccountSettings.kt`, `AccountTab.kt`, `HandStrudelApp.kt`.
24. `AND/social/AuthManager.kt`, `AND/social/data/FeedService.kt`, `AND/capture/CaptureControllerImpl.kt` — the four
    push call sites of S6.
25. `AND/app/AppServices.kt`, `AND/app/HandStrudelApplication.kt`, `AND/ui/MainActivity.kt` — the launch hooks;
    `handleDeepLink` through `openLink`.
26. `android/app/src/main/AndroidManifest.xml` and `android/app/build.gradle.kts` — 3.4.

**Tests** (348 pass; 300 before): `AT/app/FunnelTest.kt`, `AT/app/DeepLinkRouterTest.kt` (two tests added),
`AT/social/VideoSeamFieldsTest.kt`, `AT/social/SupabaseRestQueryTest.kt`, `AT/store/StoreSeamTest.kt`,
`AT/capture/ReplyPostPlumbingTest.kt`, `AT/ui/nav/NavigatorTestSupport.kt`, `NavigatorSessionSeamTest.kt`,
`LockedSoundFlowTest.kt`, `LearnFlowTest.kt`, `ReplyFlowTest.kt`. `AT/capture/VideoUploaderStateTest.kt` follows the
new `onPosted` signature.

### 3.4 Gradle and manifest entries

**Gradle** (`android/app/build.gradle.kts`)

| Workstream | Entries |
|---|---|
| store | `versionCode = 3`, `versionName = "1.0.2"`. The release guard (2.1) in the `// --- store (release config) ---` block, which exists, empty, after the `android {}` block. No new dependency (RevenueCat 8.10.8 stays). **Store is the only workstream that edits this file.** |
| platform | Already there: `implementation("com.google.firebase:firebase-messaging:24.1.0")` in the `// --- platform ---` dependency block, and in `defaultConfig`'s `// --- platform (firebase config) ---` block the four `buildConfigField`s `FIREBASE_PROJECT_ID`, `FIREBASE_APP_ID`, `FIREBASE_API_KEY`, `FIREBASE_SENDER_ID` (properties and environment names in 2.5; all default empty). No `google-services` plugin. 24.1.0 resolves and builds with Kotlin 2.0.21 / AGP 8.7.0, in the debug build and in the minified release build (no extra R8 rule was needed). Platform does not need to edit the file; if a value must change, change only the line inside the platform block and report it. |
| stage, discovery, growth | None. Media3, Coil, OkHttp and kotlinx-serialization are already there. Rust: no new crate. If you find you need a library, report it instead of adding it. |

**Manifest** (`android/app/src/main/AndroidManifest.xml`, frozen). Already there:

```xml
<!-- custom scheme filter of MainActivity -->
<data android:host="reply" />
<data android:host="invite" />
<!-- App Link filter of MainActivity -->
<data android:path="/invite" />
<data android:path="/invite/" />

<!-- platform (push), inside <application> -->
<service android:name=".push.HandStrudelMessagingService" android:exported="false">
    <intent-filter>
        <action android:name="com.google.firebase.MESSAGING_EVENT" />
    </intent-filter>
</service>
<meta-data android:name="firebase_messaging_auto_init_enabled" android:value="false" />
<provider
    android:name="com.google.firebase.provider.FirebaseInitProvider"
    android:authorities="${applicationId}.firebaseinitprovider"
    tools:node="remove" />
```

and `xmlns:tools="http://schemas.android.com/tools"` on `<manifest>`. With the init provider removed and auto-init
off, nothing of Firebase runs unless `FirebaseBootstrap.initIfConfigured` initialises it from the four values.

`POST_NOTIFICATIONS` is already declared. No other permission is needed by any workstream.
store, stage, discovery, growth: no manifest entries. Platform: none beyond the block above; if the service needs
another attribute, change only inside the `<!-- platform (push) -->` block and report it.

### 3.5 What changed from the first draft of this section

| First draft | As built | Why |
|---|---|---|
| Marked blocks `store (locked sounds)`, `stage (learn)`, `growth (reply)` inside `DefaultAppNavigator.kt` | `LockedSoundFlow.kt`, `LearnFlow.kt`, `ReplyFlow.kt`; the navigator is frozen | Three workstreams would have edited neighbouring lines of one class; git merges adjacent hunks as conflicts. |
| Five marked blocks at the end of `AppServices.create`; platform blocks in `HandStrudelApplication` and `MainActivity` | `AND/app/launch/*Launch.kt`; the three files are frozen | Same reason. |
| `createAnalytics` private in `AppServices` | `DefaultAppAnalytics.create` in platform's file | Platform has to change how analytics is built (detail, once-flags) and `AppServices` is frozen. |
| `CreatorVideoSheet(onPlayAlong, onTrySound)` | `CreatorVideoSheet(onStart, allowsPlayAlong, challenged)` | Learn and Reply would have needed two more callbacks through seven callers owned by two workstreams. |
| Platform adds the Firebase dependency, BuildConfig fields and manifest entries | Already added by the seams commits | Store also edits `build.gradle.kts`; one editor per file. Verified: the dependency resolves, the manifest merges, the APK builds without any Firebase value. |
| `wasReply` remembered in memory; undercount after a relaunch accepted | Read from the persisted submission's `reply_to_id` | The data was already on disk. |
| `postAsReply` starts as `draft.replyTo != null` | Starts `true` | iOS; the value is only used when the draft has a `replyTo`. |
| `data class LockedSoundOffer` | plain class | iOS gives each offer a fresh id; with value equality a second offer of the same sound would not be a new state. |
| `isThemeUnlocked` default `!isPremium \|\| isUnlocked(packId)` | `!isPremium \|\| (packId != null && isUnlocked(packId))` | `isUnlocked(null)` is true, which would have unlocked a premium theme that has no pack. |
| `askAfterMilestone()` in the screening-started callback | At the end of `leaveComposer()` | That is where iOS calls it. |
| Growth replaces `replyWithTake`; store, stage and growth write the navigator tests | `ReplyFlow` is complete; the frozen core and the reply flow are tested; store and stage add tests for their flow | The reply flow had no open design question. |
| "There is no Android workflow" (5.1) | `.github/workflows/android.yml` builds and tests every push to `android/**` | The base branch gained it. |

## 4. Owner-only steps

Nothing here can be done by an agent: each step needs an account, a credential, or a write to a real service.
Until a step is done the app behaves as stated in the last column.

### 4.1 Firebase and FCM (push, #111)

| # | Step | Until then |
|---|---|---|
| 1 | Create a Firebase project (or pick an existing one) and add an Android app with package `com.handstrudel.app`. No `google-services.json` goes in the repo. | Push is off; nothing else changes. |
| 2 | From Project settings copy four values into `~/.gradle/gradle.properties` (or the matching environment variables in 2.5) on the machine that builds releases: `handstrudel.firebaseProjectId`, `handstrudel.firebaseAppId` (`1:…:android:…`), `handstrudel.firebaseApiKey`, `handstrudel.firebaseSenderId`. | A debug build works; the app never asks for notifications and registers no token. Release tasks fail the guard (4.4) and name the missing value. |
| 3 | Restrict that API key in Google Cloud to the Android app (package + the Play app-signing and upload SHA-1). | Works unrestricted; do it before release. |
| 4 | Enable "Firebase Cloud Messaging API (V1)". Create a service-account key that may send messages. Set three Edge Function secrets from its JSON: `FCM_PROJECT_ID` (`project_id`), `FCM_CLIENT_EMAIL` (`client_email`), `FCM_PRIVATE_KEY` (`private_key`). | `send-push` keeps sending to iOS only; Android tokens are stored but get nothing. |
| 5 | Apply platform's two migrations to production and deploy `send-push`. Do this before the app reaches players. | Android token registration fails (the app carries on and tries again at each launch). Android diagnostics rows are refused; the app keeps the newest 50 and sends them again at each launch until the migration is there. |

### 4.2 Google Play Console (store, #109)

| # | Step | Until then |
|---|---|---|
| 6 | In-app product `com.handstrudel.pro` (one-time), active, priced like iOS. | Pro card shows `—` and cannot be bought. |
| 7 | Subscription `com.handstrudel.plus` with two base plans whose ids are exactly `monthly` and `yearly`. Optional: a free-trial offer on a plan (the button then reads `Try N … free`). | Plus card shows `—`. |
| 8 | Stop selling the old kit products if they are active in Play; keep them in RevenueCat so earlier buyers keep their entitlement. | Harmless: the app no longer lists them. |
| 9 | Licence testers and a closed-testing release with version code 3 (billing only works for an app installed from Play or by a licence tester). | Purchases cannot be tested. |
| 10 | Update the Data safety form: push token (device or other IDs, linked to the account), crash and diagnostics data (optional, not linked), purchase history. Update the store listing for the subscription. | Review risk at submission. |

### 4.3 RevenueCat

| # | Step | Until then |
|---|---|---|
| 11 | Add the Play app to the **same** RevenueCat project as iOS (so entitlements are shared), with the Play service credentials. Put the public Android SDK key in `handstrudel.revenuecatApiKey` (or `REVENUECAT_ANDROID_API_KEY`). | Store screen shows `Purchases unavailable`; everything paid stays locked; release builds fail the guard. |
| 12 | Import the products and attach them: entitlement `pro` ← `com.handstrudel.pro`; entitlement `plus_features` ← `com.handstrudel.plus:monthly` and `:yearly`. Keep the four legacy entitlements. Put all three in the current offering. | Products do not load, or a purchase unlocks nothing. |
| 13 | Confirm the Edge Function secret `REVENUECAT_SECRET_KEY` is set (invite rewards, already needed by iOS). | Invite rewards stay queued; no reward sheet. |
| 14 | Recommended: Play real-time developer notifications to RevenueCat. | Renewals and cancellations arrive late. |

### 4.4 Release configuration (the release guard)

| # | Step | Until then |
|---|---|---|
| 15 | Upload keystore properties (`handstrudel.uploadStoreFile`, `…StorePassword`, `…KeyAlias`, `…KeyPassword`), see `docs/android-play-release.md` section 1. | Release tasks fail with a message naming what is missing, unless `-Phandstrudel.allowIncompleteRelease=true`. |
| 16 | Google sign-in: `handstrudel.googleWebClientId` and the Android OAuth clients for both signing certificates (same doc, section 5). | Same guard; with the override, the Google button is hidden. |
| 16a | The four Firebase values of step 2 are part of the same guard. | Same guard; with the override, the release has no push and no Notifications row. |
| 17 | Keep each release's `mapping.txt`. | Android crash frames in `app_diagnostics` cannot be read. |

### 4.5 Supabase production and content

| # | Step | Until then |
|---|---|---|
| 18 | Confirm the 1.0.2 migrations (`20261120000000` … `20261121070000`) and the functions `publish-upload`, `moderation-media`, `grant-invite-rewards`, `send-push` from release/1.0.2 are live in production. | The matching feature fails quietly or shows its error text. |
| 19 | Add moderators to `moderation_internal.admins` (`docs/moderation.md`). | Nobody sees the Moderation row. |
| 20 | Schedule daily sounds (PR #112's scheduling function) and publish the seed posts (PR #120). | No daily card; few posts with notes to learn from. |
| 21 | Decide whether to add the missing trigger for `push_internal.notify_take_reply` and the jobs that call the daily-sound pushes. Both platforms lack them today. | No "New take" pushes and no daily-sound pushes on any platform; the `Take replies` toggle has no effect. |
| 22 | `https://handstrudel.com/.well-known/assetlinks.json` with the Play app-signing and upload SHA-256 (`docs/android-play-release.md` section 6). It covers `/watch` and the new `/invite` path. Check that `https://handstrudel.com/invite?c=…` and `/watch?v=…&reply=1` show a useful page to someone without the app, with a Play Store link. | `https` links open the browser; `handstrudel://` links work. |
| 23 | Privacy page and policy: Android crash diagnostics (opt-in), FCM push tokens, Google Play billing. | Policy text is out of date. |
| 24 | Reporting: Android sends eleven funnel events that iOS defines but never calls (1.11), and the counters have no platform column. Read the funnel report with that in mind, or ask for a platform column. | Mixed counts. |

## 5. Verification plan

### 5.1 What the automated checks prove

Run on every workstream branch and again on the merged branch:

```
cd android && ./gradlew :app:assembleDebug :app:testDebugUnitTest
cargo test --manifest-path core/handstrudel-core/Cargo.toml                      # stage
supabase test db supabase/tests/database                                           # platform (needs Docker)
node --import ./supabase/functions/_shared/node-deno-test-shim.mjs --test supabase/functions/_shared/*_test.ts   # platform
```

| Area | Proven by unit tests | Not proven |
|---|---|---|
| #104 notes | Track limits, trimming, half-speed scaling, lesson building, capture bookkeeping, JSON shape, "notes only with the preset". | That every sounding path reports notes on a real engine; lesson timing; the lesson being playable. |
| #105 locked sounds | Lock rule, offer text, the 350 ms offer, resume or drop on close, fallback never offers, event calls. | The screen appearing after a sheet closes; the purchase itself. |
| #106 octave band | Geometry for every band, layouts without a band, swapped hands. | Touch feel, drawing, TalkBack actions. |
| #108 voicing | Defaults, overrides, persistence, lane counts 9 and 12, names, setup JSON staying byte-identical by default, Rust wedge maths. | How 7ths sound; 12 wedges being comfortable to hit; Rust building for four ABIs. |
| #109 store | Entitlement truth table, offer mapping, card states, price maths, trial wording, funnel details. Gradle guard by running the four commands in 2.1. | Play billing, product loading, restore, the manage-subscription link. |
| #110 sound pages | Text, RPC names and bodies, cursors, batching and cache, the reference-post rule. | Layout, paging by scroll, video playback from the grid. |
| #111 push | Database: registration per platform, claim columns, removal (pgTAP). Function: FCM request shape, outcomes, token refresh, mixed transports (node tests). App: registrar rules, notification content, preferences. | Delivery by FCM, the service-account exchange against Google, the permission prompt, tap handling, background and reboot behaviour. |
| #112 daily sound | Payload decoding, same-sound rule, every status line, time format, loan clock, the SQL allow-list matching the free catalog. | The card on Music home, the countdown, the loan ending while the theme is selected. |
| #113 invites | Code rules, all link forms, every string, redeem paths, share URL rule, refresh sequence. | Share sheet content, reward sheet after a real grant, the entitlement arriving. |
| #116 replies | Request rules, link parsing, target lifetime in the navigator, draft and submit fields, strip title. | The pill, the composer toggle, the round trip between two accounts. |
| #118 funnel and diagnostics | Event and detail lists equal to the SQL, once-flags, opt-out, payload capping, no message text, pending-file rules, `android` accepted by the table (pgTAP). | A real crash or ANR being captured; frames in a minified build. |
| #119 moderation | Decoding, every summary and error string, RPC parameters, signed-media request. | Admin gating on a real account, hidden-video playback, actions against real rows. |

Also not covered by anything automatic: Compose layout at large font sizes, TalkBack order, and any 1.0.1 regression
in audio, camera or recording. On GitHub, `.github/workflows/android.yml` runs on every push to an `android/**`
branch: the Rust core tests, the debug build, the unit tests, the instrumented test APK (built, not run), a check
that a release task without keys stops at the release guard, and a release build with the override (R8 and
lintVital). `.github/workflows/database-tests.yml` applies every migration to a fresh Supabase database and runs
the pgTAP files when such a push changes a migration or a database test. Nothing else runs; the Edge Function
tests (last command above) have no workflow.

### 5.2 Before the device session

1. Merge order onto `android/1.0.2`: Seams agent first; then platform, store, stage, discovery, growth (any order
   works; this one keeps each merge small). After each merge run the Gradle command above.
2. `grep -rn "TODO(" android/app/src/main/java` must show no seam left open, and every composable in
   `AND/ui/slots/*.kt` and `AND/ui/store/StoreEntryPoints.kt` must have a body. The stubs in
   `AND/ui/nav/LockedSoundFlow.kt`, `AND/ui/nav/LearnFlow.kt`, `AND/push/HandStrudelMessagingService.kt` and
   `AND/app/launch/PlatformLaunch.kt` / `GrowthLaunch.kt` must be filled; an empty `StoreLaunch`, `StageLaunch` or
   `DiscoveryLaunch` is fine when that workstream starts nothing at launch.
3. Build two APKs: a debug build with **no** keys (proves the quiet no-op paths), and a build with the RevenueCat
   key, Google client id and Firebase properties.
4. Test data without touching production: a local Supabase stack (`supabase start`) with the fixtures in `scripts/`
   (`sound-pages-ui-seed.sql`, `reply-ui-seed.sql`, `daily-sound-ui-fixture.mjs`, `moderation-ui-fixture.sh`,
   `notification-ui-fixture.mjs`), and the app pointed at it with `-Phandstrudel.supabaseUrl=…` and
   `-Phandstrudel.supabaseAnonKey=…`. Steps marked **(live)** need the real services of section 4.

### 5.3 Ordered checklist for a person with a real Android device

Use an Android 13+ phone. A second account on any device is needed from step 12. An Android 10–12 device, if at
hand, for step 33.

**A. No keys (debug build without properties)**

1. Launch, start a session, play by touch and by hand. No crash, no notification prompt, no new error.
2. Music settings → a locked row opens the store: it shows `Purchases unavailable`.
3. Account → menu: `Notifications` and `Moderation` are both absent (no Firebase values, not an admin). Usage
   Analytics shows the new text with "Android version" and "device model".

**B. Stage (#108, #106, #104)**

4. Sound → `Chord voicing` sits under `Chords`. Scale wheel defaults to `7ths`; Split, Radial, Zones and a SoundFont
   mode default to `Triads`. Switch each: chords gain or lose the 7th, names gain or lose `⁷`, the melody arc shows
   12 wedges with 7ths and 9 with triads, and every wedge plays. Relaunch: choices kept per mode.
5. Scale mode by touch: the notes half always shows its octave bands; outer band plays an octave up or down; only
   the touched band lights. Split and Radial note touches are unchanged. TalkBack offers `Play an octave lower` /
   `Play an octave higher` on a note wedge.
6. Record a take with a melody. Composer: with `Share playable preset` on the caption ends `· Learn to play`; off, it
   reads `Your instrument settings and notes won't be shared.` Post it with the preset on.

**C. Feed and sound pages (#110, #104, #105)**

7. On another account, open that post: `Learn to play` is there. Tap it: the sound opens, Learn mode starts with the
   title `@<you>'s part`, and the notes match what was played.
8. Feed: the sound row reads `<title> · <key scale> · <N takes>` and opens the sound page. Check header, original
   credit, take count, `Top` / `Recent`, loading more at the end, opening a tile and swiping through the grid's posts,
   `Save preset privately`, share.
9. A post with a Pro sound, on an account without Pro: `Pro sound` badge, `Unlock & play`. Tap: the sheet closes, the
   store opens with `Unlock <instrument>`. Close it without buying: nothing starts.

**D. Store (#109) (live, licence tester)**

10. Store: both cards, prices, `Yearly` selected, `Save N%`, trial wording if an offer exists. Buy Pro: the screen
    closes itself and (from step 9) the sound starts. `You own Pro` afterwards.
11. Subscribe monthly, then check `You're a member`, `Manage subscription` (opens Play), `PLUS` badges gone from
    filters and hand themes. Restore on a fresh install. Sign in as an iOS subscriber: Plus is active.

**E. Replies and challenges (#116)**

12. On a post with a sound: `Reply with a take` → the pill `Replying to @user` over the stage; ✕ removes it. Start
    again, record, open the composer: `Reply to @user` is on. Post.
13. The reply shows `Reply to @user` (tap opens the parent). The parent shows `1 take in reply` on its cell and the
    strip on its detail.
14. Share → `Challenge a friend`: the share sheet has the challenge text and a link ending `&reply=1`. Open that link
    from another app: the post opens with the `You've been challenged` card; its button starts a reply.
    Private drafts → the published take offers `Challenge a friend`.

**F. Daily sound (#112)**

15. Music home shows the card with countdown, title, creator link, takes. `Play today's sound` starts it.
16. Post a take on it with the preset shared: composer hint `Uses today's sound: this take counts toward your streak.`
    After posting, the card shows `1-day streak` and `Today's take counted. Come back tomorrow.`
17. Profile (own and someone else's): the streak strip. Signed out: `Sign in to keep a streak`.
18. With fixture data for a 7-day streak: the theme-loan line appears and that hand theme is unlocked; after the
    loan end (fixture), it locks again and a selected loaned theme falls back to the first theme.
    Also (live, or the debug store override): as a HandStrudel+ member select a premium hand theme and relaunch: it
    is still selected. End the membership and relaunch: once the daily card has loaded, the first theme is selected.

**G. Invites (#113) (reward needs live RevenueCat)**

19. Profile: invite card, code, `Invite` opens the share sheet with the text and link.
20. Signed out, open `https://handstrudel.com/invite?c=<CODE>` (or `handstrudel://invite/<CODE>`): the notice
    `Invite code <CODE> saved. …`. Create an account: the code is prefilled under `Did someone introduce you?`.
    Also try the `@username` search.
21. Post the first take: both accounts get the sheet `A week of HandStrudel+ is yours`, and Plus features unlock.
    The inviter's card shows `1 friend joined` and the intro tracker; their public profile shows the badge chip.
22. Own code, an already-used code and a wrong code each show their message.

**H. Push (#111) (live: Firebase, FCM secrets, migrations)**

23. Fresh install, sign in, follow someone or post: 800 ms later the system prompt appears, once. Allow.
24. From a second account: play along, like (twice from two accounts: one notification, updated), comment, post as a
    followed creator. Each arrives with the text in 1.7, also while the app is open. Tapping opens the post; the
    comment one opens comments.
25. Account → Notifications: turn `Likes` off; a new like sends nothing. Airplane mode + toggle: it flips back with
    the alert.
26. Sign out: a new like for that account sends nothing to this phone. Sign in as another account: only its pushes
    arrive. Reboot the phone: pushes still arrive.

**I. Moderation (#119) (admin account, test data)**

27. Admin sees `Moderation`; a normal account does not. Queue filters and sorts work; a hidden post's video plays.
28. Hide, restore, dismiss, ban, unban: each asks first, shows its result line, and appears in the audit log.
29. As the banned account: a comment shows the "can't comment" message; posting shows the server's "can't post"
    message, not `Couldn't post this video…`.

**J. Analytics and diagnostics (#118)**

30. Usage Analytics on. Do steps 8–10 again, then run `node scripts/funnel-report.mjs`: `store_viewed`,
    `sound_page_opened`, `play_this_sound_tapped`, `locked_sound_tapped` moved. Off: nothing moves.
31. Debug build, analytics on: `adb shell am broadcast -a com.handstrudel.debug.DIAGNOSTICS -p com.handstrudel.app --es cmd crash`,
    relaunch, then `node scripts/diagnostics-report.mjs --platform android` lists one crash with frames. Repeat with
    `anr` and tap the screen while it is blocked (API 30+; the row appears after the next launch). Analytics off: no row.
32. Release build: provoke a crash the same way in an internal build if one has the hook, otherwise check a real
    report later; frames read correctly with that build's `mapping.txt`.

**K. Older Android and release**

33. Android 10–12: no notification prompt; pushes arrive after sign-in.
34. `./gradlew :app:bundleRelease` with one property missing (the keystore, the RevenueCat key, the Google client
    id or one of the four Firebase values) fails and names it; with everything set it produces a signed bundle,
    version 1.0.2 (3).
35. Install from the internal track: `adb shell pm get-app-links com.handstrudel.app` shows `verified` for
    `handstrudel.com`; an `https` watch link opens the app.

**L. 1.0.1 regression**

36. Play along with a post, record at half speed, trim, export, private drafts, comments, email-code and Google
    sign-in, deep links `handstrudel://watch|comments|sound|play/<uuid>`, the review prompt path. Nothing changed.

## 6. Status after integration (2026-12-06)

`android/1.0.2` holds the five workstream branches, merged in the order store, stage, discovery, growth,
platform. No merge had a conflict. `origin/claude/android-parity-1.0.1` and `origin/release/1.0.2` had not moved
since the base was made. Version: `versionName` 1.0.2, `versionCode` 3 (1.0.1 was 2).

Checked on the merged tree: `:app:assembleDebug`, `:app:testDebugUnitTest` (1078 tests in 93 classes, one of them
skipped) and `cargo test` in `core/` (51 tests) all pass. Every build here had no RevenueCat key, no Google client
id and no Firebase values.

**Nothing in this release has been run on a device or an emulator.** "Done" below means: the code is written, it
compiles, its unit tests pass and it was re-read against the Swift. Section 5.3 is the list a person with a phone
still has to go through; none of its 36 steps has been done.

### 6.1 Features

| # | Feature | Status | What is left |
|---|---|---|---|
| #104 | Learn to play | Done | Device steps 6–7. The note-capture calls inside the sound engines have no JVM test (they need a WebView and the native sampler); they were checked by reading. |
| #105 | Locked feed sounds | Done | Device step 9; the purchase in step 10 needs the live store. |
| #106 | Octave-band touches | Done | Device step 5. |
| #108 | Chord voicing | Done | Device step 4. The Rust change ran as host tests only; Gradle builds it for the four ABIs. |
| #109 | Store: Pro and HandStrudel+ | Done | Owner steps 4.2–4.4, then device steps 10–11. No Play product has been loaded or bought. |
| #110 | Sound pages | Done | Device step 8. `sound_page_opened` is sent from one `LaunchedEffect`, checked by reading. |
| #111 | Push | Partial | The app side is written and is off until the owner's Firebase values (4.1). No build here had them, so Firebase start-up, token registration, the permission prompt, delivery and taps have never run. The backend sends no "New take" and no daily-sound pushes on either platform, so the `Take replies` switch does nothing (4.5 step 21). |
| #112 | Daily sound and streaks | Done | Device steps 15–18. |
| #113 | Invites and intro tracker | Done | Rewards need `REVENUECAT_SECRET_KEY` and live RevenueCat (4.3). Device steps 19–22. |
| #116 | Reply with a take, Challenge a friend | Done | Device steps 12–14, with two accounts. |
| #118 | Funnel and crash diagnostics | Partial | Funnel: done; Android sends eleven events iOS defines but does not call yet (1.11). Diagnostics: native-crash rows have no stack frames, and native crashes and ANRs are only reported on Android 11 and later. Rows are refused until the migration in 4.1 step 5 is applied; the app keeps them until then (6.6). |
| #119 | Admin moderation | Done | Device steps 27–29, with a moderator account (4.5 step 19). |
| #120 | Seed posts | Nothing to port | The owner publishes them (4.5 step 20). |

### 6.2 Seams, as wired on the merged tree

Each seam has one implementation, and no caller reaches an empty stub.

| Seam | Implementation | Reached from |
|---|---|---|
| Learn from a post | `AND/ui/nav/LearnFlow.kt` (stage), through `DefaultAppNavigator` | `PerformanceStart.Learn` from the post detail and the sound page |
| Locked-sound paywall | `AND/ui/nav/LockedSoundFlow.kt` and `StoreEntryPoints.LockedSoundPaywallHost` (store), mounted once in `AND/ui/HandStrudelApp.kt` | every "play this sound" on a sound the viewer has not unlocked |
| Reply with a take | `AND/ui/nav/ReplyFlow.kt`; the composer posts `reply_to` only while its `Reply to @user` toggle is on | `PerformanceStart.Reply` from the post detail, the sound page and the challenge card |
| Feed and screen slots | `AND/ui/slots/GrowthSlots.kt`, `DiscoverySlots.kt`, `PlatformSlots.kt`: every function has a body and at least one caller | feed cell, action rail, post detail, sound page, public profile, composer, stage overlay, drafts, Music home, Account |
| Funnel events | `Funnel.recorder` is the app's analytics, set in `PlatformLaunch.start` | every `Funnel` function has a caller, except `firstNotePlayed` (Android keeps its 1.0.1 `first_note` path) |
| Push registration | `Push.registrar` is `FcmPushRegistrar`, installed only when the four Firebase values are set; otherwise the default does nothing | `AuthManager`: sign-in and the session restored at launch (`accountChanged`), sign-out before the session ends (`signingOut`). A first post and a first follow ask for the permission (`askAfterMilestone`) |
| Deep links | `MainActivity` hands every intent to `PlatformLaunch.onIntent` (notification taps) and then to the navigator; `LinkHooks.inviteCapture` is growth's | `handstrudel://watch, comments, sound, play, reply, invite` and `https://handstrudel.com/watch` and `/invite` |
| Launch hooks | `PlatformLaunch`, `DiscoveryLaunch`, `GrowthLaunch` start their services; `StoreLaunch` and `StageLaunch` are empty on purpose | `AppServices`, once |

### 6.3 What integration changed

The builders left four `TODO(` markers. All four are settled; `grep -rn "TODO(" android/` finds none.

1. **Pickers open the Pro paywall.** A locked row in the Instrument, Chord Progression or Scale picker now opens
   `StoreEntryPoints.ProPaywall` (`Every instrument, scale, and chord progression is yours with Pro.`), as iOS does.
   It used to open the control sheet's upgrade sheet. Section 1.5 is corrected.
2. **The store says when purchases have loaded.** `StoreState.entitlementsLoaded` is true once the customer info has
   arrived at least once, and from the start in a build without a RevenueCat key.
3. **A hand theme that is not unlocked is left, as on iOS.** `StreakThemeLoanCoordinator` waits for that flag
   instead of making the store reload. Once the server has said what it lends and the store has said what is
   owned, a selected hand theme that is not unlocked falls back to the first theme. Before, only the theme of an
   ended loan was left, so a HandStrudel+ theme stayed selected after the subscription ended, because Android
   keeps the selection across launches (iOS starts every launch on the first theme). The selection is checked
   again when what the store says is owned changes. While the store has not loaded, nothing is taken away,
   except that an ended loan waits at most 15 s. Camera filters are not checked: iOS keeps the last filter
   across launches without a check too.
4. **Sound page reply button.** "Reply with a take" on the sound page is the outlined button with the hint
   `Opens this sound and posts your next take as a reply`, not the post detail's accent button.
5. **No Compose UI test libraries.** Platform asked for `ui-test-junit4` and `ui-test-manifest` so the
   Notifications sheet could get an instrumented test. They were not added: the sheet only exists in a build
   with Firebase values and nothing here can run an instrumented test. It stays a device check
   (`docs/android-push-diagnostics.md` section 6, step 4).

### 6.4 Known gaps

Three gaps that stood here are closed (6.6): the migrations have run on a Supabase stack, the release guard
checks the Firebase values, and CI builds the instrumented tests and a release. What is left:

- The Edge Function tests (5.1, last command): 51 of 52 pass here. `r2_test.ts` does not load under Node 22,
  which cannot strip the constructor parameter property in `r2.ts`. Both files are unchanged from `release/1.0.2`;
  this round did not touch them. No workflow runs these tests.
- The two instrumented test classes (engine, push) are built by CI and have never run: no device, no emulator.
- A signed release build with the real keystore and keys has not been made. CI builds the release variant
  unsigned and without keys.
- The backend queues no "New take" push and no daily-sound push, on iOS or Android (4.5 step 21). Nothing in the
  Android app can change that; adding the trigger changes what iOS users receive, so it is left to the owner.
- A build without the Firebase values has no Notifications row, so its player cannot change the per-type
  switches there. Only a debug build or a release built with the override is such a build.
- Android sends eleven funnel events that iOS 1.0.2 defines but does not call yet (1.11; 4.5 step 24). This is
  on purpose: the call sites are the ones PR #118 lists for the other iOS pull requests.

### 6.5 What only a device can show

Everything in 5.3. The parts most likely to hide a problem, from the builders' own lists:

- **Store:** products loading from Play, buying Pro, subscribing, the trial wording, restore, a pending purchase;
  the store closing itself after the unlock; an iOS subscriber getting HandStrudel+ on Android.
- **Stage:** how 7th chords sound and whether 12 wedges are easy to hit; octave bands under a finger; a recorded
  note track lining up with the video, trimmed and at half speed; Learn mode timing.
- **Feed and sound pages:** layout at large font sizes, paging, the unlock screen appearing after the sheet closes,
  the `Pro sound` badge changing right after a purchase.
- **Daily sound:** the card in every state, the countdown, the theme loan unlocking, ending with the app open, and
  the fallback after a loan or a subscription that ended while the app was closed.
- **Invites, replies, moderation:** share sheet contents, every link form including App Links, the reward sheet
  after a real grant, the reply round trip between two accounts, moderation with a real moderator account.
- **Push and diagnostics:** everything (6.1). Use `docs/android-push-diagnostics.md` section 6.
- **All screens:** TalkBack labels and order. No Compose screen from this round has been rendered.

### 6.6 After the parity audit (2026-12-06)

An audit of the merged branch against the Swift, the SQL and this spec found every feature present and listed
eight gaps. What was done about each:

| Gap | Outcome |
|---|---|
| The release guard did not check the Firebase values | Fixed. The guard (4.4) now needs all four and names the missing ones with their property and environment variable. The BuildConfig fields and the guard are made from one list in `android/app/build.gradle.kts`. Checked with dry runs of `:app:bundleRelease`: nothing set (four items named), one Firebase value missing (only that one named), everything set (passes). |
| The push migration and its pgTAP files had not run on a Supabase stack | Done. `.github/workflows/database-tests.yml` now also runs on pushes to `android/**` branches. For commit `aa244c3` it applied every migration, the two Android ones last, to a fresh Supabase database and passed all 24 pgTAP files (618 tests). Nothing was applied to production. |
| Crash reports were lost, and push registration failed quietly, when the app is ahead of the two migrations | Fixed for the reports: the one refusal that means "this backend does not take Android rows yet" keeps them for the next launch (1.11). Registration was already retried at each launch; both conditions are now logged (logcat tags `Diagnostics` and `Push`). The backend still has to be deployed first (4.1 step 5). |
| No Notifications row in a build without Firebase values | Left as specified (2.5, 5.3 step 3). It only mattered for a release shipped without the values, which the guard now stops. |
| Take-reply and daily-sound pushes are never queued | Not changed: the same on iOS, and adding the trigger changes what iOS users receive. Owner decision, 4.5 step 21. |
| Android sends eleven funnel events iOS does not call yet | Left as specified (1.11): the call sites are the ones PR #118 lists. Owner step 24 covers reading the report. |
| An unused store entry point and a stale comment | Fixed: `StoreEntryPoints.UpgradeSheet` is removed (`PaywallSheet` is the port of the iOS `upgradeSheet`), and the comment in `AND/social/SupabaseProvider.kt` is corrected. |
| CI built no release and did not compile the instrumented tests | Fixed: `Build & Test` now also builds the instrumented test APK, checks that a release task without keys stops at the guard and names all four items, and builds the release with the override (R8, lintVital). The instrumented tests still never run. |

Checked after these changes, on this machine: `:app:testDebugUnitTest` (1089 tests in 93 classes, one of them
skipped as before), `:app:assembleDebug`, `:app:assembleDebugAndroidTest` and
`:app:assembleRelease -Phandstrudel.allowIncompleteRelease=true`. Still nothing has run on a device or an
emulator, and no build had a real key: the Firebase check of the guard was exercised with placeholder values in
dry runs, and the kept-reports path with a recorded PostgREST error body in unit tests, not against a backend
that lacks the migration.
