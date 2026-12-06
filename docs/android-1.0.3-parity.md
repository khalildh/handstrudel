# HandStrudel Android 1.0.3 parity spec

Source of truth: iOS `origin/release/1.0.3` (head 4cb0ad0, "Bump iOS to 1.0.3 (44)").
Android base: `android/1.0.3` = `origin/android/1.0.2` merged with `origin/release/1.0.3`.
This document is for the Seams agent and five workstream agents: **format**, **surfaces**,
**remote**, **sharing**, **ai**.

**Status:** all five workstreams are merged into `android/1.0.3`. Section 6 says what is done,
what is partial and what has not been verified.

Path abbreviations used everywhere below:

| Short | Full path |
| --- | --- |
| `AND/` | `android/app/src/main/java/com/handstrudel/` |
| `AT/` | `android/app/src/test/java/com/handstrudel/` |
| `iOS/` | `ios/HandStrudel/HandStrudel/` |
| `iOST/` | `ios/HandStrudel/HandStrudelTests/` |

Rules that apply to every section:

- Port the Swift behaviour as it is. Copy strings, limits, ids, table, RPC and function names
  exactly. If iOS looks wrong, port it and add a line to your final report.
- User-facing strings are Kotlin literals next to the UI (no `strings.xml`), as in 1.0.2.
- iOS accessibility identifiers become Compose `testTag`s with the same text.
- No RevenueCat, Google sign-in or Firebase keys exist in the build environment, and remote
  config may never be fetched. Every feature must do nothing harmful in that state.
- Never call the real `generate-instrument` function or production Supabase from code you run.
- 1.0.3 adds **no analytics or funnel events** on iOS (checked: the 1.0.2...1.0.3 diff of
  `iOS/` has no `Funnel.` or `AppAnalytics` change). Do not add any on Android. The existing
  `play_this_sound_tapped` is **not** sent by the instrument buttons on iOS; do not send it.

Not in scope: #115 (web player), iPad, the Suno song feature.

Known iOS limits to keep: surface chords are always triads; the Following and repost lists
show no instrument chip; the own-profile list shows no chip; the format-2 picker is a plain
menu behind its key; the AI generator only makes wheels; the instrument editor only edits wheels.

---

## 0. Decisions

### 0.1 Kotlin or Rust core

| Piece | Where | Why |
| --- | --- | --- |
| Instrument model, JSON parsing, loader, repairs, document, surface geometry, hit-testing | Kotlin (`AND/instruments/`) | iOS does not link the core; the Swift files and `shared/instruments/fixtures` are the reference. The document must keep the file as received (unknown fields, AI marker) as a JSON tree, which kotlinx.serialization does directly. JVM unit tests never load the `:core` `.so` (`testOptions.unitTests.isReturnDefaultValues`, see `android/app/build.gradle.kts`), so fixture tests could not exercise Rust. Geometry is read by Compose every frame and every UniFFI call is slow on low-end phones (see the comments in `AND/engine/modes/ChordMelodyModeController.kt`). |
| Remote config resolver, version compare, rollout bucket | Kotlin (`AND/remote/`) | Same reasons; `java.security.MessageDigest` gives SHA-256. |
| Surface player (zone to sound, hold/latch/retrigger) | Kotlin (`AND/instruments/surface/`) | Mirrors `iOS/Engine/InstrumentSurfacePlayer.swift`, which is Swift-only. Uses the Kotlin music helpers already in `AND/models/MusicTheory.kt`. |
| Hand-tracked Scale/Split wheel radii | **Rust core** (`core/handstrudel-core/src/chord_melody_mode.rs`) | On Android the chord+melody manager is the Rust one. It hard-codes `SPLIT_DEADZONE` 0.36 and `SPLIT_OCTAVE_BAND_THRESHOLD` 0.80. iOS 1.0.3 made them per-manager (`geometry`, `melodyOctaveBand`). The manager must take them from the playing instrument, so the core gets two setters (section 2.1). Only **format** edits `core/`. |

### 0.2 Things that differ on Android

| Topic | iOS | Android |
| --- | --- | --- |
| Platform sent to the server | `p_platform = "ios"` | `p_platform = "android"`. Both RPCs already accept it (`supabase/migrations/20261122000000_remote_config.sql`). No backend change is needed. |
| App version sent | bundle version | `BuildConfig.VERSION_NAME`. It must be plain `major.minor.patch` (`"1.0.3"`); anything else makes the RPC raise `Invalid app version`. The Seams agent sets `versionName = "1.0.3"`, `versionCode = 4`. |
| Update buttons | open `update.app_store_url` (must start with `https://apps.apple.com/`) | open the Play listing of the installed package: `market://details?id=<packageName>` with package `com.android.vending`, falling back to `https://play.google.com/store/apps/details?id=<packageName>` (`SocialConfig.PLAY_MARKET_URL` / `PLAY_LISTING_URL` already hold these for `com.handstrudel.app`). The key `update.app_store_url` is still resolved exactly like iOS (so `shared/remote-config/fixtures/resolve.json` passes) but its value is **not used** for the button. Do **not** add a Play URL key to `shared/remote-config/keys.json`: `iOST/RemoteConfigTests.swift` `testDefaultsMatchSharedKeys` requires the key set to equal the Swift definitions. |
| Blocking screen button text | "Update on the App Store" | "Update on Google Play" (the only string that changes). |
| Debug-only switches | `#if DEBUG`, launch arguments | `BuildConfig.DEBUG`, and a boolean in `SharedPrefsStore` (key `forceAIInstruments`). |
| Opening an instrument file | Document type `com.handstrudel.instrument`, extension `.handstrudel-instrument`, from Files / AirDrop / Messages | `ACTION_VIEW` intent filters (section 3.10) plus the in-app "Import" button, which uses the system document picker and always works. Export goes through the share sheet with `FileProvider`. |
| "Play this instrument" where a post sheet has no start handoff | Works everywhere (notification) | Shown only where the hosting screen passes an `onStart` handoff, the same rule Android 1.0.2 uses for "Play this sound" (`ClipPresetCard` in `AND/ui/social/feed/CreatorVideoSheet.kt`). Save and Remix always show. Every current host passes one, including the root `Sheet.Post` / `Sheet.Challenge` host of shared links (`SocialEntryPoints.CreatorVideoSheet` hands `{ onDismiss(); navigator.start(it) }`), so in practice the buttons show everywhere, as on iOS. |
| UI-test probes `MIDIProbe`, `EngineNoteLog` | DEBUG, `--uitesting` only | Not ported. They exist only for XCUITest. Android has no UI test libraries; note counts are asserted in JVM tests through a fake sound sink instead. |
| Stored draft whose instrument no longer loads | The draft's details file fails to decode as a whole. The draft is still listed, but bare: its title, mode, sound, notes, reply target and instrument are lost. | Only the instrument is dropped; the draft keeps every other detail (`LenientPostedInstrumentSerializer`, 3.6). Report this difference; do not change iOS. |
| Bundled library with no readable file (a broken build only), and before it is read at launch | `InstrumentLibrary.all` is empty; only `scaleWheel` / `splitWheel` fall back to the code wheels. | `InstrumentLibrary.all` (and so `InstalledInstruments.all` and every picker) is the two code-fallback wheels, "Scale Wheel" and "Split Wheel", as the seam (3.2) defines it. A working build always reads the 15 files at launch, so users never see this. |
| Importing a file that is not JSON | The system's decoding error text. | "This isn't a HandStrudel instrument this app can play." (the loader's `malformed`, 3.2). |

### 0.3 iOS oddities found (port as they are, already reported here)

- PR #117 and #121 text says "up to 200" saved instruments. The SQL trigger and
  `MyInstrumentsStore.limit` say **500**. Port 500.
- `instrument_generation_limit` (SQL) reads `app_config` rows with `platform in ('all','ios')`
  only. An `android` row for `ai_instruments.daily_limit_*` has no effect. Quotas are per user
  per UTC day across devices, so this is correct as long as the owner uses `platform = 'all'`.
- The hand-tracked wheel scales hand distance by 0.92 for every wheel while drawing and touch
  use the instrument's `radius` (PR #107 note). The file's `radius` drives drawing and touch only.
- The post sheet's "Save to My instruments" is disabled when the creator turned remixes off.
- `ContentView.pendingInstrument` (the instrument waiting for a session to start) is cleared
  only when it plays, when the unlock screen closes with the sound still locked, and when a
  sound is refused because a session is already running or starting. `pendingLearn` and
  `pendingReply` are also cleared when the session does not start (`trySharedSound`); the
  instrument is not. So after "setup unavailable", an engine start error or a start that
  never finishes it stays set, and it plays at the start of the next session the player
  opens, whatever that session was opened for. Ported as it is (`InstrumentFlow`, 3.4).
- "Make an instrument" → "Try <summary>" (`MakeInstrumentPanel.apply`) sets `engine.bpm` for a
  suggested tempo. That property is display only: the engine's UI timer overwrites it with the
  smoothed tempo (`manualBPM` or the mapped value) within 125 ms (`EngineController.swift`), so
  the player's tempo never changes and the message still says "Applied … BPM". Android does not
  change the tempo either (`MakeInstrumentModel.applySuggestion`). If iOS is changed to set
  `manualBPM`, Android should call `StudioEngine.setManualBPM` at the same place.
- "Make an instrument" panel transitions: iOS gives the panel
  `.transition(.move(edge: .bottom).combined(with: .opacity))`, but neither the sparkles toggle
  nor the panel's `onClose` runs inside `withAnimation`, so the transition may not animate on
  iOS at all. Android slides the panel in, and out for its own Close and "Not now"; closing from
  the sparkles button removes it at once. Check both on devices before changing either.
- `InstrumentSurfaceView.drawBands` for a wedge (iOS lines 113-118) adds the first band arc,
  then `move(to:)` the point at the second band radius on the wedge's **end** edge, then
  `addArc` for the second band. SwiftUI joins the current point to the start of the new arc
  with a straight line, so every banded wedge (for example every note wedge of the starter
  Halo, radial with `octave_bands`) shows a dashed chord from its end edge to its start edge
  at the second band radius. The likely iOS fix is to start each arc on a fresh subpath
  (move to the arc's own start point first). Android draws the same chord on purpose
  (`InstrumentSurfaceView.kt` `drawBands`: `moveTo`, then `arcTo(forceMoveTo = false)`) and
  should change only after iOS does.

---

## 1. Feature specs

### 1.1 #107 Instrument files and the wheels (workstream: format)

iOS sources to port:

| File | Lines | What |
| --- | --- | --- |
| `iOS/Models/InstrumentSpec.swift` | 1-403 | model, coding, `load`, `validated`, `WheelGeometry`, `WheelRules`, `InstrumentLibrary` |
| `iOS/Engine/ChordMelodyModeManager.swift` | diff 1.0.2...1.0.3 | `geometry`, `melodyOctaveBand` |
| `iOS/Engine/EngineController.swift` | 229-232, 596-604, 1396-1480, 1636-1672 | `customInstrument`, `wheelInstrument`, `wheelRules`, `wheelSwapHands`, `playInstrument`, `routeWheelSound`, `instrumentForPosting`, `switchMode` clearing, `configureWheelManager`, `chordMelodyTones` |
| `iOS/Engine/ChordMelodyModeController.swift` | diff | uses `configureWheelManager`, `chordMelodyTones`, manager swap |
| `iOS/Views/SplitChordMelodyOverlayView.swift`, `iOS/Views/SplitTouchOverlay.swift` | diff | geometry parameters |
| `iOS/App/ContentView.swift` | wheel overlay call sites (search `engine.wheelRules`) | overlays read rules |
| `iOST/InstrumentSpecTests.swift` | all | tests to port |
| `shared/instruments/README.md`, `schema.json`, `fixtures/*.json`, `library/*.json` | all | format, fixtures, library |

#### File format (version 1)

```json
{
  "format": "handstrudel.instrument",
  "format_version": 1,
  "id": "builtin.scale-wheel",
  "name": "Scale Wheel",
  "description": "…",            // optional
  "ai_generated": true,          // optional
  "surface": { "type": "split_wheel", "radius": 1.0, "rest_radius": 0.36, "octave_band_radius": 0.8 },
  "chords": { "side": "left" },                      // left | right
  "notes": { "source": "scale_one_octave",           // scale_one_octave | chord_tones_three_octaves
             "octave_band": true,
             "highlight_chord_tones": true }         // optional
}
```

Constants: `formatName = "handstrudel.instrument"`, `formatVersion = 2` (highest written and
asked for), `supportedVersions = 1..2`, `nameLimit = 40`, `descriptionLimit = 200`,
`byteLimit = 16 * 1024`. Wheel ranges: `radius` 0.7..1.0, `rest_radius` 0.2..0.5,
`octave_band_radius` max 0.92, min 0.6, and at least `rest_radius + 0.25`.

Unknown fields are ignored by the spec but kept by the document (section 1.2).

#### Loader: `InstrumentSpec.load(bytes): Loaded(spec?, issues)`

Rejections return `spec = null` and exactly one issue; they stop at the first failing rule:

1. `bytes.size > 16384` → `too_large`.
2. Not JSON, not a JSON object, or a header field of the wrong type (a `format` that is not a
   string; a `format_version` that is not a whole number) → `malformed`.
3. `format` missing, null or not `"handstrudel.instrument"` → `unsupported_format`.
4. `format_version` missing, null or not in 1..2 → `unsupported_version`.
   (iOS decodes a header of two optional fields first, `InstrumentSpec.load`; 3.2 "Decoding
   rules".)
5. Full decode fails (missing field, wrong type, value outside its vocabulary such as an unknown
   `surface.type`, `chords.side`, `notes.source`, zone role, style) → `malformed`.
   A `surface.type` other than `split_wheel` with `format_version` 1 → `malformed`.
6. `validated()`:
   - `id` must match `^[a-z0-9][a-z0-9._-]{0,79}$`, else `id_invalid`.
   - `name`: trim whitespace and newlines, keep the first 40 characters (Swift `Character`s:
     use grapheme clusters, `AND/capture` already has `graphemePrefix`), trim again. Empty →
     `name_missing`. Changed → repair `name_trimmed`.
   - `description`: same with 200; empty becomes null. Changed → `description_trimmed`.
   - If the file has a layout (format 2, section 1.2): run `layout.validated()`. A rejection
     returns that single issue. Otherwise append the layout's repairs.
   - Else (wheel): clamp `radius` → `radius_clamped`; clamp `rest_radius` → `rest_radius_clamped`;
     `bandMin = max(0.6, rounded(rest_radius + 0.25))`, clamp `octave_band_radius` to
     `bandMin..0.92` → `octave_band_radius_clamped`.

`rounded(v) = Math.round(v * 1_000_000) / 1_000_000.0` with **half away from zero**. Kotlin's
`kotlin.math.round` is half-even and must not be used; write
`fun rounded(v: Double) = (if (v < 0) -floor(-v * 1e6 + 0.5) else floor(v * 1e6 + 0.5)) / 1e6`.
All validation math is `Double`.

Issue codes (the enum's serialized names, in this order): `too_large`, `malformed`,
`unsupported_format`, `unsupported_version`, `id_invalid`, `name_missing`, `zones_missing`,
`zone_invalid`, `zones_overlap`, `name_trimmed`, `description_trimmed`, `radius_clamped`,
`rest_radius_clamped`, `octave_band_radius_clamped`, `surface_clamped`, `zone_clamped`,
`zone_moved`, `zone_resized`, `zones_dropped`, `octave_bands_removed`, `label_trimmed`,
`gesture_dropped`. Each repair is reported once, in the order the rules run.

A repaired instrument, encoded and loaded again, must load with no issues.

#### Derived values

- `isBuiltIn = id.startsWith("builtin.")`; `isAIGenerated = ai_generated == true`;
  `isSurfaceInstrument = layout != null`;
  `surfaceType = layout?.surface?.type ?: "split_wheel"`;
  `baseMode = if (notes.source == scale_one_octave) StudioMode.SCALE else StudioMode.SPLIT`.
- iOS `WheelGeometry(radius, restRadius, octaveBandRadius)`, `standard = (1.0, 0.36, 0.80)`. The
  Kotlin type is named `InstrumentWheelGeometry` (`STANDARD`), because
  `com.handstrudel.ui.studio.common.WheelGeometry` already exists.
- `WheelRules(geometry, chordsOnRight, voicing, noteSource, notesOctaveBand, highlightChordTones)`
  from a spec: `chordsOnRight = chords.side == right`,
  `voicing = ChordVoicing.defaultFor(scaleWheel = source == scale_one_octave)`,
  `highlightChordTones = notes.highlight_chord_tones ?: false`.
  - `swapHands(playerSwap) = playerSwap != chordsOnRight`
  - `chordNameSuffix = voicing.chordNameSuffix` ("⁷" for sevenths, else "")
  - `chordTones(key, scale, degree) = voicing.notes(key, scale, degree)`
  - `noteLanes(key, scale, chordDegree)`: `scale_one_octave` → `scaleNotesOneOctave(key, scale)`;
    chord tones → the voiced chord in octaves 0, +12, +24, de-duplicated and sorted
    (this is the existing `voicedMelodyLanes` in `AND/models/MusicTheory.kt`).
  - `chordToneLanes(...)`: empty when `highlightChordTones` is false, else the lane indexes whose
    pitch class is in the chord.

#### Library and built-ins

`shared/instruments/library/` holds 15 files: `builtin.scale-wheel` "Scale Wheel",
`builtin.split-wheel` "Split Wheel", `demo.wide-wheel` "Wide Wheel", and twelve format-2
starters (`builtin.beat-box`, `builtin.chord-grid`, `builtin.chord-ring`, `builtin.drum-pads`,
`builtin.floating-orbs`, `builtin.halo`, `builtin.note-grid`, `builtin.pulse-chords`,
`builtin.rainbow-arc`, `builtin.scale-keys`, `builtin.strum-ladder`, `builtin.synth-pads`).

`InstrumentLibrary.all`: every `*.json` in the bundled `library` folder that loads, sorted by
`(isBuiltIn ? 0 : 1, isSurfaceInstrument ? 1 : 0, name)`. `scaleWheel` and `splitWheel` are the
entries with ids `builtin.scale-wheel` / `builtin.split-wheel`, with code fallbacks if the asset
is missing: "Scale Wheel" (standard geometry, chords left, `scale_one_octave`, `octave_band`
true, `highlight_chord_tones` true) and "Split Wheel" (standard geometry, chords left,
`chord_tones_three_octaves`, `octave_band` false, highlight absent).

The library reaches the app **at build time** from `shared/`, never by copying files into the
Android tree: a Gradle `Copy` task `generateInstrumentAssets` copies
`rootProject.file("../shared/instruments/library")` `*.json` into
`build/generated/assets/instruments/instruments/library/`, registered with
`android.sourceSets["main"].assets.srcDir(...)` and `preBuild.dependsOn(...)`, the same pattern
as `generateStrudelAssets`. The app reads `assets/instruments/library/*.json`. JVM tests read
`shared/instruments/library` directly from the repo (walk up from `user.dir`, as
`AT/app/FunnelAllowListTest.kt` does).

#### Engine behaviour (the "play this instrument on stage" seam, wheel half)

State on the engine (not persisted; a new process starts on the built-in wheels):

- `customInstrument: InstrumentSpec?`. Set only by `playInstrument`. **Every** `switchMode`
  clears it, clears `customInstrumentSource`, and calls `instrumentSurface.load(null)`.
  `applySoundSetup` switches mode, so it clears it too.
- `customInstrumentSource: PostedInstrument?`: the document and source post behind the custom
  instrument.
- `wheelInstrument` = `customInstrument`, else the Scale built-in in Scale mode, else the Split
  built-in.
- `wheelRules` = `wheelInstrument.rules` with `voicing` replaced by the player's `chordVoicing`
  for the current mode. The file never decides the voicing.
- `wheelSwapHands = wheelRules.swapHands(playerSwap = chordMelodySwapHands)`.
- `surfaceInstrument` = `customInstrument` when it has a layout, else null.

`playInstrument(spec)`:
- Surface instrument: `switchMode(MELODIC)`, then `customInstrument = spec`, give the surface
  player its sink and music context, `instrumentSurface.load(spec)` (section 1.2).
- Wheel: `switchMode(spec.baseMode)`, then `customInstrument = if (spec.isBuiltIn) null else spec`.
- Key, scale, progression, BPM and the SoundFont instrument are never changed.

`playInstrument(document, sourceVideoId)`: `playInstrument(document.spec)`, then
`customInstrumentSource = if (customInstrument == null) null else PostedInstrument(document, sourceVideoId)`.

`routeWheelSound(useSoundFont)`: in Scale mode set `scaleUseSoundFont`; in Split mode set
`splitUseSoundFont`. Nothing in other modes.

`instrumentForPosting`: null without a custom instrument; the stored source when
`source.document.spec == customInstrument`; null when `InstalledInstruments.all` (bundled plus
catalogue) contains the custom instrument; else `PostedInstrument(InstrumentDocument(spec), null)`.

Wheel manager configuration each tick (`configureWheelManager`), in Scale and Split modes:
- layout = `SCALE` when `rules.noteSource == scale_one_octave || rules.notesOctaveBand`, else `SPLIT`
- manager geometry = `rules.geometry` (rest radius and octave band radius)
- manager melody octave band = `rules.notesOctaveBand`
- manager swap = `rules.swapHands(playerSwap)`

In every other mode: layout radial/grid as today, standard geometry, band true, the player's swap.

Tone tables (`chordMelodyTones`): chord = `rules.chordTones`, melody = `rules.noteLanes`, where
`rules` is `wheelRules` in Scale/Split modes and the Split built-in's rules elsewhere, always
with the player's voicing. The melody hand for the low-pass mapping is chosen with the
**manager's** swap (`wheelSwapHands` in wheel modes).

Chord-tone instruments run in the Split mode slot and use Split's "Voice through SoundFont"
setting. Scale-source instruments use Scale's.

#### Drawing and touch

`SplitScaleWheelOverlay` (`AND/ui/studio/overlays/ScaleWheelOverlay.kt`) reads `wheelRules`:
- outer radius = `min(w, h) / 2 * geometry.radius`
- rest hole = outer × `geometry.restRadius`; octave band line = outer × `geometry.octaveBandRadius`
- chord side from `wheelSwapHands`
- the notes side draws the octave band and accepts band touches when `rules.notesOctaveBand`
  (this replaces the `scaleMode` test for the band)
- melody lanes = `rules.noteLanes`; highlighted lanes = `rules.chordToneLanes`
- chord names = chord display name + `rules.chordNameSuffix`
- accessibility wedge anchor radius = `(restRadius + octaveBandRadius) / 2`

Touch (`HandStrudelEngine.wheelTouchEnterChord/Melody`): chord tones from `wheelRules`; melody
lane from `rules.noteLanes(...)` with the snap degree as today; the octave band shifts the note
only when `rules.notesOctaveBand`. A touch inside `geometry.restRadius` plays nothing.

**Built-in wheels must look and play exactly as in 1.0.2.** The two built-in files equal the
old constants (1.0 / 0.36 / 0.80; Scale: sevenths, one octave, band, highlight; Split: triads,
chord tones × 3 octaves, no band, no highlight). `AT/engine/WheelTouchTest`,
`AT/ui/studio/...WheelGeometry*` tests from 1.0.2 must pass unchanged.

Also on release/1.0.3 (commit 951ef38): the Radial wheel names chords with the voicing-aware
helper (`wheelChordName(degree)`). Android's `RadialWheelOverlay` already builds names with the
voicing (`StudioMusic.splitChordNames(key, intervals, zoneDegrees, voicing)`); format confirms
with a test that Radial chord names carry "⁷" when the voicing is sevenths and changes nothing else.

Entitlement: none. Remote keys: none for the wheels themselves (the picker that lets a player
choose a non-built-in file is gated in 1.2). Analytics: none. Backend: none.

Fixtures that must pass (format-1 subset): `bad-id`, `band-too-close-to-rest`,
`clamps-geometry`, `empty-name`, `future-version`, `ignores-unknown-fields`, `long-name`,
`unknown-surface`, `valid-scale-wheel`, `wrong-format`.

---

### 1.2 #122 Format 2: surfaces (data half: format; rendering and playing half: surfaces)

iOS sources:

| File | Lines | Owner |
| --- | --- | --- |
| `iOS/Models/InstrumentLayout.swift` | 1-540 | format |
| `iOS/Models/InstrumentDocument.swift` | 1-179 | format |
| `iOS/Models/InstrumentSurfaceGeometry.swift` | 1-316 | format |
| `iOS/Engine/InstrumentSurfacePlayer.swift` | 1-504 | surfaces |
| `iOS/Views/InstrumentSurfaceView.swift` | 1-372 | surfaces |
| `iOS/App/ControlSheetView.swift` | 270-353, 444-480 | surfaces (picker) |
| `iOS/App/ContentView.swift` | search `engine.surfaceInstrument`, `InstrumentSurfaceView` | surfaces (stage) |
| `iOS/Engine/MIDIProbe.swift` | all | not ported (0.2) |
| `iOST/InstrumentLayoutTests.swift` | all | geometry and validation tests: format; player tests: surfaces |

#### Format 2 file

Same header as format 1 with `"format_version": 2`. If `surface.type == "split_wheel"` the file
is a wheel exactly as in 1.1 (fixture `v2-split-wheel`). Otherwise the top level carries the
layout and `chords` / `notes` are absent:

```
surface:  { type: radial|grid|keys|strips|pads|arc|orbs,
            rows?, columns?,                    // grid
            orientation?: horizontal|vertical,  // keys, strips
            inner_radius?, outer_radius?,       // radial, arc
            start_angle?, end_angle?,           // arc (degrees, clockwise from up)
            motion?: drift|pulse, amount?, period? }   // orbs
zones:    [ { role: note|chord|chord_tone|drum|expression,
              degree?, octave?, slot?, tone?,
              drum?: kick|snare|hihat|crash|ride|tom,
              parameter?: filter|hipass|reverb|delay|volume|pan|drive|crush,
              axis?: x|y, hand?: left|right|any, behavior?: hold|latch|retrigger,
              octave_bands?: bool, frame?: {x,y,w,h}, shape?: round|rounded, label? } ]
gestures: { play: pinch|hover (default pinch),
            expressions: [ { hand: left|right,
                             input: x|y|spread|pinch|fist|rotation|thumbCurl|indexCurl|middleCurl|ringCurl|pinkyCurl,
                             parameter, invert? } ] }
visuals:  { palette: theme|aurora|ember|ocean|candy|mono (default theme),
            shape: rounded|round|square (default rounded),
            effect: none|glow|particles|ripple (default glow),
            labels: notes|degrees|none (default notes) }
```

`gestures` and `visuals` may be absent (defaults). For a non-wheel file the spec's wheel fields
hold placeholders (`surface` 1.0/0.36/0.8, chords left, `scale_one_octave`, band false) and are
not encoded. Encoding writes the layout's `surface`, `zones`, `gestures`, `visuals` at top level.

Ranges: rows 1..8 (default 3), columns 1..6 (default 4); `inner_radius` 0.2..0.6,
`outer_radius` 0.6..1.0 (default 1.0), minimum ring depth 0.3; angles -100..100, minimum arc
span 60; orb `amount` 0..0.06 (default 0.02), `period` 2..20 (default 8). Zone: degree 0..20,
octave -2..2, slot 0..7, tone 0..3, label limit 12. Gestures: at most 6 expressions.
`maximumZonesPerHand = 16`. Reference play area 340 × 480, minimum zone side 44, band fraction 0.28.

Display titles: drums "Kick", "Snare", "Hi-hat", "Crash", "Ride", "Tom". Expressions "Filter",
"Hi-pass", "Reverb", "Delay", "Volume", "Pan", "Drive", "Crush", mapped to engine param ids
`lpf`, `hpf`, `reverb`, `delay`, `gain`, `pan`, `shape`, `crush`.

Zone helpers: `isPitched` = role is note, chord or chord_tone; `resolvedHand = hand ?: any`;
`resolvedBehavior = if (isPitched) behavior ?: hold else retrigger`;
`hasOctaveBands = isPitched && octave_bands == true`. `surface.isFree` = pads or orbs.

#### `InstrumentLayout.validated()` (run by the loader; port `iOS/Models/InstrumentLayout.swift` exactly)

In this order. "Rejected" returns that one issue.

1. No zones → rejected `zones_missing`. Any zone incomplete → rejected `zone_invalid`.
   Complete means: on a free surface it has a `frame`; note has `degree`; chord has `slot`;
   chord_tone has `tone`; drum has `drum`; expression has `parameter`.
2. `surface.normalize()` → `surface_clamped` if any present value changed. Start from a surface
   with only `type`, then keep the fields of that type:
   - grid: rows clamped (missing → 3), columns clamped (missing → 4)
   - keys, strips: orientation (missing → horizontal)
   - radial, arc: `outer` clamped (missing → 1.0); `innerMax = rounded(min(0.6, outer - 0.3))`;
     `inner` clamped to `0.2..innerMax` (missing → `min(0.45 for arc / 0.35 for radial, innerMax)`)
   - arc also: `start` clamped to -100..40 (missing → -70); `end` clamped to
     `(start + 60)..100` (missing → `max(70, start + 60)`)
   - orbs: motion (missing → drift), amount clamped (missing → 0.02), period clamped (missing → 8)
   - pads: nothing
   A missing value taking its default does **not** count as a change. Fields of other surface
   types are removed silently.
3. Each zone `normalize(on: surface)`: start from a zone with only `role` and `hand` (hand `any`
   becomes absent); keep only the role's field, clamped (`zone_clamped` when a value changed);
   pitched zones keep `behavior` (absent when `hold`), `octave_bands`, and `octave` (0 becomes
   absent); expression zones keep `axis`; free surfaces keep `frame` and `shape`; `label` is
   trimmed to 12 characters (`label_trimmed`; empty becomes absent).
4. Free surfaces, per zone: `frame.clampIntoPlayArea()` (w and h into 0..1,
   `x = rounded(min(1 - w, max(0, x)))`, same for y) → `zone_moved` when changed; then
   `growToMinimum`: `minW = 44/340`, `minH = 44/480`, `w = max(w, minW)`, `h = max(h, minH)`;
   when changed, w and h are rounded **up** at 1e6 (`ceil(v * 1e6) / 1e6`), the centre is kept
   (`x = rounded(centerX - w/2)`, same for y) and the frame is clamped again → `zone_resized`.
5. Zone count: walk zones in order; a zone counts for each hand it can be played by (`any`
   counts for both); keep it only while all of its hands are below 16. Then keep at most
   `InstrumentSurfaceGeometry.capacity(of: surface)` zones. If the count changed → `zones_dropped`.
6. For each zone that states `octave_bands`: it stays true only if the zone is pitched and its
   banded extent on the reference geometry is at least `2 * 44 - 0.001`. A true that does not fit
   → `octave_bands_removed`. The field ends as `true` or absent.
7. Free surfaces: reference geometry `hasOverlappingZones()` → rejected `zones_overlap`.
8. Gesture expressions, in order: keep while fewer than 6 are kept, and not
   (`play == pinch` and `input == pinch`), and no kept expression already uses `"<hand>.<input>"`,
   and no kept expression **or zone** already controls that `parameter`. Otherwise drop →
   `gesture_dropped`.

#### `InstrumentSurfaceGeometry(layout, rect)` (port `iOS/Models/InstrumentSurfaceGeometry.swift`)

`ZoneShape`: `Rect(rect, corner)`, `Circle(center, radius)`,
`Wedge(center, inner, outer, start, end)` (radians, clockwise from up). Functions: `contains`,
`bounds`, `anchor`, `minimumSide`, `bandedExtent`, `octaveBand(at)`, `value(at, axis)`,
`expanded(by)`, `overlaps`. Constants: `REFERENCE_RECT = 340 × 480`, `MINIMUM_ZONE_SIDE = 44.0`,
`BAND_FRACTION = 0.28`.

- `angle(dx, dy) = atan2(dx, -dy)`; `point(center, r, a) = (cx + r sin a, cy - r cos a)`.
- `octaveBand(at)`: fraction from the bottom (rect), from the bottom of the circle, or from the
  inner edge (wedge); `>= 1 - 0.28` → +1; `< 0.28` → -1; else 0.
- `value(at, axis)`: x left to right, y bottom to top, clamped 0..1.
- `overlaps` tolerance 0.5: rect/rect needs the intersection to exceed the tolerance in both
  dimensions; circle/circle `distance < ra + rb - tol`; circle/rect nearest point
  `< radius - tol`; anything else compares bounds (intersection width and height > tol).
- `shape(of index, time)`:
  - grid: columns default 4, rows default 3; cell `(index % columns, index / columns)`;
    `visuals.shape == round` → circle radius `min(w, h) / 2`, else rect with the corner radius.
  - keys / strips: vertical → low to high from the **bottom**, height `rect.height / count`;
    horizontal → width `rect.width / count`.
  - radial: radius `min(w, h) / 2`, span `2π / count`, inner default 0.35, outer default 1.0,
    centre the rect's centre.
  - arc: radius `min(width / 2, height)`, start/end default -70/70 degrees, inner default 0.45,
    centre `(midX, maxY)`.
  - pads / orbs: `frame` as fractions of the rect. Orbs add `orbMotion`. Round when
    `zone.shape ?: (if visuals round or surface is orbs → round else rounded)` is `round`: the
    inscribed circle.
- Corner radius: `square` 4, `rounded` and `round` 14.
- `orbMotion(index, time)`: `reach = amount * min(w, h)`, `period = max(0.5, period ?: 8)`,
  `phase = 2π t / period + index * 2.399`; drift → offset `(reach sin(phase), reach cos(phase * 0.83))`,
  swell 0; pulse → offset 0, swell `reach sin(phase)` (the shape is inset by `-swell`).
- `envelope(of)`: the resting shape expanded by `reach * 1.415` (drift) or `reach` (pulse);
  used by the overlap check.
- `hit(point, time, hand)`: zones in **reverse** order; skip zones whose `resolvedHand` is the
  other hand; returns `InstrumentHit(zoneIndex, octave)` where octave is the band when the zone
  `hasOctaveBands`, else 0.
- `capacity(of surface)`: grid `rows * columns`; keys/strips `floor(length / 44)` with length
  480 when vertical (10) and 340 when horizontal (7); radial `max(1, floor(2π * middle / 44))`
  with `middle = (inner + outer) / 2 * 170`; arc `max(1, floor(span * middle / 44))` with radius
  170; pads/orbs unlimited.

#### `InstrumentDocument` (port `iOS/Models/InstrumentDocument.swift`)

Holds `json` (the file as received, a `JsonObject`) and `spec` (the repaired instrument).

- `InstrumentDocument.fromBytes(bytes)`, `fromJson(element)`, `fromSpec(spec)`. Each validates
  through the loader and throws `InstrumentLoadException(issue)` on rejection, whose message is:
  - `unsupported_version` → "This instrument was made with a newer HandStrudel. Update the app to play it."
  - `too_large` → "This instrument file is too large."
  - anything else → "This isn't a HandStrudel instrument this app can play."
- `data`: compact JSON, keys sorted (recursively), `/` not escaped. Equality of documents is
  equality of `json`.
- `name` = `spec.name`. `isAIGenerated` = `json["ai_generated"] == true` or
  `json["generator"]["kind"] == "ai"`.
- `remixCopy(suffix = first 6 characters of a random UUID, lower case)`: id
  `"${spec.id.take(67)}.remix-$suffix"`, name `"${spec.name} remix".take(40)`; everything else kept.
- `setting(path, value)`: returns a copy with one dotted path replaced and re-validated.
- `exportFile(dir)`: pretty-printed, keys sorted, written to
  `instrument-export-<UUID>/<safeName>.handstrudel-instrument`, where `safeName` is the name
  without any of `/\:?%*|"<>`, trimmed, or "Instrument" when empty.
- `importBytes(bytes)` (iOS `importFile`): rejects more than `16384 * 4` bytes with `too_large`
  before parsing. Bytes that are not JSON are rejected as `malformed`, with the third text
  above (0.2).
- `FILE_EXTENSION = "handstrudel-instrument"`, MIME `application/vnd.handstrudel.instrument+json`.
- `isInstrumentFile(name)`: ends with `.handstrudel-instrument`, case-insensitive.
- `PostedInstrument(document, sourceVideoId: UUID?)`.

The server decides copy or remix by comparing JSON, and the AI marker lives in fields the spec
may not read, so anything that travels (posts, My instruments, exports) is the **document's
`json`**, never a re-encoded spec.

#### Playing a surface (workstream: surfaces)

`InstrumentMusicContext(key, scale, progression: List<Int>, voicing = TRIAD)`. The engine builds
it from `selectedKey`, `selectedScale`, `chordMelodyProgression.degrees` and **never passes a
voicing**, so surface chords are triads (known limit).

`InstrumentMusic`:
- `chordDegree(slot)` = `progression[slot % size]` (0 when empty).
- `sound(zone, band, heldChordDegree)`: `shift = 12 * ((zone.octave ?: 0) + band)`.
  - note: lanes = `scaleNotesOneOctave(key, scale)`;
    `lanes[degree % n] + 12 * (degree / n) + shift`; no lanes → `60 + shift`.
  - chord: the voiced chord on `chordDegree(slot)`, each + shift.
  - chord_tone: `chordNotesWithSeventh(...)` of `heldChordDegree ?: chordDegree(0)`, each +12;
    index `tone` clamped into the list; + shift.
  - drum → the drum; expression → the parameter.
- `label(zone, style)`: the zone's `label` first. Style `none` → "". Drum and expression →
  their titles. Style `notes`: chord → chord display name (+ "⁷" only if the context voicing is
  sevenths), else the pitch-class name of the first note. Style `degrees`: note →
  `(degree % scaleSize) + 1`; chord → Roman numeral I..XII of `chordDegree + 1`; chord_tone →
  "R", "3", "5", "7".
- `soundDescription(zone)`: note names with octave joined by spaces; a drum's raw value; an
  expression's param id.

`InstrumentSoundSink`: `noteOn(voice, midi, velocity)`, `noteOff(voice)`,
`oneShot(midis, velocity, duration)`, `drum(drum)`, `expression(parameter, value)`.

`InstrumentSurfacePlayer` (observable state: `instrument`, `activeZones: Map<Int, Double>`,
`latchedZones: Set<Int>`, `heldChordDegree`, `handCursors`, `playRect`; `context` defaults to
C major with progression `[0, 4, 5, 3]`):
- `load(instrument?)` releases everything and resets state.
- `begin(id, point, hand)`, `move(id, point)`, `end(id)`, `releaseAll()`.
  A contact that began on an expression zone stays captured by it until it lifts.
- Entering a zone:
  - expression → `setExpression(parameter, value(at point, axis))`
  - drum → `sink.drum`
  - pitched, `hold` → voices `"inst-<contactId>-<i>"`, velocity 0.6 for chords, 0.75 otherwise
  - pitched, `retrigger` → `oneShot(..., duration = 0.5)`
  - pitched, `latch` → toggles only on `begin` (not on drag-in); voices `"inst-latch-<zone>-<i>"`
- Dragging from one zone to another releases the first and enters the second; moving between
  octave bands of the same zone replays it.
- Held chord: the last chord zone held; when none is held, the last chord played. chord_tone
  zones follow it.
- `setExpression(parameter, value)`: clamp 0..1; ignore changes smaller than 0.005.

Engine sink (`EngineInstrumentSink`): uses the SoundFont sampler when `scaleUseSoundFont` is on
and the sampler starts, else the Strudel synth (`noteOn(voice, midi, waveform, velocity)`).
One-shots: SoundFont `oneShot`, or `strudel.playNote`. Drums: `strudel.playHit(drum raw value)`,
drum haptic, `lastDrumHit`. Expressions: `PARAM_MAP[paramId]`,
`mapped = min + value * (max - min)`, `engine.smoothed[id] = mapped`,
`strudel.setSynthParam(id, mapped)`. Notes update `lastGridNote` and fire the note haptic.
Notes must reach the take's note capture (`engine.noteCapture`) the way wheel notes do, so
"Learn to play" tracks record surface takes; iOS gets this from the shared sound paths. iOS
also forwards to jam voices and the loop recorder; port those only where the Android engine
already has the equivalent hook, otherwise leave a `// TODO(surfaces)` and report it.

Hand play (`InstrumentSurfaceModeController.tick`): refresh the player's context; for each
hand (`"hand-left"`, `"hand-right"`): no hand → release its pinch detector and `player.end(id)`.
Point = the hand's pinch point mapped to the screen with the camera's aspect-fill mapping (the
same mapping `HandOverlay` uses). `gestures.play == pinch`: a pinch detector's
began / held / ended phases call begin / move / end. `hover`: begin or move every frame. Then
gesture expressions: `raw = clamp(hand value for input)`, inverted when `invert`, passed to
`setExpression`. Publish hand cursors. Finally `engine.evaluateDrumLoopsIfChanged("instrument")`.

Rendering (`InstrumentSurfaceView`): port `iOS/Views/InstrumentSurfaceView.swift`.
- Play rect = the stage bounds inset by top `safeTop + 96`, left/right 14, bottom
  `safeBottom + 140` (dp). Only touches that start inside the play rect are taken; the studio
  controls keep theirs.
- Each zone: path inset 3; fill alpha 0.78 active / 0.30 idle; stroke alpha 1 active / 0.7 idle,
  width 2.5 active / 1.5 idle, 4 with dash `[6, 4]` when latched; glow (blur 18) when active and
  effect is `glow`; octave band lines dashed at 0.28 from each edge; ripple (1.1 s cycle, radius
  `10 + progress * minSide * 0.7`); particles (10); an arrow along the axis for expression zones;
  label size `min(20, max(11, minimumSide * 0.28))`, bold rounded, white with shadow, at the
  shape's anchor; hand cursors as 28 dp white rings.
- Colour: `palette[colorIndex % palette.size]`, where the index is the degree (note), slot
  (chord), tone (chord_tone), the drum's position in the enum, or the zone index (expression).
  Palettes: `theme` = [accent, overtone, mediaAccent, ink] of the studio theme;
  `aurora` 7CF5C8 5EC8FF A88BFF FF8BD8 9DFF8B; `ember` FF8A3D FF5A5F FFC857 E84A7F FFA07A;
  `ocean` 3DA5FF 2EE6D6 6C7BFF 8FE3FF 4FD1A5; `candy` FF7AC6 FFD36E 7AE7FF B7FF7A C79BFF;
  `mono` F2F2F2 C8C8C8.
- Animate (frame clock) only for orbs or the `particles` / `ripple` effects.
- Multitouch contact ids `"touch<N>"`. `enabled = !engine.isPaused && app in foreground`; when it
  turns false, lift every touch.
- Accessibility: one node per zone, `testTag("surface-zone-<index>")`, content description = the
  notes-style label (or the role's raw value when empty), state description = `soundDescription`,
  role Button, a square of `min(44, minimumSide * 0.6)` at the anchor (it follows moving orbs).
  Its click action plays the zone like a short tap (begin, then end after 320 ms, the wheel
  overlays' preview length); iOS gets the same from VoiceOver's synthesised tap.

Stage integration (iOS `ContentView`), when `surfaceInstrument != null`:
- draw `InstrumentSurfaceView` instead of the mode overlay
- hide the code pill, the centre note text, the note badge and the beat ring; the tap-to-hide
  chrome surface and filter swipe of the melodic family are off
- the top bar, camera status, bottom controls, recording, drafts, loops and note tracks work as
  in any mode (a take records the surface; `drafts.begin` gets `engine.instrumentForPosting`,
  which is null for bundled and catalogue instruments)
- the control sheet's Play tab shows the PERFORMANCE section with the line
  "Plays in your key, scale, chords and sound." followed by the picker

#### Instrument picker (surfaces)

Visible when `instrumentFilesVisible && (mode is SPLIT or SCALE || surfaceInstrument != null)`,
where `instrumentFilesVisible = BuildConfig.DEBUG || remote key instruments.surfaces_enabled`.

- A row with the label "Instrument file" and, on the right, a menu button showing
  `wheelInstrument.name`, `testTag("instrument-file-picker")`.
- Menu content: `InstalledInstruments.all` grouped by surface type in the order
  `split_wheel, radial, grid, keys, strips, pads, arc, orbs`, section titles "Wheels", "Radial",
  "Grids", "Keys", "Strips", "Pads", "Arcs", "Orbs"; only groups that have instruments. Each item
  shows the name, with a checkmark when its id equals `wheelInstrument.id`,
  `testTag("instrument-file-<id>")`, and calls `engine.playInstrument(spec)`.
- Then, when `InstalledInstruments.mine` is not empty, a section "My instruments": each item
  shows the name; a checkmark when its spec id equals `wheelInstrument.id`; otherwise
  "<name> (Made with AI)" with a sparkles icon when the document is AI generated;
  `testTag("instrument-file-<spec id>")`; calls
  `engine.playInstrument(item.document, item.sourceVideoId)`.
- Placement in the Play tab's mode section: in Split and Scale modes, after
  "Swap hands (right = chords)" and before "Auto-strum (re-articulate on each beat)". With a
  surface instrument, at the top of the section after the "Plays in your key…" line.
- Debug builds only, directly after the picker's place, in all four chord-family modes (Chord
  Melody, Radial, Split, Scale; iOS shows it in every mode of that section, `#if DEBUG`): a toggle
  "Make an instrument (AI)", `testTag("force-ai-instruments")` (owned by **ai**, section 1.5).
  The sparkles button itself still shows in Scale and Split only.

Remote keys: `instruments.surfaces_enabled` (bool, default **false**) gates the picker in
release builds. Entitlement: none. Analytics: none. Backend: none.

Fixtures that must pass: all 33 files in `shared/instruments/fixtures` (`expect.accepted`,
`expect.issues` in order, `expect.surface`, `expect.name`, `expect.zone_count`, and every
`expect.values` dotted path into the re-encoded repaired instrument with 1e-6 accuracy; a
repaired instrument reloads with no issues).

---
### 1.3 #114 Remote config, update gate, store copy, instrument catalogue (workstream: remote)

iOS sources:

| File | Lines | What |
| --- | --- | --- |
| `iOS/Models/RemoteConfig.swift` | 1-462 | store, keys, resolver, versions, rollout, install id, fetcher, cache |
| `iOS/Models/InstrumentCatalog.swift` | 1-171 | catalogue |
| `iOS/Views/RemoteUpdateGate.swift` | 1-121 | banner, blocker, refresh triggers |
| `iOS/Views/StoreView.swift` | diff (Pro card) | remote store copy |
| `iOS/App/ContentView.swift` | 141-170, 506-511, 538 | feed kill switch |
| `iOS/Social/FeedService.swift` | `pageSize` | page size |
| `iOST/RemoteConfigTests.swift`, `iOST/InstrumentCatalogTests.swift` | all | tests to port |
| `docs/remote-updates.md`, `shared/remote-config/README.md`, `keys.json`, `fixtures/*.json` | all | contract |
| `supabase/migrations/20261122000000_remote_config.sql`, `supabase/tests/database/remote_config.test.sql` | all | backend |
| `scripts/remote-config.mjs` | all | owner's admin tool |

#### Backend contract (already deployed with iOS 1.0.3; no change expected)

Tables `public.app_config` and `public.instrument_catalog`: RLS on, no client grants. Clients
read only through two security-definer RPCs, callable as `anon`:

`POST <SUPABASE_URL>/rest/v1/rpc/app_config_for`
body `{"p_platform": "android", "p_app_version": "1.0.3"}` →
`[{ "id": <bigint>, "key": <text>, "value": <json>, "rollout_percent": <0..100>, "priority": <int> }]`,
already filtered by platform (`all` or `android`), version range and `enabled`, ordered by key,
priority desc, id desc. Errors (HTTP 400, code `22023`): `Invalid platform`, `Invalid app version`.

`POST <SUPABASE_URL>/rest/v1/rpc/instrument_catalog_for`
body `{"p_platform": "android", "p_app_version": "1.0.3", "p_max_format_version": 2}` →
`[{ "id": <text>, "format_version": <int>, "body": <text: the instrument JSON>, "sort_order": <int>, "updated_at": <timestamptz> }]`,
at most 200 rows ordered by `sort_order, id`.

Request headers for both: `Content-Type: application/json`, `apikey: <anon key>`,
`Authorization: Bearer <anon key>` (always the anon key, even when signed in). Timeout 10 s.
The fetch fails (throws) when `SocialConfig.isConfigured` is false or the status is not 2xx.

The install id never leaves the device; the rollout is applied on the device.

The remote workstream may change `supabase/`, `shared/` or `scripts/` **only** if Android cannot
work otherwise. Nothing found in this research requires it. If it becomes necessary: iOS must
keep working, a new migration needs a timestamp later than `20261123020000`, and
`supabase/tests/database/*.test.sql` (run by `.github/workflows/database-tests.yml`, which also
runs on `android/**` pushes) must pass and be extended.

#### Keys and defaults (`shared/remote-config/keys.json`; the Android table must equal it)

| Key | Type | Limits | Default |
| --- | --- | --- | --- |
| `feed.enabled` | bool | | `true` |
| `feed.page_size` | number | 5..30 | `10` |
| `store.pro_title` | string | max 40 | `"Pro"` |
| `store.pro_features` | string_array | max 6 items × 80 | `["128 instruments", "Every scale, from modes to exotic", "Every chord progression", "Every preset and drum pack"]` |
| `store.pro_note` | string | max 80 | `""` |
| `update.minimum_version` | version | | `null` |
| `update.recommended_version` | version | | `null` |
| `update.message` | string | max 200 | `""` |
| `update.app_store_url` | string | none; must start with `https://apps.apple.com/` | `"https://apps.apple.com/app/id6764415289"` |
| `instruments.remote_enabled` | bool | | `true` |
| `instruments.surfaces_enabled` | bool | | `false` |
| `ai_instruments.enabled` | bool | | `false` |
| `ai_instruments.daily_limit_free` | number | 0..1000 | `5` |
| `ai_instruments.daily_limit_pro` | number | 0..1000 | `25` |
| `ai_instruments.daily_limit_plus` | number | 0..1000 | `50` |

A unit test must assert that the Kotlin definitions' key set, types, limits and defaults equal
`shared/remote-config/keys.json` (read from the repo; shape
`{ "keys": { "<key>": { "type", "default", "min"?, "max"?, "max_length"?, "max_items"?, "doc" } } }`),
like `testDefaultsMatchSharedKeys`.

#### Resolution (must pass `shared/remote-config/fixtures/*.json`)

- `AppVersion.parse(text)`: split on `.` keeping empty pieces; 1 to 3 pieces; each piece 1 to 6
  ASCII digits; missing parts are 0; anything else is null. Compare parts lexicographically.
  Fixture `versions.json`: `parse[] {input, parts|null}` and the compare cases (-1, 0, 1).
- `RemoteRollout.bucket(key, installId)`: SHA-256 of the UTF-8 bytes of `"<key>:<installId>"`,
  first 4 bytes as a big-endian unsigned 32-bit number, mod 100. The install id is used as is
  (case matters). `includes = bucket < rolloutPercent`. Fixture `buckets.json`:
  `cases[] {key, install_id, bucket}` (at least 15 cases).
- `RemoteConfigKeys.resolve(rows, installId)`: start from the defaults. Group rows by key; ignore
  keys not in the table. Order a key's rows by `(priority, id)` descending. Take the first row
  that is included by the rollout **and** normalises; if none, keep the default.
- `normalize(value, key, kind)`:
  - bool key + JSON boolean → as is
  - number key + finite JSON number → round half away from zero
    (`if (v < 0) -floor(-v + 0.5) else floor(v + 0.5)`; 12.6 → 13), then clamp to min..max
  - string key + JSON string → cut to the limit (characters). For `update.app_store_url` a value
    not starting with `https://apps.apple.com/` is rejected.
  - string_array key + JSON array whose items are **all** strings → first `maxItems` items, each
    cut to `maxLength`. One non-string item rejects the whole value.
  - version key + JSON string that parses as a version → as is; + JSON null → null
  - anything else → rejected (the row is skipped)
  Fixture `resolve.json`: `cases[] {name, install_id, rows, expect}`; `expect` maps some keys to
  the resolved value (`null` = no value). Also assert an unknown key resolves to nothing.
- `UpdateRequirement.of(current, minimum, recommended)`: `None` when `current` does not parse
  (a "dev" build is never blocked). `Required(minimum)` when minimum parses and
  `current < minimum`. Else `Recommended(recommended)` when it parses and
  `current < recommended`. Else `None`. An unparseable minimum is ignored.

#### Store behaviour (`RemoteConfig`)

- `platform = "android"`, `MINIMUM_FETCH_INTERVAL_MS = 15 * 60 * 1000`.
- `RemoteInstall.id()`: a random UUID string created once and stored under the key
  `remoteConfigInstallID` in `SharedPrefsStore`. Not an advertising id, not tied to the account,
  never sent anywhere. (iOS stores an upper-case UUID; any stable random string is equivalent
  because buckets are per install.)
- Cache file `filesDir/RemoteContent/remote-config.json`:
  `{ "appVersion": String, "fetchedAt": <epoch ms>, "rows": [row…] }`.
  At construction: read it; ignore it when `appVersion` differs from the running version
  (the server filtered it by version); else `values = resolve(rows)`.
  Without a cache the values are the defaults, no file is written, `lastSuccess` is null.
- `refreshIfNeeded()`: return if a fetch attempt started less than 15 minutes ago; else
  `refresh()`. `refresh()`: if a fetch is in flight, await it; else set `lastFetchAttempt = now`
  **before** fetching (failed fetches are throttled too), fetch, decode rows; on any error or a
  body that does not decode, keep the current values and the cache untouched.
- `apply(rows)`: replace the whole snapshot (a missing row means "back to default", an empty
  list means all defaults), set `lastSuccess`, write the cache.
- `launchValues`: resolved once per process from the cache on disk at first use.
  `launchFeedPageSize = launchValues["feed.page_size"] ?: 10`. It does not change during the
  process even when a fetch brings a new value.
- When to refresh (iOS `.remoteUpdates`): once when the UI first appears and every time the app
  returns to the foreground: `RemoteConfig.refreshIfNeeded()` then
  `InstrumentCatalog.refreshIfNeeded()`.
- Debug builds only (iOS uses the env vars `HANDSTRUDEL_REMOTE_CONFIG_FIXTURE` /
  `HANDSTRUDEL_INSTRUMENT_CATALOG_FIXTURE`): when the file
  `filesDir/RemoteContent/remote-config-fixture.json` (or `instrument-catalog-fixture.json`)
  exists, its content (a JSON array of rows) replaces the network response. A tester pushes it
  with `adb shell run-as com.handstrudel.app sh -c 'mkdir -p files/RemoteContent && cat > files/RemoteContent/remote-config-fixture.json' < rows.json`.
  Release builds never look for these files.

Typed accessors (the seam other workstreams read, section 3.3): `feedEnabled`, `feedPageSize`,
`proTitle`, `proFeatures`, `proNote` (null when empty), `minimumVersion`, `recommendedVersion`,
`updateMessage` (null when empty), `updateRequirement`, `remoteInstrumentsEnabled`,
`instrumentSurfacesEnabled`, `aiInstrumentsEnabled`.

#### What each key does in the app

- `feed.enabled` false (and social configured): the Feed composable is not composed at all; the
  Feed tab shows the placeholder (icon and "Feed" title as for an unconfigured build) with the
  detail text "The feed is taking a short break. Your music, drafts and account still work.";
  the tab bar is the normal one. Music, drafts and the Account tab keep working. The value is
  live: when it flips while the app is open the feed appears or disappears. On the very first
  launch (no cache) the feed shows until the first fetch lands.
- `feed.page_size`: page size of the Latest and Following feeds, profile lists and play-along
  lists (everything that uses `FeedService.PAGE_SIZE`), read once per launch from the cached
  copy. Discover stays 24. The "more pages" checks that compare `page.size == PAGE_SIZE` keep
  working because they read the same value.
- `store.pro_title`, `store.pro_features`, `store.pro_note`: the Pro card
  (`AND/ui/store/StoreScreen.kt` `ProCard`). Title replaces "Pro". The bullets replace the four
  built-in ones; icons by position are the existing four (piano keys, quarter-note triplet,
  circular arrows, square stack) and a plain checkmark for the 5th and 6th. When `proNote` is not
  null it is shown under the bullets, footnote size, semibold, accent colour,
  `testTag("store-pro-note")`. The tag "One-time", prices and buttons never come from remote
  config. Defaults equal the 1.0.2 Pro card.
- `update.minimum_version` / `update.recommended_version` / `update.message`: the update gate.
- `instruments.remote_enabled`: the catalogue.
- `instruments.surfaces_enabled`, `ai_instruments.enabled`: read by surfaces and ai.
- `ai_instruments.daily_limit_*`: server-side only. The app never reads them (it shows the
  quota the function returns).

#### Update gate

Placed over the whole app (root of `HandStrudelApp`), `showsBanner = !engine.isRunning`.

Banner, when `showsBanner` and the requirement is `Recommended(version)` and the stored
dismissed version (`SharedPrefsStore` key `remoteUpdateDismissedVersion`) is not that version:
top of the screen under the status bar, padding 16 horizontal / 8 top,
`testTag("update-banner")`:
- download-arrow icon
- title "Update available"
- text: `update.message`, or "A new version of HandStrudel is ready." when empty
- button "Update", `testTag("update-banner-open")` → opens the Play listing
- close button, content description "Dismiss", `testTag("update-banner-dismiss")` → stores the
  version; the banner stays hidden for that version and returns for a newer one

Blocker, when the requirement is `Required`: a full-screen opaque layer above everything
(including a running stage and any sheet), not dismissible, `testTag("update-required")`:
- title "Update required"
- text: `update.message`, or
  "This version of HandStrudel is no longer supported. Update to keep playing." when empty
- button "Update on Google Play" (iOS: "Update on the App Store"), max width 320 dp,
  `testTag("update-required-open")` → opens the Play listing
- All touches below are blocked. System back sends the app to the background
  (`moveTaskToBack(true)`); it never closes the blocker. Add no engine logic iOS does not have
  (iOS only covers the app).

Opening the Play listing: `Intent(ACTION_VIEW, Uri.parse("market://details?id=" + context.packageName)).setPackage("com.android.vending")`;
on `ActivityNotFoundException` open
`https://play.google.com/store/apps/details?id=<packageName>` in the browser.

#### Instrument catalogue (`InstrumentCatalog`)

- `all` = bundled library, then accepted downloads (only when `instruments.remote_enabled`).
- `refreshIfNeeded()`: nothing when the key is off; same 15-minute throttle (its own
  `lastFetchAttempt`); same in-flight sharing; a failed or malformed response keeps the last
  good set.
- `accept(rows, bundledIds, supportedFormat = 2)`, per row in order:
  1. `format_version > 2` → skip (`NewerFormat`)
  2. load `body` through `InstrumentSpec.load`; rejected → skip (`Rejected(issues)`); repairs are
     applied like bundled files
  3. spec id or row id starts with `builtin.` → skip (`ReservedId`)
  4. spec id ≠ row id → skip (`IdMismatch`)
  5. id equals a bundled id → skip (`BundledCollision`); bundled files always win
  6. id already accepted → skip (`Duplicate`)
  7. else accept
- Cache file `filesDir/RemoteContent/instrument-catalog.json`:
  `{ "appVersion", "fetchedAt", "rows": [accepted rows as received] }`. Dropped when the app
  version differs. Cached rows are validated **again** at start (rules may be newer than the cache).
- An instrument that is unpublished disappears on the next successful fetch.
- The accepted list is published to `InstalledInstruments.setCatalog(...)` (section 3.2). When
  the key is off the published list is empty.

Entitlement: none. Analytics: none.

Fixtures that must pass: `shared/remote-config/fixtures/versions.json`, `buckets.json`,
`resolve.json`, `keys.json` equality, and "shared instrument fixtures behave the same when
downloaded" (each `shared/instruments/fixtures` input passed as a catalogue row body is accepted
or skipped exactly as its `expect.accepted` says, when its id is not reserved).

---

### 1.4 #121 Instruments on posts, My instruments (workstream: sharing)

iOS sources:

| File | Lines | What |
| --- | --- | --- |
| `iOS/Social/PostInstruments.swift` | 1-128 | summary, chain link, play request, `instrument(for:)`, `instrumentChain(for:)` |
| `iOS/Social/MyInstruments.swift` | 1-329 | item, remote, store, sync |
| `iOS/Social/InstrumentViews.swift` | 1-475 | chip, post sheet, My instruments, editor, stage chip |
| `iOS/Social/SocialModels.swift` | diff | `Video.postInstrument`, `VideoPostFields.attach` |
| `iOS/Social/PostComposerView.swift` | 74, 116-135, 211-224 | composer toggles |
| `iOS/Social/VideoUploader.swift` | 40, 75 | upload parameters |
| `iOS/Views/RecordingDraftsView.swift` | 24, 119-124 | draft field |
| `iOS/Social/FeedView.swift` | diff | chip and sheet on the feed cell and post detail |
| `iOS/App/ContentView.swift` | 777-830, search `showInstruments`, `MyInstrumentsStore` | open, play, file open, account sync |
| `iOS/Views/StartOverlayView.swift` | 130-135 | "Instruments" shortcut |
| `iOST/PostInstrumentTests.swift` | all | tests to port |
| `supabase/migrations/20261123020000_post_instruments.sql`, `supabase/tests/database/post_instruments.test.sql` | all | backend |
| `supabase/functions/publish-upload/index.ts`, `supabase/functions/_shared/instrument-spec.ts` | all | upload |

#### Backend contract (deployed with iOS 1.0.3; no change expected)

**Upload.** `publish-upload` `submit` takes four more optional `fields`:

| Field | Type | Sent when |
| --- | --- | --- |
| `instrument_spec` | the instrument document's JSON object, as received | an instrument is shared |
| `instrument_source_id` | uuid string | the instrument came from a post |
| `instrument_remixes_allowed` | bool | an instrument is shared (the "Allow remixes" value) |
| `instrument_ai_generated` | bool `true` | only when the document is AI generated; otherwise omitted |

All four are omitted when nothing is shared. The function drops an invalid spec (larger than
16 KB compact, or failing the server's check) and still publishes the post. The database trigger
`resolve_video_instrument` decides: no source → `own`; source missing, hidden, blocked or
without a spec → `copy` with no source; JSON equal to the source's → `copy` credited to the
source's maker, remixes allowed only if both agree; JSON different and the source forbids
remixes → the instrument is removed from the post; else `remix`.

**Feed rows.** Views `feed_videos`, `following_videos`, `saved_videos` and
`weekly_challenge_entries` carry eight more columns: `has_instrument` (bool),
`instrument_spec_name` (text, at most 40 chars), `instrument_kind` (`own` | `copy` | `remix`),
`instrument_remixes_allowed` (bool), `instrument_ai_generated` (bool),
`instrument_source_id` (uuid), `instrument_source_username` (text),
`instrument_remix_count` (int). `following_activity_videos` and `my_reposted_videos` do not
have them, and own-profile rows read from `videos` have no `has_instrument`: no chip there
(known limit; Android gets it for free by reading the same views).

**The instrument itself.**
`GET rest/v1/videos?select=instrument_spec&id=eq.<uuid>&limit=1` (as the viewer). Missing row or
null spec → error "This post's instrument is no longer available.". The JSON is validated with
`InstrumentDocument.fromJson` before use (a rejected file shows the document's error text).

**Remix chain.** `POST rest/v1/rpc/instrument_remix_chain` body `{"target_video": "<uuid>"}` →
`[{ "depth": int, "video_id": uuid, "username": text?, "instrument_name": text?, "instrument_kind": text? }]`,
the post first, then each source, at most 50. Callable as `anon`.

**My instruments.** Table `public.my_instruments` (`id uuid` chosen by the app,
`user_id uuid default auth.uid()`, `spec jsonb`, `kind` `saved|created|remixed|imported`,
`source_video_id uuid?`, `ai_generated bool` (set by trigger), `created_at`, `updated_at`).
RLS: a user reads, inserts, updates and deletes only their own rows. Insert check: for kinds
`saved` and `remixed` with a source, the source post must allow reuse
(`instrument_reuse_allowed`); other kinds must not carry a source. Column grant: only `spec` can
be updated. Trigger `prepare_my_instrument`: more than 500 rows → error `INSTRUMENT_LIMIT`
(SQLSTATE `54000`).

| Call | Request |
| --- | --- |
| fetch | `GET rest/v1/my_instruments?select=id,spec,kind,source_video_id,created_at,updated_at&order=created_at.desc&limit=500` |
| insert | `POST rest/v1/my_instruments` body `{id, spec, kind, source_video_id}`; PostgREST error code `42501` → **refused** (kept on the device only, never retried); `23505` → already there (treated as uploaded) |
| update | `PATCH rest/v1/my_instruments?id=eq.<id>` body `{spec}` |
| delete | `DELETE rest/v1/my_instruments?id=eq.<id>` |

All through the existing `SupabaseRest` (`SocialServices.current.rest`) with the user's token.
`spec` is always the document's `json`.

#### Recording and posting

1. When a take starts, capture stores `engine.instrumentForPosting` in the draft
   (`RecordingDraft.playedInstrument`). It is null for built-in wheels, bundled and catalogue
   instruments.
2. Post composer, only when the draft has a `playedInstrument`, placed after the
   "Reply to @user" toggle slot and before "Allow comments":
   - switch "Share instrument: <document name>", `testTag("share-post-instrument")`, default on
   - when on: switch "Allow remixes", `testTag("allow-instrument-remixes")`, default on
   - caption under them:
     - share on, remixes on: "Viewers can play, save and remix this instrument, with credit to you."
     - share on, remixes off: "Viewers can play this instrument but not save or remix it."
     - share off: "Your instrument won't be shared."
   - both disabled while the uploader is busy or a submission exists
3. On post: `playedInstrument = if (share) draft.playedInstrument else null`,
   `allowRemixes = the switch`. `VideoPostFields.attach(played, allowRemixes)` sets
   `instrument_spec = played?.document?.json`, `instrument_source_id = played?.sourceVideoId`,
   `instrument_remixes_allowed = if (played == null) null else allowRemixes`,
   `instrument_ai_generated = if (played?.document?.isAIGenerated == true) true else null`.
   The pending submission stored in the draft keeps these fields, so a resumed submit sends the
   same instrument.

#### Chip on posts

`PostInstrumentSummary` from a feed row: absent unless `has_instrument == true`.
`name = instrument_spec_name ?: "Instrument"`; `kind` (unknown text → `copy`);
`remixesAllowed` (default false); `aiGenerated` (default false); `sourceVideoId`;
`sourceUsername`; `remixCount`.

- `credit(poster)`: own → "Instrument by @<poster>"; copy → "Instrument by @<sourceUsername>"
  (nothing when there is no source username); remix → "Remix by @<poster>".
- `remixLine`: for a remix with a source username → "Remix of @<sourceUsername>'s instrument".
- `remixCountLine`: 1 → "1 remix"; n > 1 → "<n> remixes"; 0 or null → nothing.

`PostInstrumentChip`: instrument icon (two concentric circles), the name, an "AI" capsule when
`aiGenerated`, the credit at 75% opacity, a chevron-up; minimum height 44 dp;
`testTag("post-instrument-chip")`; content description "Instrument: <name>" plus ", made with AI"
when AI; state description = the credit. Tap opens the sheet.

Where it appears:
- Feed cell (`AND/ui/social/feed/FeedCell.kt`): after the sound row / instrument label and
  before "Inspired by @user". While its sheet is open the feed's playback pauses.
- Post detail (`PerformanceDetail` in `AND/ui/social/feed/CreatorVideoSheet.kt`): after the
  preset card / instrument label and before the caption (not the on-media style).
  This covers every place that opens a post sheet (profile, search, saved, sound page,
  notifications, deep links).
- Not on Following-activity and repost rows (no data).

#### Post instrument sheet (`PostInstrumentSheet`)

Title "Instrument", button "Done". Half or full height.

Header: the name (`testTag("post-instrument-name")`); "Made with AI"
(`testTag("post-instrument-ai")`) when AI; the credit (`testTag("post-instrument-credit")`);
`remixLine`; `remixCountLine` (`testTag("post-instrument-remix-count")`); then the text
"The instrument is the layout you play. Its sound comes from your own settings unless you play it exactly."

Remix chain (loaded when the sheet opens; shown only when it has more than one link): heading
"Remix chain"; each row "@<username or "creator">" and the instrument name;
`testTag("post-instrument-chain-link")`; the last link shows "Original" when its kind is `own`.

Actions (each first loads the instrument with the fetch above; while it works the buttons are
disabled):
- "Play this instrument" (primary), hint "Plays this layout with your own sound",
  `testTag("play-post-instrument")` → `PlayInstrumentRequest(document, sourceVideoId = video.id, sound = null)`.
- Only when the post has a sound setup: "Play this exactly" (or "Unlock & play this exactly"
  when `store.isLocked(setup)`), hint "Plays this instrument with this post's sound",
  `testTag("play-post-instrument-exactly")` → same request with `sound = video.soundSetup`.
- "Save to My instruments" / "Saved to My instruments" once saved,
  `testTag("save-post-instrument")`; disabled while working, when remixes are off, or when
  already saved (`store.hasSaved(post)`). Saves with kind `saved`, source post and the maker's
  username (`maker` = `sourceUsername` for a copy, else the poster), then syncs. Message
  "Saved to My instruments" (`testTag("post-instrument-message")`).
- "Remix", hint "Opens an editable copy credited to this post",
  `testTag("remix-post-instrument")`; disabled when remixes are off. Makes a `remixCopy`, keeps it
  with kind `remixed`, opens the editor titled "Remix", then syncs.
- When remixes are off: "The creator turned off saving and remixing. You can still play it."
  (`testTag("post-instrument-remixes-off")`).
- Errors show in red, `testTag("post-instrument-error")`.
- Android: the two play buttons are shown only when the host passed a start handoff (0.2).

Playing (`AppNavigator.playInstrument(request)`, iOS `openInstrument` / `playInstrument`):
1. Close the My instruments sheet and the navigator's post sheet; the caller closes its own.
2. Session running → play now. Otherwise remember the request, then open the post's sound
   (`trySharedSound(sound)`) when the request has one, else start a normal session; play when
   the session is running. It waits while the sound's unlock screen is up and is dropped when
   that screen closes with the sound still locked, or when the sound is refused because a
   session is already running or starting. Unlike a pending lesson or reply it is **not**
   dropped when the session does not start: it plays in the next session (iOS oddity, 0.3; 3.4).
3. Play now: if the request has a sound, `engine.applySoundSetup(sound, store)`; on failure show
   the alert "This setup is unavailable or requires a sound pack you don't own." and keep going
   with the player's sound. Then `engine.playInstrument(document, sourceVideoId)`. Then, when the
   sound applied, `engine.routeWheelSound(sound.useSoundFont)`.

Entitlement: a locked post sound goes to the existing unlock screen
(`LockedSoundFlow`); playing the layout alone never needs Pro. Saving, remixing and My
instruments need no purchase. Sync needs a signed-in account; signed out, everything stays on
the device.

#### My instruments

`MyInstrument(id: UUID, document, kind: saved|created|remixed|imported, sourceVideoId?, sourceUsername? (device only), createdAt, updatedAt)`.
`isEditable = kind != saved`. `origin`:
- saved: "Saved from @<user>" or "Saved from a post"
- remixed: "Remix of @<user>'s instrument" or "Remix"
- created: "Created by you"
- imported: "Imported file"

Store (`MyInstrumentsStore`), limit **500**:
- One cache file per account: `filesDir/MyInstruments/instruments-<lowercase user uuid | "device">.json`
  holding `{items, uploaded, edited, deleted, refused}` (ids). Items that no longer load are
  dropped when the file is read.
- `setAccount(id)`: switching to an account moves the signed-out ("device") items into it and
  clears the device file; signing out shows the (then empty) device list; the account's file stays.
- `hasSaved(postId)`; `save(document, fromPost, by)` (no duplicate for the same post and same
  document); `remix(document, fromPost, by)`; `addCreated(document)`;
  `importFile(...)` (kind imported; an identical document already kept is returned, not
  duplicated); `update(id, document)` (editable items only; marks it edited);
  `delete(id)`.
- Adding beyond 500 fails with "You have 500 instruments. Delete some to keep more."
- `sync()` (signed in only; one at a time): send deletes; insert items not yet uploaded and not
  refused; update edited items; fetch and merge. Any failure sets
  `syncError = "Couldn't sync your instruments. They're safe on this device."` and keeps local
  data. If the account changes mid-sync the result is discarded. A cancelled sync still saves
  what it has (iOS reaches its final `save()` when its Task is cancelled); it sets no error.
  Reported for both platforms, not changed on Android alone: `setAccount` clears the device file
  without writing the account file, so the moved items are on disk only after the next save.
- `merge(rows)`: drop uploaded items the server no longer has (unless edited locally); add
  server rows that validate (rows that do not load are skipped); the newer `updated_at` wins
  unless the item is edited locally; sort by `createdAt` descending.
- `isDeviceOnly(id) = signed out || refused.contains(id)`.
- Sync runs when the account changes (after `setAccount`) and after every save, remix, create,
  import, edit and delete.
- Every change republishes the list to `InstalledInstruments.setMine(...)` (section 3.2).

Screen (`MyInstrumentsScreen`), opened by the Music home shortcut "Instruments" (two-circle
icon, `testTag("my-instruments-button")`, after "Loops"; always shown) and by a file open:
- title "My instruments"; "Done"; "Import" (`testTag("import-instrument")`) opens the system
  document picker (`ACTION_OPEN_DOCUMENT`, types `application/json`, `application/octet-stream`,
  `*/*`)
- an optional notice row at the top (`testTag("my-instruments-notice")`)
- empty state: "No instruments yet" and
  "Save an instrument from a post, remix one, or import a .handstrudel-instrument file."
  (`testTag("my-instruments-empty")`)
- rows (`testTag("my-instrument")`): name; "Made with AI" with a sparkles icon when AI; the
  origin; "On this device only" when signed in and `isDeviceOnly`; a play button (content
  description "Play <name>", `testTag("play-my-instrument")`) →
  `PlayInstrumentRequest(document, sourceVideoId, sound = null)`; a menu (content description
  "More for <name>", `testTag("my-instrument-menu")`) with "Edit" (editable items only),
  "Export file" (`testTag("export-my-instrument")`) and "Delete"
- delete confirmation: title "Delete this instrument?", destructive button "Delete <name>"
- errors `testTag("my-instruments-error")`; the sync error text; pull to refresh runs `sync()`
- export: write the file (document rules in 1.2) under `cacheDir/instrument-export/…` and share
  it with `FileProvider` (`ACTION_SEND`, type `application/vnd.handstrudel.instrument+json`)

Editor (`InstrumentEditor`, title "Edit instrument" or "Remix"; wheel instruments only, as iOS):
- "Name" text field (`testTag("instrument-editor-name")`)
- "Remix of @<user>'s instrument" when it has a source username
- section "Layout": "Chords on" with choices "Left" / "Right"; switch "Octave rim on notes";
  slider "Wheel size" 0.7..1.0; slider "Rest hole" 0.2..0.5
- "Play" (`testTag("play-edited-instrument")`) plays the edited copy
- "Save" (`testTag("save-edited-instrument")`) applies `name`, `chords.side`,
  `notes.octave_band`, `surface.radius`, `surface.rest_radius` (both rounded to 2 decimals) with
  `document.setting(path, value)`, then `store.update` and sync

Opening a file (iOS `openInstrumentFile`): import it; on success the notice is
"Added <name> to My instruments." and a sync starts; on failure the notice is the error text.
If a session is running the text is shown as the global alert instead; otherwise switch to the
Music tab and open My instruments with the notice row.

Stage chip (`StageInstrumentChip`, top bar, before the "Make an instrument" button): shown when
`engine.customInstrument != null`: the two-circle icon and the instrument's name;
`testTag("stage-instrument")`; content description "Instrument: <name>"; state description
"Sound: <selected SoundFont instrument name>".

Remote keys: none gate #121. Analytics: none.

---

### 1.5 #117 Make an instrument (workstream: ai)

iOS sources:

| File | Lines | What |
| --- | --- | --- |
| `iOS/Models/AIInstrument.swift` | 1-185 | result, suggestion, errors, request, client, consent, examples |
| `iOS/Views/MakeInstrumentPanel.swift` | 1-367 | the panel |
| `iOS/App/ContentView.swift` | 105, 1414-1424, 1546-1595 | button, panel placement, `canMakeInstrument` |
| `iOS/App/ControlSheetView.swift` | 354-365 | debug toggle |
| `iOS/Models/RemoteConfig.swift` | 93-102 | `aiInstrumentsEnabled` with the debug override |
| `iOST/AIInstrumentTests.swift` | all | tests to port |
| `docs/ai-instruments.md`, `supabase/functions/generate-instrument/index.ts`, `supabase/functions/_shared/instrument-ai/*.ts`, `supabase/migrations/20261123010000_ai_instruments.sql` | all | backend (read only) |

#### Backend contract (never call the real function; tests use a fake)

`POST <SUPABASE_URL>/functions/v1/generate-instrument`
headers `apikey: <anon key>`, `Authorization: Bearer <the user's access token>`,
`Content-Type: application/json`; timeout 30 s. Body:

```json
{ "prompt": "…", "current": { "…": "the instrument file" }, "original_prompt": "…" }
```
`current` and `original_prompt` are sent only for a refine. `current` is the instrument object
exactly as the server returned it (not re-encoded from the spec).

200 response:
```json
{ "instrument": { }, "suggested_music": { "key": "D", "scale": "Minor", "bpm": 70 },
  "status": "ok", "ai_generated": true, "seed_id": "…",
  "attempts": 1, "latency_ms": 2100, "quota": { "used": 3, "limit": 5, "remaining": 2 } }
```
`status` is `ok`, `repaired` or `fallback`; `suggested_music` may be null.
Error responses `{ "error": "<message for the player>", "code": "…" }`:

| Status | Codes / message | App error |
| --- | --- | --- |
| 400 | `prompt_missing` "Describe the instrument you want."; `prompt_too_long` "Keep it under 300 characters."; `current_invalid` "That instrument can't be refined." | `InvalidPrompt(message)` |
| 401 | signed out | `SignInRequired` |
| 422 | `prompt_blocked` "That prompt can't be used. Try describing the layout or look you want." | `PromptBlocked(message)` |
| 429 | `quota_exceeded` "You've made N instruments today. Try again tomorrow." | `QuotaExceeded(message)` |
| any other | "Something went wrong" | `Server(message)` |

Tiers and limits are decided by the server: RevenueCat entitlements of the app user id (the
Supabase user id in upper case; Android already logs in to RevenueCat with that form, see
`AND/store/StoreManager.kt` `logIn`): `plus_features` → plus (50/day), `pro` → pro (25/day),
else free (5/day). The app sends nothing about the tier and shows only `quota.remaining`.
Generated ids start with `ai.`. The generator only writes wheels (format 1).

#### Client (`AIInstrumentClient.generate(request)`)

- No access token (signed out or social not configured) → `SignInRequired` without a network call.
- Transport failure or timeout → `Unreachable`.
- `decode(body, status)`: `message = body.error ?: "Something went wrong. Try again."`;
  map by status as in the table. For 200: `instrument` missing →
  `Server("The instrument didn't arrive. Try again.")`; the loader rejects it →
  `Server("That instrument needs a newer version of HandStrudel.")`; else
  `GeneratedInstrument(spec, body = the instrument object as sent (sorted keys), status = body.status ?: "ok", suggestion, quotaRemaining = body.quota.remaining)`.
  `suggested_music` is decoded to `MusicSuggestion(key: String?, scale: String?, bpm: Int?)` and
  dropped when empty. `isFallback = status == "fallback"`.
- Error texts: `SignInRequired` "Sign in to make instruments."; `Unreachable`
  "Couldn't reach HandStrudel. Check your connection and try again."; the others carry the
  server's message.
- `MusicSuggestion`: `musicKey` = the key if it is a known `MusicKey` raw value; `builtInScale` =
  the scale if it is a built-in scale raw value; `summary` = "<key> <scale>" (whichever exist,
  joined by a space) then "<bpm> BPM", the parts joined with " · ", for example
  "D Minor · 70 BPM"; `isEmpty` when all three are absent or unknown.
- Consent flag: `SharedPrefsStore` key `aiInstrumentConsent.v1`.
- Example prompts: "Huge zones I can hit without looking", "Chords on the right, glowing notes",
  "A calm wheel for slow, sad songs", "Arpeggio harp from the chord I hold".
  Refinements: "Bigger zones", "More glow", "Smaller rest hole", "Chords on the other side".

#### Where it shows

`canMakeInstrument = aiInstrumentsEnabled && (mode == SCALE || mode == SPLIT) && !capture.isRecording && !capture.isBusy && capture.countdown == null`
where `aiInstrumentsEnabled` = remote key `ai_instruments.enabled` (default **false**), or, in
debug builds only, the `forceAIInstruments` preference (the "Make an instrument (AI)" toggle in
the Play tab, `testTag("force-ai-instruments")`).

- Top bar: a 44 dp round sparkles button before the Presets button, content description
  "Make an instrument", `testTag("make-instrument-button")`; background media accent at 60% when
  the panel is open, black 40% otherwise. It toggles the panel.
- When the panel is open and `canMakeInstrument`, it replaces the stage's bottom controls
  (padding 12 dp), sliding up from the bottom. When `canMakeInstrument` turns false the bottom
  controls return.

#### Panel (`testTag("make-instrument-panel")`, black 82% background, corner radius 22)

Header: "Make an instrument" and a close button (content description "Close",
`testTag("ai-close")`).

States:

1. **Consent** (flag not set), `testTag("ai-consent")`:
   - "Instruments are designed by Claude, an AI model made by Anthropic."
   - "Only the words you type are sent to Anthropic to design the layout and look. Your camera, microphone and recordings are never sent. Prompts and results are kept with your account to prevent abuse and improve quality. Instruments made this way are labelled “Made with AI”."
   - "Not now" (`testTag("ai-consent-decline")`) closes the panel;
     "Continue" (`testTag("ai-consent-accept")`) sets the flag.
2. **Generating**: a spinner and "Designing your instrument…" (`testTag("ai-generating")`).
3. **Prompt** (no result yet):
   - text field, placeholder "Describe your instrument", 1 to 3 lines,
     `testTag("ai-prompt-field")`; the keyboard's send action makes
   - make button, content description "Make", `testTag("ai-make-button")`, disabled when the
     trimmed prompt is empty
   - example chips `testTag("ai-example-<index>")`: tapping sets the prompt and makes
   - when My instruments is not empty: a "My instruments" row of chips, one per kept instrument,
     `testTag("my-instrument-<spec id>")`, highlighted when it is the playing instrument, content
     description "<name>, made with AI" for AI ones; tapping plays it
     (`engine.playInstrument(document, sourceVideoId)`) and shows "Playing <name>."
4. **Result**:
   - the name (`testTag("ai-result-name")`); badge "Made with AI" (`testTag("ai-made-with-ai")`)
     when the spec is AI generated; the description
   - fallback note "Couldn't make that one, so here's the closest starting point. Try refining it."
     (`testTag("ai-fallback-note")`) when `isFallback`
   - when there is a suggestion not yet applied: button "Try <summary>", hint
     "Changes your key, scale or tempo. The instrument stays the same.",
     `testTag("ai-apply-suggestion")`
   - refine field, placeholder "Refine: “bigger zones”" (`testTag("ai-refine-field")`), refine
     button (content description "Refine", `testTag("ai-refine-button")`), refinement chips
     `testTag("ai-refine-chip-<index>")`
   - "Again" (content description "Regenerate", `testTag("ai-regenerate")`),
     "New" (`testTag("ai-new-prompt")`), "Save" / "Saved" (`testTag("ai-save")`, disabled when
     saved or when the result is a built-in)
5. A message line under any state, `testTag("ai-message")`.

Behaviour:
- `PROMPT_LIMIT = 300`. `cleanPrompt` trims and cuts to 300 characters.
- Make: request `(prompt)`; remember it as the original prompt.
  Again: the same original prompt, no `current`.
  Refine: `(prompt = the change, current = result.body, originalPrompt)`.
  New: back to the prompt state, result and message cleared.
- One request at a time.
- On success: show the result, clear the refine text, `saved` = My instruments already holds an
  identical document, and **play it at once**: `engine.playInstrument(document, null)` with the
  document built from the body as received (so the AI marker travels), or the spec if the
  document cannot be built. Quota message when `remaining <= 2`: 0 →
  "That was your last one today."; else "<remaining> left today.".
- On error: `SignInRequired` → "Sign in on the Profile tab to make instruments."; every other
  error → its message; anything unexpected → the `Unreachable` text.
- Save: if a kept item of kind `created` has the same spec id → `update` it; else `addCreated`.
  Message "Saved to My instruments.". Then sync; show the sync error if there is one. A failed
  add shows the store's error (the 500 limit text).
- Apply suggestion: key → `engine.setKey`; scale → only when it is not a Pro scale or the store
  has Pro access; bpm is **not applied** (iOS sets the display-only `engine.bpm`, which the
  engine's UI timer overwrites with the smoothed tempo within 125 ms, so the tempo never
  changes; ported as it is, 0.3). Then hide the button and show "Applied <summary>.".
- A generated instrument is a normal custom instrument: a take recorded on it posts it with
  `instrument_ai_generated: true`, and it shows "Made with AI" everywhere (1.4).

Entitlement: none in the app (the server picks the limit). Signed-out players see the sign-in
message after pressing Make. Remote key: `ai_instruments.enabled`. Analytics: none.

Fixtures: the generated wheel files used in tests must load through the real loader; build the
fake function's instrument from `shared/instruments/fixtures/valid-scale-wheel.json` `input`
with an `ai.` id and `"ai_generated": true`.

---

## 2. Workstream briefs

Rules for all five workstreams:

- Start: `git checkout -B wf/<key> origin/android/1.0.3-<key>`; push with
  `git push origin HEAD:android/1.0.3-<key>`. Never check out a shared branch by its own name.
  Never push to `main`, `release/*`, `android/1.0.2*`, `ipad/*`, `claude/*`. Never force-push.
- Edit only the files section 3.1 gives you. For a change in someone else's or a frozen file,
  leave `// TODO(<owner>): …` in your own file and list it in your final report.
- Unit tests are JVM tests under `AT/`. They read shared fixtures from the repo through
  `SharedFiles` (`AT/support/SharedFiles.kt`), never from copies. They never load the native
  core, never touch the network, never need an Android `Context` (put logic in plain classes;
  composables stay thin).
- Build and test with the exact commands in section 5.1. There is no emulator or device.
  "Verified" means: compiles, unit tests pass, re-read against the Swift source.
- Final report: what was done, tests added (count), every `TODO(<owner>)`, every place iOS
  looked wrong, and the device checks you could not run (copy the list from your brief).
- Before finishing delete `android/app/build`, `android/core/build`, `android/.gradle` and any
  other untracked build directory in your worktree. Leave `/opt/android-sdk` and
  `/opt/handstrudel-cargo-target` alone.

### 2.1 format: instrument files and the wheels (#107, data half of #122)

Specs: 1.1, the data parts of 1.2 (format 2 file, `validated()`, geometry, document).
The Seams agent leaves you complete model types (3.2) with three stubs to fill.

Files to finish or change:

| File | Work |
| --- | --- |
| `AND/instruments/InstrumentSpec.kt` | Check the seams port against `iOS/Models/InstrumentSpec.swift` line by line; fix what the fixtures show. |
| `AND/instruments/InstrumentLayout.kt` | Implement `validated()` (1.2, steps 1 to 8), `Surface.normalize()`, `Zone.normalize(on)`, `Frame.clampIntoPlayArea()`, `Frame.growToMinimum()`. |
| `AND/instruments/InstrumentSurfaceGeometry.kt` | Implement every function (1.2). Pure `Double` math, no Compose types. Units are the caller's (the loader uses the 340 × 480 reference; the renderer uses dp). |
| `AND/instruments/InstrumentDocument.kt` | Check against `iOS/Models/InstrumentDocument.swift`; `data` must be compact, keys sorted recursively, `/` unescaped; `setting(path, value)` re-validates. |
| `AND/instruments/InstrumentLibrary.kt` | `install(context)`: list `assets/instruments/library`, read each `*.json`, pass the bytes to `internal fun installFrom(sources: List<ByteArray>)`, which loads, drops rejects, sorts by `(isBuiltIn ? 0 : 1, isSurfaceInstrument ? 1 : 0, name)` and publishes `all`. `scaleWheel` / `splitWheel` come from `all` by id, else the code fallbacks. Never throws. |
| `android/app/build.gradle.kts`, block `// --- instruments (assets) ---` | Created by Seams. Confirm the debug APK holds the 15 files: `unzip -l android/app/build/outputs/apk/debug/app-debug.apk` shows `assets/instruments/library/*.json`. |
| `core/handstrudel-core/src/chord_melody_mode.rs` | Per-manager wheel radii (below). |
| `AND/engine/instruments/EngineInstruments.kt` | Seams wrote the state rules of 1.1 and `musicContext` (key, scale, `chordMelodyProgression` degrees, no voicing), all through the `Host` interface (3.4). Add what the wheel connection needs; if that is more of the engine, extend `Host` here and its implementation in `HandStrudelEngine.kt`, and the fake host in the test. |
| `AND/engine/HandStrudelEngine.kt` | `layout` getter: in SPLIT and SCALE modes `CoreLayout.SCALE` when `rules.noteSource == SCALE_ONE_OCTAVE \|\| rules.notesOctaveBand`, else `CoreLayout.SPLIT`. `swapHandsOn`: `wheelSwapHands` in SPLIT and SCALE modes, the player's swap elsewhere. `wheelChordTones`, `wheelMelodyLanes`, `wheelChordName` and the touch handlers `wheelTouchEnterChord` / `wheelTouchEnterMelody` read `wheelRules` in SPLIT and SCALE modes (the Split built-in's rules with the player's voicing elsewhere). `wheelTouchEnterMelody` passes `rules.notesOctaveBand` where it passed `scaleMode` to `WheelTouch.melody`, and takes its lanes from `rules.noteLanes(...)`. |
| `AND/engine/modes/ChordMelodyModeController.kt`, `SoundFontModeController.kt` | `prepareManager`: also push `setGeometry(restRadius, octaveBandRadius)` and `setMelodyOctaveBand(...)` when they changed (keep the "only when changed" pattern; UniFFI calls are slow). Standard geometry and band `true` outside SPLIT and SCALE. `TablesKey` gains the rules' `noteSource` (so a custom instrument rebuilds the tables); `toneTables` builds chord = `rules.chordTones`, melody = `rules.noteLanes`. |
| `AND/engine/WheelTouch.kt` | No signature change (`scaleMode` only decides the band). |
| `AND/ui/studio/common/WheelGeometry.kt` | `splitOuterRadius`, `splitZoneForPoint`, `splitOctaveShift`, `splitAccessibleWedges`, `melodyBandActive` take `radius`, `restRadius`, `octaveBandRadius` (and the band flag) as parameters whose defaults are today's constants, so 1.0.2 callers and tests compile unchanged. |
| `AND/ui/studio/overlays/ScaleWheelOverlay.kt` | Read `engine.wheelRules` / `engine.wheelSwapHands` (recomputed when `customInstrument`, `mode`, `chordVoicing` or the player's swap change) as listed in 1.1 "Drawing and touch". |
| `AND/ui/studio/overlays/RadialWheelOverlay.kt` | No behaviour change; covered by the chord-name test. |
| `AND/ui/studio/onboarding/OnboardingOverlay.kt` | No change (iOS did not change onboarding). |

Rust core change (`core/handstrudel-core/src/chord_melody_mode.rs`; port of the 1.0.2...1.0.3
diff of `iOS/Engine/ChordMelodyModeManager.swift`, lines 92, 296, 364, 394, 407, 412, 662, 687,
702, 708):

- `ChordMelodyState` gets `rest_radius: f64` (default `SPLIT_DEADZONE`),
  `octave_band_radius: f64` (default `SPLIT_OCTAVE_BAND_THRESHOLD`), `melody_octave_band: bool`
  (default `true`).
- Exported on `ChordMelodyModeManager`:
  ```rust
  pub fn set_geometry(&self, rest_radius: f64, octave_band_radius: f64)
  pub fn set_melody_octave_band(&self, enabled: bool)
  ```
- Add `fn split_octave_shift_at(side, angle, radius, wedge_index, zone_count, threshold: f64) -> i32`
  with the body of `split_octave_shift`; the exported `split_octave_shift` keeps its signature
  and calls it with the constant.
- Replace `SPLIT_DEADZONE` with `self.rest_radius` in `read_chord_hand` (line 468),
  `read_melody_hand` (504) and `current_zones` (741, 771, 784). Replace the three
  `split_octave_shift(...)` calls (475, 510, 791) with `split_octave_shift_at(..., self.octave_band_radius)`.
- Melody octave in the `Scale` layout (509-513 and 790-791): the shift only when
  `self.melody_octave_band`, else 0. The `Split` layout keeps 0.
- `RADIAL_RADIUS_FRACTION` stays the hand radius for every wheel (iOS oddity, 0.3).
- Exported constants and free functions keep their names (Kotlin calls some of them).
- Cargo tests (in the file's test module): defaults reproduce every existing test unchanged;
  a wider rest hole makes a hand at radius 0.40 rest when `rest_radius` is 0.45; a hand at
  radius 0.75 shifts the chord octave when `octave_band_radius` is 0.70 and not at 0.80;
  `set_melody_octave_band(false)` gives melody octave 0 in the `Scale` layout at the rim
  (ports of `testTouchUsesTheInstrumentsRestHoleAndOctaveRim` and
  `testHandTrackedOctaveRimFollowsTheInstrumentGeometry` in `iOST/InstrumentSpecTests.swift`).
- Changing `core/` changes the cargo target hash: the first Gradle build afterwards rebuilds
  the native library for every ABI. Do the core change first and build once.

Unit tests to write:

| Class | Proves |
| --- | --- |
| `AT/instruments/InstrumentFixturesTest` | Every file in `shared/instruments/fixtures` (33): `expect.accepted`; `expect.issues` equal and in order; `expect.surface`, `expect.name`, `expect.zone_count`; every `expect.values` dotted path read from the re-encoded repaired instrument (numbers within 1e-6); an accepted, repaired instrument encodes and reloads with **no** issues. Fails if the directory has fewer than 33 files. (`testSharedFixtures`) |
| `AT/instruments/InstrumentSpecTest` | `testOversizedAndNonJSONFilesAreRejected`; `rounded` is half away from zero (0.5e-6 cases, negative values); grapheme-safe name cut; `testBuiltInWheelFilesMatchTheOriginalWheels` (geometry 1.0 / 0.36 / 0.80, Scale: one octave, band, highlight; Split: chord tones, no band, no highlight; the rules equal the constants in `ui/studio/common/WheelGeometry`); `testChordToneHighlightFollowsTheInstrument`; `testChordSideIsMirroredBySwapHands`. |
| `AT/instruments/InstrumentLibraryTest` | `testBundledLibraryLoadsEveryFileCleanly` over `shared/instruments/library` (15 files, no issues, ids unique, sorted as specified, first two are the built-in wheels, contains `demo.wide-wheel`); `testStarterLibraryCoversEverySurfaceAndEveryZoneIsPlayable`; `testStarterInstrumentsNeverCarryMusicSettings`; code fallbacks equal the two library files. |
| `AT/instruments/SchemaVocabularyTest` | Reads `shared/instruments/schema.json`: every value in each `enum` list of the schema is a JSON name of the Kotlin enum used for that field, every Kotlin enum JSON name appears in the schema for that field, `name` max 40, `description` max 200, label max 12. |
| `AT/instruments/InstrumentLayoutValidationTest` | `testMinimumZoneSizeIsEnforcedOnEverySurface`, `testZoneCountPerHand`, `testOverlappingZonesAreRejected`, `testOneExpressionPerGesture`, `testV1FilesStillLoadAndWheelsKeepTheirFields`. |
| `AT/instruments/InstrumentSurfaceGeometryTest` | `testGridHitTesting`, `testKeysHitTestingWithOctaveBands`, `testVerticalStripsAreLowToHighAndRespectHands`, `testRadialHitTesting`, `testArcHitTesting`, `testPadsHitTesting`, `testOrbsAreHitWhereTheyHaveMoved`; `capacity` values (vertical strips 10, horizontal 7). |
| `AT/instruments/InstrumentDocumentTest` | `testDocumentKeepsTheFileAndPlaysTheRepairedSpec`, `testReceivedFilesAreValidatedBeforeUse` (the three error texts), `testRemixCopyGetsItsOwnIdAndKeepsUnknownFields` ("gen.orbit" + suffix "abc123" → id "gen.orbit.remix-abc123", name "Orbit remix"; an 80-character id is cut to 67 before the suffix), `testExportAndImportRoundTrip` (file name, extension, pretty sorted JSON, 64 KB import limit), `PostedInstrument` JSON round trip, `isAIGenerated` from `ai_generated` and from `generator.kind`. |
| `AT/instruments/InstalledInstrumentsTest` | From seams (5 tests): `all` = bundled then catalogue without bundled ids; `setCatalog` / `setMine` publish; defaults; `all` follows a library installed later. |
| `AT/instruments/SeamsSmokeTest` | From seams (9 tests, 3.12). Keep its cases passing; move them into the classes above if that reads better. |
| `AT/engine/EngineInstrumentsTest` | From seams (10 tests), with a fake `EngineInstruments.Host` (3.4; the engine itself cannot be built in a JVM test): `testPlayingAnInstrumentKeepsThePlayersSoundAndAdaptsToIt`, `testPlayingABuiltInWheelFileSwitchesMode`, every `switchMode` clears the custom instrument, `instrumentForPosting` rules (null for built-in, bundled and catalogue; the stored source when it matches; a bare document otherwise), `routeWheelSound` per mode, `testEngineSwitchesToAndFromASurfaceInstrument`. |
| `AT/engine/WheelRulesTouchTest` | Touch with a custom wheel: rest hole from the file, band only when `octave_band`, lanes from `noteLanes`; Radial chord names carry "⁷" with sevenths. |
| existing | `AT/engine/WheelTouchTest`, `AT/ui/studio/OverlayGeometryTest`, `WheelTouchOctaveTest`, `StudioCoreLogicTest`, `ChordVoicingTest` pass **unchanged**. |

Device checks to hand over:
- Scale and Split wheels look and play as in 1.0.2, by touch and by hand (rest hole, octave
  rim, chord side, swap hands, sevenths on Scale, highlighted chord tones).
- Wide Wheel (debug picker): smaller wheel, larger rest hole, rim further in; touch and hand
  agree with the drawing except the known 0.92 hand radius.
- A chord-tone wheel with `octave_band: true` (edit one in My instruments): the note rim shifts
  octaves by touch and by hand.
- App start time is not visibly slower (15 small asset reads).

### 2.2 surfaces: format-2 renderer and player (rendering and playing half of #122)

Specs: 1.2 "Playing a surface", "Rendering", "Stage integration", "Instrument picker".
You build against format's types (3.2) and the engine members of 3.4; read remote keys only
through `RemoteKeys` (3.3).

Until format's geometry lands on your branch the geometry stubs return "no hit". Write the
player and view against the signatures; the player tests use the library instruments and need
the real geometry, so merge `origin/android/1.0.3-format` into your branch when it has the
geometry commit (a normal merge, no rebase) or mark those tests with a clear failure message.
Never copy format's code into your files.

Files:

| File | Work |
| --- | --- |
| `AND/instruments/surface/InstrumentMusic.kt` | `InstrumentMusicContext`, `InstrumentSoundSink` (seams), plus `InstrumentMusic` (`chordDegree`, `sound`, `label`, `soundDescription`) and the `ZoneSound` result type. Uses `AND/models/MusicTheory.kt`. |
| `AND/instruments/surface/InstrumentSurfacePlayer.kt` | The player of 1.2. Plain class with `StateFlow` state; main thread only. Works in **dp** (`Double`): the view reports `setPlayRect` in dp and converts touch positions from px to dp; hand points arrive in dp. Add `fun setStage(width: Double, height: Double)` for the hand mapping. |
| `AND/engine/instruments/EngineInstrumentSink.kt` | The engine sink of 1.2 (`engine.soundFont`, `engine.strudel`, `engine.haptics`, `engine.lastGridNote`, `engine.lastDrumHit`, `engine.smoothed`, `engine.noteCapture`; all `internal` already). |
| `AND/engine/modes/InstrumentSurfaceModeController.kt` | Hand play (port `iOS/Engine/InstrumentSurfacePlayer.swift` lines 418-504): two `PinchDetector()` (the Kotlin class in `AND/engine/DrumModeManager.kt`, defaults 0.8 / 0.5), `screenPoint(x, y, stage, videoAspect)` ported as a pure function, gesture expressions, hand cursors, `engine.evaluateDrumLoopsIfChanged("instrument")`. Keep the decision logic in a plain class (`SurfaceHandPlay`) that takes hands and returns player calls, so it is testable without the engine. |
| `AND/ui/studio/instruments/InstrumentSurfaceView.kt` | Compose renderer and touch layer (`Canvas` + `pointerInput` with multitouch ids `"touch<pointerId>"`), accessibility nodes, frame clock only for orbs / particles / ripple. Scale the canvas by density so geometry stays in dp. |
| `AND/ui/studio/instruments/InstrumentPalette.kt` | The six palettes; `theme` reads the studio theme colours. |
| `AND/ui/studio/instruments/InstrumentFilePicker.kt` | The picker of 1.2 (pure `pickerSections(all, mine)` + the menu). |
| `AND/ui/slots/InstrumentSlots.kt` | `Surface`, `SurfaceSection`, `WheelFilePicker` bodies. `instrumentFilesVisible = BuildConfig.DEBUG \|\| remote.instrumentSurfacesEnabled`, with `val remote by RemoteKeys.values.collectAsState()`. |

Not ported: `MIDIProbe`, `EngineNoteLog` (0.2). Jam voices and the loop recorder: forward only
where the Android engine already has the hook the wheel touch path uses; otherwise
`// TODO(surfaces)` and report.

Unit tests:

| Class | Proves |
| --- | --- |
| `AT/instruments/surface/InstrumentMusicTest` | `testNotesFollowThePlayersKeyAndScale`, `testChordsFollowTheProgressionAndChordTonesFollowTheHeldChord`, labels for the three styles (Roman numerals, "R 3 5 7", titles), `soundDescription`. |
| `AT/instruments/surface/InstrumentSurfacePlayerTest` | With a recording fake sink and library instruments read through `SharedFiles`: `testDraggingAcrossKeysReplaysAndOctaveBandsShift`, `testLatchKeepsChordsUntilTappedAgain`, `testDrumsAndBassAndExpressionZones`, `testLatchedOrbsPlayAtEveryMomentOfTheirPulse`, voice names (`inst-<contact>-<i>`, `inst-latch-<zone>-<i>`), velocities 0.6 / 0.75, retrigger duration 0.5, expression capture until lift, 0.005 threshold, `load(null)` and `releaseAll` release every voice, every zone of every starter instrument produces a sound. |
| `AT/instruments/surface/SurfaceHandPlayTest` | Pinch began / held / ended → begin / move / end; hover mode; a lost hand ends its contact; gesture expressions with `invert`; `screenPoint` against values computed from the Swift formula for portrait 9:19.5 and a 3:4 camera. |
| `AT/ui/studio/instruments/InstrumentFilePickerTest` | Section order and titles, only non-empty groups, "My instruments" section, "(Made with AI)" suffix, visibility rule per mode / surface / key / debug. |
| `AT/ui/studio/instruments/InstrumentPaletteTest` | Colour index per role; the hex lists. |

Device checks to hand over:
- Each of the 12 starter surfaces (debug picker): every zone sounds by touch; multitouch chords;
  drag across zones; octave bands; latch on and off; expression zones and arrows.
- The same by hand: pinch play and hover play, cursors follow the pinch point, gesture
  expressions; both hands; left / right zones honour the hand.
- SoundFont on and off; drums; haptics.
- Orbs drift and pulse smoothly (60 fps) and are hit where they are drawn; particles and ripple.
- Stage chrome hidden as specified; control sheet line and picker; switching to any mode leaves
  the surface; pause lifts touches.
- Record a take on a surface: video, audio, "Learn to play" note track, loops if hooked.
- TalkBack: one node per zone, label and sound read, double tap plays.
- Release build with no remote rows: no picker anywhere.

### 2.3 remote: config, update gate, store copy, catalogue (#114)

Spec: 1.3. You own the accessors of 3.3 and are the only workstream that may touch
`supabase/`, `shared/` or `scripts/`. **Nothing in this spec needs a change there**: both RPCs
accept `android`, and `supabase/tests/database/remote_config.test.sql` and
`ai_instruments.test.sql` already cover Android rows. If you find Android cannot work without a
backend change: keep iOS working, give a new migration a timestamp later than `20261123020000`,
extend the matching `supabase/tests/database/*.test.sql` (pgTAP `plan(n)` updated), and say
so first in your report. Database tests run with `supabase db start` then
`supabase test db supabase/tests/database` (`.github/workflows/database-tests.yml`, also on
`android/**` pushes).

Files:

| File | Work |
| --- | --- |
| `AND/remote/RemoteKeys.kt` | Complete from seams. You own it; do not change signatures. |
| `AND/remote/AppVersion.kt` | `AppVersion.parse`, compare; `UpdateRequirement.of(current, minimum, recommended)` as a top-level function `updateRequirement(...)` (the type lives in `RemoteKeys.kt`). |
| `AND/remote/RemoteRollout.kt` | `bucket(key, installId)`, `includes(...)`. |
| `AND/remote/RemoteConfigKeys.kt` | The key table (key, kind, default, limits), `normalize`, `resolve(rows, installId): Map<String, JsonElement?>`, `RemoteRow(id: Long, key, value: JsonElement, rolloutPercent: Int, priority: Int)` with the wire names of 1.3, `toValues(resolved, currentVersion): RemoteValues`. |
| `AND/remote/RemoteInstall.kt` | Install id in a `PrefsStore`. |
| `AND/remote/RemoteFetcher.kt` | `fun interface RemoteFetcher { suspend fun rpc(name: String, params: JsonObject): String }` and `SupabaseRemoteFetcher` (OkHttp, anon key in both headers, 10 s call timeout, throws when not configured or not 2xx). Uses `SocialConfig.supabaseUrl` / `supabaseAnonKey`; never the signed-in token. |
| `AND/remote/RemoteContentFiles.kt` | Cache read / write under a directory passed in (`filesDir/RemoteContent`), atomic write, debug fixture files. |
| `AND/remote/RemoteConfig.kt` | The store: `RemoteConfig(fetcher, files, prefs, appVersion, clock: () -> Long, debug: Boolean)`; `refreshIfNeeded()`, `refresh()`, `apply(rows)`, `launchValues`, publishes to `RemoteKeys.publish`. |
| `AND/remote/InstrumentCatalog.kt` | `accept(rows, bundledIds, supportedFormat)` returning accepted rows and skip reasons, the store with cache and throttle, publishes to `InstalledInstruments.setCatalog`. Reacts to `instruments.remote_enabled` turning off (publishes an empty list). |
| `AND/remote/RemoteContent.kt` | Process holder built by `RemoteLaunch.start` (`config`, `catalog`); `suspend fun refreshIfNeeded()` runs config then catalogue. |
| `AND/app/launch/RemoteLaunch.kt` | 3.9. |
| `AND/ui/remote/RemoteUpdateGate.kt` | Banner and blocker of 1.3; `openPlayListing(context)`; pure `bannerVersion(values, dismissed, showsBanner): String?`. |
| `AND/ui/slots/RemoteSlots.kt` | `UpdateGate(showsBanner)`: `LaunchedEffect(Unit)` and every `Lifecycle.Event.ON_START` call `RemoteContent.refreshIfNeeded()`; hosts banner and blocker; `BackHandler` on the blocker calls `moveTaskToBack(true)`. |
| `AND/ui/store/StoreScreen.kt` (`ProCard`), `StoreScreenLogic.kt` | Title, bullets and note from `RemoteKeys.values` through a pure `proCardCopy(values): ProCardCopy(title, features: List<Pair<icon, text>>, note)`. Nothing else in the store changes. |

Graceful states you must handle: social not configured (fetch throws, defaults stay, nothing
logged as an error to the user); offline; malformed body; `versionName` that does not parse
(the RPC raises; treat as a failed fetch; `UpdateRequirement.None`).

Unit tests:

| Class | Proves |
| --- | --- |
| `AT/remote/RemoteKeysTest` | From seams (5 tests): the `RemoteValues()` defaults against `shared/remote-config/keys.json`, `publish`, the launch page size read once and then fixed. |
| `AT/remote/AppVersionTest` | `shared/remote-config/fixtures/versions.json` (`testVersionFixtures`), `testUpdateRequirement`. |
| `AT/remote/RemoteRolloutTest` | `buckets.json` (`testBucketFixtures`, at least 15 cases), `testRaisingARolloutOnlyAddsInstalls`. |
| `AT/remote/RemoteConfigResolveTest` | `resolve.json` (`testResolveFixtures`, every case, `expect` null = no value), unknown keys ignored, `testWronglyTypedValuesKeepTheDefault`, rounding 12.6 → 13 and -0.5 → -1, string cuts, the App Store URL prefix rule. |
| `AT/remote/RemoteConfigKeysTest` | The Kotlin key table equals `shared/remote-config/keys.json`: key set, types, limits, defaults (`testDefaultsMatchSharedKeys`); `RemoteValues()` defaults equal the resolved defaults. |
| `AT/remote/RemoteConfigStoreTest` | With a fake fetcher, a temp directory, `InMemoryPrefsStore` and a fake clock: `testDefaultsWithoutCacheOrNetworkMatchTodaysBehaviour`, `testFetchAppliesValuesAndCachesThem`, `testLaunchValuesComeFromThePreviousLaunchsCache`, `testMalformedResponseKeepsTheLastGoodCopy`, `testAnEmptySnapshotRollsBackToDefaults`, `testCacheIsDroppedWhenTheAppVersionChanges`, `testFetchesAreThrottledToOnceEvery15Minutes`, `testFailedFetchesAreThrottledToo`, `testInstallIDIsRandomAndStable`, `testConfigDrivesTheUpdatePrompt`; the request body is `{"p_platform":"android","p_app_version":"1.0.3"}`; debug fixture file replaces the response only when `debug` is true. |
| `AT/remote/InstrumentCatalogTest` | The ten cases of `iOST/InstrumentCatalogTests.swift`: valid accepted and listed after bundled; malformed rejected; future format skipped; out-of-range repaired; bundled wins and `builtin.` ids refused; every `shared/instruments/fixtures` input behaves as its `expect.accepted` says when downloaded; cached and re-validated at start; unpublished disappears; key off hides and skips fetching; malformed response keeps the last good set. Request params `p_platform`, `p_app_version`, `p_max_format_version = 2`. |
| `AT/remote/UpdateGateLogicTest` | Banner shown only for `Recommended`, hidden when dismissed for that version, back for a newer one, hidden while a session runs; blocker for `Required`; fallback texts. |
| `AT/remote/StoreProCopyTest` | Defaults equal the 1.0.2 card (title "Pro", the four bullets with their icons, no note); remote title, 6 bullets (checkmark icon for 5 and 6), note. |

Device checks to hand over:
- Fresh install, no rows: app as 1.0.2 (feed on, Pro card unchanged, no banner).
- Debug fixture or staging rows for Android: banner texts and buttons, dismiss persists per
  version; blocker covers a running stage and sheets, back leaves the app, the button opens
  Google Play (and the browser on a device without Play).
- `feed.enabled` false: placeholder with the break text, Music and Account work; true again
  after the next foreground.
- `feed.page_size` 5 applies after a relaunch, not before.
- Pro card title, bullets, note from rows; "One-time" and prices unchanged.
- A catalogue instrument appears in the debug picker, survives offline relaunch, disappears
  after unpublish; `instruments.remote_enabled` false hides it.
- Airplane mode and an unconfigured build: no crash, no error surface.

### 2.4 sharing: instruments on posts, My instruments (#121)

Spec: 1.4. Seams did the plumbing in feed, composer, uploader, drafts, navigator and manifest
(3.6, 3.7, 3.10); you fill the slot bodies and build the store, service and screens. Playing
goes through `navigator.playInstrument(request)` or `PerformanceStart.Instrument(request)`
(3.4); never call the engine's mode functions yourself.

Files:

| File | Work |
| --- | --- |
| `AND/social/model/PostInstrument.kt` | Complete from seams (`PostInstrumentSummary`). Add `InstrumentChainLink(depth, videoId, username, instrumentName, instrumentKind)` with the wire names of 1.4. |
| `AND/social/instruments/PostInstrumentService.kt` | `suspend fun instrument(videoId): InstrumentDocument` (error text of 1.4), `suspend fun chain(videoId): List<InstrumentChainLink>` over `SupabaseRest`. |
| `AND/social/instruments/MyInstrumentsApi.kt` | From seams (`MyInstrument`, the interface, `Unavailable`; 3.7). `update` returns nothing, like iOS; `contains` has a default body. |
| `AND/social/instruments/MyInstrumentsRemote.kt` | `interface MyInstrumentsRemote { fetch(); insert(item): InsertResult (Uploaded, Refused); update(id, spec); delete(id) }` and `SupabaseMyInstrumentsRemote` (requests of 1.4; `42501` → `Refused`, `23505` → `Uploaded`). |
| `AND/social/instruments/MyInstrumentsStore.kt` | The store of 1.4, implements `MyInstrumentsApi`. Constructor `(directory: File, remote: MyInstrumentsRemote?, scope, clock, publish: (List<KeptInstrument>) -> Unit)`. Cache JSON per account; lenient item decode. `LIMIT = 500`. |
| `AND/social/instruments/InstrumentFileOpener.kt` | The `LinkHooks.instrumentFile` handler: accepts `content://` and `file://` URLs, reads at most `BYTE_LIMIT * 4 + 1` bytes off the main thread, `store.importFile`, then on the main thread the notice rule of 1.4 ("Added <name> to My instruments." or the error text; running session → `navigator.showError("HandStrudel", text)`, else `navigator.select(Destination.Music)` and `SharingSlots.openMyInstruments(text)`). Resolve the navigator at call time from `HandStrudelApplication`, never in `start`. Returns true for every `content://` / `file://` URL (only the instrument filters deliver those). |
| `AND/app/launch/SharingLaunch.kt` | 3.9. |
| `AND/ui/social/instruments/PostInstrumentChip.kt` | Chip (both styles). |
| `AND/ui/social/instruments/PostInstrumentSheet.kt` | Sheet, remix chain, actions; state in a plain `PostInstrumentModel` class. |
| `AND/ui/social/instruments/MyInstrumentsScreen.kt` | Screen, rows, menu, delete confirmation, import (`rememberLauncherForActivityResult(OpenDocument())`), pull to refresh (`PullToRefreshBox`). |
| `AND/ui/social/instruments/InstrumentEditor.kt` | Editor (wheel instruments only); pure `editedDocument(document, name, chordsOnRight, octaveBand, radius, restRadius)`. |
| `AND/ui/social/instruments/InstrumentExport.kt` | Writes under `cacheDir/instrument-export/`, shares with `FileProvider` (`${applicationId}.fileprovider`), `ACTION_SEND`, the instrument MIME type, `FLAG_GRANT_READ_URI_PERMISSION`. |
| `AND/ui/social/instruments/ComposerInstrumentToggles.kt` | The two switches and caption (use the composer's switch style, `IosSwitch`). |
| `AND/ui/social/instruments/StageInstrumentChip.kt` | Stage chip. |
| `AND/ui/slots/SharingSlots.kt` | Bodies; `RootHost` hosts My instruments (its own state holder: open flag + notice), follows `services.auth.userId` → `store.setAccount(id)` then `sync()`; `openMyInstruments(notice)`; `showsMyInstrumentsShortcut` returns true once the screen opens (until then Music home hides the shortcut). |
| `AND/capture/upload/InstrumentSharingOptions.kt` | Complete from seams; you own it. |
| Lines between `// --- sharing (instrument) ---` markers in `RecordingDraft.kt`, `RecordingDrafts.kt`, `CaptureControllerImpl.kt`, `UploadModels.kt`, `VideoUploader.kt` | Yours to fix if a test shows a fault. Nothing else in those files. |

Behaviour notes:
- Signed out or social not configured: the store works on the device file, `sync()` returns at
  once, post sheets cannot open anyway (no feed). Nothing crashes.
- "Play this instrument" builds `PerformanceStart.Instrument(PlayInstrumentRequest(document, video.id, sound))`
  and hands it to `onStart`; the buttons are hidden when `onStart` is null (0.2).
- My instruments' play button calls `navigator.playInstrument(request)` after closing the screen.
- Icons: `StudioIcons.CircleCircle` (instrument; iOS `circle.circle`, the icon of the Music home
  shortcut), `Icons.Filled.AutoAwesome` (AI; iOS `sparkles`).

Unit tests:

| Class | Proves |
| --- | --- |
| `AT/social/instruments/PostInstrumentSummaryTest` | `testFeedRowsCarryTheInstrumentChip`: decoding a feed row with the eight columns, absent without `has_instrument`, unknown kind → copy, defaults, the three credit lines, `remixLine`, `remixCountLine` (null, 0, 1, 7). |
| `AT/social/instruments/MyInstrumentsApiTest` | From seams (5 tests): `origin` texts, `isEditable`, `Kind.from`, `contains`, the `Unavailable` default. |
| `AT/social/instruments/PostInstrumentServiceTest` | With `fakeRest` (`AT/social/SocialTestSupport.kt`): the exact request paths and bodies of 1.4; missing row and null spec → "This post's instrument is no longer available."; a rejected file → the document error text; chain decoding. |
| `AT/social/instruments/MyInstrumentsStoreTest` | With a fake remote and a temp directory: `testStoreSyncsToTheAccountAndKeepsRefusedInstrumentsOnDevice`, `testServerRowsThatDoNotLoadAreSkipped`, device items adopted on sign-in, account switch keeps each account's file, save twice does not duplicate, `hasSaved`, import of an identical document returns the kept one, `update` only for editable kinds, deletes sent once, newer `updated_at` wins unless edited locally, the 500 limit text, sync failure text and local data kept, result discarded when the account changed mid-sync, `setMine` publication, `origin` texts, `isDeviceOnly`. |
| `AT/social/instruments/MyInstrumentsRemoteTest` | Request shapes; `42501` → refused; `23505` → uploaded. |
| `AT/social/instruments/InstrumentEditorLogicTest` | `editedDocument` sets the five paths, rounds radii to 2 decimals, keeps unknown fields, result re-validates. |
| `AT/social/instruments/PostInstrumentModelTest` | Button enablement (working, remixes off, already saved), save → kind `saved` with maker username (source username for a copy), remix → `remixCopy` kind `remixed`, messages, "Play this exactly" only with a sound setup and its locked label. |
| `AT/capture/InstrumentPostPlumbingTest` | `testTheDraftKeepsTheInstrumentAndPostsItBesideTheSound`: draft round trip with `playedInstrument`; a draft whose instrument no longer loads still decodes (instrument null); `VideoPostFields.attach` (four fields; all omitted from JSON when nothing is shared; `instrument_ai_generated` only when true); `instrument_spec` is the document's `json` including unknown fields; the pending submission in the draft keeps the fields; `InstrumentSharingOptions` captions and `sharedInstrument`. |
| `AT/ui/nav/InstrumentFlowTest` | With `NavigatorTestSupport`: running session → plays at once; no session and no sound → starts a session and plays when running; with a sound → `trySharedSound` path, `applySoundSetup` failure shows the alert and still plays; locked sound waits for the unlock and is dropped when the unlock is dismissed; a request whose session does not start waits for the next session (0.3); `PerformanceStart.Instrument` routes to `playInstrument`; `openLink` asks the instrument-file hook first. (`testPlayingAPostInstrumentKeepsTheSoundAndIsCapturedForPosting`) |
| `AT/social/instruments/InstrumentFileOpenerTest` | URL acceptance, size limit, notice texts (logic class with injected reader). |

Device checks to hand over:
- Record on a remixed or imported instrument, post with both switches on: chip on the post in
  Latest, post detail from profile / search / saved / sound page / notification; sheet texts.
- Second account: Play this instrument (own sound), Play this exactly (post's sound, locked
  sound → unlock screen → plays after purchase or is dropped on cancel), Save, Remix → editor →
  post → chain shows two links and "Remix of @user's instrument", remix count on the original.
- Remixes off: save and remix disabled with the explanation; play works.
- Share switch off: no chip. Reply take with an instrument: reply credit and chip both show.
- A built-in wheel or a starter surface: no composer switches, no chip.
- My instruments: import from the document picker, export to Files and to a chat app, open the
  exported file from a file manager and from a chat app (which apps offer HandStrudel varies),
  edit, delete, pull to refresh, "On this device only" for a refused item, sync across two
  devices and after reinstall, signed-out use then sign-in adopts the items.
- Stage chip shows the instrument name; TalkBack reads "Instrument: <name>".
- Killing the app mid-upload and resuming still posts the instrument.

### 2.5 ai: Make an instrument (#117)

Spec: 1.5. Everything sits behind `ai_instruments.enabled` (default false) or the debug toggle.
Tests use a fake function. **Never call the real `generate-instrument` function or any AI
provider**, not even against staging, from this environment.

Files:

| File | Work |
| --- | --- |
| `AND/ai/AIInstrument.kt` | `GeneratedInstrument(spec, body: JsonObject, status, suggestion, quotaRemaining)`, `MusicSuggestion`, `AIInstrumentError` (sealed: `SignInRequired`, `Unreachable`, `InvalidPrompt`, `PromptBlocked`, `QuotaExceeded`, `Server`) with the texts of 1.5, `AIInstrumentRequest(prompt, current: JsonObject?, originalPrompt: String?)` and its body encoder, example and refinement lists, `PROMPT_LIMIT`, `cleanPrompt`. |
| `AND/ai/AIInstrumentClient.kt` | `fun interface AIInstrumentBackend { suspend fun post(body: ByteArray, token: String): Pair<Int, String> }` (status, body; throws on transport failure); `class AIInstrumentClient(token: suspend () -> String?, backend: AIInstrumentBackend)` with `generate(request): Result<GeneratedInstrument>` and the pure `decode(body, status)`. Real backend: `SocialServices.current?.rest?.function("generate-instrument", body, "application/json", "POST", token)`; a missing `SocialServices` or token → `SignInRequired` before any call (the REST helper would otherwise fall back to the anon key). |
| `AND/ai/AIInstrumentSettings.kt` | Consent flag (`aiInstrumentConsent.v1`), debug override (`forceAIInstruments`) on a `PrefsStore`; `enabled(values: RemoteValues, debug: Boolean): Boolean`. |
| `AND/ui/studio/ai/MakeInstrumentModel.kt` | The panel's state machine as a plain class (states of 1.5; `make`, `again`, `refine`, `new`, `save`, `applySuggestion`, messages), with injected client, `MyInstrumentsApi`, engine actions and store gate. |
| `AND/ui/studio/ai/MakeInstrumentPanel.kt` | The Compose panel. |
| `AND/ui/slots/AiSlots.kt` | `canMakeInstrument()` (remote value or debug override, mode SCALE or SPLIT, capture not recording / busy / counting down), the button, the panel, `ForceToggle()` (debug builds only). |
| `AND/app/launch/AiLaunch.kt` | Optional holder setup. |

Saving and listing go through `MyInstrumentsApi.current` (3.7): `items` for the "My
instruments" chip row, `addCreated`, `update`, `sync`, `syncError`. With sharing's store absent
(`Unavailable`) the panel still makes and plays instruments; Save shows the returned error
(`MyInstrumentsApi.Unavailable.MESSAGE`). `update` returns nothing, as on iOS: after it or
after a successful `addCreated` the panel shows "Saved to My instruments.", runs `sync()`
and then shows `syncError` when there is one.
Playing uses `engine.playInstrument(document, null)` directly (a session is already running).

Unit tests (all with a fake `AIInstrumentBackend`; the instrument in fake responses is built
from `shared/instruments/fixtures/valid-scale-wheel.json` `input` with an `ai.` id and
`"ai_generated": true`):

| Class | Proves |
| --- | --- |
| `AT/ai/AIInstrumentClientTest` | The nine cases of `iOST/AIInstrumentTests.swift` that concern the client: result loads with the AI marker; music only as a suggestion; fallback result is a playable built-in and `isFallback`; each status maps to its error and message (400 three codes, 401, 422, 429, 500, missing `error`); the request carries `prompt` only for make and `prompt`, `current`, `original_prompt` for refine; signed out → `SignInRequired` with zero backend calls; transport failure → `Unreachable`; `instrument` missing and loader-rejected texts; `body` keeps unknown fields. |
| `AT/ai/MusicSuggestionTest` | `summary` forms ("D Minor · 70 BPM", key only, bpm only), unknown key or scale ignored, `isEmpty`. |
| `AT/ai/MakeInstrumentModelTest` | Consent gate; one request at a time; make / again / refine / new transitions; plays at once with the document built from the body; quota messages (2 left, "That was your last one today.", none above 2); error messages incl. the sign-in text; save adds once, a second save of the same spec id updates, 500-limit error shown, sync error shown, "Saved" state when an identical document is kept; suggestion applies key and scale (Pro scale only with Pro access), leaves the tempo alone as iOS does (0.3), and hides the button; kept instruments return after a simulated reinstall through the fake `MyInstrumentsApi` (`kept locally and in account`, `stay on device when sync fails`). |
| `AT/ai/AIInstrumentSettingsTest` | Remote off + release → false; remote on → true; debug override only when `debug`; consent persists. |

Device checks to hand over (only against a function the owner points the build at; never
production before the owner's evals):
- Key off: no sparkles button anywhere. Debug toggle or key on: button in Scale and Split
  modes only; hidden while recording, counting down or busy.
- Consent once; decline closes; texts as specified.
- Make, Again, Refine, New; the wheel changes on stage at once; "Made with AI" badge.
- Signed out: the sign-in message. Offline: the unreachable message. Blocked prompt, quota
  reached, 300-character limit: the server's messages.
- Save → appears in My instruments and the picker with "Made with AI"; post a take on it →
  chip shows "AI".
- Suggestion button changes key / scale / tempo only.
- Panel replaces the bottom controls and they return on close; keyboard does not cover the field.

---

## 3. Ownership and seams

Method (same as 1.0.2, `docs/android-1.0.2-parity.md` section 3): one owner per file. Files
several features touch are edited **once by the Seams agent**, which places calls into one file
per workstream (launch hooks, slot objects, navigator delegate, engine delegate). After the
seams commit those shared files are **frozen**: a workstream that needs a change there leaves
`// TODO(<owner>): …` in its own file and reports it. Interface additions always have default
bodies so fakes keep compiling. No new `AppServices` constructor fields: each workstream builds
its own holder lazily from `SocialServices.current`, `SharedPrefsStore(app)` and the app context.

**State of this section.** The seams exist: the Seams agent checked every seam below against
the Android code, created the stubs and edits, and rewrote this section to describe the code
as it is on `android/1.0.3`. Where the first draft of a seam did not fit the code the design
was changed; those changes are listed in 3.13. Every seam file starts with a comment naming its
owner and what is real and what is a stub. At the seams commit the app behaves exactly like
1.0.2: no instrument is installed, every slot draws nothing, remote values are the defaults.
The final ownership table is 3.14.

### 3.1 File and package ownership

New packages:

| Package / files | Owner |
| --- | --- |
| `AND/instruments/**` except `surface/` (`InstrumentSpec.kt`, `InstrumentLayout.kt`, `InstrumentJsonReader.kt`, `InstrumentDocument.kt`, `InstrumentSurfaceGeometry.kt`, `InstrumentLibrary.kt`, `InstalledInstruments.kt`, `PlayInstrumentRequest.kt`) | format |
| `AND/engine/instruments/EngineInstruments.kt` | format |
| `AND/ui/nav/InstrumentFlow.kt` | format |
| `AND/app/launch/InstrumentsLaunch.kt` | format |
| `AND/instruments/surface/**` (`InstrumentMusic.kt`, `InstrumentSurfacePlayer.kt`) | surfaces |
| `AND/engine/instruments/EngineInstrumentSink.kt`, `AND/engine/modes/InstrumentSurfaceModeController.kt` | surfaces |
| `AND/ui/studio/instruments/**` (`InstrumentSurfaceView.kt`, `InstrumentPalette.kt`, `InstrumentFilePicker.kt`), `AND/ui/slots/InstrumentSlots.kt` | surfaces |
| `AND/remote/**`, `AND/ui/remote/**`, `AND/ui/slots/RemoteSlots.kt`, `AND/app/launch/RemoteLaunch.kt` | remote |
| `AND/social/instruments/**`, `AND/ui/social/instruments/**`, `AND/ui/slots/SharingSlots.kt`, `AND/app/launch/SharingLaunch.kt`, `AND/social/model/PostInstrument.kt`, `AND/capture/upload/InstrumentSharingOptions.kt` | sharing |
| `AND/ai/**`, `AND/ui/studio/ai/**`, `AND/ui/slots/AiSlots.kt`, `AND/app/launch/AiLaunch.kt` | ai |
| Tests: `AT/instruments/**` (not `surface/`), `AT/engine/EngineInstrumentsTest.kt`, `AT/engine/WheelRulesTouchTest.kt`. Created by Seams, extended by format: `AT/instruments/SeamsSmokeTest.kt`, `AT/instruments/InstalledInstrumentsTest.kt`, `AT/engine/EngineInstrumentsTest.kt` | format |
| Tests: `AT/instruments/surface/**`, `AT/ui/studio/instruments/**` | surfaces |
| Tests: `AT/remote/**`. Created by Seams, extended by remote: `AT/remote/RemoteKeysTest.kt` | remote |
| Tests: `AT/social/instruments/**`, `AT/capture/InstrumentPostPlumbingTest.kt`, `AT/ui/nav/InstrumentFlowTest.kt` (test only; the flow file is format's). Created by Seams, extended by sharing: `AT/social/instruments/PostInstrumentSummaryTest.kt`, `AT/social/instruments/MyInstrumentsApiTest.kt`, `AT/capture/InstrumentPostPlumbingTest.kt`, `AT/ui/nav/InstrumentFlowTest.kt` | sharing |
| Tests: `AT/ai/**` | ai |
| Test support `AT/support/SharedFiles.kt` (repo-file lookup, created by Seams) | frozen |
| Test support `AT/ui/nav/NavigatorTestSupport.kt` (1.0.2; Seams added `FakeSessionEngine.playedInstruments` and `routedWheelSound`) | frozen |

A test file "created by Seams" already holds the tests for the logic the seams commit
introduced (69 tests). Its owner adds the cases of section 2 to it and may reorganise it; nobody
else edits it.

Existing files:

| File | Seams agent edits | Owner after seams |
| --- | --- | --- |
| `AND/app/AppServices.kt` | adds four launch-hook calls | frozen |
| `AND/app/HandStrudelApplication.kt`, `AND/ui/MainActivity.kt` | none | frozen |
| `AND/ui/HandStrudelApp.kt` | feed switch (`feedAvailable`), the `FEED_PAUSED` text, `RemoteSlots.UpdateGate`, `SharingSlots.RootHost` | frozen |
| `AND/ui/common/SocialUnavailable.kt` | adds `detail: String? = null` | frozen |
| `AND/ui/nav/AppNavigator.kt`, `DefaultAppNavigator.kt` | `playInstrument`, the `instruments` delegate and its three calls (3.4), `openLink` asks `LinkHooks.instrumentFile` first | frozen |
| `AND/ui/social/feed/PerformanceStart.kt` | `Instrument` case and routing | frozen |
| `AND/app/LinkHooks.kt` | `instrumentFile` hook | frozen |
| `android/app/src/main/AndroidManifest.xml` | instrument-file intent filters | frozen |
| `android/app/src/main/res/xml/file_paths.xml` | export path | frozen |
| `android/app/build.gradle.kts` | version bump, `// --- instruments (assets) ---` block | format (that block only); rest frozen |
| `AND/engine/StudioEngine.kt` | instrument members with defaults | frozen |
| `AND/engine/HandStrudelEngine.kt` | delegate fields and calls (3.4) | format. Surfaces does not edit it: everything its sink and mode controller need is already `internal` or public (3.4) |
| `AND/engine/modes/ChordMelodyModeController.kt`, `SoundFontModeController.kt`, `AND/engine/WheelTouch.kt`, `AND/models/**`, `core/**`, `android/core/**` | none | format |
| `AND/ui/studio/overlays/ScaleWheelOverlay.kt`, `RadialWheelOverlay.kt`, `AND/ui/studio/common/WheelGeometry.kt`, `AND/ui/studio/onboarding/OnboardingOverlay.kt` | none | format |
| `AND/ui/studio/stage/Stage.kt` | surface slot, hidden melodic chrome, `TopBar(trailing = …)` with the two top-bar slots, panel slot | frozen |
| `AND/ui/studio/sheet/PlayTab.kt` | section, picker and toggle slots; the PERFORMANCE panel also shows with a surface instrument | frozen |
| `AND/ui/studio/sheet/ControlSheet.kt`, `ControlSheetLogic.kt` | none | frozen |
| `AND/ui/studio/home/MusicHome.kt` (start overlay) | "Instruments" shortcut, shown when `SharingSlots.showsMyInstrumentsShortcut` | frozen |
| `AND/ui/capture/StageOverlays.kt`, `StageBottomControls.kt`, `DraftEditor.kt` | none | frozen |
| `AND/ui/capture/PostComposerSheet.kt` | sharing state, slot, post arguments | frozen |
| `AND/capture/CaptureControllerImpl.kt`, `capture/drafts/RecordingDraft.kt`, `RecordingDrafts.kt`, `capture/upload/UploadModels.kt`, `VideoUploader.kt` | instrument plumbing (3.6) | frozen; sharing owns only the lines between `// --- sharing (instrument) ---` markers |
| `AND/social/model/Video.kt` | eight columns and `postInstrument` | frozen |
| `AT/ui/nav/NavigatorTestSupport.kt` | `FakeSessionEngine` records `playInstrument(document, sourceVideoId)` and `routeWheelSound` | frozen |
| `AND/social/data/FeedService.kt` | `PAGE_SIZE` reads the remote seam | frozen |
| `AND/ui/social/feed/FeedCell.kt`, `FeedTab.kt`, `CreatorVideoSheet.kt` | chip slot, sheet host | frozen |
| `AND/ui/store/StoreScreen.kt`, `StoreScreenLogic.kt` (store screens) | none | remote (Pro card only) |
| `AND/store/**`, `AND/social/SupabaseProvider.kt`, `AND/social/data/SupabaseRest.kt`, `AND/social/AuthSession.kt`, `AND/app/AppAnalytics.kt`, `AND/app/Funnel.kt` | none | frozen (nobody needs them changed) |
| Strings | Kotlin literals in each owner's files; no shared strings file exists | each owner |
| `supabase/**`, `shared/**`, `scripts/**` | none | remote, only if unavoidable (1.3) |
| `docs/android-1.0.3-parity.md` (this spec, committed by Seams) | adds; section 3 rewritten to match the code | integrator |

### 3.2 Seam A: instrument model types and the installed-instruments store

Owner: format. Readers: everyone. Writers of the store: remote (catalogue), sharing (My
instruments); ai adds through sharing's `MyInstrumentsApi` (seam F).

The Seams agent creates the files below **with complete type declarations and JSON coding**,
so no workstream redefines a type. What is real and what is a stub at the seams commit:

| File | Real at seams | Stub at seams (format fills) |
| --- | --- | --- |
| `InstrumentSpec.kt` | all types, JSON coding (`decode` and `toJson`, both formats), `load`, format-1 `validated()` (id, name, description, three clamps), `rounded`, derived properties, `InstrumentWheelGeometry`, `WheelRules` | calls `layout.validated()` (stub) for format 2 |
| `InstrumentLayout.kt` | all types, enums with their JSON names (`raw`), ranges, zone helpers, coding | `validated()` returns `Validation.Accepted(this, emptyList())` |
| `InstrumentJsonReader.kt` | the JSON reading rules of Swift's `JSONDecoder` that the two files above share (see "Decoding rules" below) | none |
| `InstrumentDocument.kt` | everything in 1.2 "InstrumentDocument", `PostedInstrument`, `InstrumentDocumentSerializer`, `LenientPostedInstrumentSerializer` | none |
| `InstrumentSurfaceGeometry.kt` | `ZoneShape`, `InstrumentHit`, constants, class and method signatures | `shape` returns the whole play area, `hit` returns null, `contains` / `overlaps` / `hasOverlappingZones` false, `capacity` `Int.MAX_VALUE`, `bandedExtent` 0.0, `octaveBand` 0, `value` 0.0, `expanded` and `envelope` unchanged; `bounds`, `anchorX/Y` and `minimumSide` are exact only for `Rect` |
| `InstrumentLibrary.kt` | `scaleWheel`, `splitWheel` code fallbacks; `all` = those two; `installFrom(sources)` (load, drop rejected files, the iOS sort, publish) | `install(context)` does nothing: format lists `ASSET_DIRECTORY`, reads each `.json` file and calls `installFrom` |
| `InstalledInstruments.kt`, `PlayInstrumentRequest.kt` | complete | none |

Signatures (package `com.handstrudel.instruments`):

```kotlin
enum class InstrumentIssue(val code: String) {
    TOO_LARGE("too_large"), MALFORMED("malformed"), UNSUPPORTED_FORMAT("unsupported_format"),
    UNSUPPORTED_VERSION("unsupported_version"), ID_INVALID("id_invalid"), NAME_MISSING("name_missing"),
    ZONES_MISSING("zones_missing"), ZONE_INVALID("zone_invalid"), ZONES_OVERLAP("zones_overlap"),
    NAME_TRIMMED("name_trimmed"), DESCRIPTION_TRIMMED("description_trimmed"),
    RADIUS_CLAMPED("radius_clamped"), REST_RADIUS_CLAMPED("rest_radius_clamped"),
    OCTAVE_BAND_RADIUS_CLAMPED("octave_band_radius_clamped"), SURFACE_CLAMPED("surface_clamped"),
    ZONE_CLAMPED("zone_clamped"), ZONE_MOVED("zone_moved"), ZONE_RESIZED("zone_resized"),
    ZONES_DROPPED("zones_dropped"), OCTAVE_BANDS_REMOVED("octave_bands_removed"),
    LABEL_TRIMMED("label_trimmed"), GESTURE_DROPPED("gesture_dropped")
}

data class InstrumentSpec(
    val format: String, val formatVersion: Int, val id: String, val name: String,
    val description: String? = null, val aiGenerated: Boolean? = null,
    val surface: SplitWheel, val chords: Chords, val notes: Notes,
    val layout: InstrumentLayout? = null,
) {
    data class SplitWheel(val radius: Double, val restRadius: Double, val octaveBandRadius: Double) {
        companion object {
            const val TYPE = "split_wheel"
            val RADIUS_RANGE = 0.7..1.0; val REST_RADIUS_RANGE = 0.2..0.5
            const val OCTAVE_BAND_RADIUS_MAX = 0.92; const val OCTAVE_BAND_RADIUS_MIN = 0.6
            const val MINIMUM_BASE_BAND = 0.25
            val UNUSED: SplitWheel                                       // iOS `unusedWheel`: 1.0 / 0.36 / 0.8
        }
    }
    enum class Side(val raw: String) { LEFT("left"), RIGHT("right") }
    data class Chords(val side: Side)
    enum class NoteSource(val raw: String) { SCALE_ONE_OCTAVE("scale_one_octave"), CHORD_TONES_THREE_OCTAVES("chord_tones_three_octaves") }
    data class Notes(val source: NoteSource, val octaveBand: Boolean, val highlightChordTones: Boolean? = null)

    val isBuiltIn: Boolean; val isAIGenerated: Boolean; val isSurfaceInstrument: Boolean
    val surfaceType: String; val baseMode: StudioMode; val rules: WheelRules
    fun validated(): Loaded
    fun toJson(): JsonObject                                              // iOS `encode(to:)`

    data class Loaded(val spec: InstrumentSpec?, val issues: List<InstrumentIssue>) { val accepted: Boolean }
    companion object {
        const val FORMAT_NAME = "handstrudel.instrument"; const val FORMAT_VERSION = 2
        val SUPPORTED_VERSIONS = 1..2
        const val NAME_LIMIT = 40; const val DESCRIPTION_LIMIT = 200; const val BYTE_LIMIT = 16 * 1024
        fun load(bytes: ByteArray): Loaded
        internal fun decode(json: JsonObject): InstrumentSpec             // iOS `init(from:)`; throws InstrumentDecodeException
        fun isValidId(id: String): Boolean
        fun trim(text: String, limit: Int): String                        // trim, cut to `limit` graphemes, trim
        fun clamp(value: Double, range: ClosedFloatingPointRange<Double>): Double
        fun rounded(value: Double): Double                                // six decimals, half away from zero
    }
}

/** iOS `WheelGeometry` (renamed: `ui.studio.common.WheelGeometry` already exists). */
data class InstrumentWheelGeometry(val radius: Double, val restRadius: Double, val octaveBandRadius: Double) {
    companion object { val STANDARD = InstrumentWheelGeometry(1.0, 0.36, 0.80) }
}

data class WheelRules(
    val geometry: InstrumentWheelGeometry, val chordsOnRight: Boolean, val voicing: ChordVoicing,
    val noteSource: InstrumentSpec.NoteSource, val notesOctaveBand: Boolean, val highlightChordTones: Boolean,
) {
    fun swapHands(playerSwap: Boolean): Boolean
    val chordNameSuffix: String
    fun chordTones(key: MusicKey, scale: ScaleSelection, degree: Int): List<Int>
    fun noteLanes(key: MusicKey, scale: ScaleSelection, chordDegree: Int): List<Int>
    /** Indexes of [lanes] (the result of `noteLanes`) that belong to the held chord; empty when highlighting is off. */
    fun chordToneLanes(key: MusicKey, scale: ScaleSelection, chordDegree: Int, lanes: List<Int>): Set<Int>
}

data class InstrumentLayout(val surface: Surface, val zones: List<Zone>,
                            val gestures: Gestures = Gestures(), val visuals: Visuals = Visuals()) {
    // Surface, SurfaceType, Orientation, Motion, Frame, Hand, Behavior, Axis, PadShape, Drum,
    // Expression, Zone, Role, Gestures, Play, GestureExpression, GestureHand, GestureInput,
    // Visuals, Palette, Shape, Effect, Labels: fields and JSON names exactly as in 1.2.
    // Every enum carries its JSON name as `raw`. The ranges and limits are companion constants
    // (`Surface.ROWS_RANGE`, `Zone.DEGREE_RANGE`, `Zone.LABEL_LIMIT`, `Gestures.EXPRESSION_LIMIT`, …).
    sealed interface Validation {
        data class Accepted(val layout: InstrumentLayout, val issues: List<InstrumentIssue>) : Validation
        data class Rejected(val issue: InstrumentIssue) : Validation
    }
    fun validated(): Validation
    fun toJson(): JsonObject                                              // the four top-level fields
    companion object {
        const val MAXIMUM_ZONES_PER_HAND = 16
        internal fun decode(json: JsonObject): InstrumentLayout           // from the instrument's top-level object
    }
}

class InstrumentLoadException(val issue: InstrumentIssue?) : Exception(/* message per 1.2 */)

@Serializable(with = InstrumentDocumentSerializer::class)
class InstrumentDocument private constructor(val json: JsonObject, val spec: InstrumentSpec) {
    val data: ByteArray; val name: String; val isAIGenerated: Boolean
    fun remixCopy(suffix: String = UUID.randomUUID().toString().take(6).lowercase()): InstrumentDocument
    fun edited(change: (MutableMap<String, JsonElement>) -> Unit): InstrumentDocument   // iOS `edited(_:)`; throws
    fun setting(path: List<String>, value: JsonElement): InstrumentDocument             // iOS `setting(_:to:)`; throws
    fun setting(path: String, value: JsonElement): InstrumentDocument                   // dotted: "surface.rest_radius"
    fun exportFile(directory: File): File
    override fun equals(other: Any?): Boolean   // json equality, numbers by value
    companion object {
        const val FILE_EXTENSION = "handstrudel-instrument"
        const val MIME_TYPE = "application/vnd.handstrudel.instrument+json"
        fun fromBytes(bytes: ByteArray): InstrumentDocument      // throws InstrumentLoadException
        fun fromJson(json: JsonElement): InstrumentDocument      // throws InstrumentLoadException
        fun fromSpec(spec: InstrumentSpec): InstrumentDocument
        fun importBytes(bytes: ByteArray): InstrumentDocument    // size limit BYTE_LIMIT * 4
        fun isInstrumentFile(name: String): Boolean
    }
}

/** An `InstrumentDocument` as its JSON object. Decoding validates; a rejected file fails the decode. */
object InstrumentDocumentSerializer : KSerializer<InstrumentDocument>

/** Serialised as { "document": <json object>, "sourceVideoId": "<uuid>" }. */
@Serializable data class PostedInstrument(val document: InstrumentDocument, val sourceVideoId: UUID? = null)

/** A stored `PostedInstrument` that may no longer load: decodes to null instead of failing its holder (the draft, 3.6). */
object LenientPostedInstrumentSerializer : KSerializer<PostedInstrument?>

/** iOS `PlayInstrumentRequest`. */
data class PlayInstrumentRequest(val document: InstrumentDocument, val sourceVideoId: UUID? = null, val sound: SoundSetup? = null)

/** One of the player's kept instruments, as the picker and the AI panel list it. */
data class KeptInstrument(val document: InstrumentDocument, val sourceVideoId: UUID? = null) {
    val name: String get() = document.name
    val isAIGenerated: Boolean get() = document.isAIGenerated
}

/** Every instrument the app can play that is not on a post. */
object InstalledInstruments {
    val bundled: List<InstrumentSpec> get() = InstrumentLibrary.all            // format
    val catalog: StateFlow<List<InstrumentSpec>>                               // remote writes
    val mine: StateFlow<List<KeptInstrument>>                                  // sharing writes
    /** iOS `InstrumentCatalog.shared.all`: bundled, then catalogue ids that are not bundled. */
    val all: StateFlow<List<InstrumentSpec>>
    fun setCatalog(instruments: List<InstrumentSpec>)    // caller: remote only
    fun setMine(items: List<KeptInstrument>)             // caller: sharing only
    internal fun libraryChanged()                        // caller: InstrumentLibrary only
    internal fun merge(bundled: List<InstrumentSpec>, catalog: List<InstrumentSpec>): List<InstrumentSpec>  // iOS `InstrumentCatalog.merge`
}

object InstrumentLibrary {
    const val SCALE_WHEEL_ID = "builtin.scale-wheel"; const val SPLIT_WHEEL_ID = "builtin.split-wheel"
    const val ASSET_DIRECTORY = "instruments/library"
    val scaleWheel: InstrumentSpec; val splitWheel: InstrumentSpec    // the bundled file, else the code fallback
    val all: List<InstrumentSpec>
    fun builtIn(id: String): InstrumentSpec?
    /** Reads `assets/instruments/library/*.json`. Called once from `InstrumentsLaunch.start`. Stub at seams. */
    fun install(context: Context)
    /** iOS `loadAll`: load, drop rejected files, sort (built-in, wheels before surfaces, name), publish. */
    internal fun installFrom(sources: List<ByteArray>)
    internal fun resetForTests()
}
```

Defaults when nothing is installed: `catalog` and `mine` are empty, `all` is the two built-in
wheels (plus the bundled library once format loads it). `InstalledInstruments.all` follows the
library: `InstrumentLibrary.installFrom` calls `libraryChanged()`. Both objects are
process-wide, so a test that touches either restores it afterwards
(`InstrumentLibrary.resetForTests()`, `setCatalog(emptyList())`, `setMine(emptyList())`).

**Decoding rules** (`InstrumentJsonReader.kt`, taken from Swift's `JSONDecoder` as the iOS
loader uses it; pinned by `SeamsSmokeTest` and the shared fixtures):
- A missing key and JSON `null` are both "absent". A value of the wrong type, or a name outside
  an enum's vocabulary, fails the whole decode and the loader reports `malformed`. Unknown keys
  are ignored.
- An integer field accepts any JSON number with a whole value (`2`, `2.0`, `2e0`) and fails on a
  fraction.
- The header is read first: a `format` or `format_version` of the **wrong type** is `malformed`;
  a **missing** `format` (or another name) is `unsupported_format`; a missing or out-of-range
  `format_version` is `unsupported_version`.
- Doubles are written the way Swift's `JSONEncoder` writes them: a whole value has no fraction
  (`1`, not `1.0`).
- `InstrumentDocument` holds numbers **by value**, like iOS's `InstrumentJSON`: `1` and `1.0`
  are the same document, `0.50` equals `0.5`. `data` is compact JSON with sorted keys.
- `InstrumentDocument.importBytes` rejects bytes that are not JSON as `malformed`, with the
  loader's text (iOS shows a system decoding error there; see 0.2).
- Kotlin block comments nest: never write a slash followed by a star inside a comment in these
  files (a path pattern such as "every `.json` file of `library/`" must be worded like this).

`InstrumentSurfaceGeometry` (format implements, surfaces and the loader call):

```kotlin
sealed interface ZoneShape {
    data class Rect(val left: Double, val top: Double, val width: Double, val height: Double, val corner: Double) : ZoneShape
    data class Circle(val cx: Double, val cy: Double, val radius: Double) : ZoneShape
    data class Wedge(val cx: Double, val cy: Double, val inner: Double, val outer: Double, val start: Double, val end: Double) : ZoneShape
    fun contains(x: Double, y: Double): Boolean
    val bounds: Rect; val anchorX: Double; val anchorY: Double
    val minimumSide: Double; val bandedExtent: Double
    fun octaveBand(x: Double, y: Double): Int
    fun value(x: Double, y: Double, axis: InstrumentLayout.Axis): Double
    fun expanded(by: Double): ZoneShape
    fun overlaps(other: ZoneShape): Boolean
}
data class InstrumentHit(val zone: Int, val octave: Int)
class InstrumentSurfaceGeometry(val layout: InstrumentLayout, val left: Double, val top: Double, val width: Double, val height: Double) {
    fun shape(index: Int, time: Double = 0.0): ZoneShape
    fun hit(x: Double, y: Double, time: Double = 0.0, hand: InstrumentLayout.Hand? = null): InstrumentHit?
    fun envelope(index: Int): ZoneShape
    fun hasOverlappingZones(): Boolean
    fun bandedExtent(index: Int): Double
    companion object {
        const val REFERENCE_WIDTH = 340.0; const val REFERENCE_HEIGHT = 480.0
        const val MINIMUM_ZONE_SIDE = 44.0; const val BAND_FRACTION = 0.28
        fun reference(layout: InstrumentLayout): InstrumentSurfaceGeometry
        fun capacity(surface: InstrumentLayout.Surface): Int
    }
}
```

### 3.3 Seam B: remote key accessors

Owner: remote. Readers: surfaces, sharing, ai, the store screen, the feed, the root. File
`AND/remote/RemoteKeys.kt`, complete at the seams commit:

```kotlin
package com.handstrudel.remote

sealed interface UpdateRequirement {
    data object None : UpdateRequirement
    data class Recommended(val version: String) : UpdateRequirement
    data class Required(val version: String) : UpdateRequirement
}

/** Resolved values. The defaults are the app's behaviour when nothing was ever fetched. */
data class RemoteValues(
    val feedEnabled: Boolean = true,
    val feedPageSize: Int = 10,
    val proTitle: String = "Pro",
    val proFeatures: List<String> = listOf("128 instruments", "Every scale, from modes to exotic",
        "Every chord progression", "Every preset and drum pack"),
    val proNote: String? = null,
    val updateRequirement: UpdateRequirement = UpdateRequirement.None,
    val updateMessage: String? = null,
    val remoteInstrumentsEnabled: Boolean = true,
    val instrumentSurfacesEnabled: Boolean = false,
    val aiInstrumentsEnabled: Boolean = false,
)

object RemoteKeys {
    /** Live values; composables use `RemoteKeys.values.collectAsState()`. */
    val values: StateFlow<RemoteValues>
    val current: RemoteValues get() = values.value
    /** `feed.page_size` as of process start; fixed for the life of the process. Default 10. */
    val launchFeedPageSize: Int
    /** Remote only. */
    fun publish(values: RemoteValues)
    /** Remote only; called from `RemoteLaunch.start` before anything reads `launchFeedPageSize`. */
    fun setLaunchFeedPageSize(provider: () -> Int)
    /** Tests only: back to the defaults, with the launch page size unread. */
    internal fun resetForTests()
}
```

Until remote calls `publish`, every reader sees the defaults above: feed on, page size 10,
built-in Pro copy, no update prompt, surfaces picker hidden in release builds, AI off.

`launchFeedPageSize` asks the provider on its **first read** and keeps the answer for the life
of the process. A provider that throws or answers 0 or less gives 10. `setLaunchFeedPageSize`
is ignored once the value has been read, and `publish` never changes it. `RemoteKeysTest`
checks the defaults against `shared/remote-config/keys.json` and these rules; a test that sets
either calls `RemoteKeys.resetForTests()` before and after, because other tests read
`FeedService.PAGE_SIZE` in the same process.

### 3.4 Seam C: play this instrument on stage

Implemented by format (state, wheels) and surfaces (surface player). Called by sharing, ai and
the picker.

Added to `AND/engine/StudioEngine.kt` (all with defaults):

```kotlin
// ---- Instruments (1.0.3) ----
/** iOS `customInstrument`: the non-built-in instrument on stage, or null. Cleared by every mode switch. */
val customInstrument: StateFlow<InstrumentSpec?> get() = NO_INSTRUMENT_FLOW
/** iOS `wheelInstrument`. */
val wheelInstrument: InstrumentSpec get() = customInstrument.value
    ?: if (mode.value == StudioMode.SCALE) InstrumentLibrary.scaleWheel else InstrumentLibrary.splitWheel
/** iOS `wheelRules`: the instrument's rules with the player's voicing. */
val wheelRules: WheelRules get() = wheelInstrument.rules.copy(voicing = chordVoicing.value)
/** iOS `wheelSwapHands`. */
val wheelSwapHands: Boolean get() = wheelRules.swapHands(chordMelodySwapHands.value)
/** iOS `surfaceInstrument`. */
val surfaceInstrument: InstrumentSpec? get() = customInstrument.value?.takeIf { it.isSurfaceInstrument }
/** iOS `playInstrument(_:)`. Main thread. Works whether or not a session is running. */
fun playInstrument(instrument: InstrumentSpec) {}
/** iOS `playInstrument(_:sourceVideoID:)`. */
fun playInstrument(document: InstrumentDocument, sourceVideoId: UUID?) = playInstrument(document.spec)
/** iOS `routeWheelSound(useSoundFont:)`. */
fun routeWheelSound(useSoundFont: Boolean) {}
/** iOS `instrumentForPosting`. Capture reads it when a take starts. */
val instrumentForPosting: PostedInstrument? get() = null
/** The surface player (surfaces' class). Null on fakes. */
val instrumentSurface: InstrumentSurfacePlayer? get() = null
```

`AND/engine/instruments/EngineInstruments.kt` (format; the Seams agent wrote the state logic
of 1.1 "Engine behaviour" in full, format connects the wheel manager). It talks to the engine
through a small `Host` interface instead of holding `HandStrudelEngine`, because the engine
needs an Android `Context` and the native core and so cannot be built in a JVM test; with a
fake `Host` the rules are tested directly (`AT/engine/EngineInstrumentsTest`):

```kotlin
internal class EngineInstruments(private val host: Host) {
    interface Host {
        val currentMode: StudioMode
        fun switchMode(mode: StudioMode)             // the engine's `switchMode`, which calls `clearForModeSwitch`
        fun setUseSoundFont(mode: StudioMode, enabled: Boolean)
        val key: MusicKey
        val scale: ScaleSelection
        val progressionDegrees: List<Int>            // `chordMelodyProgression.degrees`
        val surface: InstrumentSurfacePlayer
        val sink: InstrumentSoundSink
    }
    val custom: StateFlow<InstrumentSpec?>
    var source: PostedInstrument?; private set
    val musicContext: InstrumentMusicContext         // key, scale, progression; never a voicing (triads)
    fun play(instrument: InstrumentSpec)
    fun play(document: InstrumentDocument, sourceVideoId: UUID?)
    fun routeWheelSound(useSoundFont: Boolean)       // `setUseSoundFont(mode, …)` in SCALE or SPLIT, else nothing
    val forPosting: PostedInstrument?
    /** iOS `switchMode`'s three lines: `customInstrument = nil`, `instrumentSurface.load(nil)`, `customInstrumentSource = nil`. */
    fun clearForModeSwitch()
}
```

Edits the Seams agent made in `AND/engine/HandStrudelEngine.kt` (the file is format's from now on):
- fields `override val instrumentSurface = InstrumentSurfacePlayer()`,
  `private val instrumentSink: InstrumentSoundSink = EngineInstrumentSink(this)`,
  `private val instrumentSurfaceMode = InstrumentSurfaceModeController()`,
  `internal val instruments = EngineInstruments(object : EngineInstruments.Host { … })`
- overrides of `customInstrument`, both `playInstrument`, `routeWheelSound` and
  `instrumentForPosting` delegating to `instruments` (the other members keep their interface
  defaults)
- `activeMode`: `LEARN` → `learnMode`; else a surface instrument → `instrumentSurfaceMode`; else
  the mode's own controller (the former body, now `private val modeController`)
- `silenceAll()`: `instrumentSurface.releaseAll()`
- `switchMode(...)`: `instruments.clearForModeSwitch()` after `silenceAll()` and `clearTouches()`
  and **before** `_mode.value = mode`, the order of iOS `switchMode`
  (`EngineInstruments.play` sets the custom instrument **after** calling `switchMode`)

Not changed, like iOS: `tick()` keeps its guard
`if (!strudel.isReady && mode !is SoundFontModeController) return` (iOS:
`guard strudelBridge.isReady || mode is SoundFontModeController`), so a surface instrument's
hand play waits for the Strudel engine even when it voices through the sampler; and `stop()`
does not clear the custom instrument (it is cleared by the next mode switch, and a session start
without a posted sound switches to Scale mode).

Surfaces works only in its own files. Everything the iOS sink and mode controller use already
exists on `HandStrudelEngine` as `internal` or public: `soundFont`, `strudel`, `haptics`,
`smoothed`, `currentHands`, `lastGridNote`, `lastDrumHit`, `elapsed()`,
`evaluateDrumLoopsIfChanged`, `noteCapture`, `selectedWaveform`, `scaleUseSoundFont`, `cameraAspect`.
The Android engine has no loop recorder and no jam session (see the last list of this document).

Surfaces' types the engine needs, created by Seams as stubs in surfaces' files:

```kotlin
// AND/instruments/surface/InstrumentMusic.kt
data class InstrumentMusicContext(val key: MusicKey, val scale: ScaleSelection,
                                  val progression: List<Int>, val voicing: ChordVoicing = ChordVoicing.TRIAD)
interface InstrumentSoundSink {
    fun noteOn(voice: String, midi: Int, velocity: Double)
    fun noteOff(voice: String)
    fun oneShot(midis: List<Int>, velocity: Double, duration: Double)
    fun drum(drum: InstrumentLayout.Drum)
    fun expression(parameter: InstrumentLayout.Expression, value: Double)
}

// AND/instruments/surface/InstrumentSurfacePlayer.kt
class InstrumentSurfacePlayer {
    val instrument: StateFlow<InstrumentSpec?>
    val activeZones: StateFlow<Map<Int, Double>>
    val latchedZones: StateFlow<Set<Int>>
    val heldChordDegree: StateFlow<Int?>
    val handCursors: StateFlow<List<Pair<Float, Float>>>
    var sink: InstrumentSoundSink?
    var context: InstrumentMusicContext
    fun setPlayRect(left: Double, top: Double, width: Double, height: Double)
    fun load(instrument: InstrumentSpec?)
    fun begin(id: String, x: Double, y: Double, hand: InstrumentLayout.Hand? = null)
    fun move(id: String, x: Double, y: Double)
    fun end(id: String)
    fun releaseAll()
    fun setExpression(parameter: InstrumentLayout.Expression, value: Double)
}

// AND/engine/instruments/EngineInstrumentSink.kt
internal class EngineInstrumentSink(private val engine: HandStrudelEngine) : InstrumentSoundSink { /* no-ops at seams */ }

// AND/engine/modes/InstrumentSurfaceModeController.kt
internal class InstrumentSurfaceModeController : ModeController { override fun tick(engine: HandStrudelEngine) {} }
```

The `InstrumentSurfacePlayer` stub is not empty: `load(instrument)` keeps the instrument (only
one with a `layout`) and clears the published state, `releaseAll()` clears `activeZones` and
`latchedZones`, and `context` starts as C major, I–V–vi–IV. `begin`, `move`, `end`,
`setPlayRect` and `setExpression` do nothing until surfaces ports the player. Surfaces keeps
the member signatures: the engine and `EngineInstruments` call `sink`, `context`, `load` and
`releaseAll`.

Navigator (the app-level entry sharing and ai call). Added to `AppNavigator`:

```kotlin
/** iOS `openInstrument`: play now when a session runs; else open one (with the request's sound, if any) and play when it runs. */
fun playInstrument(request: PlayInstrumentRequest) = Unit
```

`PerformanceStart` gains `data class Instrument(val request: PlayInstrumentRequest) : PerformanceStart`
and `AppNavigator.start` routes it to `playInstrument(request)`.

`AND/ui/nav/InstrumentFlow.kt` (the Seams agent wrote it complete; owner format):

```kotlin
class InstrumentFlow(private val navigator: DefaultAppNavigator, private val services: AppServices, private val scope: CoroutineScope) {
    /** iOS `pendingInstrument`: cleared when it plays and by `dropPending()`, and by nothing else. */
    private var pending: PlayInstrumentRequest? = null

    fun play(request: PlayInstrumentRequest) {             // iOS `openInstrument`
        navigator.dismissSheet()
        if (services.engine.isRunning.value) return playNow(request)
        pending = request
        val sound = request.sound
        if (sound != null) navigator.trySharedSound(sound) else navigator.startSession()
    }
    internal fun onSessionRunning() { val request = pending ?: return; pending = null; playNow(request) }
    internal fun dropPending() { pending = null }
    internal fun playNow(request: PlayInstrumentRequest) {  // iOS `playInstrument`
        val engine = services.engine
        val sound = request.sound?.takeIf { engine.applySoundSetup(it, services.store) }
        if (request.sound != null && sound == null)
            navigator.showError(DefaultAppNavigator.ALERT_TITLE, DefaultAppNavigator.SETUP_UNAVAILABLE)
        engine.playInstrument(request.document, request.sourceVideoId)
        sound?.let { engine.routeWheelSound(it.useSoundFont) }
    }
}
```

`DefaultAppNavigator` got `internal val instruments = InstrumentFlow(this, services, scope)`,
`override fun playInstrument(request) = instruments.play(request)`, and three calls:

- the `isRunning` collector, when a session comes up: the waiting lesson or reply action
  first, then `instruments.onSessionRunning()` (the order of iOS `onChange(of: engine.isRunning)`)
- `trySharedSound(setup)`, where it refuses because a session is running or starting:
  `instruments.dropPending()`
- `dropPendingAction()` (the unlock screen closed with the sound still locked):
  `instruments.dropPending()`

The waiting instrument is kept **apart** from the navigator's one waiting action
(`pendingOnRunning`, iOS `pendingLearn` / `pendingReply`), because iOS clears
`pendingInstrument` in fewer places than the other two. The rules, all in
`AT/ui/nav/InstrumentFlowTest`:

- With a session **running**, the instrument plays at once. A request with a sound applies it
  first; a sound that cannot be applied (unavailable, or it needs Pro) shows
  `SETUP_UNAVAILABLE` and the instrument still plays, with no unlock offer (iOS `playInstrument`).
- With a session **starting**, a request without a sound joins that start and plays when it is
  running; a request with a sound gets `CLOSE_SESSION_FIRST` and is dropped (iOS the same).
- A sound that needs Pro: the unlock screen is offered and the request waits. Bought: the
  session opens with the sound and the instrument plays. Closed still locked: dropped.
- A session that **does not start** (the sound cannot be opened, an engine error, the 20 s
  watchdog): the request **stays** and plays in the next session the player opens, whatever
  that session was opened for. This is the iOS oddity of 0.3, ported as it is. A newer request
  replaces the waiting one.

`AT/ui/nav/NavigatorTestSupport.kt`: `FakeSessionEngine` gained `playedInstruments`
(the arguments of `playInstrument(document, sourceVideoId)`) and `routedWheelSound`; both calls
are still listed in `calls`. `engine.customInstrument` answers null on that fake (it is a
`java.lang.reflect.Proxy`, and interface defaults go through its handler), so navigator code must
not read it.

### 3.5 Seam D: the instrument picker and the stage

`AND/ui/slots/InstrumentSlots.kt` (owner surfaces; every slot renders nothing when it has
nothing to show):

```kotlin
object InstrumentSlots {
    /** Stage: the surface renderer and touch layer, in place of the mode overlay, when `engine.surfaceInstrument != null`. */
    @Composable fun Surface(enabled: Boolean, modifier: Modifier = Modifier) {}
    /** Play tab, top of the mode section: "Plays in your key, scale, chords and sound." and the picker, only with a surface instrument. */
    @Composable fun SurfaceSection() {}
    /** Play tab, Split and Scale modes, after "Swap hands": the "Instrument file" row. Nothing unless the picker is visible (1.2). */
    @Composable fun WheelFilePicker(mode: StudioMode) {}
}
```

The picker's three sources never share a composable:
- **catalogue (remote)**: writes `InstalledInstruments.setCatalog(...)`; the picker lists
  `InstalledInstruments.all`.
- **My instruments (sharing)**: writes `InstalledInstruments.setMine(...)`; the picker lists
  `InstalledInstruments.mine` under "My instruments".
- **Make an instrument (ai)**: `AiSlots.ForceToggle()` is its own row, placed by Seams directly
  after `InstrumentSlots.WheelFilePicker(mode)`.

`AND/ui/slots/AiSlots.kt` (owner ai):

```kotlin
object AiSlots {
    /** 1.5 `canMakeInstrument`. False until ai fills it. */
    @Composable fun canMakeInstrument(): Boolean = false
    /** Top bar sparkles button; nothing when `canMakeInstrument()` is false. */
    @Composable fun MakeInstrumentButton(open: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {}
    /** The panel, in place of the bottom controls. */
    @Composable fun MakeInstrumentPanel(onClose: () -> Unit, modifier: Modifier = Modifier) {}
    /** Debug builds: the "Make an instrument (AI)" toggle in the Play tab. Nothing in release builds. */
    @Composable fun ForceToggle() {}
}
```

Edits the Seams agent makes:

`AND/ui/studio/stage/Stage.kt`
- `val customInstrument by engine.customInstrument.collectAsState()`;
  `val surfaceInstrument = customInstrument?.takeIf { it.isSurfaceInstrument }`
- `val melodicActive = mode.isMelodicFamily && surfaceInstrument == null`. The melodic touch
  layer, the chrome-hiding tap layer, the code pill, the note badge and the beat ring all hang
  on `melodicActive`, which covers the three iOS `surfaceInstrument == nil` conditions.
- mode overlays: the `when (mode) { … }` block is untouched; right after it
  `if (surfaceInstrument != null) InstrumentSlots.Surface(enabled = touchEnabled, modifier = Modifier.fillMaxSize())`.
  A surface instrument always runs in Melodic mode, which has no overlay of its own, so nothing
  is drawn under the surface (iOS composes `InstrumentSurfaceView` the same way, after the mode
  overlays).
- `var showMakeInstrument by remember { mutableStateOf(false) }`; `val canMakeInstrument = AiSlots.canMakeInstrument()`
- `TopBar` gained `trailing: @Composable RowScope.() -> Unit = {}`, called right before the
  Presets button. The stage passes
  `SharingSlots.StageInstrumentChip(Modifier.padding(end = 8.dp))` then
  `AiSlots.MakeInstrumentButton(open = showMakeInstrument, onToggle = { showMakeInstrument = !showMakeInstrument }, modifier = Modifier.padding(end = 8.dp))`.
  Each slot applies the modifier to what it draws, so an empty slot leaves no gap.
- bottom: `if (showMakeInstrument && canMakeInstrument) AiSlots.MakeInstrumentPanel(onClose = { showMakeInstrument = false }, modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) else` the existing `CaptureEntryPoints.StageBottomControls(...)` box

`AND/ui/studio/sheet/PlayTab.kt`
- `val customInstrument by engine.customInstrument.collectAsState()`;
  `val onSurface = customInstrument?.isSurfaceInstrument == true`
- the PERFORMANCE panel shows when `ControlSheetLogic.hasModeContextControls(mode) || onSurface`
  (iOS `hasModeContextControls`: `default: engine.surfaceInstrument != nil`).
  `ControlSheetLogic.kt` itself is not changed.
- `ModeSection`: first child `InstrumentSlots.SurfaceSection()`; in the
  `CHORD_MELODY, RADIAL, SPLIT, SCALE` branch, between the "Swap hands (right = chords)" toggle
  and the "Auto-strum (re-articulate on each beat)" toggle:
  `InstrumentSlots.WheelFilePicker(mode)` then `AiSlots.ForceToggle()`

Slots read what they need from `LocalAppServices` (the engine, `capture.state`), `LocalAppNavigator`
and their owner's holder; none takes the engine as a parameter. With a fake engine built on
`java.lang.reflect.Proxy`, `engine.customInstrument` is null, so these two composables are only
for the real engine (no JVM test composes them).

### 3.6 Seam E: the instrument on a take (composer and uploader)

Owner: sharing. Capture honours it. The Seams agent did all the plumbing; sharing fills the
slot body. `AT/capture/InstrumentPostPlumbingTest` (created by Seams, sharing's from now on)
covers the draft, the four upload fields and the option texts.

```kotlin
// AND/capture/upload/InstrumentSharingOptions.kt (iOS PostSharingOptions.shareInstrument / allowRemixes)
data class InstrumentSharingOptions(val shareInstrument: Boolean = true, val allowRemixes: Boolean = true) {
    fun sharedInstrument(played: PostedInstrument?): PostedInstrument? = if (shareInstrument) played else null
    val caption: String   // NOT_SHARED, else REMIXABLE or PLAY_ONLY
    companion object {
        const val REMIXABLE = "Viewers can play, save and remix this instrument, with credit to you."
        const val PLAY_ONLY = "Viewers can play this instrument but not save or remix it."
        const val NOT_SHARED = "Your instrument won't be shared."
        fun shareLabel(played: PostedInstrument): String = "Share instrument: ${played.document.name}"
        const val ALLOW_REMIXES_LABEL = "Allow remixes"
    }
}
```

The slot body takes the two switch labels from `shareLabel` and `ALLOW_REMIXES_LABEL`, so every
text of the composer's instrument rows lives in one tested place.

- `RecordingDraft`:
  `@Serializable(with = LenientPostedInstrumentSerializer::class) val playedInstrument: PostedInstrument? = null`.
  Omitted from `draft.json` when null. Read leniently: a stored instrument this version can no
  longer load becomes null and the draft keeps its title, sound, notes and reply target (0.2).
- `RecordingDrafts.begin(…, replyTo: ReplyTarget? = null, playedInstrument: PostedInstrument? = null)`.
- `CaptureControllerImpl.startRecording`:
  `drafts.begin(…, replyTo = navigator?.replyTarget?.value, playedInstrument = engine.instrumentForPosting)`.
- `VideoPostFields`: `@SerialName("instrument_spec") val instrumentSpec: JsonObject? = null`,
  `@SerialName("instrument_source_id") val instrumentSourceId: UUID? = null` (UuidSerializer),
  `@SerialName("instrument_remixes_allowed") val instrumentRemixesAllowed: Boolean? = null`,
  `@SerialName("instrument_ai_generated") val instrumentAiGenerated: Boolean? = null`, and
  `fun attach(played: PostedInstrument?, allowRemixes: Boolean): VideoPostFields` (1.4): the
  document's `json`, its source post, `allowRemixes` only with an instrument, the AI flag only
  when true. `UploadJson` has `explicitNulls = false`, so nulls are omitted.
- `VideoUploader.post(…, noteTrack: NoteTrack? = null, playedInstrument: PostedInstrument? = null, allowRemixes: Boolean = true, onScreeningStarted: () -> Unit = {})`:
  `fields = VideoPostFields(…).attach(playedInstrument, allowRemixes)`.
- `CaptureControllerImpl.post(…, noteTrack: NoteTrack? = null, playedInstrument: PostedInstrument? = null, allowRemixes: Boolean = true, onLeave: () -> Unit)`;
  it passes both to the uploader by name.
- `PostComposerSheet`: `val playedInstrument = stored?.playedInstrument ?: draft.playedInstrument`;
  `var instrumentSharing by remember { mutableStateOf(InstrumentSharingOptions()) }`; after
  `GrowthSlots.PostAsReplyToggle(…)` and before "Allow comments" (the iOS order: playable
  preset, post as reply, instrument, comments):
  `SharingSlots.ComposerInstrumentToggles(playedInstrument, instrumentSharing, enabled = !locked) { instrumentSharing = it }`;
  `controller.post(…, playedInstrument = instrumentSharing.sharedInstrument(playedInstrument), allowRemixes = instrumentSharing.allowRemixes, …)`.

In the five capture files (`CaptureControllerImpl.kt`, `RecordingDraft.kt`, `RecordingDrafts.kt`,
`UploadModels.kt`, `VideoUploader.kt`) every added line sits between
`// --- sharing (instrument) ---` and `// --- end sharing (instrument) ---`, or, where it is a
single argument of an existing call, carries a trailing `// sharing (instrument)` comment. Those
lines are sharing's to fix if a test shows a fault; the rest of each file stays frozen.

### 3.7 Seam F: sharing's slots, My instruments API, feed chip, file links

`AND/social/model/PostInstrument.kt` (Seams wrote it complete; owner sharing):

```kotlin
data class PostInstrumentSummary(
    val name: String, val kind: Kind, val remixesAllowed: Boolean = true, val aiGenerated: Boolean = false,
    val sourceVideoId: UUID? = null, val sourceUsername: String? = null, val remixCount: Int? = null,
) {
    enum class Kind(val raw: String) {
        OWN("own"), COPY("copy"), REMIX("remix");
        companion object { fun from(raw: String?): Kind }   // unknown or missing: COPY (iOS `?? .copy`)
    }
    fun credit(poster: String?): String?
    val remixLine: String?
    val remixCountLine: String?
    companion object {
        /** iOS `init(from:)` over a feed row: null unless `has_instrument` is true; no name: "Instrument"; a flag the row lacks: false. */
        fun fromColumns(hasInstrument: Boolean?, name: String?, kind: String?, remixesAllowed: Boolean?, aiGenerated: Boolean?,
                        sourceVideoId: UUID?, sourceUsername: String?, remixCount: Int?): PostInstrumentSummary?
    }
}
```

`Video` has the eight nullable columns of 1.4 (`hasInstrument`, `instrumentSpecName`,
`instrumentKind: String?`, `instrumentRemixesAllowed`, `instrumentAiGenerated`,
`instrumentSourceId`, `instrumentSourceUsername`, `instrumentRemixCount`) and
`val postInstrument: PostInstrumentSummary?`, which is `PostInstrumentSummary.fromColumns(…)`.
`Video`'s serializer (`VideoSerializer`) first runs `PostInstrumentColumns.sanitize`, so a
column of the wrong type drops only the instrument (a wrong `instrument_kind` reads as a copy),
as iOS `try? PostInstrumentSummary(from:)` does; the post itself still decodes.

`AND/ui/slots/SharingSlots.kt` (owner sharing):

```kotlin
object SharingSlots {
    /** Chip on a post; nothing when `video.postInstrument == null`. [onMedia]: white-on-video style (feed cell). */
    @Composable fun PostInstrumentChip(video: Video, onMedia: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {}
    /** The instrument sheet. [onStart] null hides the two play buttons. The host closes its own sheets in [onStart]. */
    @Composable fun PostInstrumentSheet(video: Video, onDismiss: () -> Unit, onStart: ((PerformanceStart) -> Unit)?) {}
    /** Composer switches; nothing when [played] is null. */
    @Composable fun ComposerInstrumentToggles(played: PostedInstrument?, options: InstrumentSharingOptions,
                                              enabled: Boolean, onChange: (InstrumentSharingOptions) -> Unit) {}
    /** Stage top bar: the playing custom instrument's name. */
    @Composable fun StageInstrumentChip(modifier: Modifier = Modifier) {}
    /** Root of `HandStrudelApp`: hosts My instruments, follows the account, runs sync. */
    @Composable fun RootHost() {}
    /** Whether Music home shows its "Instruments" shortcut. False until sharing opens the screen. */
    val showsMyInstrumentsShortcut: Boolean get() = false
    /** Opens My instruments (Music home shortcut; a file open passes the notice). No-op until sharing fills it. */
    fun openMyInstruments(notice: String? = null) {}
}
```

`showsMyInstrumentsShortcut` exists because the seams commit must not change the app: a
shortcut that opens nothing would. iOS always shows it; sharing makes it return true in the
same change that makes `openMyInstruments` open the screen.

`AND/social/instruments/MyInstrumentsApi.kt` (owner sharing; ai's panel calls it; the picker
reads the same list through `InstalledInstruments.mine`, which sharing's store republishes on
every change):

```kotlin
interface MyInstrumentsApi {
    val items: StateFlow<List<MyInstrument>>                // newest first
    val syncError: StateFlow<String?>
    /** iOS `items.contains { $0.document == made }`. */
    fun contains(document: InstrumentDocument): Boolean = items.value.any { it.document == document }
    /** Kind `created`. A failure's message is the text to show (the 500 limit). */
    fun addCreated(document: InstrumentDocument): Result<MyInstrument>
    /** iOS `update(_:document:)`: nothing happens for an unknown id, a saved item or an unchanged document. */
    fun update(id: UUID, document: InstrumentDocument)
    suspend fun sync()
    object Unavailable : MyInstrumentsApi { const val MESSAGE = "My instruments is unavailable in this build." }
    companion object {
        /** Sharing installs the real store from `SharingLaunch.start`. Default: [Unavailable]. */
        @Volatile var current: MyInstrumentsApi = Unavailable
    }
}

data class MyInstrument(val id: UUID, val document: InstrumentDocument, val kind: Kind,
                        val sourceVideoId: UUID? = null, val sourceUsername: String? = null,
                        val createdAt: Instant, val updatedAt: Instant) {
    enum class Kind(val raw: String) { SAVED("saved"), CREATED("created"), REMIXED("remixed"), IMPORTED("imported");
        companion object { fun from(raw: String?): Kind? } }
    val name: String; val isEditable: Boolean               // every kind but SAVED
    val origin: String                                      // the four texts of 1.4
}
```

`Unavailable` has an empty list and no sync error, `addCreated` fails with `MESSAGE`, `update`
and `sync` do nothing. `MESSAGE` is this build's own text (iOS has no such state: its store
always exists); no player sees it once sharing's store is installed. `update` returns nothing,
as on iOS: the caller shows "Saved to My instruments.", runs `sync()` and then shows
`syncError` if there is one (`iOS/Views/MakeInstrumentPanel.swift` `save`).

Edits the Seams agent made:

`AND/ui/social/feed/FeedCell.kt`: new last parameter `showInstrument: () -> Unit = {}`, passed
on to the private `PostControls`; there, after the sound row / instrument label block and before
the "Inspired by" text: `SharingSlots.PostInstrumentChip(video, onMedia = true, onClick = showInstrument)`.

`AND/ui/social/feed/FeedTab.kt`: state `var instrumentVideo by remember { mutableStateOf<Video?>(null) }`;
`showInstrument = { instrumentVideo = video }`; `instrumentVideo = null` in `closeSheets()`;
`instrumentVideo == null` joins the conditions of `allowsFeedPlayback`; host, after the sound
page's:
`instrumentVideo?.let { video -> key(video.id) { SharingSlots.PostInstrumentSheet(video, onDismiss = { instrumentVideo = null }, onStart = ::startPerformance) } }`
(`startPerformance` closes the feed's sheets first, as it does for the sound page).

`AND/ui/social/feed/CreatorVideoSheet.kt` (`PerformanceDetail`): state `showInstrument`; after
the preset card / instrument label and before the caption:
`SharingSlots.PostInstrumentChip(video, onMedia = false) { showInstrument = true }`;
`!showInstrument` joins `isCurrent`; the existing `start` wrapper (it closes the sound page and
the nested post, pauses the clip and hands the start up) also sets `showInstrument = false`;
host `if (showInstrument) SharingSlots.PostInstrumentSheet(video, onDismiss = { showInstrument = false }, onStart = start)`.
`start` is null when the detail was opened without an `onStart` handoff, and the sheet then
hides its two play buttons (0.2).

`AND/ui/studio/home/MusicHome.kt`: after each "Loops" shortcut (both layouts):
`if (SharingSlots.showsMyInstrumentsShortcut) LibraryShortcut("Instruments", StudioIcons.CircleCircle, "my-instruments-button", …) { SharingSlots.openMyInstruments() }`.
`StudioIcons.CircleCircle` is the app's drawing of the SF Symbol `circle.circle`, which iOS uses
for this shortcut and for instruments on posts.

`AND/app/LinkHooks.kt`:
```kotlin
/** Sharing installs it. Returns true when [url] was an instrument file (content:// or file://) and was handled. */
@Volatile var instrumentFile: (url: String) -> Boolean = { false }
```
`DefaultAppNavigator.openLink` asks `LinkHooks.instrumentFile(url)` **first**, then the invite
hook, then performance links (iOS order).

### 3.8 Seam G: root and feed (remote)

`AND/ui/slots/RemoteSlots.kt` (owner remote):

```kotlin
object RemoteSlots {
    /** Root overlay: refresh on first composition and on every return to the foreground; the banner; the blocker. */
    @Composable fun UpdateGate(showsBanner: Boolean) {}
}
```

Edits the Seams agent made in `AND/ui/HandStrudelApp.kt`:
- `val remote by RemoteKeys.values.collectAsState()`; `val feedAvailable = socialConfigured && remote.feedEnabled`
- every use of `socialConfigured` that decides whether the **feed** is composed or covers the
  screen is now `feedAvailable` (the feed box, `forceDark`, the
  `destination != Destination.Feed || !feedAvailable` test); the Account tab keeps `socialConfigured`
- `Destination.Feed -> SocialUnavailable(Destination.Feed, detail = if (socialConfigured) FEED_PAUSED else null)`,
  with `internal const val FEED_PAUSED = "The feed is taking a short break. Your music, drafts and account still work."`
  at the bottom of the file
- after `GrowthSlots.RootHost()`: `SharingSlots.RootHost()`
- last child of the root `Box`, after `NoticeHost`: `RemoteSlots.UpdateGate(showsBanner = !running)`

`AND/ui/common/SocialUnavailable.kt`: `SocialUnavailable(destination, modifier = Modifier, detail: String? = null)`;
`detail` replaces "This section is unavailable in this build." (iOS `socialUnavailable(_:icon:detail:)`).

`AND/social/data/FeedService.kt`: `const val PAGE_SIZE = 10` became
`val PAGE_SIZE: Int get() = RemoteKeys.launchFeedPageSize`. Nothing used it as a compile-time
constant.

### 3.9 Launch hooks

Four new objects in `AND/app/launch/`, each with `fun start(app: Context, services: AppServices)`,
called at the end of `AppServices.create` after the five existing hooks, in this order:
`InstrumentsLaunch` (format), `RemoteLaunch` (remote), `SharingLaunch` (sharing), `AiLaunch`
(ai). The rules of 1.0.2 hold: cheap, never throws, the navigator does not exist yet. At the
seams commit three of them are `= Unit`; `InstrumentsLaunch.start` already calls
`InstrumentLibrary.install(app)`, which is itself a stub until format fills it (3.2).

- `InstrumentsLaunch.start`: `InstrumentLibrary.install(app)`. It runs first, so the bundled
  instruments are installed before the catalogue and My instruments publish theirs.
- `RemoteLaunch.start`: builds the config and catalogue stores (reads both caches), calls
  `RemoteKeys.setLaunchFeedPageSize`, `RemoteKeys.publish`, `InstalledInstruments.setCatalog`.
  No network here; the first fetch is triggered by `RemoteSlots.UpdateGate`.
- `SharingLaunch.start`: builds `MyInstrumentsStore`, sets `MyInstrumentsApi.current`, installs
  `LinkHooks.instrumentFile` (here, not in `RootHost`, so a file that launches the app is
  handled before the first screen), publishes `InstalledInstruments.setMine`.
- `AiLaunch.start`: nothing required; available for the client holder.

### 3.10 Deep links and file opens

No new `handstrudel://` or `https://handstrudel.com` route is added by 1.0.3 on iOS (the web
`/play?v=` page of #115 is out of scope). The only new entry is the instrument file.

Manifest, inside the `MainActivity` element, added by Seams (a comment above the first filter
names the owner and says what each filter is for):

```xml
<!-- sharing (instrument files) -->
<intent-filter>
    <action android:name="android.intent.action.VIEW" />
    <category android:name="android.intent.category.DEFAULT" />
    <category android:name="android.intent.category.BROWSABLE" />
    <data android:scheme="content" />
    <data android:scheme="file" />
    <data android:mimeType="application/vnd.handstrudel.instrument+json" />
</intent-filter>
<intent-filter>
    <action android:name="android.intent.action.VIEW" />
    <category android:name="android.intent.category.DEFAULT" />
    <category android:name="android.intent.category.BROWSABLE" />
    <data android:scheme="content" />
    <data android:scheme="file" />
    <data android:host="*" />
    <data android:mimeType="*/*" />
    <!-- One pattern per number of dots in the path: `.*` stops at the first dot it must match. -->
    <data android:pathPattern=".*\\.handstrudel-instrument" />
    <data android:pathPattern=".*\\..*\\.handstrudel-instrument" />
    <data android:pathPattern=".*\\..*\\..*\\.handstrudel-instrument" />
</intent-filter>
<!-- end sharing -->
```

The first filter matches senders that label the type (this app's own export does). The second
matches by file name, for senders that label the file as generic data. A content URI whose path
does not carry the file name (some download providers) matches neither: such a file is opened
with "Import" in My instruments, which always works. A path with more than three dots before
the extension is not matched either.

`MainActivity` already passes `intent.dataString` of any `ACTION_VIEW` to
`navigator.openLink(url)`; with the `LinkHooks.instrumentFile` hook first, no activity change is
needed. Sharing's hook reads the bytes at once through `contentResolver.openInputStream`
(application context; the URI grant is valid while the launching activity lives), then imports.

`android/app/src/main/res/xml/file_paths.xml`: added
`<cache-path name="instrument_exports" path="instrument-export/" />`.

### 3.11 Gradle and manifest needs per workstream

No workstream needs a new library. Everything used is already a dependency:
kotlinx-serialization-json 1.7.3, coroutines 1.9.0 (+ test), OkHttp 4.12.0, Compose BOM
2024.10.00 (Material 3 with `PullToRefreshBox`), `material-icons-extended`
(`Icons.Filled.AutoAwesome` for sparkles), `activity-compose`
(`ActivityResultContracts.OpenDocument`), `androidx.core` `FileProvider`, JUnit 4 and `org.json`
for tests. SHA-256 is `java.security.MessageDigest`. The instrument icon is the app's own
`StudioIcons.CircleCircle` (`AND/ui/theme/StudioIcons.kt`).

The only Gradle change (added by Seams in `android/app/build.gradle.kts`, owned by format):

```kotlin
// --- instruments (assets) ---
// Owner: format. The starter instruments are the files of shared/instruments/library, copied at
// build time. Nothing is duplicated in git.
val instrumentLibrary = rootProject.file("../shared/instruments/library")
val instrumentAssetsOut = layout.buildDirectory.dir("generated/assets/instruments")
val generateInstrumentAssets by tasks.registering(Copy::class) {
    description = "Copies the shared instrument library into Android assets."
    from(instrumentLibrary) { include("*.json") }
    into(instrumentAssetsOut.map { it.dir("instruments/library") })
}
android.sourceSets.getByName("main").assets.srcDir(instrumentAssetsOut)
tasks.named("preBuild") { dependsOn(generateInstrumentAssets) }
// --- end instruments (assets) ---
```

plus `versionCode = 4`, `versionName = "1.0.3"`. Checked at the seams commit: the debug APK
holds the 15 files under `assets/instruments/library/`.

| Workstream | Gradle | Manifest |
| --- | --- | --- |
| format | the assets block above; `core/` rebuild (changing `core/` changes the cargo target hash, so the first build after it is a full native build) | none |
| surfaces | none | none |
| remote | none | none (`INTERNET` exists) |
| sharing | none | the two intent filters; `file_paths.xml` line (both in place) |
| ai | none | none |

### 3.12 What the Seams agent created

Done on `android/1.0.3`: seven commits (spec; format and engine; remote keys; posting plumbing;
navigator; slots, launch hooks and manifest; tests), then one that ports iOS's
waiting-instrument rule (3.4) and one that rewrites this section. Checked on the last code
commit: `:app:assembleDebug`, `:app:testDebugUnitTest` (1158 tests: the 1089 of 1.0.2
unchanged plus 69 new; 1 skipped as before; no failures),
`:app:assembleDebugAndroidTest`, `:app:assembleRelease -Phandstrudel.allowIncompleteRelease=true`,
and the release guard (`--dry-run :app:bundleRelease` fails as designed without the keys).

New files (signatures in the sections named):

1. `AND/instruments/InstrumentSpec.kt`, `InstrumentLayout.kt`, `InstrumentJsonReader.kt`,
   `InstrumentDocument.kt`, `InstrumentSurfaceGeometry.kt`, `InstrumentLibrary.kt`,
   `InstalledInstruments.kt`, `PlayInstrumentRequest.kt` (3.2).
2. `AND/instruments/surface/InstrumentMusic.kt`, `InstrumentSurfacePlayer.kt` (3.4, stubs).
3. `AND/engine/instruments/EngineInstruments.kt` (3.4, state logic real),
   `EngineInstrumentSink.kt`, `AND/engine/modes/InstrumentSurfaceModeController.kt` (stubs).
4. `AND/remote/RemoteKeys.kt` (3.3, complete).
5. `AND/ui/nav/InstrumentFlow.kt` (3.4, complete).
6. `AND/ui/slots/InstrumentSlots.kt`, `AiSlots.kt`, `SharingSlots.kt`, `RemoteSlots.kt`
   (3.5, 3.7, 3.8; empty bodies).
7. `AND/social/model/PostInstrument.kt`, `AND/social/instruments/MyInstrumentsApi.kt` (3.7),
   `AND/capture/upload/InstrumentSharingOptions.kt` (3.6); all complete.
8. `AND/app/launch/InstrumentsLaunch.kt`, `RemoteLaunch.kt`, `SharingLaunch.kt`, `AiLaunch.kt` (3.9).
9. `AT/support/SharedFiles.kt`:
   ```kotlin
   object SharedFiles {
       /** The repo root: the first directory above `user.dir` that contains `shared/instruments`. */
       val repoRoot: File
       fun file(relative: String): File            // e.g. "shared/remote-config/keys.json"
       fun instrumentFixtures(): List<File>        // shared/instruments/fixtures/*.json, sorted
       fun instrumentLibrary(): List<File>         // shared/instruments/library/*.json, sorted
   }
   ```
   Fixtures are always read from the repo through this; no test keeps its own copy.
10. Tests for the logic the seams introduced (69, each file handed to the owner named):

    | File | Tests | Owner | Covers |
    | --- | --- | --- | --- |
    | `AT/instruments/SeamsSmokeTest.kt` | 9 | format | `valid-scale-wheel.json`, `clamps-geometry.json`, `v2-valid-grid.json` load as their `expect` says; loader rejections; document round trip with an unknown field; numbers by value; error texts; lenient decode; library fallbacks; `installFrom` over the 15 library files |
    | `AT/instruments/InstalledInstrumentsTest.kt` | 5 | format | defaults, `setCatalog`, `setMine`, the merge rule, the library change |
    | `AT/engine/EngineInstrumentsTest.kt` | 10 | format | play a built-in, a custom wheel and a surface; mode switches clear; `forPosting`; `routeWheelSound` (fake `Host`) |
    | `AT/remote/RemoteKeysTest.kt` | 5 | remote | defaults against `shared/remote-config/keys.json`; `publish`; the launch page size |
    | `AT/ui/nav/InstrumentFlowTest.kt` | 17 | sharing | running, starting and closed sessions; locked and unavailable sounds; a request that outlives a start that fails (0.3); `PerformanceStart.Instrument`; sheet dismissal; the file hook order |
    | `AT/capture/InstrumentPostPlumbingTest.kt` | 9 | sharing | the draft's instrument, lenient decode, the four `instrument_*` fields, `attach`, the option texts |
    | `AT/social/instruments/PostInstrumentSummaryTest.kt` | 9 | sharing | feed row columns, kinds, credit and remix lines |
    | `AT/social/instruments/MyInstrumentsApiTest.kt` | 5 | sharing | `MyInstrument` texts, `Kind.from`, `contains`, `Unavailable` |

Edits to existing files: `StudioEngine.kt`, `HandStrudelEngine.kt` (3.4); `AppNavigator.kt`,
`DefaultAppNavigator.kt`, `PerformanceStart.kt`, `LinkHooks.kt` (3.4, 3.7);
`Stage.kt`, `PlayTab.kt` (3.5); `RecordingDraft.kt`, `RecordingDrafts.kt`,
`CaptureControllerImpl.kt`, `UploadModels.kt`, `VideoUploader.kt`, `PostComposerSheet.kt` (3.6);
`Video.kt`, `FeedCell.kt`, `FeedTab.kt`, `CreatorVideoSheet.kt`, `MusicHome.kt` (3.7);
`HandStrudelApp.kt`, `SocialUnavailable.kt`, `FeedService.kt` (3.8); `AppServices.kt` (3.9);
`AndroidManifest.xml`, `file_paths.xml` (3.10); `android/app/build.gradle.kts` (3.11);
`AT/ui/nav/NavigatorTestSupport.kt` (3.4). No other test or fake needed a change: every
interface addition has a default.

Not verified (no device or emulator here): anything drawn through the slots, the Stage and Play
tab edits on screen, the feed and post detail edits on screen, the intent filters and file
opens, and anything that needs the real engine. The instrument assets are in the APK but are
not read yet (`InstrumentLibrary.install` is a stub).

### 3.13 Design changes made while creating the seams

Where the first draft of this section did not compile, did not fit the Android code or did not
match the Swift, the design was changed. The sections above describe the result; this is the
list of what moved and why.

| Seam | First draft | As built | Why |
| --- | --- | --- | --- |
| A (loader, 1.1) | A file without a string `format` is `malformed`; a `format_version` that is not an integer is `unsupported_version` | Wrong **type** in the header is `malformed`; a **missing** `format` is `unsupported_format`; a missing or out-of-range `format_version` is `unsupported_version` | iOS decodes an optional header first (`InstrumentSpec.load`): absent fields pass that step and fail the next guard |
| A | (none) | `InstrumentJsonReader.kt`, one reader shared by `InstrumentSpec.kt` and `InstrumentLayout.kt` | The rules of Swift's `JSONDecoder` (absent and null, whole numbers as integers, unknown keys) have to be the same in both files |
| A | Document equality is `JsonObject` equality | Numbers compare **by value** (`1` equals `1.0`) | iOS's `InstrumentJSON` reads a whole number as an integer whether the file says `1` or `1.0`; kotlinx compares the text of numbers |
| A | `setting(path: String, value)` | `setting(path: List<String>, value)` plus the dotted overload; `edited(change)` | iOS has `setting(_ path: [String], to:)` and `edited(_:)`; `remixCopy` is built on `edited` |
| A | `importBytes` only limits the size | Bytes that are not JSON are `malformed`, with the loader's text | iOS shows a system decoding error there; Android has no equivalent text (0.2) |
| A | `chordToneLanes(key, scale, chordDegree)` | Takes the `lanes` it indexes as a fourth argument | The iOS signature (`chordToneLanes(key:scale:chordDegree:lanes:)`): the indexes refer to the caller's list |
| A | `InstrumentLibrary.install` reads the assets | `install(context)` is a stub; `installFrom(sources)` is real and tested with the 15 library files | `install` needs an Android `Context`; the load, the drop and the sort are plain logic and are pinned now |
| A | (none) | `InstrumentLibrary.resetForTests()`, `InstalledInstruments.libraryChanged()` and `merge(...)`, all `internal` | Process-wide state needs a way back for tests; `all` must follow the library; the merge rule is iOS `InstrumentCatalog.merge` and is tested on its own |
| A, E | "decoded leniently" (no mechanism) | `LenientPostedInstrumentSerializer` in `InstrumentDocument.kt`, named on the draft's field | kotlinx fails the whole object when one field fails; the draft must survive |
| B | (none) | `RemoteKeys.resetForTests()` | Other tests read `FeedService.PAGE_SIZE` in the same process |
| C | `EngineInstruments(engine: HandStrudelEngine)`, tested "with the engine fakes" | `EngineInstruments(host: Host)`, a small interface (eight members) the engine implements inline | The engine needs a `Context` and the native core and cannot be built in a JVM test; the test fakes of `StudioEngine` are proxies with no state |
| C | `onModeSwitched()` right after `_mode.value = mode` | `clearForModeSwitch()` after `silenceAll()` and `clearTouches()` and before the mode changes | The order of iOS `switchMode`; observers of `mode` must not see the old instrument with the new mode |
| C | `tick()` also lets the surface controller through while Strudel is not ready | `tick()` unchanged | iOS has the same guard (`strudelBridge.isReady \|\| mode is SoundFontModeController`); do not improve on iOS |
| C | (not said) | `stop()` does not clear the custom instrument | iOS does not; the next mode switch clears it |
| C | A waiting instrument is one more `pendingOnRunning` action, set through a new `startSession(onRunning)`; "the existing pending-action rules apply unchanged", so it is dropped when the session does not start | `InstrumentFlow` holds its own waiting request; the navigator calls `onSessionRunning()` and `dropPending()`; there is no `startSession(onRunning)` | iOS keeps `pendingInstrument` beside `pendingLearn` and `pendingReply` and does not clear it when a start fails (0.3). The rule is to port iOS as it is, so the request waits for the next session on Android too |
| C | (none) | `FakeSessionEngine` records `playInstrument(document, sourceVideoId)` and `routeWheelSound` | `InstrumentFlowTest` needs the arguments; the file stays frozen |
| C | `InstrumentSurfacePlayer` is a stub (no behaviour said) | `load` keeps the instrument and clears state; `releaseAll` clears; `context` starts as C major | `EngineInstruments` and its test need `load(null)` to mean something before surfaces lands |
| C | (not said whether surfaces edits the engine) | Checked: surfaces edits no engine file; every member its sink and controller need is already `internal` or public | One owner for `HandStrudelEngine.kt` (format) |
| D (Stage) | `if (surface != null) Surface(...) else when (mode) { … }` | The `when` is untouched; the surface slot is composed right after it | A surface instrument always runs in Melodic mode, which has no overlay; iOS composes it the same way, and the frozen file changes less |
| D (Stage) | `trailing: @Composable () -> Unit` | `trailing: @Composable RowScope.() -> Unit = {}`; each slot takes a `modifier` and applies the end padding to what it draws | The top bar is a `Row`; an empty slot must leave no gap |
| E | Label texts written in the slot | `InstrumentSharingOptions.shareLabel`, `ALLOW_REMIXES_LABEL` and the three caption constants | One tested place for the composer's instrument texts |
| F | `Kind { OWN, COPY, REMIX }`, summary built inside `Video` | `Kind(raw)` with `Kind.from`, and `PostInstrumentSummary.fromColumns(...)`, which `Video.postInstrument` calls | The decoding rules of iOS `init(from:)` (unknown kind is a copy, missing name is "Instrument") are testable without a feed row and stay in sharing's file |
| F | `MyInstrumentsApi.update(...)`: `Result<MyInstrument>`; `contains` abstract | `update` returns nothing; `contains` has a default body | iOS `update(_:document:)` returns nothing and cannot fail; fewer members for fakes |
| F | `Unavailable` fails with the sync error text | Its own text, `Unavailable.MESSAGE` | The sync text says the instruments are safe on the device, which is untrue when nothing was kept |
| F | Music home always shows "Instruments", icon `Icons.Outlined.Adjust` | Shown when `SharingSlots.showsMyInstrumentsShortcut`; icon `StudioIcons.CircleCircle` | The seams commit must not change the app; iOS uses `circle.circle`, which the app already draws |
| F | Post detail wraps `onStart` in a new lambda that closes the sheet | `onStart = start`; the existing `start` wrapper also sets `showInstrument = false` | One place closes everything that is open above the post before a start is handed up |
| F | Feed host without a key | `key(video.id) { … }` around the sheet | The same pattern as the sound page next to it: state does not leak from one post's sheet to the next |
| F | `FeedCell` calls the slot | The parameter is passed through the private `PostControls`, where the label block is | That is where the chip belongs in the layout |
| G | The break text inline | `FEED_PAUSED` constant | Remote's tests and the device checklist quote it |
| 3.10 | Two filters | The same two, with a comment on what neither matches | A content URI without the file name in its path cannot be matched by a manifest filter |
| 3.12 | One commit, one smoke test | Small commits, 69 tests in eight files | Work survives a reclaimed machine; every rule the seams introduced is pinned before five branches build on it |

### 3.14 Final ownership table

One owner per file. 3.1 lists the same ownership by file; this table lists it by workstream and
is the one to check before editing. "From seams" means the file exists and its owner continues
it. A workstream that needs a change in a file it does not own leaves `// TODO(<owner>): …` in
its own file and reports it.

| Owner (branch) | New files and packages it creates | Files from seams it fills or continues | Existing 1.0.2 files it may edit | Tests |
| --- | --- | --- | --- | --- |
| format (`android/1.0.3-format`) | anything else under `AND/instruments/` outside `surface/` | `AND/instruments/InstrumentSpec.kt`, `InstrumentLayout.kt`, `InstrumentJsonReader.kt`, `InstrumentDocument.kt`, `InstrumentSurfaceGeometry.kt`, `InstrumentLibrary.kt`, `InstalledInstruments.kt`, `PlayInstrumentRequest.kt`; `AND/engine/instruments/EngineInstruments.kt`; `AND/ui/nav/InstrumentFlow.kt`; `AND/app/launch/InstrumentsLaunch.kt`; the `// --- instruments (assets) ---` block of `android/app/build.gradle.kts` | `AND/engine/HandStrudelEngine.kt`; `AND/engine/modes/ChordMelodyModeController.kt`, `SoundFontModeController.kt`; `AND/engine/WheelTouch.kt`; `AND/models/**`; `core/**`, `android/core/**`; `AND/ui/studio/overlays/ScaleWheelOverlay.kt`, `RadialWheelOverlay.kt`; `AND/ui/studio/common/WheelGeometry.kt`; `AND/ui/studio/onboarding/OnboardingOverlay.kt` | `AT/instruments/**` outside `surface/` (from seams: `SeamsSmokeTest.kt`, `InstalledInstrumentsTest.kt`); `AT/engine/EngineInstrumentsTest.kt` (from seams); `AT/engine/WheelRulesTouchTest.kt`; cargo tests in `core/` |
| surfaces (`android/1.0.3-surfaces`) | `AND/ui/studio/instruments/**`; anything else under `AND/instruments/surface/` | `AND/instruments/surface/InstrumentMusic.kt`, `InstrumentSurfacePlayer.kt`; `AND/engine/instruments/EngineInstrumentSink.kt`; `AND/engine/modes/InstrumentSurfaceModeController.kt`; `AND/ui/slots/InstrumentSlots.kt` | none | `AT/instruments/surface/**`, `AT/ui/studio/instruments/**` |
| remote (`android/1.0.3-remote`) | `AND/remote/**`, `AND/ui/remote/**` | `AND/remote/RemoteKeys.kt`; `AND/ui/slots/RemoteSlots.kt`; `AND/app/launch/RemoteLaunch.kt` | `AND/ui/store/StoreScreen.kt`, `StoreScreenLogic.kt` (Pro card only); `supabase/**`, `shared/**`, `scripts/**` only if unavoidable (2.3) | `AT/remote/**` (from seams: `RemoteKeysTest.kt`) |
| sharing (`android/1.0.3-sharing`) | `AND/social/instruments/**`, `AND/ui/social/instruments/**` | `AND/social/instruments/MyInstrumentsApi.kt`; `AND/social/model/PostInstrument.kt`; `AND/capture/upload/InstrumentSharingOptions.kt`; `AND/ui/slots/SharingSlots.kt`; `AND/app/launch/SharingLaunch.kt` | only the lines marked `sharing (instrument)` in `AND/capture/CaptureControllerImpl.kt`, `capture/drafts/RecordingDraft.kt`, `RecordingDrafts.kt`, `capture/upload/UploadModels.kt`, `VideoUploader.kt` | `AT/social/instruments/**` (from seams: `PostInstrumentSummaryTest.kt`, `MyInstrumentsApiTest.kt`); `AT/capture/InstrumentPostPlumbingTest.kt` and `AT/ui/nav/InstrumentFlowTest.kt` (both from seams) |
| ai (`android/1.0.3-ai`) | `AND/ai/**`, `AND/ui/studio/ai/**` | `AND/ui/slots/AiSlots.kt`; `AND/app/launch/AiLaunch.kt` | none | `AT/ai/**` |
| integrator | none | `docs/android-1.0.3-parity.md` | merges only | the full suite after the merge (5.2) |

Frozen after the seams commits (nobody edits them; the slot, hook or delegate each one calls is
where the work goes):

| Frozen file | What it calls | Whose code that is |
| --- | --- | --- |
| `AND/app/AppServices.kt` | `InstrumentsLaunch`, `RemoteLaunch`, `SharingLaunch`, `AiLaunch` | format, remote, sharing, ai |
| `AND/ui/HandStrudelApp.kt` | `RemoteKeys.values`, `RemoteSlots.UpdateGate`, `SharingSlots.RootHost` | remote, sharing |
| `AND/ui/common/SocialUnavailable.kt` | (the `detail` text) | none |
| `AND/ui/nav/AppNavigator.kt`, `DefaultAppNavigator.kt`, `AND/ui/social/feed/PerformanceStart.kt` | `InstrumentFlow`, `LinkHooks.instrumentFile` | format, sharing |
| `AND/app/LinkHooks.kt` | the `instrumentFile` hook, installed from `SharingLaunch` | sharing |
| `AND/engine/StudioEngine.kt` | interface defaults; the real members are in `HandStrudelEngine.kt` | format |
| `AND/ui/studio/stage/Stage.kt` | `InstrumentSlots.Surface`, `SharingSlots.StageInstrumentChip`, `AiSlots.canMakeInstrument`, `MakeInstrumentButton`, `MakeInstrumentPanel` | surfaces, sharing, ai |
| `AND/ui/studio/sheet/PlayTab.kt` | `InstrumentSlots.SurfaceSection`, `WheelFilePicker`, `AiSlots.ForceToggle` | surfaces, ai |
| `AND/ui/studio/sheet/ControlSheet.kt`, `ControlSheetLogic.kt` | nothing new | none |
| `AND/ui/studio/home/MusicHome.kt` | `SharingSlots.showsMyInstrumentsShortcut`, `openMyInstruments` | sharing |
| `AND/ui/capture/PostComposerSheet.kt` | `SharingSlots.ComposerInstrumentToggles`, `InstrumentSharingOptions` | sharing |
| `AND/ui/capture/StageOverlays.kt`, `StageBottomControls.kt`, `DraftEditor.kt` | nothing new | none |
| `AND/capture/CaptureControllerImpl.kt`, `capture/drafts/RecordingDraft.kt`, `RecordingDrafts.kt`, `capture/upload/UploadModels.kt`, `VideoUploader.kt` | `engine.instrumentForPosting`, `PostedInstrument`, `VideoPostFields.attach` | frozen except sharing's marked lines |
| `AND/social/model/Video.kt` | `PostInstrumentSummary.fromColumns` | sharing |
| `AND/social/data/FeedService.kt` | `RemoteKeys.launchFeedPageSize` | remote |
| `AND/ui/social/feed/FeedCell.kt`, `FeedTab.kt`, `CreatorVideoSheet.kt` | `SharingSlots.PostInstrumentChip`, `PostInstrumentSheet` | sharing |
| `android/app/src/main/AndroidManifest.xml`, `res/xml/file_paths.xml` | the instrument file filters and export path | none (in place) |
| `android/app/build.gradle.kts` outside format's block | version 1.0.3 (4) | none |
| `AND/app/HandStrudelApplication.kt`, `AND/ui/MainActivity.kt`, `AND/store/**`, `AND/social/SupabaseProvider.kt`, `AND/social/data/SupabaseRest.kt`, `AND/social/AuthSession.kt`, `AND/app/AppAnalytics.kt`, `AND/app/Funnel.kt` | not touched by 1.0.3 | none |
| `AT/support/SharedFiles.kt`, `AT/ui/nav/NavigatorTestSupport.kt` | test support | none |

Shared state, one writer each:

| State | Writer | Readers |
| --- | --- | --- |
| `InstrumentLibrary` (`install`, `installFrom`) | format | everyone, through `InstalledInstruments.bundled` / `all` |
| `InstalledInstruments.setCatalog` | remote | the picker (surfaces); `EngineInstruments.forPosting` (format), which never posts an instrument that ships with the app or the catalogue |
| `InstalledInstruments.setMine` | sharing | the picker (surfaces) |
| `RemoteKeys.publish`, `setLaunchFeedPageSize` | remote | the root, the feed, the store card, surfaces, sharing, ai |
| `MyInstrumentsApi.current` | sharing | ai (the panel) |
| `LinkHooks.instrumentFile` | sharing | the navigator |
| The engine's custom instrument (`EngineInstruments`) | format; changed only through `engine.playInstrument` and mode switches | Stage, Play tab, capture (`instrumentForPosting`), every slot |
| Playing an instrument from outside a session | `navigator.playInstrument(request)` or `PerformanceStart.Instrument` (sharing's screens) | `InstrumentFlow` (format) |
| Playing one inside a running session | `engine.playInstrument(document, sourceVideoId)` (ai's panel, surfaces' picker) | the engine |

Strings are Kotlin literals in each owner's files; there is no shared strings file. Two
workstreams never add to the same file: where 1.0.3 needed that (the stage, the Play tab, the
root, launch, the engine, the navigator, the picker's sources), the seams commits split it into
one slot object, hook, delegate or flow per owner, as the tables show.

---

## 4. Owner-only steps

Things no agent can do or may do. None of them blocks writing or testing the code.

**Backend (shared with iOS 1.0.3; Android adds no migration and no function).** Must be live
on production before the Android build reaches players, in this order
(`docs/ios-release-checks.md`, "1.0.3 candidate"):
1. Migrations `20261122000000_remote_config`, `20261123010000_ai_instruments`,
   `20261123020000_post_instruments`.
2. Deploy the Edge Function `generate-instrument`; redeploy `publish-upload`.

If iOS 1.0.3 is already live these are done. An Android 1.0.3 build against a backend without
them still runs: remote config fetches fail (defaults stay), feed rows have no instrument
columns (no chips), uploads ignore the instrument fields, My instruments stays on the device.

**Secrets and switches for AI instruments** (Supabase Edge Function secrets):
`ANTHROPIC_API_KEY` (required for the function to answer), `ANTHROPIC_INSTRUMENT_MODEL`
(optional), `REVENUECAT_SECRET_KEY` (so Pro and Plus buyers, Android ones included, get their
limits; without it everyone gets the free limit). The Android purchases must live in the same
RevenueCat project with the entitlements `pro` and `plus_features`. Before turning the feature
on: run the real-model evals in `docs/ai-instruments.md` and play a few results on an Android
device.

**Remote config rows for Android.** None are needed to ship; with no rows the app behaves like
1.0.2 plus instruments on posts. Rows are written with
`node scripts/remote-config.mjs set <key> <json-value> --platform android [--min 1.0.3] [--rollout N] --prod`
and checked with `node scripts/remote-config.mjs preview --version 1.0.3 --platform android`.

| Key | Advice for Android |
| --- | --- |
| `update.minimum_version`, `update.recommended_version` | Always `--platform android`, and only after that version is live on Google Play. A row with platform `all` also prompts or blocks iOS. Android 1.0.2 and older never read remote config, so they cannot be prompted. |
| `update.message` | Optional text for the banner and blocker. |
| `update.app_store_url` | No effect on Android (the buttons open the Play listing of the installed package). |
| `instruments.surfaces_enabled` | `true --platform android` only after every starter surface was played with hands and touch on a device. |
| `ai_instruments.enabled` | `true --platform android` only after the evals, the secrets and the Play data-safety update. |
| `ai_instruments.daily_limit_free` / `_pro` / `_plus` | Use platform `all`. The SQL reads only `all` and `ios` rows; an `android` row is ignored (0.3). |
| `feed.enabled`, `feed.page_size`, `store.pro_title`, `store.pro_features`, `store.pro_note`, `instruments.remote_enabled` | Optional. |

Catalogue instruments: `node scripts/remote-config.mjs publish-instrument <file.json> [--platform android|all] --min 1.0.3 --prod`.

**Google Play.**
- Build and upload the signed release (`versionCode 4`, `versionName 1.0.3`) with the release
  keystore, RevenueCat key, Google sign-in client and `google-services.json`, none of which
  exist in the agents' environment.
- Release notes.
- Data safety form before `ai_instruments.enabled` goes on: typed prompts are sent to a third
  party (Anthropic) to make the instrument and are stored with the account; instruments a
  player saves are stored with the account. Confirm Play's AI-generated-content requirements
  are met by the existing report and block flows on posts.
- Store listing text or screenshots, if instruments are advertised.
- Check that the Play listing's package is `com.handstrudel.app` (the update buttons open the
  installed package's listing).

**Repository.** Agents do not open pull requests or merge to `main`. The owner reviews
`android/1.0.3`, opens the PR and merges. The owner also decides on the reported differences:
play buttons hidden where a post sheet has no start handoff, lenient draft decoding, typed
instrument columns on feed rows, the import error text (all in 0.2), and the iOS oddities in
0.3.

**Device testing.** Section 5.3; nothing in this round has run on a phone.

---

## 5. Verification plan

### 5.1 Commands (this machine: 4 cores, 15 GB shared; no emulator)

Run from the root of your worktree. Shell state does not persist between calls, so start every
build or test call with the environment lines.

```bash
export ANDROID_HOME=/opt/android-sdk ANDROID_SDK_ROOT=/opt/android-sdk
export ANDROID_NDK_HOME=/opt/android-sdk/ndk/27.0.12077973
export PATH="$HOME/.cargo/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
export CARGO_TARGET_DIR=/opt/handstrudel-cargo-target/$(find core/Cargo.toml core/handstrudel-core/Cargo.toml core/handstrudel-core/src -type f | LC_ALL=C sort | xargs cat | sha1sum | cut -c1-12)

# once per worktree (ignored by git; never commit it)
printf 'sdk.dir=%s\n' "$ANDROID_HOME" > android/local.properties

# debug build
(cd android && flock /tmp/handstrudel-android-build.lock ./gradlew :app:assembleDebug --no-daemon --max-workers=2 "-Dorg.gradle.jvmargs=-Xmx2g -XX:MaxMetaspaceSize=768m" -Pkotlin.daemon.jvmargs=-Xmx2g)

# all JVM unit tests
(cd android && flock /tmp/handstrudel-android-build.lock ./gradlew :app:testDebugUnitTest --no-daemon --max-workers=2 "-Dorg.gradle.jvmargs=-Xmx2g -XX:MaxMetaspaceSize=768m" -Pkotlin.daemon.jvmargs=-Xmx2g)

# one class
(cd android && flock /tmp/handstrudel-android-build.lock ./gradlew :app:testDebugUnitTest --tests 'com.handstrudel.instruments.InstrumentFixturesTest' --no-daemon --max-workers=2 "-Dorg.gradle.jvmargs=-Xmx2g -XX:MaxMetaspaceSize=768m" -Pkotlin.daemon.jvmargs=-Xmx2g)

# Rust core tests (format only)
(cd core && cargo test)
```

Do not change the flags, do not start a Gradle daemon, do not run two builds at once (the
`flock` serialises them across agents).

### 5.2 What the unit tests prove

| Area | Tests | Shared files read from the repo |
| --- | --- | --- |
| Instrument loader, both formats | `InstrumentFixturesTest`, `InstrumentSpecTest`, `InstrumentLayoutValidationTest`, `SchemaVocabularyTest` | `shared/instruments/fixtures/*.json` (33), `shared/instruments/schema.json` |
| Starter library | `InstrumentLibraryTest` | `shared/instruments/library/*.json` (15) |
| Geometry and hit-testing | `InstrumentSurfaceGeometryTest` | library files |
| Document, export, import, remix copy | `InstrumentDocumentTest` | fixtures |
| Engine state for instruments, wheel rules, touch | `EngineInstrumentsTest`, `WheelRulesTouchTest`, the unchanged 1.0.2 wheel tests | library files |
| Hand-tracked wheel radii | `cargo test` in `core/` | none |
| Surface music, player, hand play, picker | `InstrumentMusicTest`, `InstrumentSurfacePlayerTest`, `SurfaceHandPlayTest`, `InstrumentFilePickerTest`, `InstrumentPaletteTest` | library files |
| Remote resolver | `AppVersionTest`, `RemoteRolloutTest`, `RemoteConfigResolveTest`, `RemoteConfigKeysTest` | `shared/remote-config/fixtures/versions.json`, `buckets.json`, `resolve.json`, `shared/remote-config/keys.json` |
| Remote store, cache, throttle, update prompt, Pro copy | `RemoteConfigStoreTest`, `UpdateGateLogicTest`, `StoreProCopyTest` | none |
| Catalogue | `InstrumentCatalogTest` | `shared/instruments/fixtures/*.json` |
| Posts, My instruments, composer, uploader, navigator | `PostInstrumentSummaryTest`, `PostInstrumentServiceTest`, `MyInstrumentsStoreTest`, `MyInstrumentsRemoteTest`, `InstrumentEditorLogicTest`, `PostInstrumentModelTest`, `InstrumentPostPlumbingTest`, `InstrumentFlowTest`, `InstrumentFileOpenerTest` | a fixture input for sample instruments |
| AI | `AIInstrumentClientTest`, `MusicSuggestionTest`, `MakeInstrumentModelTest`, `AIInstrumentSettingsTest` | `shared/instruments/fixtures/valid-scale-wheel.json` |
| Seams | `SeamsSmokeTest`, `InstalledInstrumentsTest`, `EngineInstrumentsTest`, `RemoteKeysTest`, `InstrumentFlowTest`, `InstrumentPostPlumbingTest`, `PostInstrumentSummaryTest`, `MyInstrumentsApiTest` (69 tests at the seams commits, 3.12) | three instrument fixtures, the library, `shared/remote-config/keys.json` |
| Regression | every 1.0.2 unit test (1089 at the start of this round; 1158 with the seam tests) still passes | as before |

The same fixture files are run by the iOS tests (`iOST/InstrumentSpecTests.swift`,
`RemoteConfigTests.swift`, `InstrumentCatalogTests.swift`) and by the server validators
(`supabase/functions/_shared/instrument-spec.ts` and its tests), so passing them is the proof
that Android accepts, repairs and rejects files, and resolves remote keys, exactly like iOS and
the server.

What unit tests do **not** prove: anything drawn (wheels, surfaces, chip, sheets, panel,
banner), touch and multitouch, hand tracking and pinch play, audio, haptics, the native core
on a device (JVM tests never load it), file-open intents, the share sheet, the Play listing
intent, real network calls, real sync, and the real AI function.

After the five branches are merged into `android/1.0.3`: full build, full unit tests,
`cargo test`, and a re-read of every seam call site (section 3) to confirm no slot is left
empty and no `TODO(<owner>)` is unanswered.

### 5.3 Device checklist (a person with a real Android phone, in this order)

Use a debug build first (it shows the debug picker and the AI toggle), then repeat steps 1, 2,
14 and 15 on the release build.

1. **Fresh install, offline.** App opens, Music home shows "Instruments" after "Loops", feed
   placeholder or feed as in 1.0.2, no banner, no crash.
2. **Built-in wheels unchanged.** Scale and Split by touch and by hand: rest hole, octave rim,
   chord side, swap hands, sevenths on Scale, chord-tone highlight, "Voice through SoundFont".
   Compare side by side with a 1.0.2 build if one is at hand. Radial names sevenths "⁷".
3. **Wide Wheel** from the picker (Play tab, "Instrument file"): drawing, touch and hand agree
   (hand radius is the known 0.92 exception). Switching mode returns to the built-in.
4. **Each starter surface** (12): touch every zone, multitouch, drag, octave bands, latch,
   drums, expression zones; then hands with pinch and hover; cursors; orbs motion; effects.
   With SoundFont on and off.
5. **Recording on a surface and on a custom wheel.** Count-in, video, audio, draft opens, note
   track present, loops.
6. **My instruments.** Import a `.handstrudel-instrument` file with "Import"; edit; export to
   Files and to a chat app; open the exported file from a file manager and from the chat app;
   delete. Signed out, then sign in: items move to the account. Second device: items arrive.
7. **Posting.** Take on an imported or remixed instrument → composer shows
   "Share instrument: <name>" and "Allow remixes" with the right caption → post. Kill the app
   during upload once and resume.
8. **Chip and sheet.** The post shows the chip in Latest and in post detail (profile, search,
   saved, sound page, notification, shared link). Sheet texts, "Made with AI" where it applies.
9. **Second account.** Play this instrument; Play this exactly (also with a locked sound: unlock
   screen, then plays; cancel drops it); Save; Remix → edit → post → remix chain and remix
   count. A post with remixes off: save and remix disabled, play works.
10. **Reply with an instrument.** Reply credit and instrument chip both show.
11. **Catalogue.** Publish a test instrument to a staging backend (or use the debug fixture
    file): it appears in the picker, survives an offline relaunch, disappears after unpublish.
12. **Remote keys** (debug fixture file or staging rows for platform `android`): feed off and
    on; page size after relaunch; Pro card title, bullets and note; surfaces picker key in a
    release build.
13. **Update gate.** Recommended version above the installed one: banner, "Update" opens
    Google Play, dismiss persists, a higher version brings it back, hidden while playing.
    Minimum version above the installed one: blocker over stage and sheets, back leaves the
    app, "Update on Google Play" opens the listing. Remove the rows: both disappear after the
    next foreground (within 15 minutes, or relaunch).
14. **AI panel** (debug toggle, against a function the owner chose; never production before
    the evals): consent, make, again, refine, new, save, suggestion, signed-out, offline,
    blocked prompt, quota, keyboard, panel replaces bottom controls, hidden while recording.
    Post a take on an AI instrument: chip shows "AI".
15. **Release build, no rows.** No picker, no sparkles button, no banner; instruments on posts
    and My instruments work; purchases and sign-in as in 1.0.2.
16. **TalkBack.** Wheels as in 1.0.2; surface zones; chip ("Instrument: <name>"); sheet; panel.
17. **Low-end phone.** Orbs and particles frame rate; hand play latency on a surface; app start.

### 5.4 Known gaps and risks to watch

- Nothing ran on a device. Hand play on surfaces, multitouch, animation cost and the native
  core change are verified only by reading and unit tests.
- The core change must mirror the Swift diff exactly; a mistake changes how the built-in wheels
  feel. The unchanged cargo tests and step 2 above are the guard.
- Opening an instrument file from other apps depends on what MIME type and file name those apps
  pass; some will not offer HandStrudel. "Import" always works.
- The seams commits are large (they port the model, loader and document). Every workstream
  depends on them compiling and on the 69 seam tests passing.
- `FeedService.PAGE_SIZE` is no longer a compile-time constant. Nothing used it as one.
- Surface notes reach the take's note capture; jam voices and the loop recorder only where the
  Android engine already has hooks.
- A stored draft whose instrument no longer loads keeps its other details on Android and
  loses them on iOS (0.2).
- A "play this instrument" request whose session does not start plays in the next session
  the player opens, as on iOS (0.3). Worth a look on a device.

---

## 6. Status after integration (2026-12-06)

`android/1.0.3` holds the seams and the five workstreams, merged one at a time in this order,
with a debug build and the full JVM suite after each merge: format (`a0fd001`), surfaces
(`7066e68`), remote (`02e3421`), sharing (`eddcb07`), ai (`2569d2b`). No merge had a conflict.
Version: `versionName` 1.0.3, `versionCode` 4 (1.0.2 was 3).

### 6.1 Done

- **#107 instrument files and the wheels (format).** Model, loader, repairs and document are
  real; `InstrumentLibrary.install` reads the 15 bundled files at launch; the format-2 layout
  rules (`InstrumentLayout.validated`) and the surface geometry are ported. The Rust core takes
  the instrument's rest radius and octave band. Every fixture in `shared/instruments/fixtures`
  passes, through the loader and through the catalogue.
- **#122 surfaces (surfaces).** Renderer, touch and hand routing, the surface player and the
  engine sink; the Play tab picker (debug builds always, release builds behind
  `instruments.surfaces_enabled`).
- **#114 remote config, update gate, store copy, catalogue (remote).** The resolver passes
  `shared/remote-config/fixtures`; values are cached and published to `RemoteKeys` at launch;
  the update banner and blocker open the Play listing; `feed.enabled`, `feed.page_size` and the
  Pro card copy are read; the catalogue is checked and published to `InstalledInstruments`.
- **#121 instruments on posts, My instruments (sharing).** The take's instrument travels
  through the draft, the composer and the uploader; the chip in the feed cell and post detail;
  the post sheet (play, play exactly, save, remix); My instruments with sync, import and export;
  instrument files opened from other apps.
- **#117 Make an instrument (ai).** Client, panel, consent, make, again, refine, new, save to My
  instruments, suggestions, the sparkles button and the debug toggle.

Seams checked after the merge (each has exactly one real implementation and every caller
reaches it): `InstrumentLibrary` (format, from `InstrumentsLaunch`);
`InstalledInstruments.setCatalog` (remote, `RemoteContent`) and `setMine` (sharing,
`SharingServices`); `RemoteKeys.publish` and `setLaunchFeedPageSize` (remote);
`MyInstrumentsApi.current` and `LinkHooks.instrumentFile` (sharing, `SharingServices`);
`engine.playInstrument` (format, `HandStrudelEngine` through `EngineInstruments`), called from
`InstrumentFlow` (posts, My instruments, opened files), the picker (bundled, catalogue and My
instruments entries) and the AI panel; `engine.instrumentForPosting` read by capture and
`VideoPostFields.attach` in the uploader; `SharingSlots`, `RemoteSlots`, `InstrumentSlots` and
`AiSlots`, each slot called from exactly one frozen screen. The four 1.0.3 launch hooks run
after the five 1.0.2 hooks in `AppServices`, which are unchanged, and the 1.0.2
`LinkHooks.inviteCapture` still has its one writer (growth).

Requests left by the workstreams and how they were settled:

- remote: four format-2 fixtures were exempted in `InstrumentCatalogTest` until format's
  validator landed. With format merged every fixture meets its `expect`; the exemption is gone.
- remote: `InstrumentLibrary.install` and `InstrumentLayout.validated` were stubs on its base.
  Both are real after the format merge.
- ai: the debug "Make an instrument (AI)" toggle is in all four chord-family modes, as on iOS;
  1.2 now says so. The sparkles button stays Scale and Split only.
- ai: "Try <summary>" does not change the tempo, as on iOS; 1.5 and the test table now say so
  and 0.3 records the iOS oddity. Owner decision: if iOS is changed to set `manualBPM`, Android
  calls `setManualBPM` at the same place.
- surfaces: the jam session and event loop forwarding of iOS `EngineInstrumentSink` has nothing
  to forward to on Android (no jam session, loops are captured audio). The `TODO` became a plain
  note in `EngineInstrumentSink.kt`.
- No `TODO(` marker from this round is left in `android/`.

### 6.2 Partial or different from iOS (reported, not changed)

- ai-3: the panel slides out for its own Close and "Not now"; closing it from the sparkles
  button, or when it stops being allowed (recording starts, mode changes), removes it at once,
  and the bottom controls return after the slide, not with it. iOS may not animate either case
  (0.3). `Stage.kt` was not changed; decide after seeing both on devices.
- surfaces-1: iOS draws a stray dashed chord across every banded wedge between its two band
  arcs (0.3; the fix belongs to iOS). Android draws the same until iOS changes.
- surfaces-3: `EngineInstrumentSink.EngineOutput` (the real engine wiring) has no JVM test; it
  needs a Context and the native core, and Robolectric is not a dependency. The routing rules
  behind it are tested through a fake.
- sharing-1: `MyInstrumentsStore.setAccount` clears the device file before the account file is
  written, as iOS does (1.4); a crash in between can lose the moved items on both platforms.
- format: `InstrumentLibrary.all` keeps the two code wheels when no bundled file loads, where
  iOS is empty (0.2). Owner decision.
- The differences listed in 0.2 (play buttons only where a start handoff exists, lenient draft
  decoding, the import error text, the Play update target).
- `instrument_generation_limit` ignores `android` rows; set the daily limits with platform
  `all` (0.3, `docs/android-play-release.md` section 11).

### 6.2.1 Parity audit follow-up

- audit-1 (shared links hide the post sheet's play buttons): not a defect. The root
  `Sheet.Post` / `Sheet.Challenge` host calls `SocialEntryPoints.CreatorVideoSheet`, which
  passes `onStart = { onDismiss(); navigator.start(it) }` to `CreatorVideoScreen`, and that
  hands its `start` to `SharingSlots.PostInstrumentSheet`. Every other host passes `onStart`
  too, so "Play this instrument" and "Play this exactly" show from every host.
- audit-4, feed rows: aligned with iOS. A wrong-typed instrument column now drops only the
  instrument (`VideoSerializer` / `PostInstrumentColumns.sanitize` in `social/model/Video.kt`),
  where it used to fail the whole row. The lenient draft decoding stays as 0.2 describes:
  iOS loses every detail of such a draft, which is an iOS defect to fix there.
- audit-2 (`instrument_generation_limit` ignores `android` rows) and audit-3 (the update gate
  opens the Play listing; `update.*` rows need `--platform android`) are owner decisions,
  already recorded in 0.2, 0.3 and section 5; no code change.

### 6.3 Not verified (no device or emulator here)

Verification was: it compiles (debug, release with R8 and lintVital, the instrumented test
APK), every JVM unit test passes, `cargo test` passes in `core/`, and the code was read against
the Swift. Nothing ran on a phone. Before release, run section 5.3 in order, in particular:

- the built-in Scale and Split wheels side by side with a 1.0.2 build, by touch and by hand,
  and the native core change on a real device;
- all 12 starter surfaces by touch and by hand, TalkBack on wheels and surfaces, haptics,
  SoundFont and synth output, recording a take on a surface;
- the update banner and blocker, `feed.enabled`, `feed.page_size` after a relaunch, the Pro
  copy, catalogue publish and unpublish, offline and unconfigured builds;
- the chip, post sheet, remix editor, My instruments (sync on a real backend, two devices,
  sign-in adopting signed-out items), import from the document picker, export through the
  share sheet, opening a file from a file manager or chat app;
- the AI panel against a function the owner points a build at (never production before the
  evals): consent, make, refine, save and its sync, quota and error messages, the keyboard.

