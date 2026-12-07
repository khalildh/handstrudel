# AI songs (Suno) for HandStrudel 1.0.2: specification

Final version, written 2026-12-06 against `origin/release/1.0.2` (e7600ac) and
`origin/android/1.0.2` (7aa6117), after two independent reviews (Appendix C lists what was not
taken over and why). Audience: three engineers who do not talk to each other (backend, iOS,
Android). Everything they share is in sections 2 to 7 and Appendix A. Where this document says
MUST, the other two workstreams depend on it.

## 0. Fixed names and conventions

| Thing | Name |
|---|---|
| Feature name in UI copy | "AI song", "AI songs" (never "song" alone; Learn mode owns that word) |
| Contract version | `1` |
| Client RPCs (PostgREST) | `ai_song_status`, `ai_song_accept_terms`, `ai_song_withdraw_consent` |
| Edge functions | `ai-songs` (called by the apps), `ai-songs-worker` (called by the scheduler only) |
| Tables | `public.ai_song_settings`, `ai_song_consent_texts`, `ai_song_presets`, `ai_song_consents`, `ai_song_jobs`, `ai_song_results`, `ai_song_reports`, `ai_song_plus_checks`; private helpers in schema `ai_song_internal` |
| Migration | `supabase/migrations/20261206000000_ai_songs.sql` (one file) |
| Contract fixtures | `supabase/functions/_shared/ai-songs/contract-v1.json` (Appendix A, byte for byte, on both branches) |
| Storage | private R2 bucket (`R2_VIDEO_STAGING_BUCKET`), keys `ai-songs/<job id>/source.<ext>` and `ai-songs/<job id>/v<n>.<ext>`; no key contains an account id |
| Push kinds / link | `ai_song_ready`, `ai_song_failed` / `handstrudel://ai-songs` |
| Function secrets | `SUNO_API_KEY`, `SUNO_MCP_URL`, `AI_SONG_WORKER_SECRET` |
| Vault secrets (cron) | `ai_song_worker_url`, `ai_song_worker_secret` |
| Code prefixes | Swift `AISong…`, Kotlin package `com.handstrudel.aisong` and `AISong…`, TypeScript folder `supabase/functions/_shared/ai-songs/` |

Certainty labels used below: **verified** (read in the code or run), **decided** (a choice made by
this spec), **unknown** (cannot be known until Suno provides documentation; the design does not
depend on the answer).

Do not invent anything about Suno's API. No endpoint path, header name, field name, price or
limit of Suno's appears in this document, and none may appear in code until it is copied from
Suno's own documentation. What this document says about Suno's consumer product (formats, age
rules, credits, terms) comes from the research notes of 2026-12-06, could not be re-read from
the build machine (the network refuses Suno's sites), and is marked as such where it is used.
Unofficial resellers and wrappers of Suno are never a source.

Access to Suno is through **Suno's own MCP server** (Model Context Protocol), not a REST API
(15.9). The MCP transport itself (JSON-RPC 2.0 over Streamable HTTP, `initialize`, `tools/list`,
`tools/call`) comes from the public MCP specification at modelcontextprotocol.io and is not
Suno-specific; everything Suno-specific (the server's address, its authentication, its tool
names, arguments and results, credits per call) is **unknown** until it is read from Suno's own
server (its `tools/list` answer) and Suno's own documentation and terms. Community or
third-party "Suno MCP" servers (resellers, browser-automation wrappers) are never a source and
are never called.

## 1. Summary and scope

### 1.1 What ships in 1.0.2

A signed-in player opens one of their takes in Private drafts, taps **Make an AI song**, agrees
once to a plain disclosure, picks a style (eight presets or their own words) and submits. The app
uploads the take's audio to HandStrudel's own storage. The server asks the provider (Suno) for a
new AI version based on that audio, checks on it in the background, copies the returned versions
into HandStrudel's storage and sends a push, whether it worked or not. The player finds the
result under **AI songs**, where each version can be played, saved to the device and shared.
Every surface labels the result "AI-generated · Made with Suno". Vocals exist as an option but
are switched off on the server until the owner decides otherwise (8.4).

All cost control is on the server: a master switch (off), a per-account allowance per UTC
calendar month (default 3 AI songs, and at most 2 more failed tries), a global cap per UTC day
(default 20) that is taken at the moment a job is queued, one AI song in the making per player,
an optional HandStrudel+ requirement checked against RevenueCat by the server (with one free AI
song per account before it applies, 15.12), a breaker that
pauses the public path when the provider keeps failing, and counts that are derived from job
rows so nothing can be refunded twice.

Parts:

- Backend: one migration, two edge functions, a provider interface with a fake provider and a
  Suno adapter that is deliberately not implemented, two push kinds, account-deletion handling,
  tests, a function-test workflow, the contract fixtures.
- iOS and Android: an availability holder that fails closed, the entry button in the draft
  editor, consent, HandStrudel+ gate, create, waiting, result, library, privacy and report
  screens, WAV and M4A source export, the push link.
- Web: privacy policy text.

### 1.2 Explicit follow-ups (not in 1.0.2)

1. **Posting an AI song to the feed** (for example the take's video with the AI song as its
   soundtrack). Decided: out of scope. Reasons, verified in the audits: neither app has code
   that replaces a video's audio track; results can be minutes long while a post is at most 60 s;
   muxing would drop whatever provenance data the provider embeds; the feed's screening looks at
   pictures only, so AI vocals would reach the feed unreviewed; and redistribution inside the
   feed needs Suno's written yes (section 14, question 16).
2. **Own posted takes as input.** Decided: drafts only in 1.0.2. A posted take still has its
   draft on the device unless the player deleted it, the posted audio is a lower-quality
   re-encode, a posted take cannot say whether the microphone was on, and it would add entry
   points in the feed that also have to vanish when the feature is off. The contract leaves room
   (`source.kind`).
3. **Funnel analytics for AI songs.** 1.0.2 adds no app analytics event, no allow-list
   migration and no change to the usage-analytics screens (section 10). Numbers come from the
   job tables.
4. **A provider callback.** Completion is detected by polling only (6.9).
5. Audio loops as input, free upload of files, lyrics typed by the player, extending a result,
   stems, a per-type notification switch for the two AI song pushes, and end-user Suno account
   linking.
6. Moderator tooling for AI song reports inside the in-app moderation queue (1.0.2 stores
   reports in a table the owner reads with the queries in `docs/ai-songs.md`).

### 1.3 How it ships switched off

The migration creates one settings row with `enabled = false` and `provider = 'none'`. With
that row, `ai_song_status` answers `{"contract":1,"available":false,"signed_in":false,"library":false}`
to signed-out callers and `available: false` to everyone else, the `ai-songs` function refuses
to create jobs, the cron job finds nothing due and makes no HTTP call, and no push of the new
kinds can be queued. The apps ask `ai_song_status` and render nothing of the feature unless an
answer said `available: true` (or the account already has AI songs); a call that never
succeeded, a missing function, a build with no backend, and CI (which points Supabase at
`http://127.0.0.1:1`) all read as "not available", so 1.0.2 looks and behaves exactly as it does
today. The Suno adapter reports itself not ready until someone fills it in from Suno's
documentation, so even `enabled = true` with `provider = 'suno'` cannot create a job or spend a
credit today. A fake provider, usable only by accounts listed in `tester_ids`, lets the owner
exercise the whole pipeline in production before Suno access exists.

One refinement of "no trace" is an owner decision (D15): an account that already made AI songs
keeps its **AI songs** library while the feature is off, so that players can reach and delete
what they made. The strict reading, no trace for anyone, is `enabled = false` together with
`library_enabled = false`.

### 1.4 Decisions that shape everything else

| # | Decision | Why |
|---|---|---|
| D1 | Availability is one SQL RPC, callable signed-out, that returns one JSON object; everything else is one edge function with an `action` field | Follows `daily_sound_today()` and `publish-upload`; cheap to call at launch; fail-closed |
| D2 | Jobs are rows. A reservation (`awaiting_upload`) holds nothing. An account's month counts jobs that were queued and have not failed, plus a bound on jobs that were sent to the provider whatever their outcome (allowance + `failure_slack`) | A failed job stops counting by a status change, so nothing can be refunded twice; the slack bounds what repeated failures can cost |
| D3 | The global day cap is taken when a job becomes `queued`, under one global lock, and a job that was sent to the provider keeps its place even if it fails | A reservation that never uploads cannot use up the day; a job that may have cost credits is not handed out again |
| D4 | The source is uploaded by the client as WAV or M4A, whichever the server names (default WAV) | The research notes report WAV and MP3 as upload formats of Suno's consumer product; M4A is unconfirmed; Android cannot encode MP3; edge functions cannot transcode |
| D5 | Completion is detected by polling: pg_cron wakes `ai-songs-worker` every minute when a job is due, and a client `get` also nudges its own job. No callback in 1.0.2 | Follows the push dispatcher; works before the owner stores the cron secrets; nothing depends on undocumented provider behaviour |
| D6 | Before calling the provider the job is stamped `submit_started_at` inside the SQL gate that also re-checks the switch, the pause, the ban and the consent; an attempt whose outcome is unknown is never repeated blindly | Audio leaves only through one gate; prevents double spending |
| D7 | The disclosure text and the provider-facing labels are stored on the server and rendered by the apps (with built-in fallbacks); agreement is recorded as append-only events with the version and a hash of the text | Suno's API terms are unknown; text and attribution must be correctable without an app release; the record shows what was agreed to |
| D8 | Not eligible: takes recorded in Learn mode, play-along takes, takes recorded with the microphone on **or with the microphone state unknown**, and (iOS) takes recorded while a jam was active at any point | Existing songs, another creator's audio, voices and bystanders, other players' performances |
| D9 | No job state is stored on the device; the server list is the source of truth | Works across reinstall and devices; removes resume code |
| D10 | Two pushes, "ready" and "didn't work", without a per-type switch, both opening the AI songs list | Avoids redefining `claim_push_notifications` (Android redefines it); both are answers to something the player asked for |
| D11 | No new app analytics events, no allow-list migration, no change to the usage-analytics footer | The footer is pinned by tests and shown to everyone, so changing it would be a visible trace while the feature is off; opened AI song pushes already count as `notification_opened` / `other` on both apps (verified) |
| D12 | Players must confirm they are 18 or older to use AI songs | The research notes report that Suno's consumer terms require parental consent for 13 to 17, which the app cannot verify |
| D13 | Storage keys contain only the job id; every upload link has a recorded expiry, and an object is considered gone only after that expiry has passed | No account id reaches the provider through a link; a late upload cannot leave an orphan |
| D14 | Deleting an account keeps its job rows without the account (id cleared, text scrubbed) | The caps keep counting, so deleting and recreating accounts cannot multiply cost beyond the day cap |
| D15 | With the feature off, accounts that already have AI songs keep their library | Players can reach and delete their results; `library_enabled = false` removes that too |

## 2. User experience

Both apps use the same copy, word for word, and the same identifiers (iOS accessibility
identifiers are Compose `testTag`s on Android). Copy is hard-coded English, like the rest of
both apps, except the strings of `status.copy` and `status.consent`, which come from the server.
"→" means "on tap".

### 2.1 Vocabulary and labelling

- The feature is "AI songs". A result is "an AI song" with "Version 1", "Version 2".
- Every string that names or credits the provider comes from `status.copy` (4.2), so the owner
  can change attribution without a release. Each app carries the defaults below as fallbacks
  and uses a fallback when a key is missing or empty.

| `copy` key | Default | Used |
|---|---|---|
| `label` | AI-generated · Made with Suno | result header, every version card, library row subtitle |
| `share_text` | AI-generated song made with HandStrudel and Suno. | text attached to every shared file |
| `file_suffix` | Made with Suno | file names |
| `button_note` | AI-generated with Suno | under the draft button; create page footer |
| `send_note` | Sends this take's sound to Suno. | directly above **Make AI song** |
| `create_note` | Suno makes a new AI version inspired by your take. It can sound different from what you played. It usually takes a few minutes and comes back as one or two versions. | create page |
| `vocals_note` | Off makes an instrumental. On, the AI version can include sung vocals. | vocals switch footnote |
| `waiting_note` | Suno is working on it. This usually takes a few minutes. | waiting screen |
| `rights_note` | For personal use. AI songs are generated by Suno and can differ from what you played. | result footer |
| `plus_note` | Make up to {limit} AI songs a month, inspired by your takes. A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro. | HandStrudel+ page; `{limit}` is `allowance.limit`. With no `allowance`, the sentence holding `{limit}` (from just after the previous ". " or the start, to just after the next ". " or the end) is left out, on both platforms |

- When a job's `provider` is `fake`, three strings are built in and ignore `copy`: label
  **AI-generated · Test song (not made by Suno)**, share text `Test song from HandStrudel.`, file
  suffix `test`. (The create and waiting pages still show the Suno wording during a rehearsal;
  only testers ever see that.)
- Saved and shared file name: `HandStrudel AI song - <style label> - v<n> (<file suffix>).<ext>`,
  with characters outside letters, digits, space, `-`, `(`, `)` replaced by `-`. `<ext>` (also
  used for the cached file) is the version's `ext` keeping only ASCII letters and digits; when
  that is empty or missing it follows `content_type` (`audio/mpeg` → `mp3`, `audio/wav` → `wav`,
  `audio/mp4` → `m4a`), and is `bin` otherwise. Both apps apply this when the version decodes.
- Promise wording: "a new AI version inspired by your take". Never "your take, mastered", never
  "you own this", never "commercial use". The only rights statement is the `rights_note`.
- No Suno logo anywhere. The word "Suno" appears only as text.
- Identifiers of labels are unique: `ai-song-label` (result header only),
  `ai-song-version-<n>-label`, `ai-song-library-row-<job id>-label`.

### 2.2 The one visibility rule

Each app holds the last **successful** answer of `ai_song_status` for the current account
(section 4.2) in memory. Call it `status`; it is `null` until a call succeeds and is reset to
`null` when the account changes.

- **Create entry points** render only when `status != null && status.available`.
- **Library entry points** render only when `status != null && status.library`, or, while
  `status` is still `null`, when the device remembers that this account had a library (below).
- Everything else of the feature is reachable only through those. There is no settings row,
  no notification switch, no paywall copy and no placeholder that exists outside them.
- Refresh `status`: after sign-in state is known at launch, when the app returns to the
  foreground, when the account changes, when the draft editor opens (at most once per 60 s), and
  after every `create`, `submit`, `delete`, consent change, or any `AI_SONG_UNAVAILABLE` error.
- **A failed refresh keeps the previous answer.** While the app is in the foreground, retry
  after 2 s, 5 s and 15 s, then wait for the next trigger. Only a successful answer or an
  account change replaces `status`. (A first call that never succeeds leaves `status` null:
  nothing is shown.)
- **Remembered library.** After each successful answer store `status.library` under the account
  id (`UserDefaults` / `SharedPreferences`, key `aiSongs.library.<account id>`). At a cold start
  without a connection, an account that had AI songs still sees its library shortcut; opening it
  shows the loading-failure state of 2.12. An account that never had AI songs has no stored
  value and sees nothing.
- **No pop-in while editing.** The draft editor reads the create rule once when it appears and
  keeps that answer until it closes. A tap always re-checks (2.5).
- A build with no backend configured (`SocialConfig.isConfigured == false` on iOS,
  `SocialServices.getOrNull() == null` on Android) never calls and shows nothing.

### 2.3 Entry points

**iOS**

1. Draft editor (`RecordingDraftEditor` in `Views/RecordingDraftsView.swift`, the action area).
   It serves both Private drafts and the post-recording review, and both are sheets presented by
   `ContentView` (verified), so nothing at the root can present on top of them. Add one
   self-contained view, `AISongDraftButton(draft:savedTrim:busy:onWillPresent:)`, between the
   post action block (`if SocialConfig.isConfigured { postAction … }`) and the export row (a
   `ViewThatFits` holding "Save to Photos", "Save audio", "Share" and "Retake"). It renders nothing unless the create rule in 2.2 holds. When
   shown: a full-width `.bordered` button, SF Symbol `wand.and.stars`, title **Make an AI song**,
   identifier `draft-ai-song`, and under it in `.caption` / `.secondary`: `copy.button_note`.
   If `status.active_job` belongs to this draft the title is **AI song in the making…**; if it
   belongs to another take the title stays and the tap explains (2.5). When the player is
   signed in, `status.requires_plus`, `status.free_remaining` is 0 and the device says the player has no
   HandStrudel+, the title carries a small "PLUS" capsule built in the feature's own file (the app's existing badge views are
   private). The button is disabled while the editor is busy or cannot export.
   **The button owns its own sheets**: one `.sheet(item:)` attached to the button view presents
   sign-in or the flow sheet (2.5); moving from one to the other happens in `onDismiss`, the
   chaining the editor already uses. `onWillPresent` lets the editor pause its player first.
2. Music tab library shortcuts (`StartOverlayView.libraryShortcuts`): a fourth shortcut
   **AI songs**, icon `wand.and.stars`, identifier `music-ai-songs`, passed as a new optional
   closure `onAISongs: (() -> Void)? = nil` and rendered only when the closure is non-nil.
   `ContentView` passes it only when the library rule in 2.2 holds. With three shortcuts the
   layout is exactly today's; only when the fourth exists do the four form a 2 × 2 grid.
3. One root modifier, `.aiSongs(auth:storeManager:drafts:)`, attached in `ContentView` next to
   `.inviteRewards(auth:)`. It owns only the library sheet, the push link and the refresh
   triggers, and hands `storeManager` (a private `@StateObject` of `ContentView`, verified) and
   `drafts` to a shared holder, `AISongCenter.shared`, the way `InviteManager.shared` works. The
   draft button reads that holder; it does not use `@EnvironmentObject`.
4. The push link `handstrudel://ai-songs` (from a notification tap or `onOpenURL`) opens the
   AI songs library. If `status` has not loaded yet, wait up to 8 s for it; if it then says the
   library rule does not hold, do nothing; if no answer came, show an alert titled "AI songs":
   "Couldn't load your AI songs. Check your connection and try again."

**Android**

1. `DraftEditor` (`ui/capture/DraftEditor.kt`): slot `AISongSlots.DraftButton(draft, …)` as its
   own full-width row between `PostAction` and the Save / Share row (that row is already
   crowded, verified), `testTag("draft-ai-song")`, icon `Icons.Outlined.AutoAwesome`
   (`StudioIcons.MusicNote` already means "instrument"), same titles, note and rules. Before it
   presents anything it stops the editor's preview (`onWillPresent`). The preview player holds
   no audio focus, and the flow asks for none while it is only showing pages: a consent or
   create page that stays up for minutes must not silence another app's music. Focus is taken
   only by the result player, while it plays (2.11).
2. `MusicHome` library shortcuts (`ui/studio/home/MusicHome.kt`): slot
   `AISongSlots.LibraryShortcut(…)`, `testTag("music-ai-songs")`, label **AI songs**, icon
   `Icons.Outlined.AutoAwesome`; three-shortcut layouts (normal and accessibility size) are
   unchanged, the fourth makes a 2 × 2 grid.
3. `AISongSlots.RootHost()` in `HandStrudelApp` next to the three existing root hosts: owns the
   library, job, consent, HandStrudel+ and create surfaces, and opens the library for the push
   link with the same waiting rule as iOS.

There is no entry point on posts, in the feed, on the Account tab, in notification settings or
in the store.

### 2.4 Which takes can be used (decided, enforced on the device)

Evaluate in this order when the entry button is tapped. `outputSeconds` is the length of the
take as it will be exported with its saved trim: `(trimEnd − trimStart) × outputScale`
(half-speed takes play back at half the captured length).

| # | Condition | Result | Alert text (title "AI song") |
|---|---|---|---|
| 1 | the take has no audio track | blocked | "This take has no sound, so there's nothing to turn into an AI song." |
| 2 | `draft.includesMicrophone == null` | blocked | "This take was recorded before HandStrudel kept track of the microphone, so it can't be turned into an AI song. Record a new take." |
| 3 | `draft.mode == "learn"` | blocked | "Takes recorded in Learn mode follow an existing tune, so they can't be turned into AI songs." |
| 4 | `draft.backingCredit != null` | blocked | "Play-along takes include another creator's sound, so they can't be turned into AI songs." |
| 5 | `draft.includesMicrophone == true` | blocked | "This take was recorded with the microphone on. To keep voices private, only takes recorded with “Include microphone” off can be turned into AI songs." |
| 6 | iOS only: `draft.recordedInJam == true` | blocked | "Takes recorded in a jam include your friends' playing, so they can't be turned into AI songs." |
| 7 | `outputSeconds < status.source.min_seconds` | blocked | "AI songs need at least {min} seconds of music. Record a longer take or widen the trim." |
| 8 | `outputSeconds > status.source.max_seconds + 1` | blocked | "AI songs can use up to {max} seconds. Trim this take first." |
| 9 | otherwise | allowed | |

`{min}` and `{max}` are the server's numbers shown as whole seconds. The signed-out answer of
`ai_song_status` carries `source` too, so these checks run before sign-in.

`includesMicrophone` and `recordedInJam` are **new optional fields on the draft** (iOS
`RecordingDraft`, Android `RecordingDraft`; Android has no jam and adds only
`includesMicrophone`). They are written when a take is recorded with a build that has this
feature: `true` or `false`. Drafts recorded earlier have `null`, which is not eligible (row 2):
a draft without metadata also has no mode (it loads with `mode: nil`, verified), so nothing
about it can be trusted. The fields must be on disk before capture starts, so a take whose
recording is interrupted still carries them:

- iOS: after the microphone decision in `ContentView.startRecording()` (the block that sets
  `recordingUsesMicrophone`), set both fields on `activeDraft` and call a new
  `RecordingDrafts.recordCaptureContext(_ draft: RecordingDraft)` that rewrites `draft.json`
  for that id (the in-memory list is untouched until `complete`). `recordedInJam` starts as
  `engine.jamSession.isActive`. A jam can become active during a take (verified in
  `ContentView`): where the jam state changes, if a recording is in progress and the jam is now
  active, set `recordedInJam = true` and call `recordCaptureContext` again. It never goes back
  to false. `RecordingDrafts.complete` must write metadata when either field is set, not only
  when notes were captured.
- Android: compute the microphone decision before `drafts.begin(...)` in
  `CaptureControllerImpl.startRecording()` and pass it as a new defaulted parameter
  `includesMicrophone: Boolean? = null`. (Android asks for the system microphone permission
  just to capture the app's own sound, verified; the field records the "Include microphone"
  setting, not the permission.)

The server cannot see a draft, so it cannot check rows 2 to 6. They are privacy and rights
safeguards, not cost controls. Rows 1, 7 and 8 are checked again by the server on the uploaded
file.

### 2.5 What a tap on the draft button does (normative order)

A pure coordinator (`AISongFlow` on both platforms, unit-tested, no UI types) decides the next
step from the draft, the session and `status`. It makes **no service call other than
`ai_song_status` until the player has pressed the agree button**, and none at all after a
decline.

1. **Eligibility** (2.4). Blocked → the alert, stop.
2. **Today's capacity, early.** If `status.daily_capacity == "full"` → alert titled "AI song":
   "Today's AI songs are all taken. New ones open at {time}." (`{time}` is
   `status.daily_resets_at` as a short time in the device's time zone; when `daily_resets_at` is
   missing the text is "Today's AI songs are all taken. Try again tomorrow."). Stop. This comes before
   sign-in, consent and any paywall.
3. **Account.** Signed out, or signed in with an unfinished profile (`needsProfileSetup` on
   iOS, the equivalent state on Android): present the existing sign-in sheet (`SignInView`,
   `SocialEntryPoints.SignInSheet`), exactly like "Post to HandStrudel" does. When it closes
   without a finished profile, stop silently.
4. **Fresh status.** Refresh `status` and wait for it. No answer → alert "Couldn't check AI
   songs right now. Check your connection and try again." `available` false (for example a
   banned account) → stop silently; the button disappears with the next editor.
5. **An AI song already in the making** (`status.active_job != null`). If its `source_id` is
   this draft's id → open that job's screen (2.10). Otherwise → open the flow sheet on an
   information page: "You already have an AI song in the making. You can start another when
   it's done." with **See it** (`ai-song-see-active`) → that job's screen, and **Close**.
6. **Capacity and allowance again**, now for the account: capacity full → the alert of step 2;
   `allowance.remaining == 0` → alert with the allowance line of 2.8. Stop.
7. **Consent** when `status.consent.accepted` is false (2.6).
8. **HandStrudel+** when `status.requires_plus`, `status.free_remaining` is 0 and the device
   says the player has none (2.7). While a free creation is left (`free_remaining > 0`) there is
   no HandStrudel+ page: the player goes straight on to create.
9. **Create** (2.8).

Steps 7 to 9 and the job screen are pages of **one flow sheet**; the sheet is presented once
and changes its page. Its presentation makes a fresh request id (4.11).

### 2.6 First-use disclosure and consent

The consent page is a full page of the flow sheet, not an alert. Navigating away, swiping the
sheet down or tapping "Not now" is not consent and sends nothing.

- Title: `status.consent.title`.
- Body: each string of `status.consent.body` as its own paragraph, plain text, scrollable.
- Links: each of `status.consent.links` as a row that opens the URL in the system browser. Only
  `https` URLs are opened.
- Primary button (existing primary style): `status.consent.agree` (default "I'm 18 or older.
  Send my takes to Suno"), identifier `ai-song-consent-agree`. → call
  `ai_song_accept_terms(p_version = status.consent.version)`; on success refresh `status` and
  go on. On failure show "Couldn't save your choice. Try again." and stay. On `CONSENT_VERSION`
  refresh `status` and show the new text.
- Secondary button: **Not now**, identifier `ai-song-consent-decline` → close the sheet.

The text comes from the server so it can follow Suno's API terms without an app release. The
default text (version 1) is printed in 5.2 and explained in 9.1. If the server later raises the version, `accepted`
becomes false and the page is shown again before the next AI song.

### 2.7 HandStrudel+ (only when `status.requires_plus` is true)

Owner decision of 2026-12-07 (15.12): AI songs are a HandStrudel+ feature, and every account
gets **one free AI song for its whole life** (`status.free_remaining`, from the server setting
`free_creations`). HandStrudel+ means the subscription entitlement `plus_features`; the one-time
Pro purchase does not count. Members make `allowance.limit` (5) AI songs per UTC month.

The device's own purchase state (`storeManager.hasPlusFeatures` on iOS,
`services.store.hasPlusFeatures` on Android) only chooses which page is shown; the server
decides (8.3). It is asked after consent and after the capacity checks, so nobody pays and then
meets a full day.

- `free_remaining > 0`: no HandStrudel+ page. Unless the device says HandStrudel+, the draft
  button carries "1 free AI song" (in place of the PLUS capsule; "{n} free AI songs" when more
  are left), and the create page shows, instead of the allowance line of 2.8, "Your first AI
  song is free. After that, AI songs come with HandStrudel+." (`ai-song-free-note`; with more
  than one left: "Your next {n} AI songs are free. After that, AI songs come with
  HandStrudel+."). The library's top line and a failed job's page show the same line.
- `free_remaining == 0` and the device says no Plus: the PLUS capsule on the draft button, and no
  line in place of the allowance line on the create page, in the library or on a failed job (a
  month's count would mislead). The flow sheet shows a page titled **AI
  songs come with HandStrudel+** with "You've used your free AI song. HandStrudel+ includes
  {limit} AI songs a month." (`ai-song-plus-free-used`; `{limit}` is `allowance.limit` when
  positive, else 5), under it as secondary text `copy.plus_note` with its `{limit}` replaced
  (`ai-song-plus-note`), a primary button
  **See HandStrudel+** (`ai-song-plus-open`) and
  **Not now**. The first line only when the answer carried a valid `free_remaining` (iOS
  `freeRemainingKnown`, Android `AISongStatus.freeRemainingKnown`); without it (a server before
  20261207000200, or a bad value) the page shows `copy.plus_note` alone, in body text. An answer
  under `free_creations` 0 ("HandStrudel+ only", 5.3) carries `free_remaining` 0 exactly like a
  used free AI song and cannot be told apart from it; the page then says the free AI song is
  used. The button opens the existing store as a nested sheet (iOS
  `StoreView(storeManager:highlight: .plus, …)`; Android a `StoreEntryPoints` opener). When
  `hasPlusFeatures` becomes true, close the store and go on to the create page.
- `create` answers `PLUS_REQUIRED` although the device says Plus: show on the create page "Your
  HandStrudel+ membership isn't linked to this account yet. Open HandStrudel+ and tap Restore
  purchases, then try again." with a button to the store.
- `create` answers `PLUS_REQUIRED` while the device says no Plus (the free AI song was used
  meanwhile, for example on another device): refresh `status`, show the HandStrudel+ page and
  announce "You've used your free AI song." (VoiceOver; TalkBack hears it after the page title).
- Signed out there is no badge, no free note and no HandStrudel+ page: the signed-out answer
  has neither `requires_plus` nor `free_remaining`, and the account signed in with decides.
- `status.plus_active` is the server's view (its newest RevenueCat lookup for the account in
  the last day found HandStrudel+). It is display information only: false means "not seen",
  never "has no HandStrudel+", and the apps never gate on it.
- When `requires_plus` is false nothing about HandStrudel+ is shown (and `free_remaining` is 0:
  everyone creates within the month's allowance).
- **One wording, two apps.** The words and rules above are the same on iOS (`AISongPlusOffer`,
  `AISongText.freeBadge` / `freeNote` / `plusFreeUsed`) and Android (`AISongPlusGate`,
  `res/values/strings.xml`); change them on both together and here first. How the apps read
  `free_remaining` and `plus_active` is the one table
  `supabase/functions/_shared/ai-songs/status-lenient-cases.json`, read by the tests of both.

The owner must not set `requires_plus = true` (with or without free creations) before Suno has
agreed in writing that AI songs may be offered as a feature of a paid subscription, with one
free creation per account (section 13); until then the page's wording does not say "with Suno".

### 2.8 The create page

Navigation title **Make an AI song** and a Cancel button. Layout follows `StudioThemePicker` on
iOS (NavigationStack, ScrollView, padding 20, max width 520, surface cards with radius 16) and
`StudioSheet` on Android.

1. Take line: the draft's display title and its `outputSeconds` as `m:ss`.
2. Section **Style**. Chips, single choice, in server order from `status.style.presets`
   (identifier `ai-song-style-<preset id>`), followed by a chip **Your own**
   (`ai-song-style-custom`). Android: `PickerCategoryChip`. Nothing is selected at first.
   Selecting **Your own** reveals a single-line text field (`ai-song-style-text`), placeholder
   "Describe the sound, like dreamy synth pop with soft drums", with a counter
   "{count}/{status.style.text_max}". Under it, in secondary text: "Describe the sound and mood.
   No artist or song names."
3. Section **Vocals**, only when `status.vocals` is true: a switch **Add vocals**
   (`ai-song-vocals-toggle`), off by default, with `copy.vocals_note` as its footnote. (iOS
   `Toggle`, Android `IosSwitch`.) When `status.vocals` is false the section is absent and the
   request is instrumental.
4. Note, secondary text: `copy.create_note`.
5. Allowance line (`ai-song-allowance`), from `status.allowance`:
   - `remaining > 0`: "{remaining} of {limit} AI songs left this month"
   - `remaining == 0` and `used >= limit`: "You've made your {limit} AI songs for this month.
     You can make more from {date}."
   - `remaining == 0` and `used < limit`: "You've used this month's tries. You can try again
     from {date}."
   - `{date}` is `allowance.resets_at` as a medium date in the device's time zone.
6. `copy.send_note`, secondary text, directly above the button.
7. Primary button **Make AI song** (`ai-song-create`; iOS `StudioActionStyle`, Android
   `StudioActionButton`). Enabled when a preset is chosen or the own text is valid.
8. Footer, secondary text: `copy.button_note`, and a text button **Privacy**
   (`ai-song-privacy`) → the privacy page (2.13).

**The preset list** (decided; stored on the server in `ai_song_presets`, so the apps render
whatever arrives; labels are at most 24 characters; no preset names an artist):

| id | Label | Prompt sent to the provider (server side only) |
|---|---|---|
| `lofi` | Lo-fi | lo-fi hip hop, mellow, warm tape, dusty drums, relaxed |
| `pop` | Pop | modern pop, catchy, polished, bright synths, punchy drums |
| `rock` | Rock | indie rock, electric guitars, live drums, energetic, anthemic |
| `house` | House | house, four-on-the-floor, bright piano chords, uplifting, dance |
| `synthwave` | Synthwave | synthwave, retro 80s synths, driving bass, neon, nostalgic |
| `acoustic` | Acoustic | acoustic folk, fingerpicked guitar, warm, intimate, organic |
| `cinematic` | Cinematic | cinematic orchestral score, sweeping strings, epic, emotional |
| `ambient` | Ambient | ambient, lush pads, slow, spacious, calm, dreamy |

**Own text, client-side rule** (the server repeats it; section 8.4): after collapsing every run
of whitespace to one space and trimming, the text must be `text_min` to `text_max` characters
(defaults 3 and 120, counted as Unicode code points) and contain only letters, combining marks,
digits, spaces and `, . ' ’ - & / + # ( ) !`. Anything else disables the button and shows, in
place of the hint: "Use 3 to 120 letters, numbers and simple punctuation." The field stops
accepting input at `text_max`.

### 2.9 Submitting

Tapping **Make AI song** runs section 4.11's algorithm. While it runs the form is disabled and
the button area shows, in order: "Preparing audio…" (spinner), "Uploading…" (a determinate bar
when the platform reports upload progress, otherwise a spinner), "Starting…" (spinner).

- **Cancel stays available** during "Preparing audio…" and "Uploading…". It stops the export or
  the upload, calls `delete` for the job if one was created (a reservation is simply closed),
  and returns to the form. During "Starting…" there is no cancel.
- Export and WAV conversion run off the main thread. If the app is sent to the background
  while preparing, and the work is cut off: "Preparing was interrupted. Try again."
- If the upload fails: "The upload didn't finish. Check your connection and try again." The
  form stays; trying again reuses the same request id, so nothing counts twice.
- If `create` answers `SOURCE_FORMAT` (the server changed the format meanwhile), refresh
  `status`, export again in the new format with a new request id and try once more without
  asking; a second `SOURCE_FORMAT` shows the copy of 2.15.
- On success the page is replaced by the job screen in its waiting state (2.10), the
  first-ever success asks for notification permission through the existing once-only prompt
  (`PushManager.shared.askAfterMilestone()` on iOS, the equivalent on Android), and `status` is
  refreshed.

### 2.10 Waiting, leaving and coming back

The job screen for a job that is `queued` or `generating` (identifier `ai-song-waiting`):

- Title **Making your AI song**, an indeterminate progress indicator, the style label and
  "Instrumental" or "With vocals".
- Text: `copy.waiting_note`. After 5 minutes since `created_at` it becomes: "This is taking
  longer than usual. You can close this; it keeps going."
- Then one of: "You can close this. We'll send a notification when it's done." (when the app
  is allowed to show notifications and, on Android, push is configured) or "You can close this.
  Your AI song will be waiting under AI songs on the Music tab."
- Button **Done** closes the sheet. There is no cancel: a job that has been sent cannot be
  stopped.

While this screen or the library is visible and a job is active, call `get` for that job every
`status.poll_seconds` seconds (clamp to 3 to 30; double the wait after a failed call, up to
30 s; stop when the screen goes away or the job is `ready` or `failed`). After three failed
calls in a row show, under the text: "Can't check on it right now. It's still being made;
we'll keep trying." and remove the line on the next success. There are no background modes or
workers: when the app is not in front, nothing polls. Coming back (foreground, relaunch,
another device) refreshes `status` and, if the library is open, the list; the job is found
again through `status.active_job` and `list`. Nothing about a job is stored on the device.

Pushes (when the platform has them), both with link `handstrudel://ai-songs`, both opening the
library, whose first row is the job:

| Kind | Title | Body |
|---|---|---|
| `ai_song_ready` | Your AI song is ready | Tap to listen to the versions made from your take. |
| `ai_song_failed` | Your AI song didn't work | Tap to see what happened. |

A job sends at most one push, and only if it had been queued. Neither push promises anything
about the allowance.

### 2.11 The result

The job screen for a `ready` job, navigation title **Your AI song**:

- Header: the label (`ai-song-label`), then "{style label} · Instrumental" or "{style label} ·
  With vocals", then "Inspired by your take “{draft title}”" when a draft with `source.id` is on
  this device, else "Inspired by one of your takes".
- One card per version in `versions` order, titled **Version {n}**, with the label
  (`ai-song-version-<n>-label`) and its length as `m:ss` when known. Controls:
  - play / pause, a 44 pt accent circle like the loop shelf (`ai-song-version-<n>-play`), with
    a thin progress bar;
  - **Save** (`ai-song-version-<n>-save`), only when `status.save`;
  - **Share** (`ai-song-version-<n>-share`), only when `status.share`.
- A version whose `reported` is true has no controls and shows instead: "You reported this
  version. It's hidden while we take a look."
- Footer, secondary: `copy.rights_note`.
- Menu (ellipsis): **Report a problem** (`ai-song-report`), **Delete AI song**
  (`ai-song-delete`, destructive).

Behaviour:

- Play, Save and Share first call `get` for fresh URLs (never reuse a URL across screens, never
  store one), download the version to a cache file, then act on the file. While that happens
  the tapped control shows a spinner and the card says "Loading…". One version plays at a time.
  iOS: pause the instrument engine while this screen is up and call `restoreInstrumentAudio()`
  when it closes, as the review sheet does; play with `AVAudioPlayer`. Android: `ExoPlayer` on
  the downloaded file with `setAudioAttributes(USAGE_MEDIA / CONTENT_TYPE_MUSIC,
  handleAudioFocus = true)`: Media3 requests `AUDIOFOCUS_GAIN` when playback starts (a result is
  a song of a minute or more, not a short sound, so transient focus would be the wrong kind),
  abandons it when playback stops, pauses on a permanent loss and resumes after a transient
  one; the player is released when the screen closes.
- Cache location: iOS `Caches/AISongs/<job id>/v<n>.<ext>`; Android `cacheDir/exports/` (the
  existing FileProvider root; files there are swept after an hour, which is fine because they
  can be downloaded again). Result files are never written to backed-up storage.
- Save: both platforms let the player choose the place. iOS presents the system exporter
  (`UIDocumentPickerViewController(forExporting:asCopy: true)`); Android launches
  `ACTION_CREATE_DOCUMENT` with the file name of 2.1 and the version's MIME type and copies the
  bytes to the returned URI, then shows the toast "Saved." Nothing is shown when the picker is
  cancelled.
- Share: the system share sheet with the file and the share text (iOS `ShareSheet`, Android
  `rememberShareCopyLauncher` / `shareFile` with `EXTRA_TEXT`).
- The file is the provider's bytes, unchanged. The apps never transcode, trim or re-tag it.
- Download failure: "Couldn't load this version. Try again."
- Delete → confirmation "Delete this AI song?" with message "Its versions are removed from
  HandStrudel. Copies you saved or shared stay where you put them. Deleting doesn't give back
  the AI song it used." and a destructive **Delete AI song** → `delete`, close the screen,
  refresh list and `status`.

A `failed` job's screen shows the title **This AI song didn't work**, the failure text from
2.15, the allowance line of 2.8 when `status.available`, and **Remove** (confirmation "Remove
this from your AI songs?" → `delete`).

Posting to the feed: not in 1.0.2 (section 1.2). There is no "Post" control on this screen.

### 2.12 The library ("AI songs")

A sheet titled **AI songs** with Done, opened from the Music tab shortcut or the push link.
Layout follows `LoopShelfView` on iOS (a small uppercase section label built in the feature's
own file, surface cards, 44 pt accent circle) and `SocialScreen` with `GroupedCell` rows on
Android.

- Top line: the allowance line from 2.8, only when `status.available`.
- Rows from `list`, newest first (`ai-song-library-row-<job id>`), each → the job screen:
  - title: the style part, then " · {draft title}" when a draft with `source.id` is on this
    device. The style part is the preset's label, or for own text the text itself (one line,
    truncated);
  - subtitle by state (`ai-song-library-row-<job id>-label`): "In the making…" (queued,
    generating); the label plus " · {count} version" / "versions" (ready); "Didn't work"
    (failed);
  - trailing: the creation date, short.
- First load: a centred progress indicator. Load more rows when the list reaches its end and
  `next` is not null (a small indicator as the last row).
- Empty state (`EmptyCard` on Android): "No AI songs yet." and, when `status.available`,
  "Open a take in Private drafts and tap Make an AI song."
- Footer row **Privacy** (`ai-song-privacy`) → 2.13.
- Loading failure: "Couldn't load your AI songs. Pull to try again." (iOS `.refreshable`,
  Android the existing pull-to-refresh pattern).

While the library is open and any row is active, poll that job as in 2.10 and update the row.

### 2.13 The privacy page

Title **AI songs and privacy**. Reachable from the create page footer and the library footer,
so a player who agreed but has no AI songs can still reach it.

- The consent title, body and links, read-only.
- "You agreed on {date}." when `status.consent.accepted`, with `consent.accepted_at` as a
  medium date.
- Button **Withdraw permission** (`ai-song-withdraw`, destructive), only when accepted →
  confirmation "Withdraw permission?" with message "You'll be asked again before your next AI
  song. An AI song that hasn't been sent yet is stopped. AI songs you already made stay in your
  library until you delete them. Audio already sent to Suno can't be recalled." →
  `ai_song_withdraw_consent()`, refresh `status`, close.

### 2.14 Report a problem

From the result menu: a sheet **Report a problem** with a version picker at the top
("Version 1", …), a single-choice list and an optional note (300 characters), then
**Send report** (`ai-song-report-send`):

| Reason value | Row text |
|---|---|
| `offensive` | "It's offensive or inappropriate" |
| `copies_existing` | "It sounds like an existing song" |
| `voice` | "It uses someone's voice" |
| `other` | "Something else" |

Sent with `report`. On success: toast "Thanks. We'll take a look.", then `get` again. For every
reason except `other` the version is hidden (2.11) until the owner has looked at the report.
The AI song stays in the library; the player can delete it separately.

### 2.15 Every error, failure and empty state

Apps map the machine `code` (section 4.9) to this copy. For a code not in the table show the
server's `error` string if it is not empty, otherwise "Something went wrong. Try again." All of
these are shown inline on the page that is up (or as an alert titled "AI song" when no page is
up), never as a blocking system error.

| Code | Copy | Extra behaviour |
|---|---|---|
| `SIGNED_OUT`, `PROFILE_REQUIRED` | (none) | present sign-in, then retry once |
| `CONSENT_REQUIRED` | (none) | refresh `status`, show the consent page |
| `PLUS_REQUIRED` | see 2.7 (the free AI song is used and no membership was found) | refresh `status` |
| `PLUS_CHECK_FAILED` | "Couldn't check your HandStrudel+ membership. Try again in a moment." | |
| `AI_SONG_UNAVAILABLE` | "AI songs aren't available right now." | refresh `status` |
| `UPDATE_REQUIRED` | "Update HandStrudel to make AI songs." | refresh `status` |
| `ANOTHER_IN_PROGRESS` | "You already have an AI song in the making. You can start another when it's done." | refresh `status` |
| `STILL_IN_PROGRESS` | "This AI song is still being made. You can delete it when it's done." | |
| `ALLOWANCE_USED` | the allowance line of 2.8 after a refresh; with no `allowance` in `status`, "You've made your AI songs for this month." (the server's `error` text is not shown) | refresh `status` |
| `DAILY_CAP` | "Today's AI songs are all taken. New ones open at {time}." (no `daily_resets_at`: "… Try again tomorrow.", as in 2.5 step 2) | refresh `status` |
| `RATE_LIMITED` | "Too many tries. Try again in about an hour." | |
| `STYLE_INVALID` | "Use 3 to 120 letters, numbers and simple punctuation to describe the style." | |
| `STYLE_BLOCKED` | "That description can't be used. Describe the sound and mood, without names, links or offensive words." | |
| `VOCALS_UNAVAILABLE` | "Vocals aren't available right now. Make an instrumental instead." | refresh `status` |
| `SOURCE_TOO_SHORT` | the row 7 text of 2.4 | |
| `SOURCE_TOO_LONG` | the row 8 text of 2.4 | |
| `SOURCE_TOO_LARGE`, `SOURCE_FORMAT` | "This take's audio couldn't be prepared. Try another take." | refresh `status` (and 2.9 for `SOURCE_FORMAT`) |
| `UPLOAD_MISSING` | (none) | upload again, then `submit` again (section 4.11) |
| `NOT_FOUND` | "This AI song is no longer available." | remove it from the list |
| `TRY_AGAIN`, `INTERNAL`, `BAD_REQUEST`, network errors | "Something went wrong. Try again." | |

Device-side errors: no audio track → row 1 of 2.4; export failed for any reason → "This take's
audio couldn't be prepared. Try another take."; upload failed → 2.9.

Job failures (`job.failure`, shown on the failed job's screen and nowhere else). Only failures
that can never have reached the provider say that nothing was used:

| `failure` | Copy |
|---|---|
| `rejected` | "Suno couldn't use this take or style. Try a different style or another take." |
| `provider_error` | "Something went wrong while this AI song was being made." |
| `timeout` | "This AI song took too long and was stopped." |
| `source_invalid` | "This take's audio couldn't be read. It didn't use one of your AI songs. Try another take." |
| `daily_cap` | "Today's AI songs were all taken before this one could start. It didn't use one of your AI songs." |
| `unavailable` | "AI songs were paused before this one could start. It didn't use one of your AI songs." |
| `canceled`, `upload_expired` | "This AI song was stopped before it started. It didn't use one of your AI songs." |
| anything else | "This AI song didn't finish." |

When the job's `provider` is `fake`, "Suno" in the `rejected` line is replaced by "The test
provider".

### 2.16 Components to reuse

- iOS: `StudioPalette` through `@Environment(\.studioPalette)`, `StudioActionStyle`, the
  `StudioThemePicker` sheet layout, `LoopShelfView` rows, `ShareSheet(activityItems:onCompleted:)`,
  `SignInView`, `StoreView`, `restoreInstrumentAudio()`. `ProfileEyebrow`, the iOS `ProBadge` and
  `DraftError` are private to their files (verified): do not widen them; build the small
  equivalents inside the feature's files. Single-parameter `.onChange`, no iOS 17-only API
  without `#available` (deployment target 16.0).
- Android: `StudioSheet`, `SocialScreen`, `StudioActionButton`, `IosBorderedButton`,
  `PickerCategoryChip`, `IosSwitch`, `GroupedCell` / `GroupedHeader` / `GroupedFooter`,
  `EmptyCard`, `SocialToast`, `ProBadge`, `rememberShareCopyLauncher`,
  `SocialEntryPoints.SignInSheet`, `navigator.showNotice` / `showError`.

### 2.17 Accessibility (normative)

- Every control has a label that says what it does and for which version: "Play version 1",
  "Pause version 1", "Save version 1", "Share version 1". The progress bar is not a separate
  element; its value ("0:42 of 2:11") is the play button's accessibility value.
- Style chips expose the selected state (iOS `.isSelected` trait, Compose
  `Modifier.selectable` with `Role.RadioButton`). The own-text field's label is "Describe the
  style"; the counter is read as "{count} of {max} characters".
- The vocals switch reads "Add vocals", its state, and the footnote as its hint.
- The consent page: title is a heading; each paragraph is its own element; links have the
  link trait and say that they open the browser; the two buttons are reachable without
  scrolling to the end only if the text fits, otherwise after it (never floating over text).
- Changes are announced (iOS `UIAccessibility.post(.announcement)`, Compose `liveRegion`):
  "Preparing audio", "Uploading", "Starting", "Making your AI song", "Your AI song is ready",
  "This AI song didn't work", every inline error, and the report and save toasts.
- The waiting indicator is labelled "Making your AI song"; the label line is read as one
  element ("AI-generated, made with Suno").
- All text uses the system text styles and scales with Dynamic Type / font scale up to the
  largest accessibility sizes; every page scrolls; chips wrap to more lines instead of
  truncating; library rows grow in height.
- Touch targets are at least 44 × 44 pt (iOS) and 48 × 48 dp (Android), including the Privacy
  text buttons and the ellipsis menu.
- Text and controls meet 4.5:1 contrast on every studio theme: use the palette's primary and
  secondary text colours on surface colours, never the accent colour for body text.
- Nothing depends on colour alone: "Didn't work" and "In the making…" are words; the hidden
  version says why in text.
- With Reduce Motion (iOS) or animations disabled (Android) the page changes of the flow sheet
  cross-fade or cut instead of sliding.

## 3. Source audio

### 3.1 What is sent

Exactly the audio of the take with its saved trim, as the player hears it in the draft editor,
half-speed takes corrected to normal tempo. No video, no thumbnail, no note track, no sound
setup, no title, no caption. For an eligible take (recorded with "Include microphone" off) this
is the app's own sound only. The source file is produced on the device, uploaded to
HandStrudel's private bucket, checked by the server, passed to the provider, and deleted from
HandStrudel's storage when the job reaches `ready` or `failed`, and once more after the last
upload link for it has expired (5.10).

### 3.2 Format (decided: the server names it)

`status.source.format` is `"wav"` or `"m4a"`. Both apps MUST implement both. The default is
`"wav"`, because WAV is the only format on the research notes' list for Suno's consumer product
that both platforms can produce; the owner switches to `"m4a"` (smaller uploads) once Suno
confirms its API accepts M4A/AAC. If a client meets a format it does not know, it treats the
feature as unavailable.

| | `wav` | `m4a` |
|---|---|---|
| Content-Type | `audio/wav` | `audio/mp4` |
| Container / codec | RIFF WAVE, PCM (format tag 1), 16-bit little-endian, interleaved | MPEG-4 audio, AAC-LC, one audio track, not fragmented |
| Channels | 1 or 2 (send what the take has; do not upmix) | 1 or 2 |
| Sample rate | 44 100 or 48 000 Hz (resample to 44 100 if the take has anything else) | as exported (8 000 to 48 000 Hz) |
| Max size (`status.source.max_bytes`) | 12 582 912 bytes (12 MiB) | 5 242 880 bytes (5 MiB) |
| Typical size, 60 s stereo | 10.6 to 11.5 MB | 1 to 2 MB |

Duration: `status.source.min_seconds` (default 6) to `status.source.max_seconds` (default 60);
the server accepts up to one second over the maximum and a quarter second under the minimum to
absorb encoder rounding. Minimum file size 1 024 bytes.

### 3.3 How each platform produces it

**iOS** (new `AISongSourceAudio`, all of it off the main thread):

1. Check for sound first, without the export: load the audio tracks of
   `drafts.videoURL(for: draft)` (`AVURLAsset.loadTracks(withMediaType: .audio)`); none → the
   row 1 alert of 2.4.
2. `let export = try await drafts.makeExport(for: draft, audioOnly: true)`. This applies the
   saved trim and half-speed. Its error type is private (2.16): catch any error and show the
   generic "couldn't be prepared" copy. Keep the returned `RecordingDraftExport` alive until
   the upload has finished; it deletes its file when released.
3. Measure seconds from the exported file (`AVURLAsset(url:).load(.duration)`).
4. `m4a`: upload that file.
5. `wav`: read the M4A with `AVAudioFile(forReading:)` and write a second temporary file with
   `AVAudioFile(forWriting:settings:commonFormat:interleaved:)` using linear PCM, 16-bit,
   little-endian, the source's channel count (fail if more than 2) and its sample rate; copy in
   buffers of about 32 768 frames. If the source rate is not 44 100 or 48 000, convert with
   `AVAudioConverter` to 44 100. Release the writer before measuring the size or uploading
   (Core Audio finalises the header on release). Core Audio may put a padding chunk before
   `data`; that is valid and the server's parser walks chunks. Delete the WAV after the upload
   ends, whatever the outcome.

**Android** (new `AISongSourceAudio`, on `Dispatchers.IO` / `Default`):

1. `MediaInfo.hasAudioTrack` for a cheap early answer, then
   `DraftExport.make(context, store, draft, audioOnly = true)`; any failure → the generic copy.
2. `m4a`: upload `cacheDir/exports/HandStrudel-<uuid>.m4a`.
3. `wav`: decode that file with `MediaExtractor` + `MediaCodec` to 16-bit PCM and write a WAV
   with the existing header helper in `capture/LoopCapture.kt` (44.1 kHz stereo is what
   `AppAudioCapture` produces). Keep the header writer and the size / duration arithmetic in a
   pure-JVM class so it has unit tests; the decode loop itself cannot run on the JVM.
4. Measure seconds from the decoded frame count (`wav`) or from `MediaExtractor`'s duration
   (`m4a`).

Both: `source.bytes` in the request is the exact file size; `source.seconds` is the measured
duration.

### 3.4 Too short, too long, silent, unreadable

- No audio track: stopped on the device (2.4 row 1). Nothing is uploaded.
- Too short or too long: stopped on the device from the trim (rows 7 and 8), refused again by
  `create` (`SOURCE_TOO_SHORT`, `SOURCE_TOO_LONG`), and measured again by the server from the
  uploaded bytes at `submit`; a file whose real length or format is outside the limits makes
  the job `failed` / `source_invalid`, which counts for nothing.
- An audio track that is present but silent: not detected. The provider decides; a rejection
  comes back as `failed` / `rejected`.
- The server never transcodes. Edge functions have no media tools.

## 4. The client/server contract (version 1)

Appendix A holds one example of every request and response as a machine-readable file. The
examples in this section are the same shapes, pretty-printed.

### 4.1 Conventions

- JSON everywhere. Clients ignore fields they do not know. The value sets listed here are
  closed for contract version 1; a client that still meets an unknown `status` or `failure`
  treats the job as failed with the generic copy, and an unknown `source.format` as "not
  available".
- Timestamps are strings in UTC with milliseconds and `Z`, exactly like JavaScript's
  `toISOString()`: `2026-12-10T18:04:00.000Z`. The SQL side formats with
  `to_char(ts at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.MS"Z"')`.
- UUIDs are lowercase in responses. The server lowercases what it receives; clients compare
  ids case-insensitively (iOS `uuidString` and Android draft folders are uppercase).
- Durations are JSON numbers in seconds; sizes are integers in bytes.
- Authentication is the player's Supabase session (`Authorization: Bearer <access token>`),
  sent the way each app already calls functions and RPCs. On Android use
  `AuthSession.functionsFor(accountId)` so a job is never created or read as another account; on
  iOS pin the `FunctionsClient` to the account as `VideoUploader` does.
- The apps never call Suno and never receive a Suno URL, key or identifier.
- Job objects are built by one SQL function (`ai_song_internal.job_json`) and carry exactly the
  keys of 4.5. No table column reaches a client any other way.

### 4.2 `ai_song_status` (RPC, availability and allowance)

`POST {SUPABASE_URL}/rest/v1/rpc/ai_song_status`, callable signed-out (anon key) and signed-in.

Request:

```json
{ "p_platform": "ios", "p_build": 44, "p_contract": 1, "p_region": "US" }
```

- `p_platform`: `"ios"` or `"android"`.
- `p_build`: the integer build (iOS `CFBundleVersion`, Android `versionCode`); send 0 if it
  cannot be read.
- `p_contract`: `1`.
- `p_region`: the device's two-letter region in upper case (iOS `Locale.current.region?.identifier`,
  Android `Locale.getDefault().country`), or `null`. It is a best-effort, client-declared value.

Signed out, not available (exactly these four keys; this is the shipped answer):

```json
{ "contract": 1, "available": false, "signed_in": false, "library": false }
```

Signed out, available (exactly these eight keys):

```json
{
  "contract": 1, "available": true, "signed_in": false, "library": false,
  "daily_capacity": "open", "daily_resets_at": "2026-12-11T00:00:00.000Z",
  "source": { "format": "wav", "content_type": "audio/wav", "min_seconds": 6, "max_seconds": 60, "max_bytes": 12582912 },
  "copy": { "label": "AI-generated · Made with Suno", "button_note": "AI-generated with Suno", "…": "…" }
}
```

Signed in (always all of these keys, whether or not `available` is true; `free_remaining` and
`plus_active` since 20261207000200, 15.12):

```json
{
  "contract": 1,
  "available": true,
  "signed_in": true,
  "library": true,
  "requires_plus": false,
  "free_remaining": 0,
  "plus_active": false,
  "consent": {
    "version": 1,
    "accepted": true,
    "accepted_at": "2026-12-10T18:03:11.000Z",
    "title": "Before you make an AI song",
    "body": ["AI songs are made by Suno, a separate company that makes music with AI.", "…"],
    "agree": "I'm 18 or older. Send my takes to Suno",
    "links": [
      { "label": "Suno Terms of Service", "url": "https://suno.com/terms-of-service" },
      { "label": "Suno Privacy Notice", "url": "https://suno.com/privacy" },
      { "label": "HandStrudel Privacy Policy", "url": "https://handstrudel.com/privacy" }
    ]
  },
  "allowance": { "limit": 3, "used": 1, "remaining": 2, "resets_at": "2027-01-01T00:00:00.000Z" },
  "daily_capacity": "open",
  "daily_resets_at": "2026-12-11T00:00:00.000Z",
  "active_job": null,
  "vocals": false,
  "save": true,
  "share": true,
  "source": { "format": "wav", "content_type": "audio/wav", "min_seconds": 6, "max_seconds": 60, "max_bytes": 12582912 },
  "style": {
    "text_min": 3,
    "text_max": 120,
    "presets": [ { "id": "lofi", "label": "Lo-fi" }, { "id": "pop", "label": "Pop" } ]
  },
  "copy": {
    "label": "AI-generated · Made with Suno",
    "share_text": "AI-generated song made with HandStrudel and Suno.",
    "file_suffix": "Made with Suno",
    "button_note": "AI-generated with Suno",
    "send_note": "Sends this take's sound to Suno.",
    "create_note": "Suno makes a new AI version inspired by your take. …",
    "vocals_note": "Off makes an instrumental. On, the AI version can include sung vocals.",
    "waiting_note": "Suno is working on it. This usually takes a few minutes.",
    "rights_note": "For personal use. AI songs are generated by Suno and can differ from what you played.",
    "plus_note": "Make up to {limit} AI songs a month, inspired by your takes. …"
  },
  "poll_seconds": 5
}
```

When an AI song is in the making, `active_job` is

```json
{ "id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "source_id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "created_at": "2026-12-10T18:04:00.000Z" }
```

Field meanings:

| Field | Meaning |
|---|---|
| `available` | the caller may start AI songs right now (section 5.4 gives the exact rule) |
| `library` | this build is supported, serving results is enabled, and the caller has at least one AI song that was queued and is not deleted |
| `requires_plus` | the feature needs HandStrudel+ beyond the free creations; the server checks it at `create` |
| `free_remaining` | (15.12, additive) the free AI songs this account can still make without HandStrudel+: `max(0, min(free − made, free + slack − sent))` over the account's whole life, where `made` is its AI songs that were queued and have not failed (deleted ones included, whether made with HandStrudel+ or not), `sent` its jobs sent to the provider whatever their outcome, `free` the server's `free_creations` (1) and `slack` its `failure_slack`. 0 whenever `requires_plus` is false. Only in the signed-in answer; missing reads as 0 |
| `plus_active` | (15.12, additive) true when the server's newest HandStrudel+ lookup for this account, in the last 24 hours, found it. Display only: false means "not seen", never "no membership"; only `create` decides. Only in the signed-in answer; missing reads as false |
| `consent.accepted` | the caller's newest consent event is an agreement to the current `consent.version`; `accepted_at` is its time, else null |
| `allowance.limit` | AI songs per UTC month (for a caller without HandStrudel+ while `requires_plus` is true, `create` honours `min(free_remaining, allowance.remaining)`) |
| `allowance.used` | the caller's jobs queued this UTC month whose status is `queued`, `generating` or `ready` (deleted ones included) |
| `allowance.remaining` | `max(0, min(limit − used, limit + slack − sent))`, where `sent` is the caller's jobs that were sent to the provider this month whatever their outcome and `slack` is the server's `failure_slack`. It is the number `create` will honour |
| `allowance.resets_at` | the first instant of the next UTC month |
| `daily_capacity`, `daily_resets_at` | `"open"`, or `"full"` when the global cap for the current UTC day is reached; the first instant of the next UTC day |
| `active_job` | the caller's job that is `queued` or `generating`, or null; `source_id` may be null |
| `vocals`, `save`, `share` | whether the vocals switch, the Save control and the Share control are offered |
| `source`, `style` | limits and presets; `max_bytes` matches `format` |
| `copy` | the strings of 2.1 |
| `poll_seconds` | how often to call `get` while a job is watched |

Decoding rules for the clients:

- `contract`, `available`, `signed_in` and `library` are required. An answer without them, or
  any failure of the call (network, HTTP error, `PGRST202` because the migration is not
  applied, a body that does not decode), is "no answer" (2.2).
- When `available` is true, `source` must decode with a known `format`, and for a signed-in
  caller `consent`, `allowance`, `style` and `daily_capacity` must decode; otherwise treat the
  answer as `available: false`.
- `consent` decodes when `version` and `accepted` are present and `body` is an array of strings
  of which at least one is not blank; otherwise it does not decode (so a signed-in answer reads
  as `available: false`). A missing or blank `title` or `agree` uses its default ("Before you
  make an AI song", "I'm 18 or older. Send my takes to Suno"); `links` defaults to none and a
  link without `label` or `url` is dropped; `accepted_at` may be null. `allowance` decodes only
  with `limit`, `used`, `remaining` and `resets_at` all present.
- `copy` keys fall back one by one (2.1): a key whose value is missing, null, not a string or
  blank uses its default and the other keys keep the server's text. `save` and `share` default
  to false, `vocals` to false, `requires_plus` to true, `poll_seconds` to 5 when missing.
  `free_remaining` defaults to 0 when missing, null or not a non-negative integer, and
  `plus_active` to false when missing or not a boolean (an older server, or a signed-out answer).
- `style` decodes when `presets` is an array; a preset without a string `id` and `label` is
  dropped, and a missing `text_min` or `text_max` is 3 or 120. `active_job` needs only `id`;
  its `created_at` may be missing.
- Arrays decode item by item everywhere: one link, preset, version or job that does not
  decode is dropped and its neighbours are kept; it never empties the array or fails the
  answer.
- Job objects (4.5), in every answer: only `id` is required. A missing `status` reads as
  `failed` (as an unknown one does, 4.1), a missing `style` or `style.label` as "Your own",
  `provider` as `suno`, `instrumental` as true; `created_at`, `finished_at` and `source` may be
  missing. A version needs only an integer `n`. In a `create` answer, `upload` needs `url`
  (else there is no upload); `method` defaults to `PUT`, a header whose value is not a string
  (a number, boolean, null, object or array) or is a blank string is left out, its neighbours
  are kept, and `expires_at` may be missing (the link is then not treated as expired). In a `list`
  answer `jobs` must be an array.
- If the function meets an unexpected error it answers the four-key object with the caller's
  `signed_in`, never an error.

### 4.3 Consent RPCs (signed-in only)

`ai_song_accept_terms(p_version integer, p_platform text default null) returns jsonb`

```json
{ "p_version": 1, "p_platform": "android" }
```

→ `{ "version": 1, "accepted": true, "accepted_at": "2026-12-10T18:03:11.000Z" }`.
Errors: `42501` with message `SIGN_IN_REQUIRED` when signed out; `22023` with message
`CONSENT_VERSION` when `p_version` is not the current version (refresh `status` and show the
new text). Calling it again while the newest event is already an agreement to the current
version adds nothing and returns the first `accepted_at`.

`ai_song_withdraw_consent() returns void`: records a withdrawal. Idempotent. A job that has not
been sent to the provider yet is stopped at the gate (`failed` / `canceled`); a job that was
already sent runs to its end; finished AI songs stay.

### 4.4 `ai-songs` (edge function): envelope

`POST {SUPABASE_URL}/functions/v1/ai-songs`, `Content-Type: application/json`, body
`{ "v": 1, "action": "<name>", … }`.

- Success: HTTP 200 and the action's object.
- Failure: a non-2xx status and `{ "error": "<English sentence>", "code": "<CODE>" }`. Every
  failure has a `code` (section 4.9). The `error` text is safe to show.
- `OPTIONS` answers with the same CORS headers as the other functions.

### 4.5 The job object

```json
{
  "id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11",
  "status": "ready",
  "failure": null,
  "provider": "suno",
  "created_at": "2026-12-10T18:04:00.000Z",
  "finished_at": "2026-12-10T18:06:41.000Z",
  "style": { "preset": "lofi", "label": "Lo-fi", "text": null },
  "instrumental": true,
  "source": { "kind": "draft", "id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "seconds": 42.5 },
  "versions": [
    {
      "n": 1, "content_type": "audio/mpeg", "ext": "mp3", "bytes": 3145728, "seconds": 131.2, "reported": false,
      "url": "https://<account>.r2.cloudflarestorage.com/<bucket>/ai-songs/<job id>/v1.mp3?X-Amz-…",
      "url_expires_at": "2026-12-10T18:21:41.000Z"
    },
    { "n": 2, "content_type": "audio/mpeg", "ext": "mp3", "bytes": 3009912, "seconds": 127.9, "reported": true, "url": null, "url_expires_at": null }
  ]
}
```

| Field | Type | Notes |
|---|---|---|
| `status` | `"awaiting_upload"`, `"queued"`, `"generating"`, `"ready"`, `"failed"` | section 4.8 |
| `failure` | null unless `status` is `"failed"`: `"canceled"`, `"upload_expired"`, `"source_invalid"`, `"daily_cap"`, `"rejected"`, `"provider_error"`, `"timeout"`, `"unavailable"` | copy in 2.15 |
| `provider` | `"suno"` or `"fake"` | chooses the built-in test labels (2.1) |
| `finished_at` | timestamp or null | set when the job became `ready` or `failed` |
| `style.preset` | preset id or null | null for own text |
| `style.label` | string | the preset's label, or `"Your own"` |
| `style.text` | string or null | the player's own text; null for presets and after deletion |
| `source.kind` | `"draft"` | the only kind in version 1 |
| `source.id` | UUID or null | the draft's id, as sent by the client |
| `versions` | array, empty unless `ready`; 1 to 4 items ordered by `n` | only versions that are in HandStrudel's storage |
| `versions[].content_type` / `ext` | `audio/mpeg`/`mp3`, `audio/wav`/`wav`, `audio/mp4`/`m4a` | decided from the file's bytes |
| `versions[].seconds` | number or null | |
| `versions[].reported` | boolean | true while a report with a reason other than `other` is open for this version |
| `versions[].url`, `url_expires_at` | string or null | non-null only in the answer to `get`, for a `ready` job, for versions that are not `reported` and whose `playback.kind` is `"audio"`; valid 15 minutes; a plain `GET` returns the file |
| `versions[].playback` | object | additive (15.10): `kind` is `"audio"` (the file at `url`, as in 1.0.2) or `"embed"` (no file: play it in the provider's embed player); `embed_url` is `https://suno.com/embed/<clip id>` for an embed version that is not `reported`, else null |
| `versions[].clip_id` | string or null | the provider's id of this version (Suno's clip id); null for audio versions and for a reported version (the player link could be rebuilt from it) |
| `versions[].title`, `style` | string or null | the provider's title and style tags, for display |
| `versions[].song_url` | string or null | the song's public page on suno.com (`https://suno.com/song/<clip id>`), for Share only; null when `reported` |
| `versions[].cover_image_url` | string or null | Suno's cover image (`https://cdn2.suno.ai/...`) |

**Embed versions (additive change to contract 1, 15.10).** A Suno song is not downloaded: Suno
does not let apps stream or download it (6.8). For such a version `content_type`, `ext` and
`bytes` are null, `url` stays null, and the apps play `playback.embed_url` in a web view (Suno's
own player; the song is public on Suno). An app that predates 1.0.3 decodes the new keys as
unknown and sees a version without a link. The fake provider still answers `"audio"` versions,
and `"embed"` ones for the `fake-embed` scenario. Fixture: `get_response_ready_embed` (Appendix A).

```json
{ "n": 1, "content_type": null, "ext": null, "bytes": null, "seconds": 55.16, "reported": false,
  "url": null, "url_expires_at": null,
  "playback": { "kind": "embed", "embed_url": "https://suno.com/embed/c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b" },
  "clip_id": "c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b", "title": "HandStrudel AI song", "style": "lo-fi, warm keys",
  "song_url": "https://suno.com/song/c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b",
  "cover_image_url": "https://cdn2.suno.ai/image_c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b.jpeg" }
```

### 4.6 Actions

#### `create`: reserve an AI song and get an upload URL

```json
{
  "v": 1, "action": "create",
  "request_id": "7f1e2d3c-4b5a-4c6d-8e9f-0a1b2c3d4e5f",
  "platform": "ios", "build": 44, "region": "US",
  "style": { "preset": "lofi" },
  "instrumental": true,
  "source": { "kind": "draft", "id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "format": "wav", "bytes": 7497644, "seconds": 42.5 }
}
```

- `request_id`: a UUID the client makes for this attempt. It is the idempotency key (4.11).
- `style`: exactly one of `{ "preset": "<id>" }` or `{ "text": "<own words>" }`.
- `instrumental`: `true` = no vocals.
- `source.id` and `region` may be null.

Response:

```json
{
  "job": { "id": "0b6f…", "status": "awaiting_upload", "failure": null, "provider": "suno", "…": "…", "versions": [] },
  "upload": {
    "method": "PUT",
    "url": "https://<account>.r2.cloudflarestorage.com/<bucket>/ai-songs/<job id>/source.wav?X-Amz-…",
    "headers": { "Content-Type": "audio/wav", "Content-Length": "7497644", "If-None-Match": "*" },
    "expires_at": "2026-12-10T18:14:00.000Z"
  }
}
```

Rules, in the order the server applies them (the first that fails is the answer):

1. Not signed in → `SIGNED_OUT`. Malformed body → `BAD_REQUEST`. `v` is not `1` →
   `UPDATE_REQUIRED`. Own text that fails the shape rule of 2.8 → `STYLE_INVALID`. (These four
   apply to every call, replays included.)
2. **Replay.** If a job exists for this account and `request_id`: when it was deleted →
   `NOT_FOUND`; otherwise return it and skip every other rule. `upload` is a fresh URL while
   the job is `awaiting_upload` and null otherwise. The request's other values are ignored.
3. The cheap refusals, in this order, before anything outside the database is asked:
   contract version 1 retired → `UPDATE_REQUIRED`; the feature is not available to this caller
   → `AI_SONG_UNAVAILABLE`; no finished profile → `PROFILE_REQUIRED`; no current agreement →
   `CONSENT_REQUIRED`; vocals asked but switched off → `VOCALS_UNAVAILABLE`; wrong
   `source.kind` or `format` → `SOURCE_FORMAT`; `bytes` outside the limits →
   `SOURCE_TOO_LARGE`; `seconds` outside the limits → `SOURCE_TOO_SHORT` / `SOURCE_TOO_LONG`;
   unknown preset → `STYLE_INVALID`; own text on the block list → `STYLE_BLOCKED`; a job
   `queued` or `generating` → `ANOTHER_IN_PROGRESS`; too many reservations in the last hour →
   `RATE_LIMITED`; the month used up (4.2) → `ALLOWANCE_USED`; today full → `DAILY_CAP`.
4. The provider is not ready, or storage is not configured → `AI_SONG_UNAVAILABLE`.
5. HandStrudel+ is required **and the caller has no free creation left** (15.12): too many
   membership lookups in the last hour → `RATE_LIMITED`; RevenueCat could not be asked →
   `PLUS_CHECK_FAILED`; no membership → `PLUS_REQUIRED`. With a free creation left RevenueCat is
   not asked.
6. Rule 3 again inside one transaction under the caller's lock, then, while HandStrudel+ is
   required and rule 5 did not confirm it, the free creations again (none left →
   `PLUS_REQUIRED`; when another request took the free creation after rule 3, rule 5 runs once
   and rule 6 again); then the caller's earlier reservations still `awaiting_upload` are closed
   as `failed` / `canceled` and the job row is inserted.

A reservation holds nothing: not a unit of the month, not a place in the day. Both are taken at
`submit`. The `DAILY_CAP` answer of `create` is an early warning, not a guarantee.

#### `submit`: the upload is done, start the AI song

```json
{ "v": 1, "action": "submit", "id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11" }
```

Response: `{ "job": { … } }`.

- Not the caller's job, or deleted → `NOT_FOUND`.
- Status is not `awaiting_upload` → the job as it is (this makes `submit` idempotent). This
  holds for a `ready` job also while `library_enabled` is false (where `get` answers
  `NOT_FOUND`); `submit` never carries links.
- The uploaded object is not in storage → `UPLOAD_MISSING` (HTTP 409); the job stays
  `awaiting_upload`.
- Storage could not be read → `TRY_AGAIN` (HTTP 503); the job stays `awaiting_upload`.
- The stored object is not what was declared (size, type, wrong container, not PCM 16-bit or
  AAC in MPEG-4, real duration outside the limits) → HTTP 200 with the job `failed` /
  `source_invalid`.
- The reservation is older than 30 minutes → HTTP 200 with the job `failed` / `upload_expired`.
- The feature was switched off or paused meanwhile → the job becomes `failed` / `unavailable`
  and the answer is `AI_SONG_UNAVAILABLE`.
- The agreement was withdrawn or its version changed meanwhile → `failed` / `canceled`,
  answer `CONSENT_REQUIRED`.
- Today's last place went to someone else meanwhile → `failed` / `daily_cap`, answer
  `DAILY_CAP` (HTTP 429).
- Otherwise the job becomes `queued`, the server starts working on it after answering, and the
  job is returned with status `queued`.

After any error answer other than `UPLOAD_MISSING` and `TRY_AGAIN` the attempt is over: the
client refreshes `status` and uses a new request id next time.

#### `get`: one job, with playable URLs

```json
{ "v": 1, "action": "get", "id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11" }
```

Response: `{ "job": { … } }`. For a `ready` job every version that is not `reported` carries
`url` and `url_expires_at`. For a `queued` or `generating` job the call also nudges the server
to check on the provider if a check is due, so polling `get` keeps a watched job moving even
where the scheduler is not set up. Errors: `NOT_FOUND`, `TRY_AGAIN`.

#### `list`: the caller's AI songs

```json
{ "v": 1, "action": "list", "limit": 20, "before": null }
```

Response:

```json
{ "jobs": [ { "…": "…" } ], "next": "2026-12-10T18:04:00.000Z|0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11" }
```

- Jobs that were ever `queued` and are not deleted, newest first (`created_at` descending, then
  `id` descending). Reservations that never got past `awaiting_upload` are not listed.
- `limit` 1 to 50, default 20. `next` is an opaque cursor, or null on the last page; pass it
  back as `before`. The server accepts only its own cursor shape
  (`^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z\|[0-9a-f-]{36}$`) holding a real UTC time
  from the year 2000 on; anything else (including a date that does not exist, such as
  February 30) → `BAD_REQUEST`.
- URLs are always null in `list`.

#### `delete`: remove an AI song (or abandon an upload)

```json
{ "v": 1, "action": "delete", "id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11" }
```

Response: `{ "deleted": true }`.

- `ready` or `failed`: the stored files are deleted, the player's own style text is erased,
  and the job disappears from `list`. A deleted `ready` job still counts in `allowance.used`.
- `awaiting_upload`: the reservation is closed as `failed` / `canceled`.
- `queued` or `generating` → `STILL_IN_PROGRESS` (HTTP 409).
- Already deleted → `{ "deleted": true }`. Not the caller's → `NOT_FOUND`.

#### `report`: flag a version

```json
{ "v": 1, "action": "report", "id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "version": 1, "reason": "offensive", "note": null }
```

Response: `{ "reported": true }`. `reason` is `offensive`, `copies_existing`, `voice` or
`other`; `note` is null or up to 300 characters and may not contain U+0000. Only `ready` jobs of the caller and versions
that exist; a second report of the same version by the same player replaces the first and
opens it again. Errors: `NOT_FOUND`, `BAD_REQUEST`.

### 4.7 The upload itself

`PUT` the file to `upload.url` with exactly the three headers in `upload.headers` (they are
part of the signature) and the raw file as the body. The URL is valid for 10 minutes and can
create the object once.

| Storage answer | Meaning | Client action |
|---|---|---|
| 200 or 201 | stored | call `submit` |
| 412 | the object already exists (an earlier try got through) | call `submit` |
| 403, or any answer after `expires_at` | the URL expired | call `create` again with the same `request_id` for a fresh URL, then `PUT` again (once) |
| anything else, or a network failure | not stored | `PUT` again once; then show the upload error and keep the `request_id` |

### 4.8 Status values and transitions

```
                 submit ok                 provider accepted          a version is stored and
awaiting_upload ───────────► queued ───────────────────────► generating ──── none is pending ──► ready
      │                        │                                  │
      │ canceled               │ rejected                         │ rejected
      │ upload_expired         │ provider_error                   │ provider_error
      │ source_invalid         │ unavailable                      │ timeout
      │ unavailable            │ canceled                         │
      │ daily_cap              ▼                                  ▼
      └──────────────────────► failed ◄───────────────────────────┘
```

- `ready` and `failed` are final. Nothing leaves them.
- **A stored version wins.** A job that runs out of time, or whose provider reports failure,
  after at least one version is in HandStrudel's storage becomes `ready` with what it has.
- Deletion is separate from status: a deleted job is simply no longer returned.
- A job is `awaiting_upload` for at most 30 minutes and `queued` + `generating` together for at
  most `generation_timeout_minutes` (default 20) after it was queued; the server closes it
  (`upload_expired`, `timeout` or `ready`) at the next check, including the checks that
  `ai_song_status`, `create`, `submit` and `get` make for the caller's own jobs.

### 4.9 Error codes

| HTTP | `code` | Meaning | Returned by |
|---|---|---|---|
| 400 | `BAD_REQUEST` | body is not what the action needs, including a body over 4 096 bytes (with or without `Content-Length`), a string the database cannot store (U+0000 anywhere, any control character in `source.kind` or `source.format`) and a cursor that is not a real date | all |
| 401 | `SIGNED_OUT` | no session or an invalid one | all |
| 403 | `PROFILE_REQUIRED` | the account has no finished profile (username and accepted terms) | create |
| 403 | `CONSENT_REQUIRED` | no agreement to the current disclosure version | create, submit |
| 403 | `PLUS_REQUIRED` | HandStrudel+ is required, the account has used its free creations (`free_remaining` 0) and RevenueCat does not show the membership | create |
| 404 | `NOT_FOUND` | no such job for this account | create (replay of a deleted job), submit, get, delete, report |
| 405 | `BAD_REQUEST` | not a POST | all |
| 409 | `UPDATE_REQUIRED` | this contract version is no longer or not yet served | all |
| 409 | `ANOTHER_IN_PROGRESS` | the caller already has a job `queued` or `generating` | create |
| 409 | `STILL_IN_PROGRESS` | the job cannot be deleted while it is being made | delete |
| 409 | `UPLOAD_MISSING` | the source file is not in storage | submit |
| 413 | `SOURCE_TOO_LARGE` | declared size over `max_bytes` (or under 1 024) | create |
| 422 | `SOURCE_TOO_SHORT`, `SOURCE_TOO_LONG` | declared duration outside the limits | create |
| 422 | `SOURCE_FORMAT` | `source.kind` is not `draft`, or `format` is not the one the server asks for | create |
| 422 | `STYLE_INVALID` | unknown preset, both or neither of preset and text, or text outside the shape rule | create |
| 422 | `STYLE_BLOCKED` | own text matches the block list | create |
| 422 | `VOCALS_UNAVAILABLE` | vocals requested while switched off | create |
| 429 | `ALLOWANCE_USED` | the month's AI songs or tries are used up | create |
| 429 | `DAILY_CAP` | global cap for today reached | create, submit |
| 429 | `RATE_LIMITED` | too many reservations or membership lookups in the last hour | create |
| 503 | `AI_SONG_UNAVAILABLE` | the feature is off or paused for this caller, or the provider is not ready | create, submit |
| 503 | `PLUS_CHECK_FAILED` | HandStrudel+ is required and RevenueCat could not be asked | create |
| 503 | `TRY_AGAIN` | a temporary storage problem | submit, get |
| 500 | `INTERNAL` | anything else; the message is fixed and generic | all |

`get`, `list`, `delete` and `report` keep working while the feature is switched off, so players
can reach and delete what they made. `list` returns no jobs and `get` answers `NOT_FOUND` for
ready jobs when the owner has also disabled serving results (`library_enabled = false`).

### 4.10 Idempotency, in one place

| Step | Key | What a repeat does |
|---|---|---|
| `create` | (account, `request_id`), unique in the database | returns the same job; never reserves twice |
| upload | the object key plus `If-None-Match: *` | 412, treated as success |
| `submit` | job id and its status | returns the job; verification and queueing happen once |
| calling the provider | `submit_started_at`, stamped by the gate before the call; the job id passed as the provider's idempotency or reference value where the provider has one | a call whose outcome is unknown is never repeated blindly (section 6.5) |
| storing a result | the provider's own id of the result, unique per job, mapped once to `n`; a write-once object key | no duplicate versions, and `n` never changes meaning between polls |
| finishing a job | one SQL function that only acts on a job that is not finished | a late or duplicate finish changes nothing |
| the push | `dedupe_key = 'ai_song:<job id>'` | one push per job |
| `delete`, `report`, consent | naturally idempotent | |

### 4.11 What the client does to make one AI song (normative)

```
0. The tap order of 2.5 has passed: eligible, signed in, status fresh and available,
   no active job, capacity open, remaining > 0, consent accepted, Plus page passed (or
   skipped because `free_remaining > 0`).

attempt.requestId = new UUID
  // A new one: each time the flow sheet is presented; whenever the style, the vocals switch
  // or the take changes; after any attempt whose job reached queued or failed; after any
  // error answer of submit other than UPLOAD_MISSING and TRY_AGAIN; and when the exported
  // file is gone. Otherwise keep it for retries.

1. file = export the source in status.source.format                      "Preparing audio…"
   stop with the device-side copy if bytes > max_bytes or seconds are outside the limits
2. r = create(requestId, platform, build, region, style, instrumental, source)   "Uploading…"
   network failure, timeout or HTTP 5xx without a code → retry with the same requestId
   after 1 s and after 3 s, then show the generic error
   SOURCE_FORMAT → once: refresh status, new requestId, go to step 1
3. if r.job.status == "awaiting_upload":
      PUT file (section 4.7)
      s = submit(r.job.id)                                               "Starting…"
        UPLOAD_MISSING            → go to step 2 once
        TRY_AGAIN / network       → retry after 1 s, 2 s, 4 s, then show the generic error
        any other error           → show its copy, refresh status, the attempt is over
      job = s.job
   else job = r.job             // a replay of an attempt that already got further
4. job.status is queued, generating or ready → show the job screen, refresh status
   job.status is failed                      → show the failure copy inline, the attempt is over
```

Request timeouts: 30 s for function calls; the upload may take as long as the platform's
upload timeout allows (use the same settings as the video upload).

A retry with the same request id must upload the same file: the upload link is bound to the
byte count that was declared first. Keep the exported file until the attempt ends.

Cancel (2.9) during steps 1 to 3 before `submit`: stop the work, call `delete` for `r.job.id`
if `create` had answered, drop the request id.

## 5. Data model

All of this is `supabase/migrations/20261206000000_ai_songs.sql` (backend workstream). The apps
never read or write these tables; they use only the RPCs of 4.2 and 4.3 and the `ai-songs`
function.

### 5.1 Rules for the migration

- Follow the house style of the existing migrations: lowercase SQL, `language plpgsql security
  definer set search_path = ''`, every name schema-qualified, `raise exception '<CODE>' using
  errcode = 'P0001'` for business refusals.
- Every table: `enable row level security`, `revoke all … from public, anon, authenticated`,
  `grant all … to service_role`, and **no policies**. Client roles have no path to the tables.
- Every function: `revoke all on function … from public, anon, authenticated`, then grant
  execute only to the roles named below.
- Do not create, replace or drop anything that another branch also defines:
  `claim_push_notifications` (android/1.0.2 redefines it), `publish_screened_video`,
  `feed_videos`, `push_internal.enqueue`, `push_internal.wants`, `moderation_report_digest`,
  the usage-analytics functions and constraint, and do not use the names `app_config*` or
  `instrument_generations`.
- The migration must apply on a database that has the migrations of `release/1.0.2`, of
  `android/1.0.2` or of both. It depends only on `public.profiles`,
  `public.account_is_banned(uuid)`, `comment_internal.blocked_patterns`,
  `push_internal.enqueue(...)`, `public.notifications`, `vault`, `pg_cron` and `pg_net`, all of
  which exist on both (verified).
- Its timestamp is later than everything on `release/1.0.2`, but `android/1.0.2` (20261201…)
  and `release/1.0.3` (20261122…, 20261123…) carry migrations with earlier stamps that may not
  be applied yet where this one already is (verified that those files exist). `supabase/README.md`
  gets a note: check `supabase migration list` first, and apply earlier-stamped pending
  migrations with `supabase db push --include-all`. (CLI behaviour recalled, not run here;
  Appendix B.)

### 5.2 Tables

```sql
create schema if not exists ai_song_internal;
revoke all on schema ai_song_internal from public, anon, authenticated;

-- One row. Everything the owner can change without a release.
create table public.ai_song_settings (
  id boolean primary key default true check (id),
  enabled boolean not null default false,
  provider text not null default 'none' check (provider in ('none', 'fake', 'suno')),
  tester_ids uuid[] not null default '{}',
  paused_reason text check (char_length(paused_reason) between 1 and 40),
  paused_at timestamptz,
  breaker_failures integer not null default 5 check (breaker_failures between 0 and 100),
  ios_enabled boolean not null default true,
  android_enabled boolean not null default true,
  min_ios_build integer not null default 0,
  min_android_build integer not null default 0,
  min_contract integer not null default 1 check (min_contract >= 1),
  blocked_regions text[] not null default '{}',
  requires_plus boolean not null default false,
  plus_counts_promotional boolean not null default false,
  monthly_allowance integer not null default 3 check (monthly_allowance between 0 and 1000),
  failure_slack integer not null default 2 check (failure_slack between 0 and 1000),
  daily_global_cap integer not null default 20 check (daily_global_cap between 0 and 100000),
  hourly_attempts integer not null default 6 check (hourly_attempts between 1 and 1000),
  allow_vocals boolean not null default false,
  allow_save boolean not null default true,
  allow_share boolean not null default true,
  library_enabled boolean not null default true,
  source_format text not null default 'wav' check (source_format in ('wav', 'm4a')),
  min_source_seconds integer not null default 6 check (min_source_seconds between 1 and 59),
  max_source_seconds integer not null default 60 check (max_source_seconds between 2 and 60),
  check (min_source_seconds < max_source_seconds),
  generation_timeout_minutes integer not null default 20 check (generation_timeout_minutes between 2 and 120),
  poll_seconds integer not null default 5 check (poll_seconds between 3 and 30),
  result_retention_days integer check (result_retention_days >= 1),
  consent_version integer not null default 1 check (consent_version >= 1),
  consent_text jsonb not null default $json${
    "title": "Before you make an AI song",
    "body": [
      "AI songs are made by Suno, a separate company that makes music with AI.",
      "When you make an AI song, HandStrudel sends Suno the sound of the take you pick and the style you choose. Suno gets everything that can be heard in that take. Your name, email and account are not sent.",
      "Suno returns new recordings that are generated by AI. They are inspired by your take; they are not your original performance, and they can differ from what you played.",
      "Suno may keep the audio it receives and may use it to improve its AI, under its own terms. Once a take has been sent, HandStrudel can't take it back.",
      "Only send music you played yourself. Don't send other people's songs or voices.",
      "AI songs are for personal use. Each one is labelled as AI-generated and credited to Suno when you play or share it.",
      "You must be 18 or older to use AI songs. You can withdraw this permission at any time: open Make an AI song or AI songs and tap Privacy. That stops new AI songs but can't recall audio already sent."
    ],
    "agree": "I'm 18 or older. Send my takes to Suno",
    "links": [
      { "label": "Suno Terms of Service", "url": "https://suno.com/terms-of-service" },
      { "label": "Suno Privacy Notice", "url": "https://suno.com/privacy" },
      { "label": "HandStrudel Privacy Policy", "url": "https://handstrudel.com/privacy" }
    ]
  }$json$::jsonb,
  copy jsonb not null default $json${
    "label": "AI-generated · Made with Suno",
    "share_text": "AI-generated song made with HandStrudel and Suno.",
    "file_suffix": "Made with Suno",
    "button_note": "AI-generated with Suno",
    "send_note": "Sends this take's sound to Suno.",
    "create_note": "Suno makes a new AI version inspired by your take. It can sound different from what you played. It usually takes a few minutes and comes back as one or two versions.",
    "vocals_note": "Off makes an instrumental. On, the AI version can include sung vocals.",
    "waiting_note": "Suno is working on it. This usually takes a few minutes.",
    "rights_note": "For personal use. AI songs are generated by Suno and can differ from what you played.",
    "plus_note": "Make up to {limit} AI songs a month, inspired by your takes. A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro."
  }$json$::jsonb,
  updated_at timestamptz not null default now()
);

-- Every disclosure text that was ever in force, so an agreement's hash can be shown as text.
create table public.ai_song_consent_texts (
  version integer not null,
  text_sha256 text not null,
  body jsonb not null,
  first_seen_at timestamptz not null default now(),
  primary key (version, text_sha256)
);

create function ai_song_internal.consent_hash(p_text jsonb) returns text
language sql immutable set search_path = '' as $$
  select encode(sha256(convert_to(p_text::text, 'UTF8')), 'hex')
$$;

create function ai_song_internal.record_consent_text() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
  insert into public.ai_song_consent_texts (version, text_sha256, body)
  values (new.consent_version, ai_song_internal.consent_hash(new.consent_text), new.consent_text)
  on conflict do nothing;
  return new;
end
$$;
create trigger ai_song_record_consent_text after insert or update of consent_version, consent_text
  on public.ai_song_settings for each row execute function ai_song_internal.record_consent_text();

insert into public.ai_song_settings default values;

create table public.ai_song_presets (
  id text primary key check (id ~ '^[a-z0-9_]{1,24}$'),
  label text not null check (char_length(label) between 1 and 24),
  prompt text not null check (char_length(prompt) between 3 and 200),
  position integer not null default 0,
  enabled boolean not null default true
);
insert into public.ai_song_presets (id, label, prompt, position) values
  ('lofi', 'Lo-fi', 'lo-fi hip hop, mellow, warm tape, dusty drums, relaxed', 1),
  ('pop', 'Pop', 'modern pop, catchy, polished, bright synths, punchy drums', 2),
  ('rock', 'Rock', 'indie rock, electric guitars, live drums, energetic, anthemic', 3),
  ('house', 'House', 'house, four-on-the-floor, bright piano chords, uplifting, dance', 4),
  ('synthwave', 'Synthwave', 'synthwave, retro 80s synths, driving bass, neon, nostalgic', 5),
  ('acoustic', 'Acoustic', 'acoustic folk, fingerpicked guitar, warm, intimate, organic', 6),
  ('cinematic', 'Cinematic', 'cinematic orchestral score, sweeping strings, epic, emotional', 7),
  ('ambient', 'Ambient', 'ambient, lush pads, slow, spacious, calm, dreamy', 8);

-- Append-only. The newest row of an account is its current state.
create table public.ai_song_consents (
  id bigint generated always as identity primary key,
  user_id uuid not null references public.profiles(id) on delete cascade,
  action text not null check (action in ('accepted', 'withdrawn')),
  version integer not null,
  text_sha256 text not null,
  platform text check (platform in ('ios', 'android')),
  created_at timestamptz not null default date_trunc('milliseconds', now())
);
create index ai_song_consents_user on public.ai_song_consents (user_id, id desc);

create table public.ai_song_jobs (
  id uuid primary key default gen_random_uuid(),
  -- No foreign key: a row outlives its account (with user_id cleared) so the caps keep counting.
  user_id uuid,
  request_id uuid not null,
  status text not null default 'awaiting_upload'
    check (status in ('awaiting_upload', 'queued', 'generating', 'ready', 'failed')),
  failure text check (failure in ('canceled', 'upload_expired', 'source_invalid', 'daily_cap', 'rejected',
                                  'provider_error', 'timeout', 'unavailable')),
  provider text not null check (provider in ('fake', 'suno')),
  platform text not null check (platform in ('ios', 'android')),
  consent_version integer not null,
  style_preset text,                       -- no foreign key: presets can be retired
  style_label text not null check (char_length(style_label) between 1 and 24),
  style_text text check (char_length(style_text) between 3 and 120),
  style_prompt text check (char_length(style_prompt) <= 200),   -- what the provider receives
  instrumental boolean not null,
  source_kind text not null default 'draft' check (source_kind = 'draft'),
  source_id uuid,
  source_format text not null check (source_format in ('wav', 'm4a')),
  source_bytes integer not null check (source_bytes between 1024 and 12582912),
  source_seconds real not null check (source_seconds > 0),
  -- Milliseconds, so the list cursor and the job JSON carry the exact value.
  created_at timestamptz not null default date_trunc('milliseconds', now()),
  upload_url_expires_at timestamptz not null,   -- no upload link for this job works after this
  uploaded_at timestamptz,                 -- set when the job became queued; the day and month it counts for
  submit_started_at timestamptz,           -- stamped before the provider is called; cleared when it surely started nothing
  submit_attempts integer not null default 0,
  provider_job_id text check (char_length(provider_job_id) between 1 and 200),
  provider_state jsonb check (octet_length(provider_state::text) <= 2048),
  next_check_at timestamptz,               -- when a worker should look at it next
  claimed_at timestamptz,                  -- a worker's claim; also its token
  checks integer not null default 0,
  copy_failures integer not null default 0,
  finished_at timestamptz,
  source_deleted_at timestamptz,           -- the source object is gone and can no longer be written
  deleted_at timestamptz,                  -- removed by the player, by retention or with the account
  objects_deleted_at timestamptz,          -- every object of the job is gone and can no longer be written
  unique (user_id, request_id),
  check ((status = 'failed') = (failure is not null)),
  check ((status in ('ready', 'failed')) = (finished_at is not null))
);
create index ai_song_jobs_user on public.ai_song_jobs (user_id, created_at desc, id desc);
create index ai_song_jobs_created on public.ai_song_jobs (created_at);
create index ai_song_jobs_uploaded on public.ai_song_jobs (uploaded_at);
create index ai_song_jobs_due on public.ai_song_jobs (next_check_at) where status in ('queued', 'generating');
create unique index ai_song_jobs_provider_job on public.ai_song_jobs (provider, provider_job_id)
  where provider_job_id is not null;

create table public.ai_song_results (
  job_id uuid not null references public.ai_song_jobs(id) on delete cascade,
  n smallint not null check (n between 1 and 4),
  provider_result_id text not null check (char_length(provider_result_id) between 1 and 200),
  content_type text check (content_type in ('audio/mpeg', 'audio/wav', 'audio/mp4')),
  bytes integer check (bytes between 1 and 26214400),
  seconds real,
  stored_at timestamptz,                   -- null until the object is in storage
  created_at timestamptz not null default now(),
  primary key (job_id, n),
  unique (job_id, provider_result_id),
  check ((stored_at is null) = (content_type is null)),
  check ((stored_at is null) = (bytes is null))
);

create table public.ai_song_reports (
  id uuid primary key default gen_random_uuid(),
  job_id uuid not null references public.ai_song_jobs(id) on delete cascade,
  user_id uuid not null references public.profiles(id) on delete cascade,
  version_n smallint not null check (version_n between 1 and 4),
  reason text not null check (reason in ('offensive', 'copies_existing', 'voice', 'other')),
  note text check (char_length(note) <= 300),
  status text not null default 'open' check (status in ('open', 'cleared', 'removed')),
  reviewed_at timestamptz,
  created_at timestamptz not null default now(),
  unique (job_id, version_n, user_id)
);

-- RevenueCat lookups made for the HandStrudel+ requirement: a short cache and a budget.
create table public.ai_song_plus_checks (
  id bigint generated always as identity primary key,
  user_id uuid not null references public.profiles(id) on delete cascade,
  has_plus boolean not null,
  checked_at timestamptz not null default now()
);
create index ai_song_plus_checks_user on public.ai_song_plus_checks (user_id, checked_at desc);

-- Regular expressions, matched case-insensitively like comment_internal.blocked_patterns.
create table ai_song_internal.blocked_patterns (pattern text primary key);
insert into ai_song_internal.blocked_patterns values
  ('\m(in the style of|sounds? like|sound-?alike|cover of|remix of|version of|feat[.]?|featuring)\M'),
  ('\m(voice of|sung by|vocals by|performed by|written by)\M');
grant all on ai_song_internal.blocked_patterns to service_role;

do $$
declare t text;
begin
  foreach t in array array['ai_song_settings', 'ai_song_consent_texts', 'ai_song_presets', 'ai_song_consents',
                           'ai_song_jobs', 'ai_song_results', 'ai_song_reports', 'ai_song_plus_checks'] loop
    execute format('alter table public.%I enable row level security', t);
    execute format('revoke all on public.%I from public, anon, authenticated', t);
    execute format('grant all on public.%I to service_role', t);
  end loop;
end $$;
```

Storage keys are derived, never stored: `ai-songs/<job id>/source.<source_format>` and
`ai-songs/<job id>/v<n>.<mp3|wav|m4a>` (the extension follows `content_type`). Ids are
lowercase in keys. Nothing else may be put in a key.

### 5.3 Settings: what each one does and its default

| Column | Default | Effect |
|---|---|---|
| `enabled` | **false** | the master switch for the public |
| `provider` | **`'none'`** | `'suno'` for real use; `'fake'` only ever serves `tester_ids` |
| `tester_ids` | `{}` | accounts that may use the feature while `enabled` is false or the public path is paused (with `fake` or `suno`) |
| `paused_reason`, `paused_at` | null | set by the breaker (`'breaker'`) or when the provider reports no credit (`'no_credit'`); while set, the public path is closed and jobs not yet sent fail as `unavailable`; the owner clears it with one statement |
| `breaker_failures` | 5 | pause when this many Suno jobs in a row, counted over jobs that were sent, ended as `provider_error` or `timeout`; 0 disables the breaker |
| `ios_enabled`, `android_enabled` | true | per-platform switch |
| `min_ios_build`, `min_android_build` | 0 | builds below this see nothing |
| `min_contract` | 1 | raise to retire contract version 1 |
| `blocked_regions` | `{}` | upper-case region codes that see nothing (client-declared, best effort) |
| `requires_plus` | false | AI songs need HandStrudel+ beyond `free_creations` (checked by the server against RevenueCat; 15.12) |
| `free_creations` | 1 | AI songs an account may make in its whole life without HandStrudel+ while `requires_plus` is true; counted like the month (queued and not failed, plus the `failure_slack` bound on tries), never given back by deleting or by HandStrudel+ ending; 0 makes it HandStrudel+ only |
| `plus_counts_promotional` | false | whether promotional HandStrudel+ time (invite rewards) satisfies `requires_plus` |
| `monthly_allowance` | 5 (3 before 20261207000200) | AI songs per account per UTC calendar month (for HandStrudel+ members while `requires_plus` is true); a row still at the old default 3 was moved to 5 |
| `failure_slack` | 2 | extra tries per account per month: jobs sent to the provider, whatever their outcome, are bounded by allowance + slack |
| `daily_global_cap` | 45 (20 before 1.0.3) | AI songs for everyone per UTC day; Suno publishes at most 100 songs a UTC day and each AI song is two, so keep it at 50 or below |
| `suno_songs_playlist_id` | `be429198-eaf6-41ae-8859-6bf1e9a29986` | the public Suno playlist every song is added to ("HandStrudel"); null: found by name, or created |
| `suno_uploads_playlist_id` | `43040c9b-cbb1-4e83-acc1-f44bc812f518` | the private Suno playlist every uploaded take is added to ("HandStrudel Uploads"); null: found by name, or created |
| `suno_upload_hosts` | `{suno-external-api-raw-prod.s3.us-east-2.amazonaws.com}` | the exact hosts Suno's one-hour upload links may name (https only); a link on any other host is never used |
| `hourly_attempts` | 6 | reservations per account per rolling hour, whatever their outcome |
| `allow_vocals` | **false** | true shows the switch and accepts vocals (8.4 says what the owner decides first) |
| `allow_save`, `allow_share` | true | hide Save / Share on results if Suno's terms require it |
| `library_enabled` | true | false stops serving every result and hides every library (emergency switch); nothing is deleted |
| `source_format` | `'wav'` | what the apps upload |
| `min_source_seconds`, `max_source_seconds` | 6, 60 | take length limits |
| `generation_timeout_minutes` | 20 | after this long in the making a job ends (`timeout`, or `ready` with what is stored) |
| `poll_seconds` | 5 | client polling interval |
| `result_retention_days` | null | when set, ready AI songs older than this are removed like a player delete |
| `consent_version`, `consent_text` | 1, the text in 5.2 (explained in 9.1) | the disclosure; raising the version asks everyone again; every text that was ever in force is kept in `ai_song_consent_texts` |
| `copy` | section 2.1 | provider-facing strings shown by the apps |

The owner changes settings with SQL in the dashboard (`update public.ai_song_settings set …`);
there is no admin screen in 1.0.2. `docs/ai-songs.md` lists the statements.

### 5.4 Availability (the exact rule)

The first three helpers below decide it everywhere; the last two are the consent and day-count
helpers that 5.6 uses:

```sql
create function ai_song_internal.build_supported(s public.ai_song_settings, p_platform text,
                                                 p_build integer, p_contract integer)
returns boolean language sql stable set search_path = '' as $$
  select coalesce(
    p_platform in ('ios', 'android')
    and case p_platform
          when 'ios' then s.ios_enabled and coalesce(p_build, 0) >= s.min_ios_build
          else s.android_enabled and coalesce(p_build, 0) >= s.min_android_build
        end
    and coalesce(p_contract, 0) between s.min_contract and 1,
    false)
$$;

-- Who may start AI songs, whatever build they run. Also the gate before audio leaves (5.5).
create function ai_song_internal.open_to(s public.ai_song_settings, p_user uuid)
returns boolean language sql stable set search_path = '' as $$
  select coalesce(
    case
      when p_user is null then s.enabled and s.provider = 'suno' and s.paused_reason is null
      else not public.account_is_banned(p_user)
           and ((s.enabled and s.provider = 'suno' and s.paused_reason is null)
                or (p_user = any (s.tester_ids) and s.provider in ('fake', 'suno')))
    end,
    false)
$$;

create function ai_song_internal.available(s public.ai_song_settings, p_user uuid, p_platform text,
                                           p_build integer, p_contract integer, p_region text)
returns boolean language sql stable set search_path = '' as $$
  select ai_song_internal.build_supported(s, p_platform, p_build, p_contract)
     and not (upper(coalesce(p_region, '')) = any (s.blocked_regions))
     and ai_song_internal.open_to(s, p_user)
$$;

create function ai_song_internal.has_consent(p_user uuid, p_version integer)
returns boolean language sql stable set search_path = '' as $$
  select coalesce((select c.action = 'accepted' and c.version = p_version
                     from public.ai_song_consents c
                    where c.user_id = p_user order by c.id desc limit 1), false)
$$;

-- AI songs that hold a place in today's global cap.
create function ai_song_internal.day_count() returns bigint
language sql stable set search_path = '' as $$
  select count(*) from public.ai_song_jobs
   where uploaded_at >= ai_song_internal.day_start()
     and (status <> 'failed' or submit_started_at is not null)
$$;
```

- `build_supported`: platform switch, minimum build, contract. It also gates the library.
- `open_to`: who may start AI songs whatever build they run. It is checked at `ai_song_status`
  and `create`, again when the upload is verified, and again at the gate before audio leaves.
- Consequences: with the defaults nobody is available; the fake provider can never reach a
  non-tester even if `enabled` is set by mistake; a banned account is never available; a pause
  closes the public path but not the testers', so the owner can investigate; a signed-out
  caller sees `available: true` only when the feature is open to the public.

One thing SQL cannot know is whether the function has a working provider (a key and a finished
adapter). `create` checks that and answers `AI_SONG_UNAVAILABLE`. The owner checklist (section
13) therefore sets `enabled` last.

### 5.5 Functions

Client RPCs:

| Function | Roles | Behaviour |
|---|---|---|
| `public.ai_song_status(p_platform text, p_build integer, p_contract integer, p_region text default null) returns jsonb` | anon, authenticated | Section 4.2. For a signed-in caller it first runs `ai_song_internal.expire_stale(auth.uid())`. `used`, `sent` and the day count are computed exactly as `ai_song_reserve` computes them. Presets = enabled rows ordered by `position, id`. Never raises: any error answers the four-key object. |
| `public.ai_song_accept_terms(p_version integer, p_platform text default null) returns jsonb` | authenticated | Section 4.3. Appends an `accepted` event with the hash of the current text, unless the newest event already is one for the current version. |
| `public.ai_song_withdraw_consent() returns void` | authenticated | Appends a `withdrawn` event when the newest event is `accepted`. |

Month and day boundaries are UTC (`ai_song_internal.month_start()`, `day_start()`).

Service functions (execute granted to `service_role` only; called by the edge functions):

| Function | Behaviour |
|---|---|
| `ai_song_reserve(…, p_dry_run boolean default false) returns jsonb` | 5.6 |
| `ai_song_mark_uploaded(p_user uuid, p_job uuid, p_valid boolean, p_seconds real) returns jsonb` | 5.6 |
| `ai_song_begin_submission(p_job uuid, p_claim timestamptz) returns text` | The gate, below |
| `ai_song_get(p_user uuid, p_job uuid, p_for_submit boolean default false) returns jsonb` | Runs `expire_stale(p_user)`. `{ "job": <4.5>, "nudge": <boolean>, "source": { "format", "bytes" } }` for the caller's job that is not deleted; a `ready` job while `library_enabled` is false (unless `p_for_submit`, the lookup of a repeated `submit`), another account's job or an unknown id raise `NOT_FOUND`. `nudge` is true when the job is in the making, its check is due and no worker holds it. The handler adds the URLs and returns only `job`. |
| `ai_song_list(p_user uuid, p_limit integer, p_before_ts timestamptz, p_before_id uuid) returns jsonb` | `{ "jobs": [<4.5>…], "next": "<created_at>\|<id>" or null }`: the caller's jobs with `uploaded_at is not null and deleted_at is null`, `(created_at, id)` descending, strictly before the cursor; empty while `library_enabled` is false. |
| `ai_song_delete(p_user uuid, p_job uuid) returns jsonb` | Section 4.6 `delete`, under the caller's lock. `awaiting_upload` → `failed` / `canceled`. `queued` / `generating` → raises `STILL_IN_PROGRESS`. Sets `deleted_at`, clears `style_text` and `style_prompt`. Unknown or another account's → `NOT_FOUND`. Returns `{ "deleted": true, "job": "<id>" }`; the handler then deletes the objects under `ai-songs/<id>/`. |
| `ai_song_report(p_user uuid, p_job uuid, p_version integer, p_reason text, p_note text) returns void` | Upsert on `(job_id, version_n, user_id)` that also sets `status = 'open'`, `reviewed_at = null`; the job must be the caller's, `ready`, not deleted, and have that stored version, else `NOT_FOUND`. |
| `ai_song_plus_begin(p_user uuid) returns text`, `ai_song_plus_confirm(p_user uuid) returns void` | 8.3: `'cached'` when a positive lookup is younger than 10 minutes, `'limited'` after 10 lookups in an hour, else records a lookup and answers `'check'`; `confirm` marks the newest lookup positive. |
| `ai_song_claim(p_job uuid default null, p_limit integer default 1) returns setof jsonb` | Picks jobs with `status in ('queued', 'generating')`, `next_check_at <= now()` and no live claim (`claimed_at is null or claimed_at < now() - interval '3 minutes'`), oldest `next_check_at` first, `for update skip locked`; sets `claimed_at = clock_timestamp()`, `checks = checks + 1`; returns for each the columns the worker needs (id, status, provider, provider ids and state, prompt, instrumental, source format / bytes / seconds, the submission and copy counters, timestamps, and `claimed_at` as text). `p_job` restricts it to one job. |
| `ai_song_record_submission(p_job uuid, p_claim timestamptz, p_provider_job_id text, p_delay_seconds integer) returns boolean` | → `generating`, stores the id, clears `provider_state`, `next_check_at = now() + delay`, clears the claim. |
| `ai_song_release(p_job uuid, p_claim timestamptz, p_delay_seconds integer, p_outcome text default 'wait', p_state jsonb default null) returns boolean` | Clears the claim and sets `next_check_at`. `'not_accepted'` also clears `submit_started_at` (the attempt stays counted in `submit_attempts`). `'continue'` clears `submit_started_at`, takes the attempt back and stores `p_state` in `provider_state`. `'unknown'` leaves `submit_started_at` set. `'copy_failed'` adds one to `copy_failures`. The two that clear `submit_started_at` are refused once `provider_job_id` is set. A `'continue'` state over 2 048 bytes of jsonb text raises `BAD_REQUEST` and changes nothing (the worker checks the size first, 6.5). |
| `ai_song_reserve_result(p_job uuid, p_claim timestamptz, p_provider_result_id text, p_playback text default 'audio') returns integer` | For a `generating` job with a matching claim: the `n` already allotted to this provider result id, or the lowest free `n` of 1 to 4 (inserting the row with `stored_at` null), or null when four are taken. `p_playback = 'embed'` (1.0.3, 15.10) marks the row as an embed before the provider is asked to publish it, so every way the job ends queues its unpublish. |
| `ai_song_record_result(p_job uuid, p_claim timestamptz, p_n integer, p_content_type text, p_bytes integer, p_seconds real) returns boolean` | Sets type, size, seconds and `stored_at = now()` on the allotted row if the job is still `generating` and the claim matches. True when the row is stored afterwards; false tells the worker to delete the object it just wrote. |
| `ai_song_finish(p_job uuid, p_claim timestamptz, p_status text, p_failure text default null, p_nothing_started boolean default false) returns boolean` | Checks the claim, then `ai_song_internal.finish` (5.7). `ready` requires at least one stored result, else it raises. |
| `ai_song_pause(p_reason text) returns void` | Sets `paused_reason` and `paused_at` if no pause is in force. |
| `ai_song_sweep(p_limit integer default 50) returns jsonb` | Runs `ai_song_internal.expire_stale(null)`; applies retention (`result_retention_days`) by setting `deleted_at` on old ready jobs; deletes job rows whose `deleted_at` is older than 90 days and whose objects are stamped gone, and `ai_song_plus_checks` rows older than a day; returns `{ "sources": [{ "job", "key" }], "prefixes": [{ "job", "prefix" }] }`: sources of `ready` jobs with `source_deleted_at is null`, and prefixes of jobs that are `failed` or deleted with `objects_deleted_at is null`. |
| `ai_song_swept(p_jobs uuid[], p_what text) returns void` | `'source'` stamps `source_deleted_at`; `'all'` stamps both and deletes the jobs' result rows. **It stamps only jobs whose `upload_url_expires_at` is more than a minute in the past**; for the others the deletion is simply repeated by a later sweep. |

The gate before audio leaves HandStrudel. The worker calls it immediately before
`provider.submit`, and only `'go'` allows the call:

```sql
create function public.ai_song_begin_submission(p_job uuid, p_claim timestamptz)
returns text
language plpgsql security definer set search_path = '' as $$
declare
  s public.ai_song_settings;
  j public.ai_song_jobs;
begin
  select * into j from public.ai_song_jobs
   where id = p_job and status = 'queued' and claimed_at = p_claim and submit_started_at is null
     for update;
  if not found then return 'stop'; end if;
  select * into s from public.ai_song_settings;
  if j.user_id is null or not ai_song_internal.open_to(s, j.user_id) or s.provider is distinct from j.provider then
    perform ai_song_internal.finish(j.id, 'failed', 'unavailable');
    return 'unavailable';
  end if;
  if not ai_song_internal.has_consent(j.user_id, s.consent_version) then
    perform ai_song_internal.finish(j.id, 'failed', 'canceled');
    return 'canceled';
  end if;
  update public.ai_song_jobs
     set submit_started_at = now(), submit_attempts = submit_attempts + 1
   where id = j.id;
  return 'go';
end
$$;
```

`ai_song_internal.style_blocked(p_text text) returns boolean`: true when
`normalize(regexp_replace(p_text, '[[:space:]]+', ' ', 'g'), NFKC)` matches (`~*`) any row of
`ai_song_internal.blocked_patterns` or of `comment_internal.blocked_patterns` (which already
blocks links). `normalize` needs a UTF-8 database, which Supabase's is (a scratch database
created with another encoding raises here; seen while checking).

The claim token is the `claimed_at` value. The worker passes it back **as the string it
received**; it must not go through a JavaScript `Date`, which would drop the microseconds and
make every later write a no-op. This is the pattern of `claim_invite_grants`.

### 5.6 Allowance and global cap, atomically

Reference implementation. The order of the checks is part of the contract (section 4.6).

```sql
create function public.ai_song_reserve(
  p_user uuid, p_request uuid, p_platform text, p_build integer, p_contract integer, p_region text,
  p_preset text, p_text text, p_instrumental boolean,
  p_source_kind text, p_source_id uuid, p_format text, p_bytes integer, p_seconds real,
  p_dry_run boolean default false)
returns jsonb
language plpgsql security definer set search_path = '' as $$
declare
  s public.ai_song_settings;
  j public.ai_song_jobs;
  preset public.ai_song_presets;
  month_start timestamptz := ai_song_internal.month_start();
begin
  if p_user is null or p_request is null then
    raise exception 'BAD_REQUEST' using errcode = 'P0001';
  end if;
  -- One reservation at a time per account.
  perform pg_advisory_xact_lock(hashtextextended('ai_song:' || p_user::text, 0));
  perform ai_song_internal.expire_stale(p_user);

  -- Replay: the same request id answers with the same job and never counts twice.
  select * into j from public.ai_song_jobs where user_id = p_user and request_id = p_request;
  if found then
    if j.deleted_at is not null then raise exception 'NOT_FOUND' using errcode = 'P0001'; end if;
    if j.status = 'awaiting_upload' and not p_dry_run then
      update public.ai_song_jobs set upload_url_expires_at = now() + interval '11 minutes'
       where id = j.id returning * into j;
    end if;
    return jsonb_build_object('replayed', true, 'dry_run', p_dry_run, 'job', ai_song_internal.job_json(j));
  end if;

  select * into s from public.ai_song_settings;
  if s.min_contract > 1 then
    raise exception 'UPDATE_REQUIRED' using errcode = 'P0001';
  end if;
  if not ai_song_internal.available(s, p_user, p_platform, p_build, p_contract, p_region) then
    raise exception 'AI_SONG_UNAVAILABLE' using errcode = 'P0001';
  end if;
  if not exists (select 1 from public.profiles p
                  where p.id = p_user and p.username is not null and p.accepted_terms_at is not null) then
    raise exception 'PROFILE_REQUIRED' using errcode = 'P0001';
  end if;
  if not ai_song_internal.has_consent(p_user, s.consent_version) then
    raise exception 'CONSENT_REQUIRED' using errcode = 'P0001';
  end if;
  if p_instrumental is null or (not p_instrumental and not s.allow_vocals) then
    raise exception 'VOCALS_UNAVAILABLE' using errcode = 'P0001';
  end if;
  if p_source_kind is distinct from 'draft' or p_format is distinct from s.source_format then
    raise exception 'SOURCE_FORMAT' using errcode = 'P0001';
  end if;
  if p_bytes is null or p_bytes < 1024 or p_bytes > ai_song_internal.max_source_bytes(p_format) then
    raise exception 'SOURCE_TOO_LARGE' using errcode = 'P0001';
  end if;
  if p_seconds is null or p_seconds < s.min_source_seconds - 0.25 then
    raise exception 'SOURCE_TOO_SHORT' using errcode = 'P0001';
  end if;
  if p_seconds > s.max_source_seconds + 1 then
    raise exception 'SOURCE_TOO_LONG' using errcode = 'P0001';
  end if;
  if (p_preset is null) = (p_text is null) then
    raise exception 'STYLE_INVALID' using errcode = 'P0001';
  end if;
  if p_preset is not null then
    select * into preset from public.ai_song_presets where id = p_preset and enabled;
    if not found then raise exception 'STYLE_INVALID' using errcode = 'P0001'; end if;
  elsif char_length(p_text) not between 3 and 120 then
    raise exception 'STYLE_INVALID' using errcode = 'P0001';
  elsif ai_song_internal.style_blocked(p_text) then
    raise exception 'STYLE_BLOCKED' using errcode = 'P0001';
  end if;

  if exists (select 1 from public.ai_song_jobs
              where user_id = p_user and status in ('queued', 'generating')) then
    raise exception 'ANOTHER_IN_PROGRESS' using errcode = 'P0001';
  end if;
  if (select count(*) from public.ai_song_jobs
       where user_id = p_user and created_at > now() - interval '1 hour') >= s.hourly_attempts then
    raise exception 'RATE_LIMITED' using errcode = 'P0001';
  end if;
  -- The allowance: AI songs made this month, and (whatever their outcome) requests sent to the provider.
  if (select count(*) from public.ai_song_jobs
       where user_id = p_user and uploaded_at >= month_start
         and status in ('queued', 'generating', 'ready')) >= s.monthly_allowance
     or (select count(*) from public.ai_song_jobs
          where user_id = p_user and submit_started_at >= month_start)
        >= s.monthly_allowance + s.failure_slack then
    raise exception 'ALLOWANCE_USED' using errcode = 'P0001';
  end if;
  -- Early answer only. The day's place is taken in ai_song_mark_uploaded, under the global lock.
  if ai_song_internal.day_count() >= s.daily_global_cap then
    raise exception 'DAILY_CAP' using errcode = 'P0001';
  end if;

  if p_dry_run then
    return jsonb_build_object('replayed', false, 'dry_run', true, 'provider', s.provider,
                              'requires_plus', s.requires_plus,
                              'plus_counts_promotional', s.plus_counts_promotional);
  end if;

  -- An upload the app abandoned must not linger. (At most one reservation per account is open.)
  update public.ai_song_jobs
     set status = 'failed', failure = 'canceled', finished_at = date_trunc('milliseconds', now())
   where user_id = p_user and status = 'awaiting_upload';

  insert into public.ai_song_jobs (user_id, request_id, provider, platform, consent_version,
      style_preset, style_label, style_text, style_prompt, instrumental,
      source_kind, source_id, source_format, source_bytes, source_seconds, upload_url_expires_at)
  values (p_user, p_request, s.provider, p_platform, s.consent_version,
      p_preset, coalesce(preset.label, 'Your own'), p_text, coalesce(preset.prompt, p_text), p_instrumental,
      'draft', p_source_id, p_format, p_bytes, p_seconds, now() + interval '11 minutes')
  returning * into j;
  return jsonb_build_object('replayed', false, 'dry_run', false, 'job', ai_song_internal.job_json(j));
end
$$;

create function public.ai_song_mark_uploaded(p_user uuid, p_job uuid, p_valid boolean, p_seconds real)
returns jsonb
language plpgsql security definer set search_path = '' as $$
declare
  s public.ai_song_settings;
  j public.ai_song_jobs;
  refusal text;
begin
  if p_user is null then raise exception 'NOT_FOUND' using errcode = 'P0001'; end if;
  perform pg_advisory_xact_lock(hashtextextended('ai_song:' || p_user::text, 0));
  perform ai_song_internal.expire_stale(p_user);
  select * into j from public.ai_song_jobs where id = p_job and user_id = p_user and deleted_at is null;
  if not found then raise exception 'NOT_FOUND' using errcode = 'P0001'; end if;
  if j.status <> 'awaiting_upload' then
    return jsonb_build_object('job', ai_song_internal.job_json(j), 'refusal', null);
  end if;

  select * into s from public.ai_song_settings;
  if not coalesce(p_valid, false) or p_seconds is null
     or p_seconds < s.min_source_seconds - 0.25 or p_seconds > s.max_source_seconds + 1 then
    perform ai_song_internal.finish(j.id, 'failed', 'source_invalid');
  elsif not ai_song_internal.open_to(s, p_user) or s.provider is distinct from j.provider then
    perform ai_song_internal.finish(j.id, 'failed', 'unavailable');
    refusal := 'AI_SONG_UNAVAILABLE';
  elsif not ai_song_internal.has_consent(p_user, s.consent_version) then
    perform ai_song_internal.finish(j.id, 'failed', 'canceled');
    refusal := 'CONSENT_REQUIRED';
  else
    -- One at a time for everyone, only for the count and the status change.
    perform pg_advisory_xact_lock(hashtextextended('ai_song:global', 0));
    if ai_song_internal.day_count() >= s.daily_global_cap then
      perform ai_song_internal.finish(j.id, 'failed', 'daily_cap');
      refusal := 'DAILY_CAP';
    else
      update public.ai_song_jobs
         set status = 'queued', uploaded_at = now(), next_check_at = now(), source_seconds = p_seconds
       where id = j.id;
    end if;
  end if;
  select * into j from public.ai_song_jobs where id = p_job;
  return jsonb_build_object('job', ai_song_internal.job_json(j), 'refusal', refusal);
end
$$;
```

Why this holds:

- Two requests from the same account wait on the account lock, so the second one sees the first
  one's row: same `request_id` → replay; different → the first reservation is cancelled, or
  `ANOTHER_IN_PROGRESS` once a job is queued. At most one reservation per account is open, and
  only a reservation can become `queued`, so an account's month can only grow by one from a
  state that `ai_song_reserve` has just checked.
- The day's place is taken in `ai_song_mark_uploaded`: every caller takes the account lock
  first and the global lock second (no deadlock), counts, and either queues the job or fails it
  as `daily_cap`. The count and the status change are one transaction, so the day can never
  exceed the cap, and a reservation that never uploads never held a place.
- A refusal of `ai_song_reserve` raises, which rolls back the whole call, including the
  cancellation of an abandoned upload.
- `ai_song_reserve` is the only code that inserts jobs; `ai_song_mark_uploaded` is the only
  code that queues them.
- A replay restamps `upload_url_expires_at`, because the handler is about to sign a new link.
- The free creation (15.12) is checked the same way: under the account lock, after every other
  refusal, in the transaction that inserts the reservation, and only a reservation can become
  `queued`; so two requests at once can never both take the single free creation
  (`ai_songs_free_trial.test.sql` and scenario E of the concurrency script).

### 5.7 Finishing a job, counting and "refunds"

```sql
-- The only code that moves a job to ready or failed.
create function ai_song_internal.finish(p_job uuid, p_status text, p_failure text,
                                        p_push boolean default true, p_nothing_started boolean default false)
returns boolean language plpgsql security definer set search_path = '' as $$
declare
  j public.ai_song_jobs;
  s public.ai_song_settings;
begin
  update public.ai_song_jobs
     set status = p_status, failure = p_failure, finished_at = date_trunc('milliseconds', now()),
         claimed_at = null, next_check_at = null, provider_state = null,
         submit_started_at = case when p_nothing_started then null else submit_started_at end
   where id = p_job and status in ('awaiting_upload', 'queued', 'generating')
  returning * into j;
  if not found then return false; end if;

  -- One push per job, and only for a job the player saw start.
  if p_push and j.user_id is not null and j.uploaded_at is not null then
    perform push_internal.enqueue(j.user_id, null,
      case when p_status = 'ready' then 'ai_song_ready' else 'ai_song_failed' end,
      null, null, null, 'ai_song:' || j.id::text);
  end if;

  -- Breaker: stop the public path when the provider keeps failing.
  if p_status = 'failed' and p_failure in ('provider_error', 'timeout')
     and j.provider = 'suno' and j.submit_started_at is not null then
    select * into s from public.ai_song_settings;
    if s.breaker_failures > 0 and s.paused_reason is null
       and (select count(*) = s.breaker_failures
                   and bool_and(coalesce(x.failure in ('provider_error', 'timeout'), false))
              from (select f.failure from public.ai_song_jobs f
                     where f.provider = 'suno' and f.submit_started_at is not null and f.finished_at is not null
                     order by f.finished_at desc, f.id limit s.breaker_failures) x) then
      update public.ai_song_settings set paused_reason = 'breaker', paused_at = now(), updated_at = now();
    end if;
  end if;
  return true;
end
$$;

create function ai_song_internal.expire_stale(p_user uuid) returns void
language plpgsql security definer set search_path = '' as $$
declare
  s public.ai_song_settings;
  r record;
begin
  select * into s from public.ai_song_settings;
  for r in
    select j.id, j.status,
           exists (select 1 from public.ai_song_results x
                    where x.job_id = j.id and x.stored_at is not null) as has_version
      from public.ai_song_jobs j
     where (p_user is null or j.user_id = p_user)
       and ((j.status = 'awaiting_upload' and j.created_at < now() - interval '30 minutes')
         or (j.status in ('queued', 'generating')
             and j.uploaded_at < now() - make_interval(mins => s.generation_timeout_minutes)))
       for update of j skip locked
  loop
    if r.status = 'awaiting_upload' then
      perform ai_song_internal.finish(r.id, 'failed', 'upload_expired');
    elsif r.has_version then
      perform ai_song_internal.finish(r.id, 'ready', null);       -- a stored version wins
    else
      perform ai_song_internal.finish(r.id, 'failed', 'timeout');
    end if;
  end loop;
end
$$;
```

There is no counter to give back. Three counts are derived from the rows:

| Count | Definition | Limit |
|---|---|---|
| the account's AI songs this month (`used`) | `uploaded_at` in this UTC month and status `queued`, `generating` or `ready` | `monthly_allowance` |
| the account's tries this month (`sent`) | `submit_started_at` in this UTC month, any status | `monthly_allowance + failure_slack` |
| today's places | `uploaded_at` in this UTC day and (not `failed`, or `submit_started_at` set) | `daily_global_cap` |

When a job fails, its status change removes it from `used` at that instant, once. If it had
been sent to the provider it keeps counting as a try and keeps its place in the day, because
the provider may have charged for it. A job that failed before the provider was called
(expired, canceled, invalid file, paused, day full), or after an answer that says nothing was
started (`p_nothing_started`), counts for nothing. A `ready` job keeps counting after the
player deletes it, and every row keeps counting after its account is deleted (5.10).

With the defaults one account can cause at most 5 provider requests a month (3 + 2), and all
accounts together at most 20 a day.

Whether Suno charges for failed or rejected generations is unknown (section 14). The slack and
the day count assume it does.

**The breaker.** `finish` pauses the public path (`paused_reason = 'breaker'`) when the last
`breaker_failures` Suno jobs that were sent all ended as `provider_error` or `timeout`. The
adapter's "no credit" answer pauses at once (`ai_song_pause('no_credit')`, 6.5). While paused:
`ai_song_status` says `available: false` to the public, `create` and `submit` refuse, jobs not
yet sent fail as `unavailable`, jobs already sent run to their end. Testers are not affected.
The owner clears it: `update public.ai_song_settings set paused_reason = null, paused_at = null;`

### 5.8 The scheduler

```sql
-- Every call made to the worker, so its answers can be read back from net._http_response (15.4).
create table ai_song_internal.worker_calls (
  request_id bigint primary key,
  called_at timestamptz not null default now()
);

create function ai_song_internal.kick_worker() returns void
language plpgsql security definer set search_path = '' as $$
declare
  url text;
  secret text;
  request bigint;
begin
  -- One EXISTS per kind of pending work, each served by its own partial index.
  if not (
       exists (select 1 from public.ai_song_jobs j
                where j.status in ('queued', 'generating') and j.next_check_at <= now())
    or exists (select 1 from public.ai_song_jobs j
                where j.status = 'awaiting_upload' and j.created_at < now() - interval '30 minutes')
    or exists (select 1 from public.ai_song_jobs j
                where j.status = 'ready' and j.deleted_at is null and j.source_deleted_at is null
                  and j.upload_url_expires_at < now() - interval '1 minute')
    or exists (select 1 from public.ai_song_jobs j
                where (j.status = 'failed' or j.deleted_at is not null) and j.objects_deleted_at is null
                  and j.upload_url_expires_at < now() - interval '1 minute')) then
    return;
  end if;
  select decrypted_secret into url from vault.decrypted_secrets where name = 'ai_song_worker_url';
  select decrypted_secret into secret from vault.decrypted_secrets where name = 'ai_song_worker_secret';
  if url is null or secret is null then
    raise exception 'ai_song worker is not configured: Vault secrets ai_song_worker_url / ai_song_worker_secret are missing';
  end if;
  request := net.http_post(url := url, body := '{}'::jsonb,
                           headers := jsonb_build_object('Content-Type', 'application/json',
                                                         'x-ai-song-worker-secret', secret),
                           timeout_milliseconds := 55000);
  insert into ai_song_internal.worker_calls (request_id) values (request) on conflict do nothing;
  delete from ai_song_internal.worker_calls where called_at < now() - interval '1 day';
end
$$;
revoke all on function ai_song_internal.kick_worker() from public, anon, authenticated;
select cron.schedule('advance-ai-song-jobs', '* * * * *', 'select ai_song_internal.kick_worker()');
select cron.schedule('forget-ai-song-unsent-text', '17 * * * *', 'select ai_song_internal.forget_unsent_text()');
```

With no job rows (the shipped state) the function returns at the first `if`: no secret is read
and no HTTP call is made. Each of the four searches has a partial index
(`ai_song_jobs_due`, `ai_song_jobs_awaiting`, `ai_song_jobs_source_pending`,
`ai_song_jobs_objects_pending`), so rows that are done for good are never read again.
Retention (`result_retention_days`) is applied only when another reason wakes the worker; that
is enough for 1.0.2. `forget_unsent_text` (5.10) has its own hourly cron job, so it needs no
worker and is not rolled back with a failed `kick_worker` run.

The worker is the only path that deletes objects outside an explicit `delete` (sources of
finished jobs, failed jobs, retention, and the files of deleted accounts). So when work is
waiting and the Vault secrets are missing the function **raises**: the cron run is recorded as
`failed` in `cron.job_run_details`, which 15.4 watches. A worker that answers anything but 200
(for example 401 when the Vault secret and `AI_SONG_WORKER_SECRET` differ) shows up in
`net._http_response` for the request ids in `ai_song_internal.worker_calls` (15.4). Jobs still
move while a client polls `get` (section 6.3), but deletions do not. The owner checklist stores
the secrets before anyone can make a job.

### 5.9 The push kinds

```sql
alter table public.notifications drop constraint notifications_kind_check;
alter table public.notifications add constraint notifications_kind_check
  check (kind in ('remix', 'take_reply', 'like', 'comment', 'following_post', 'challenge',
                  'ai_song_ready', 'ai_song_failed')) not valid;
-- in its own migration, 20261206000001_ai_songs_validate_notification_kinds.sql:
alter table public.notifications validate constraint notifications_kind_check;
```

The new list only adds kinds, so every existing row passes. Adding the check `NOT VALID` keeps
the ACCESS EXCLUSIVE lock (needed to drop and add it) to an instant instead of a full scan of a
live table; `VALIDATE CONSTRAINT` then scans in its own transaction under SHARE UPDATE
EXCLUSIVE, which lets pushes, likes and comments keep inserting notifications.

Nothing else about push changes in SQL: `push_internal.wants` has no branch for an unknown kind
and answers true (verified), `push_internal.enqueue` accepts a null actor and video, skips
recipients without a device token and ignores a repeated `(recipient, dedupe_key)` (verified),
and `claim_push_notifications` returns the row with null actor and video (verified). Any later
migration that restates this check must keep both new kinds.

### 5.10 Retention and deletion

| Data | Kept until |
|---|---|
| Source audio in HandStrudel storage | the job reaches `ready` or `failed`: the worker deletes it right away, and the sweep deletes it again once the last upload link has expired |
| Result versions | the player deletes the AI song, the account is deleted, or `result_retention_days` passes (default: no limit) |
| Job row | 90 days after it was deleted (by then it carries no audio, no style text, no provider prompt and, after account deletion, no account id); a reservation that never got queued (never listed, so its player cannot delete it): 90 days after its objects were recorded as gone; otherwise as long as the account |
| Own style text | deleted with the AI song; for a reservation that never got queued (canceled by the next one, `upload_expired`, `source_invalid`, `daily_cap`, or failed at `submit`), erased one to two hours after it ended by `ai_song_internal.forget_unsent_text`, which its own hourly cron job runs in SQL alone (the hour keeps the answer to a late `submit` or `get` unchanged) |
| Consent events | until the account is deleted (a withdrawal is an event, not a deletion) |
| Disclosure texts (`ai_song_consent_texts`) | kept |
| Reports | with the job row or the reporting account, whichever goes first |
| Audio and style text at Suno | under Suno's terms; HandStrudel cannot recall them (the disclosure says so) |

- **Upload links and late writes.** An upload link is valid 10 minutes and creates the object
  only if it does not exist, so a link that is still valid could write the source again after
  the server deleted it. Therefore every link's expiry is recorded with a minute to spare
  (`upload_url_expires_at`, now + 11 minutes at insert and at every replay), deletions are done
  at once **and** repeated after that time, and only the repeat is recorded as final
  (`ai_song_swept`). A failed job's whole prefix is swept the same way, and `submit` deletes the
  source of a job it finds already failed.
- **Delete AI song** (`delete`): the row is marked, the function lists and deletes every object
  under `ai-songs/<job id>/` and calls `ai_song_swept(…, 'all')`. If storage fails, the answer
  is still `{ "deleted": true }` and the sweep finishes the work.
- **Deleting a draft** on the device has no effect on AI songs made from it.
- **Deleting the account.** `ai_song_jobs.user_id` has no foreign key. A trigger on
  `public.profiles` handles the rows:

```sql
create function ai_song_internal.purge_account() returns trigger
language plpgsql security definer set search_path = '' as $$
declare
  r record;
begin
  perform pg_advisory_xact_lock(hashtextextended('ai_song:' || old.id::text, 0));
  for r in select id from public.ai_song_jobs
            where user_id = old.id and status in ('awaiting_upload', 'queued', 'generating') loop
    perform ai_song_internal.finish(r.id, 'failed', 'canceled', false);
  end loop;
  -- The rows stay, without the account, so the day's cap keeps counting them (8.1).
  update public.ai_song_jobs
     set deleted_at = coalesce(deleted_at, now()), style_text = null, style_prompt = null,
         source_id = null, user_id = null
   where user_id = old.id;
  return old;
end
$$;
create trigger ai_song_purge_account before delete on public.profiles
  for each row execute function ai_song_internal.purge_account();
```

  Jobs in the making are closed without a push; every row is marked deleted, scrubbed of text
  and draft id, and loses its account id, but keeps its dates and status, so the month's and the
  day's counts are unchanged by deleting accounts. The sweep then removes the objects (their
  keys need no account id). Consent events, reports made by the account and membership lookups
  cascade. `supabase/functions/delete-account/index.ts` needs **no edit**. A worker that is
  writing a version at that moment gets `false` from `ai_song_record_result` and deletes its own
  object. An AI song still in the making at Suno is never collected.
- **Withdrawing consent** adds an event; nothing is deleted.
- **Kill switch for results**: `library_enabled = false` stops every URL from being issued
  (URLs already issued die within 15 minutes) and hides every library. To remove everything,
  `docs/ai-songs.md` gives the statement that sets `deleted_at` on all jobs; the sweep then
  empties storage.
- **After a long pause.** If the feature has been off for more than 30 days, the owner raises
  `consent_version` before switching it back on, so everyone reads the current text again.

**What was run.** The SQL shown in 5.2, 5.4, 5.5 (the gate), 5.6, 5.7, 5.8, 5.9 and 5.10,
together with `ai_song_status`, the two consent RPCs, `ai_song_get`, `ai_song_list`,
`ai_song_delete`, the two membership functions and `ai_song_internal.job_json` as described,
was applied to a scratch PostgreSQL 16 (UTF-8) with stand-ins for the surrounding schema.
Exercised and seen to hold: the shipped answers; the key sets of 4.2 and 4.5; every refusal of
`ai_song_reserve` in the documented order; dry run, replay and cancellation of an abandoned
reservation; `used` / `sent` / `remaining` with failed tries; the day's last place given at
`ai_song_mark_uploaded` and `daily_cap` for the loser; the gate answering `go` once; consent
events, withdrawal and the re-check; one push per job and none for a job that was never queued;
"a stored version wins" at time-out; the breaker and the testers' path through a pause; the
purge trigger leaving the day count unchanged; the three scheduler conditions; client roles
denied. Four concurrency scenarios (11.1) held in five rounds each. Applied but not exercised:
the success path of `ai_song_delete`, a second page of `ai_song_list`, the two membership
functions. At the time of the draft the worker functions that appear only in the table above
(`ai_song_claim`, `ai_song_record_submission`, `ai_song_release`, `ai_song_reserve_result`,
`ai_song_record_result`, `ai_song_finish`, `ai_song_pause`, `ai_song_report`, `ai_song_sweep`,
`ai_song_swept`), the extra block-list rows of 8.4 and all TypeScript were not written.

**As built** (backend workstream, `release/1.0.2-songs`): all of section 5 is in
`supabase/migrations/20261206000000_ai_songs.sql` and passes `supabase/tests/database/ai_songs.test.sql`
(501 assertions) and the four scenarios of `supabase/tests/concurrency/ai_song_reserve.sh` five
times each, in the "Database Tests" workflow against a fresh local Supabase. Two small additions
to the reference SQL above: `ai_song_reserve` (replay and real call) and `ai_song_get` also
return `"source": { "format", "bytes" }` so the function can sign the upload link and check the
stored object; and `ai_song_claim` returns the job's stored results
(`results: [{ n, id, stored }]`) and `submit_age_seconds`, which `advance` needs. The
TypeScript of section 6 is described in section 15.

## 6. The provider seam

### 6.1 Where the code lives

```
supabase/functions/ai-songs/index.ts          HTTP entry for the apps: auth, envelope, wiring
supabase/functions/ai-songs-worker/index.ts   HTTP entry for the scheduler
supabase/functions/_shared/ai-songs/
  types.ts            the provider interface (6.2), row and job types
  style.ts            validateStyle (8.4)
  source-audio.ts     WAV and M4A inspection for submit (format, channels, rate, seconds)
  media-sniff.ts      result type from the first bytes
  safe-fetch.ts       the guarded download of 8.6, and safeRequest (one exact host, no redirects)
  mcp-client.ts       a dependency-free MCP client (Streamable HTTP), used by provider-suno.ts
  plus.ts             the HandStrudel+ check (8.3)
  providers.ts        providerFor(name, env, deps)
  provider-fake.ts    6.6
  provider-suno.ts    6.7 (Suno's MCP server: upload, cover, publish, embed results)
  suno-auth.ts        6.7 (SUNO_API_KEY, or the owner's stored Suno sign-in with serialized refresh)
  suno-mcp-tools.fixture.json  the schemas of the Suno tools the adapter calls (from tools/list)
  tools/suno-signin.ts       owner tool: the one-time Suno sign-in (6.8)
  tools/suno-mcp-inspect.ts  developer tool: prints an MCP server's tools/list
  api.ts              the six actions as functions of (deps, user, body)
  advance.ts          the state machine of 6.5 as a function of (deps, job)
  store.ts            the only file that touches Supabase and R2 (implements the deps)
  contract-v1.json    Appendix A
  *_test.ts           tests beside each file
```

Everything except `store.ts` and the two `index.ts` files is pure TypeScript with its I/O
injected (clock, fetch, storage, database calls), so it runs under the existing Node shim
(`node --import ./supabase/functions/_shared/node-deno-test-shim.mjs --test`). To stay loadable
there: no `npm:` or `jsr:` imports, no `enum`, no constructor parameter properties, `.ts`
extensions on relative imports. `r2.ts` is not edited and not imported by the pure files (its
`HttpError` uses a parameter property); `store.ts` uses `privateVideoR2().fetch(...)`,
`privateVideoBucketUrl()`, `presignPut`, `presignGet`, `listKeys`, `deleteKeys`, `admin()` and
`caller()` from it.

`ai-songs/index.ts` has its own small wrapper instead of `handler()`, because every error needs
a `code`: it maps a thrown `{ status, code, message }` to the envelope of 4.4, the 401 of
`caller()` to `SIGNED_OUT`, a `P0001` database error whose message is one of the codes of 4.9
to that code and its HTTP status, and anything else to 500 `INTERNAL` with the fixed message
"Something went wrong." Request bodies over 4 KiB are `BAD_REQUEST`. Both functions get a
`[functions.<name>] verify_jwt = false` block in `supabase/config.toml`, like the others.

How `create` is put together (the rule order of 4.6):

1. Authenticate; check the body shape and `v`; `validateStyle`.
2. `ai_song_reserve(…, p_dry_run := true)`. It answers a replay or raises the first cheap
   refusal, and writes nothing. For a replay: call `ai_song_reserve` again without the dry run
   (that restamps the link expiry), sign a link if the job is `awaiting_upload`, answer.
3. `providerFor(provider)` is null or not `ready()`, or the private bucket is not configured →
   `AI_SONG_UNAVAILABLE`. (So no reservation is ever made that could not be uploaded or sent.)
4. If the dry run said `requires_plus` and `free_remaining` is 0 (or missing): the check of
   8.3; the real reservation is then told HandStrudel+ was confirmed (`p_plus`). If the real
   reservation answers `PLUS_REQUIRED` without it (the free creation went to another request),
   the check of 8.3 once and the reservation again.
5. `ai_song_reserve(…)` for real; sign the upload link for `ai-songs/<job id>/source.<format>`
   with the declared type and byte count (`presignPut`, 600 s, write-once); `upload.expires_at`
   is now + 600 s.

How `submit` is put together: `ai_song_get` for the caller's job; if it is not
`awaiting_upload`, answer it (and if it is `failed`, delete its source object first); ask
storage for the object's metadata (missing → `UPLOAD_MISSING`, storage error → `TRY_AGAIN`);
if the stored size is not `source.bytes`, the stored type is not the format's content type, or
a content encoding is set, the file is invalid and is not read; otherwise read it and inspect
it with `source-audio.ts`; `ai_song_mark_uploaded(valid, seconds)`; a `refusal` becomes the
error answer and the source object is deleted; a `queued` job is answered and `advance` starts
after the answer; a `failed` job is answered and its source object deleted.

### 6.2 The interface

```ts
// supabase/functions/_shared/ai-songs/types.ts
export type AISongSource = {
  format: "wav" | "m4a";
  contentType: "audio/wav" | "audio/mp4";
  bytes: number;
  seconds: number;
  /** The file, read from HandStrudel storage. */
  read(): Promise<Uint8Array>;
  /** A short-lived link to the file in HandStrudel storage, for a provider that fetches.
   *  The link names the job and nothing about the account. */
  url(expiresInSeconds: number): Promise<string>;
};

export type AISongRequest = {
  /** HandStrudel's job id. The only identifier a provider may be given. */
  jobId: string;
  source: AISongSource;
  /** A preset's prompt or the player's own checked text. */
  stylePrompt: string;
  /** true = no vocals. */
  instrumental: boolean;
  /** Always null in 1.0.2 (6.9). */
  callbackUrl: string | null;
  /** Aborted when the step's time limit passes (6.4). The adapter passes it to every request it
   *  makes for this call, uploads included. */
  signal: AbortSignal;
  /** Which try this is (1 for the first; a `continue` step does not count). An adapter derives a
   *  provider idempotency key from the job id and this (1.0.3). */
  attempt?: number;
};

/** What `recover` gets to repeat an unknown creation call exactly (same idempotency key). */
export type RecoverContext = { state: ProviderState | null; attempt: number; stylePrompt: string; instrumental: boolean };

/** Opaque to everything but the adapter. JSON of at most 2 048 bytes; never a key. */
export type ProviderState = Record<string, unknown>;

export type SubmitOutcome =
  | { kind: "accepted"; providerJobId: string }
  /** A definite refusal of this input (content rules, unusable audio). Not retried. */
  | { kind: "rejected" }
  /** Definitely nothing was started (documented busy / rate limit / out of credit). Retried,
   *  except: `no_credit` pauses Suno; `quota` (the provider's daily quota) ends the job as
   *  `daily_cap`, `unavailable` (sign-in gone, plan refuses) as `unavailable`, both uncharged. */
  | { kind: "not_accepted"; retryAfterSeconds?: number; reason?: "no_credit" | "quota" | "unavailable" }
  /** A preparatory step is done and nothing that costs credits has started.
   *  submit is called again with this state after delaySeconds. */
  | { kind: "continue"; state: ProviderState; delaySeconds: number };
// A thrown error means "unknown": the provider may have started a job.

/** What an embed provider tells about one result (4.5): public song page and cover image only. */
export type EmbedMeta = { title: string | null; style: string | null; songUrl: string | null; coverImageUrl: string | null };

/** id: the provider's own stable identifier of one result within the job. `embed`: the result is
 *  played in the provider's embed player and is never downloaded (15.10). */
export type ProviderResult = { id: string; seconds: number | null; embed?: EmbedMeta };

/** Making one embed result playable. `pending`: not yet, look again later. */
export type PublishOutcome = { kind: "published" } | { kind: "pending"; retryAfterSeconds: number };

export type PollOutcome =
  | { kind: "pending" }
  | { kind: "succeeded"; results: ProviderResult[] }
  | { kind: "failed"; reason: "rejected" | "error" };

export type DownloadLimits = { maxBytes: number; timeoutMs: number };

export type ProviderDeps = {
  fetch: typeof fetch;
  /** The guarded download of 8.6, bound to the adapter's resultHosts. */
  download(url: string, limits: DownloadLimits): Promise<Uint8Array>;
  now(): number;
};

export interface AISongProvider {
  readonly name: "fake" | "suno";
  /** Hosts result links may point at; a name also covers its subdomains. */
  readonly resultHosts: readonly string[];
  /** The time limit of one submit call, sized for the adapter's slowest documented step (for
   *  example a source upload in a "continue" step). Kept within 1 to 50 s; default 20 s (6.4). */
  readonly submitTimeoutMs?: number;
  /** "audio" (default): results are copied with fetchResult. "embed": results carry `embed` and
   *  are published with publishResult instead (15.10). */
  readonly playback?: "audio" | "embed";
  /** True only when the adapter has what it needs (for Suno: a key or a working sign-in).
   *  May ask the database, so callers await it; a throw counts as false. */
  ready(): boolean | Promise<boolean>;
  submit(request: AISongRequest, state: ProviderState | null): Promise<SubmitOutcome>;
  poll(providerJobId: string): Promise<PollOutcome>;
  /** The bytes of one result. Result links never leave the adapter and are never stored. */
  fetchResult(providerJobId: string, resultId: string, limits: DownloadLimits): Promise<Uint8Array>;
  /** After an unknown submit: the provider's job for this jobId, or null if none or unknowable.
   *  `context` lets the adapter repeat the unknown call with the same idempotency key.
   *  `nothingStarted`: the adapter knows nothing costly was started (1.0.3). */
  recover(jobId: string, context?: RecoverContext): Promise<{ providerJobId: string } | { nothingStarted: true } | null>;
  /** Embed providers: makes one result playable (Suno: public, not remixable, on the playlist). */
  publishResult?(providerJobId: string, result: ProviderResult): Promise<PublishOutcome>;
  /** Embed providers: makes a published result private again (delete, report). Throws to be retried. */
  unpublish?(resultId: string): Promise<void>;
}
```

`providerFor("none")` is null. `create` answers `AI_SONG_UNAVAILABLE` when the provider is null
or `ready()` is false. Nothing outside `provider-suno.ts` and `suno-auth.ts` may know anything
about Suno's API, and `advance.ts` never sees a provider link: it asks for bytes by result id,
or (embed) records the metadata the adapter already checked.

### 6.3 Who runs `advance`

`advance(deps, jobId)` claims one job (`ai_song_claim(p_job)`), does **one step** (6.5) and
releases or finishes it. It is called from three places:

1. `submit`, after answering: `EdgeRuntime.waitUntil(advance(job.id))` (the pattern of
   `publish-upload`).
2. `get`, after answering, when `ai_song_get` said `nudge`. This keeps a watched job moving
   even if the scheduler is not configured.
3. `ai-songs-worker`, every minute while something is due (5.8): a loop like `send-push`'s that
   claims and advances one job at a time until nothing is due or 40 s have passed, then runs the
   sweep (`ai_song_sweep`, delete the listed objects, `ai_song_swept`).

Because of the claim, the three never work on the same job at once. Whether a function may
keep working after it has answered, and for how long, is a platform limit that was not verified
(Appendix B); the design does not depend on it, because a step that is cut off leaves a stale
claim and is done again a few minutes later, and every step is safe to repeat.

`ai-songs-worker` requires the header `x-ai-song-worker-secret` to equal `AI_SONG_WORKER_SECRET`
(compare with `sameSecret` from `_shared/apns.ts`); otherwise 401. If the secret is not set the
function answers 503 and does nothing. It has no other caller and no other path.

### 6.4 Time limits inside a step

Provider calls: 20 s, except `submit`, whose limit is the adapter's own `submitTimeoutMs`
(kept within 1 to 50 s, default 20 s) so a "continue" step that uploads up to 12 MiB can be
sized for it. `submit` receives `request.signal`, which aborts when that limit passes; the
adapter passes it to every request it makes, so a call that ran out of time is cut off at the
provider's end too, and the step stops waiting 1 s later even if the adapter ignores the
signal. Result download: 45 s. Storage read or write: 30 s. One step performs at most one
provider call that can cost money and copies at most one version. No step waits for a
generation to finish.

### 6.5 The state machine (one step per call)

| Job is | Condition | Action |
|---|---|---|
| `queued` | `submit_started_at is null` and the provider is null or not ready | finish `failed` / `unavailable` |
| `queued` | `submit_started_at is null` | `ai_song_begin_submission` (the gate, 5.5): `stop` → do nothing; `unavailable` or `canceled` → the gate has finished the job. Only on `go`: `provider.submit(request, provider_state)`: |
| | → `accepted` | `ai_song_record_submission(id, 10 s)` |
| | → `rejected` | finish `failed` / `rejected` |
| | → `not_accepted` with `reason: "no_credit"` | for provider `suno`: `ai_song_pause('no_credit')` and log `ai_song.provider_no_credit`; finish `failed` / `provider_error` with `p_nothing_started` |
| | → `not_accepted` with `reason: "quota"` | finish `failed` / `daily_cap` with `p_nothing_started` (the apps show the busy / try-tomorrow state; uncharged) |
| | → `not_accepted` with `reason: "unavailable"` | log `ai_song.provider_unavailable`; finish `failed` / `unavailable` with `p_nothing_started` |
| | → `not_accepted` | if `submit_attempts >= 3`: finish `failed` / `provider_error` with `p_nothing_started`; else `ai_song_release(delay = max(retryAfterSeconds, 30 × attempts), 'not_accepted')` |
| | → `continue` | `ai_song_release(delay = delaySeconds clamped to 1…60, 'continue', state)`. A state that is not a JSON object Postgres can keep (over 2 048 bytes as jsonb text, or holding U+0000), or that `ai_song_release` refuses, finishes `failed` / `provider_error` with `p_nothing_started`: nothing costly was started, so it is not read later as an unknown submit and does not count as a try |
| | → throws | `ai_song_release(delay = 20, 'unknown')`: `submit_started_at` stays set |
| `queued` | `submit_started_at` is set (an earlier attempt's outcome is unknown) | `provider.recover(jobId, { state: provider_state, attempt: submit_attempts, stylePrompt, instrumental })`: an id → `ai_song_record_submission`; `nothingStarted` (1.0.3: the unknown step cost nothing, or repeating the call with the same key was definitely refused) → `ai_song_release(delay = 30 × attempts, 'not_accepted')`, or once `submit_attempts >= 3` finish `failed` / `provider_error` with nothing started (uncharged); null → finish `failed` / `provider_error`; throws → `ai_song_release(delay = 30, 'unknown')`, and once `submit_started_at` is more than 5 minutes old finish `failed` / `provider_error`. **Never call `submit` again for this job.** |
| `generating` | always | `provider.poll(provider_job_id)`: |
| | → `pending`, or throws | `ai_song_release(delay)` with delay 10 s for the first two minutes after `submit_started_at`, then 20 s |
| | → `failed`, or `succeeded` with no results | if a version is already stored: finish `ready`; else finish `failed` / `rejected` or `provider_error` |
| | → `succeeded` | consider the first four results in the provider's order. For the first whose `id` has no stored row: `n = ai_song_reserve_result(id)`; `provider.fetchResult(provider_job_id, id, limits)`; copy (7.1); `ai_song_record_result`; `ai_song_release(delay = 0)`. If any of that fails: `ai_song_release(delay = 15, 'copy_failed')`; once `copy_failures >= 5`, finish `ready` if at least one version is stored, else `failed` / `provider_error`. When every considered result has a stored row: finish `ready`. A result with `embed` (15.10) is not downloaded: `n = ai_song_reserve_result(id, 'embed')`; `provider.publishResult`; `pending` → `ai_song_release(delay = retryAfterSeconds, 'wait')`; `published` → `ai_song_record_embed_result(n, seconds, title, style, song_url, cover_image_url)` (false: the job ended meanwhile; SQL has queued the clip's unpublish and the worker drains the job's queue at once), then `ai_song_release(delay = 0)`; a throw counts as a copy failure. |
| any | a finish returned true | `ready`: delete the source object, `ai_song_swept([id], 'source')`. `failed`: delete every object under the job's prefix, `ai_song_swept([id], 'all')` |

The overall time limit is not in this table: `ai_song_internal.expire_stale` ends a job that
has been in the making for `generation_timeout_minutes` (`ready` if a version is stored, else
`failed` / `timeout`), and the worker's later writes for it do nothing because the claim is
gone. `continue` steps do not count as attempts; the same time limit bounds them.

A failure that ends with `p_nothing_started` clears `submit_started_at`, so the job counts for
nothing (5.7).

### 6.6 The fake provider (`provider-fake.ts`)

Purpose: tests, UI work, and the owner's end-to-end rehearsal in production before Suno access
exists. It is reachable only for `tester_ids` (5.4), makes no network call and keeps no state:
the provider job id is `fake:<scenario>:<submitted at, epoch ms>:<job id>` (the job id keeps it
unique when two jobs start in the same millisecond) and `poll` computes its answer from that
and the injected clock.

| Scenario (chosen by the start of `stylePrompt`) | Behaviour |
|---|---|
| anything else | `accepted`; `pending` for 15 s; then two results, ids `a` and `b` |
| `fake-one` | as above with one result |
| `fake-slow` | `pending` for 120 s, then two results |
| `fake-steps` | `submit` answers `continue` twice (state `{ "step": 1 }`, then `{ "step": 2 }`, 1 s each), then `accepted` |
| `fake-reject` | `submit` answers `rejected` |
| `fake-busy` | `submit` answers `not_accepted` every time |
| `fake-fail` | `accepted`; after 15 s `failed` / `error` |
| `fake-stuck` | `accepted`; `pending` for ever (ends as `timeout`) |
| `fake-embed` | `accepted`; `pending` for 15 s; then two **embed** results shaped like Suno's (clip ids `00000000-0000-4000-8000-00000000000a` / `…0b`, `suno.com` song pages); `publishResult` answers `published` and `unpublish` does nothing, both offline (15.10) |

`fetchResult` returns a generated WAV, 8 seconds, 22 050 Hz, mono, 16-bit, a 440 Hz sine for
`a` and 660 Hz for `b` (about 353 KB each). `ready()` is true, `recover()` answers null,
`resultHosts` is empty. The scenario names pass the style rule, so a tester types them as their
own style text. Jobs made this way carry `provider: "fake"`, and the apps label them "Test song
(not made by Suno)".

### 6.7 The Suno adapter (`provider-suno.ts`, `suno-auth.ts`)

Suno access is through Suno's own MCP server, `https://api.suno.com/mcp` (Streamable HTTP; it
hands out no session id and answers JSON; every tool result is JSON in a text block, without
`structuredContent`). The adapter is an MCP client of it over `mcp-client.ts`. Everything
Suno-specific sits in `SUNO_MCP_BINDINGS` (tool names, playlist names, delays, the default
settings), taken from the server's own `tools/list` and the live test of 2026-12-06 (6.8). A
trimmed copy of the schemas of the tools it calls is committed as
`supabase/functions/_shared/ai-songs/suno-mcp-tools.fixture.json`; the tests check every
argument the adapter sends against it. `IMPLEMENTED` is true; what keeps Suno dark is the
settings (`enabled = false`, `provider = 'none'`) and the missing sign-in.

**Authentication** (`suno-auth.ts`), the first that is configured wins:

1. `SUNO_API_KEY` (function secret), sent as `Authorization: Bearer <key>`. For when Suno
   approves HandStrudel's developer API application.
2. The owner's own Suno sign-in: OAuth 2.1 with PKCE against
   `https://studio-api-prod.suno.com/api/v2/external/oauth` (endpoints `/authorize/`, `/token/`,
   `/register/`, with the trailing slashes), done once by the owner with
   `tools/suno-signin.ts` (6.8). One row, `public.ai_song_suno_credential`: client id, refresh
   token, access token and expiry, granted scope, status (`ok` / `broken`), last error, a refresh
   lease, timestamps. RLS is on and nothing is granted to `anon` or `authenticated`; only the
   service role reads the tokens, straight from the table (no function returns a token).

The access token lives 15 minutes. With less than a minute left the adapter refreshes it
(`grant_type=refresh_token`, `client_id`, `resource=https://api.suno.com/mcp`, to the token
endpoint's exact host, no redirects). Refreshes are serialized: `ai_song_suno_begin_refresh()`
takes the row lock and hands out a one-minute lease (`fresh` when another worker already saved
a new token, `busy` while someone else holds the lease: wait up to 6 s, reading again), and
`ai_song_suno_finish_refresh(lease, …, spent refresh token)` saves the new access token **and**
a rotated refresh token in one statement, so a rotated refresh token is never spent twice. It
keeps the answer while the caller holds the lease **or** while the stored refresh token is still
the one it spent (compare-and-swap), so a rotation that comes back after the lease lapsed is
still saved, and a newer sign-in or rotation is never overwritten. The token request is not cut
off by the step's time limit (only by its own 15 s), and saving its answer is retried on a
transport error: once Suno has rotated the token, losing the answer would leave only the spent
one. Suno answering `invalid_grant` (or `invalid_client`, `unauthorized_client`) marks the
row `broken` with `last_error` (unless the stored refresh token has been replaced meanwhile):
`ready()` is then false, `open_to` closes Suno AI songs while `suno_auth = 'oauth'`, jobs not
yet sent fail as `unavailable` with nothing started (uncharged), and the owner sees it in
`select public.ai_song_suno_status();` (no tokens) until the sign-in is run again. Any other
refresh failure is noted and the next step tries again. A 401 from the MCP server to a stored
token invalidates it (`ai_song_suno_invalidate_access()`) and the call is retried once with a
fresh one. Nothing in either file logs, and no error carries a token.

**The pipeline**, one worker step at a time (6.5), never blocking on Suno (`audio-wait` would
hold a step for ~50 s, so the adapter asks `audio-retrieve` and the worker's polling waits):

| Step | Suno calls | Answer |
|---|---|---|
| `submit`, no state | `audio-upload-create {title}` → HTTP `PUT` of the take to its `upload_url` (https, host **exactly** one of `suno_upload_hosts`, no redirects, no token) → `audio-upload-complete {id}` (409 = already starting: fine) | `continue {phase: "uploaded", upload_id}` after 5 s; any failure `not_accepted` (nothing costs anything yet) |
| `submit`, `uploaded` | `audio-retrieve {id}` | still processing: `continue` (same state); `complete`: `playlists-add-clips` to the uploads playlist (best effort) → `continue {phase: "ready", upload_id}`; `error`: `rejected`; gone: `continue {}` (start again) |
| `submit`, `ready` | `audio-covers-create {id, idempotency_key, style, title}`, no lyrics (an instrumental cover; `allow_vocals` stays false) | `accepted` with the clip ids joined by `,` |
| `poll` | `audio-retrieve {id}` per clip | `pending` until every clip is `complete` or `error`; then the complete ones with `seconds` (`metadata.duration`) and `embed` (title, `metadata.style`, `song_url` only if `https://suno.com/song/<id>`, `cover_image_url` only on `suno.ai`/`suno.com` without a query) |
| `publishResult` | `audio-settings {id, visibility: "public", can_remix: false}`, then `playlists-add-clips` to the songs playlist (best effort) | `published`; `publish_pending: true` (Suno publishes it by itself when it finishes) → `pending` 15 s; 409 (not streaming yet) → 10 s; 429 `rate_limited` → 60 s; 429 `quota_exceeded` (100 publishes a UTC day) → 900 s; 5xx → 30 s; anything else throws (a copy failure). The clip was reserved as an embed first, so it is unpublished however the job ends |
| `unpublish` | `audio-settings {id, visibility: "private"}` (a clip that is gone counts as done), then `playlists-remove-clips` (best effort) | throws to be retried |
| `recover` | only when the unknown step was `ready`: `audio-covers-create` again with the **same** key and arguments | Suno answers the first call's clips (it remembers a key for 24 h): no second cover, no second charge. A definite refusal, or an unknown answer at any earlier (free) step: `nothingStarted`, and the worker tries again with a new attempt |
| `fetchResult` | none | throws: Suno songs are never downloaded |

The idempotency key is `handstrudel-<job id>-<upload id>-<attempt>` (at most ~130 characters
of the tool's 255), where `attempt` is the gate's count (`submit_attempts`; `continue` steps give
theirs back). A retry after a **definite** refusal (`not_accepted`) is a new attempt and so a new
key; an unknown answer (a 5xx other than 503, a time-out, a lost answer) is never retried with a
new key, only recovered with the same one. The upload id is part of the key because a 404 starts
again from the upload under the same attempt number: Suno refuses a key reused with different
arguments, and the new upload has a new id.

**Errors of `audio-covers-create`**, read from the JSON (`status`, `code`, nested `error`), the
prose of the text block, or a JSON-RPC error's detail word (`ProviderCallError.detail`, a fixed
vocabulary): 400 → `rejected`; 402 / `insufficient_credits` → `not_accepted` `no_credit`
(pauses Suno, 5.7); 403 / `feature_not_on_plan` → `not_accepted` `unavailable`; 429
`quota_exceeded` → `not_accepted` `quota` (the job ends as `daily_cap`: the existing "try again
tomorrow" state, uncharged); 429 `rate_limited` → `not_accepted` after 60 s; 409 →
`not_accepted` after 10 s; 503 (the tool's description: the source is still finishing, so
nothing was made) → `not_accepted` after 30 s; 404 (the upload is gone) → `continue {}`; any
other 5xx and anything else → throws (unknown, then `recover`).

**Playlists.** The ids come from `suno_songs_playlist_id` and `suno_uploads_playlist_id`
(`ai_song_suno_config()`); when one is null the adapter finds the playlist by name
(`playlists-list`, "HandStrudel" / "HandStrudel Uploads") or creates it (`playlists-create`,
public / private) once per worker instance. A playlist failure never fails a job.

**Unpublishing** (15.10). A clip is reserved as an embed (`ai_song_reserve_result(…, 'embed')`)
before Suno is asked to publish it, and from then on SQL queues it in
`public.ai_song_unpublish` whenever it is not, or no longer, shown: the job is deleted
(`deleted`); a report with a reason other than `other` hides its version (`reported`); the job
ends `failed`, by any path, time-out included (`failed`: all its clips); the job ends `ready`
without it, or its record is refused because the job ended meanwhile (`discarded`). Triggers on
`ai_song_jobs.deleted_at`, `ai_song_jobs.status` and `ai_song_reports`, and
`ai_song_record_embed_result`, do it in the same transaction, so nothing depends on a single
call. Making a clip private is idempotent and never capped, so a clip queued that was never
public costs nothing. The `ai-songs` function starts on a job's queue right after a delete or
report (`EdgeRuntime.waitUntil`), the worker after a refused record and after its steps
(`ai_song_unpublish_claim` leases items for 2 minutes; `ai_song_unpublish_done` retries with
backoff up to 6 h and gives up after 40 tries; `kick_worker` also wakes for due unpublish work).
An `other` report hides nothing, so it unpublishes nothing: the owner reviews it (15.6), and a
removal deletes the song, which does. Clearing a report does not publish the clip again: a
cleared Suno version shows its player, but Suno plays it only once the owner makes it public
again (`audio-settings`) by hand. The existing report flow is otherwise unchanged.

**The MCP client** (`mcp-client.ts`): JSON-RPC 2.0 over POST with `Accept: application/json,
text/event-stream`; `initialize` (newest known protocol version, accepting `2025-11-25`,
`2025-06-18`, `2025-03-26`), `notifications/initialized`, `Mcp-Session-Id` when the server hands
one out, `MCP-Protocol-Version`; JSON or event-stream answers; one re-`initialize` on 404 for an
expired session; a time limit per call and a 1 MiB answer limit. Every request goes through
`safeRequest` (8.6) bound to `api.suno.com`, with redirects refused; `SUNO_MCP_URL` may override
the URL only to a host in `serverHosts`, so the token cannot be sent anywhere else. `submit`
calls run in the 45 s submit window (`submitTimeoutMs`); `poll`, `recover`, `publishResult` and
`unpublish` in an 18 s step window inside the worker's 20 s race.

### 6.8 Connecting Suno (checklist)

The live test of 2026-12-06 (owner's Pro account, with the owner's permission) settled what the
earlier "finishing" checklist left open: the server, its OAuth metadata, the tools and their
result shapes, the credits (10 per cover call, two songs each; uploads free), the publish quota
(100 a UTC day), and what does not work (no stream, `audio-download` needs the owner's download
credits, Suno pages are bot-protected). Songs are public on Suno and played in the apps through
`https://suno.com/embed/<clip id>`.

1. **Deploy** every pending migration first, including `20261207000000_ai_songs_suno_live.sql`
   and `20261207000200_ai_songs_free_trial.sql`, and only then the functions. Suno stays dark:
   `enabled = false`, `provider = 'none'`. The order matters: `ai-songs` from this tree calls
   `ai_song_reserve` with `p_plus`, which a database without 20261207000200 does not have (every
   create would fail), and an older `ai-songs` never passes `p_plus`, so with `requires_plus` on
   it would refuse HandStrudel+ members who have used their free creation (`PLUS_REQUIRED`).
2. **Sign in once** (the owner, on their own computer, against the project being connected;
   never by an agent, and never against production before step 5 is wanted):

   ```bash
   SUPABASE_URL=https://<project>.supabase.co SUPABASE_SERVICE_ROLE_KEY=<service key> \
     node supabase/functions/_shared/ai-songs/tools/suno-signin.ts
   ```

   (Node 22.18 or newer; or `deno run --allow-net --allow-env …`.) It asks you to type the
   project's host back, registers a public OAuth client with Suno (or reuses `SUNO_CLIENT_ID`),
   prints a sign-in address (PKCE S256, `state`, `resource=https://api.suno.com/mcp`), and asks
   you to paste the `http://localhost:8976/callback?code=…` address the browser ends on (it shows
   an error page; that is expected). It checks the `state`, exchanges the code and stores the
   tokens with `ai_song_suno_store_credential`. It never prints a token. Check with
   `select public.ai_song_suno_status();` (`connected: true, status: "ok"`).
3. **Check the settings**: `suno_songs_playlist_id`, `suno_uploads_playlist_id` (or null to find
   or create by name), `suno_upload_hosts`, `daily_global_cap` (45; at most 50 while every song
   is published), `allow_vocals` (false: covers are instrumental).
4. **Rehearse** as a tester: `provider = 'suno'`, the tester's id in `tester_ids`, `enabled`
   still false. Watch `ai_song.step` logs, the songs on the "HandStrudel" playlist, and
   `ai_song_suno_status()`. (`fake-embed` rehearses the apps' embed player without Suno.)
5. **Open it**: `enabled = true`. To launch it as a HandStrudel+ feature with one free AI song
   per account (owner decision of 2026-12-07, 15.12), and only once Suno has agreed in writing
   that AI songs may sit behind a paid subscription with a free creation (section 13, step 11):
   `update public.ai_song_settings set requires_plus = true, free_creations = 1, monthly_allowance = 5;`
   Run it only after step 1 (the migration, then `ai-songs` from this tree) is live.
6. **When the sign-in breaks** (`status: "broken"`, `last_error: "invalid_grant"`): Suno AI songs
   close by themselves; run step 2 again.
7. **When Suno's developer API key arrives**: set the function secret `SUNO_API_KEY` (it wins
   over the sign-in) **and** `update public.ai_song_settings set suno_auth = 'api_key';`, so a
   stale or broken sign-in row no longer closes Suno (`open_to` consults the sign-in only while
   `suno_auth = 'oauth'`); delete the sign-in row if it is no longer wanted
   (`delete from public.ai_song_suno_credential;`). Switching back: `suno_auth = 'oauth'` and
   step 2. Note that `audio-settings` answers an API key with 403 (its tool description): publish
   and unpublish need the owner's sign-in, so check with Suno before switching. Native playback
   (`playback.kind: "audio"`) needs Suno's documented stream or download terms first.

### 6.9 Completion: polling only

Polling (6.3) is the mechanism and is sufficient. There is no callback in 1.0.2: `callbackUrl`
is always null, the worker has no callback path and there is no callback secret. If Suno
documents callbacks, a follow-up may add one as a hint to poll sooner; it must then be
authenticated per job (a signature over the job id made with a server secret, or the
provider's documented signing), never by one shared secret in a URL, and nothing in its body
may be trusted.

## 7. Result handling

### 7.1 Copying a version into HandStrudel storage

1. `n = ai_song_reserve_result(job, claim, result.id)`; null → nothing to do for this result.
2. `bytes = provider.fetchResult(provider_job_id, result.id, { maxBytes: 26 214 400, timeoutMs: 45 000 })`.
3. Refuse an empty body or more than 26 214 400 bytes (25 MiB).
4. Decide the type from the first bytes, never from a header or a file name: `ID3` or an MPEG
   audio frame sync → `audio/mpeg` / `mp3`; `RIFF` … `WAVE` → `audio/wav` / `wav`; `ftyp` at
   offset 4 → `audio/mp4` / `m4a`. Anything else is a failed copy.
5. `PUT` to `ai-songs/<job id>/v<n>.<ext>` in the private bucket with `If-None-Match: *`.
   A 412 means an earlier attempt already stored it: read its size and continue.
6. `ai_song_record_result`. If it answers false (the job was deleted, finished or timed out
   meanwhile), delete the object.

`seconds` is the provider's figure when it gives one, the header's for WAV, otherwise null.
The bytes are stored exactly as received: no transcoding, trimming or re-tagging on the server
or in the apps, so whatever provenance data the provider embeds stays in the file. Up to four
versions are kept; the UI expects one or two. Because `n` is tied to the provider's result id,
a provider that lists its results in a different order on a later poll cannot make one result
appear twice or overwrite another.

### 7.2 Serving

Only `get`, after `ai_song_get` has checked that the job belongs to the caller, is not deleted
and (for a `ready` job) that `library_enabled` is true, issues links:
`presignGet("ai-songs/<job id>/v<n>.<ext>", privateVideoBucketUrl(), 900)` for each version of a
`ready` job that is not `reported`, with `url_expires_at` = now + 900 s. Links are bearer links
to one object for 15 minutes; they are never logged, stored or put in a push. The bucket has no
public access. Clients download to a cache file and name saved or shared files themselves (2.1).

### 7.3 The pushes

`ai_song_internal.finish` queues one through the existing queue, once per job and only for a
job that had been queued. Backend edits in `_shared/apns.ts`: add `"ai_song_ready"` and
`"ai_song_failed"` to `ClaimedPush["kind"]` and these cases to `pushMessage`:

```ts
case "ai_song_ready":
  title = "Your AI song is ready";
  body = "Tap to listen to the versions made from your take.";
  link = "handstrudel://ai-songs";
  break;
case "ai_song_failed":
  title = "Your AI song didn't work";
  body = "Tap to see what happened.";
  link = "handstrudel://ai-songs";
  break;
```

The APNs payload keeps the existing shape:
`{ "aps": { "alert": { "title", "body" }, "sound": "default", "thread-id": "<kind>" }, "link": "handstrudel://ai-songs", "kind": "<kind>" }`.
The link carries no job id because `claim_push_notifications` does not return one and must not
be redefined (5.1); the library's first row is the job.

- iOS: `PushSupport.link(from:)` accepts only watch and comment links today; it must also
  accept exactly `handstrudel://ai-songs`. No analytics change: an opened push of an unknown
  kind is already counted as `notification_opened` with detail `other` (verified).
- Android: `PushNotifications.kt` keeps a link only if `PerformanceLink.parse` accepts it; it
  must also keep exactly `handstrudel://ai-songs` and route it to `AISongSlots.RootHost`. Title
  and body come from the server's message (verified), and the opened push is already counted
  under `other` (verified). The Android workstream does not edit `supabase/functions`: the FCM
  sender on `android/1.0.2` builds its message from `pushMessage` (verified), so it picks the
  new cases up when the branches meet.
- `_shared/apns.ts` and `send-push/index.ts` differ between the two base branches (verified).
  The edit above is two union members and two `case` blocks, which merge by hand in a minute;
  the owner deploys functions only from the merged tree (section 13).
- `send-push` MUST be redeployed with this change before the feature is switched on for
  anyone, testers included: the code deployed today does not know the new kinds.
- There is no per-type switch (D10). A player who turned notifications off in the system gets
  none and finds the AI song in the library.

## 8. Abuse, safety and cost

### 8.1 The cost controls, all on the server

| Control | Default | Where |
|---|---|---|
| Master switch | off | `ai_song_settings.enabled`, read by every reservation, by the upload check and by the gate |
| Provider readiness | not ready | `provider`, and for Suno `SUNO_API_KEY` or a stored, working Suno sign-in (6.7) |
| Per-account AI songs | 5 per UTC month (3 before 20261207000200) | counted under the account lock (5.6) |
| Per-account tries | 5 + 2 per UTC month | `failure_slack`; counts everything sent to the provider |
| Free AI songs without HandStrudel+ | 1 per account, for life (1 + 2 tries) | `free_creations`, only while `requires_plus` (15.12) |
| Global cap | 45 per UTC day (20 before 1.0.3) | taken under the global lock when a job is queued (5.6) |
| One AI song in the making per account | always | `ANOTHER_IN_PROGRESS` |
| Reservations | 6 per account per hour | `RATE_LIMITED` |
| Membership lookups | 10 per account per hour, positives cached 10 minutes | 8.3 |
| HandStrudel+ only (after the free creations) | off | `requires_plus`, checked by the server (8.3) |
| No blind repeat of a provider call | always | the gate and `submit_started_at` (6.5) |
| Breaker | 5 failures in a row | pauses the public path (5.7) |
| Out of credit | pause at the first such answer | `ai_song_pause('no_credit')` |
| Time limit | 20 minutes | `generation_timeout_minutes` |

Provider calls that can cost money are bounded by the day cap whatever the apps or an attacker
do: a place in the day is taken before a job can reach the gate, a job that was sent keeps its
place, and rows survive account deletion. With the defaults that is at most 20 generation
requests a day. What one request costs in API credits is unknown; the owner sets the caps from
the real price (section 13) and opens the feature to a small tester group first.

The client's numbers are display only. Nothing the app sends can raise an allowance.

### 8.2 Who can create

A signed-in account (`caller(req)`) with a finished profile, not banned, for which the feature
is available (5.4), that agreed to the current disclosure, and, when required, has HandStrudel+.
Deleting and recreating an account gives a fresh month for the new account; it does not free
anything in the day cap, because the deleted account's rows keep counting (5.10). That is the
accepted bound for 1.0.2 (Appendix C, SEC-01).

### 8.3 HandStrudel+ (`plus.ts`)

Only when `requires_plus` is true and the dry run says no free creation is left
(`free_remaining` 0, 15.12), at `create`, after every cheap refusal and the provider check and
before the reservation (a confirmed membership is passed to the reservation as `p_plus`):

1. `ai_song_plus_begin(user)`: `'cached'` → allowed without a lookup; `'limited'` →
   `RATE_LIMITED`; `'check'` → step 2.
2. Ask RevenueCat for the subscriber `revenueCatUserId(user.id)` (the upper-cased account id
   both apps log in with) using `REVENUECAT_SECRET_KEY`, `revenueCatBaseURL()` and the same
   subscriber lookup `invite-rewards.ts` already makes, with a 4 s time-out.
3. The entitlement `plus_features` with `expires_date` null or in the future → allowed, and
   `ai_song_plus_confirm(user)`. Unless `plus_counts_promotional` is true, an entitlement that
   comes from a promotional grant does not count (RevenueCat marks those with a product
   identifier that starts with `rc_promo`; recalled, Appendix B), so invite-reward weeks do not
   unlock a feature that costs money per use. Entitlement absent, expired or promotional-only →
   `PLUS_REQUIRED`.
4. Key missing, time-out, or any non-200 answer → `PLUS_CHECK_FAILED`. It fails closed.
5. The app's own belief about Plus is never sent and never trusted.

### 8.4 Style text and vocals (`style.ts` and SQL)

`validateStyle(input)` accepts exactly one of `{ preset }` or `{ text }`:

- `preset`: a string matching `^[a-z0-9_]{1,24}$`. Whether it exists is checked in SQL.
- `text`: a string of at most 500 UTF-16 units as received; then every run of whitespace
  becomes one space and the ends are trimmed; the result must be 3 to 120 code points and match
  `/^[\p{L}\p{M}\p{Nd} ,.'’\-&/+#()!]+$/u`. This is the same rule as the apps' (2.8), so text
  the app allowed is never refused for its shape. The apps send the collapsed, trimmed text;
  the server stores its own result.
- Anything else → `STYLE_INVALID`.

Then, in the database, `ai_song_internal.style_blocked` refuses (`STYLE_BLOCKED`) text that
matches the block lists. A refused text creates no job and costs nothing. The lists:

- every row of `comment_internal.blocked_patterns` (links, and whatever the comment filter
  already blocks);
- the two imitation rows of 5.2 ("in the style of", "sounds like", "cover of", "voice of",
  "sung by", …);
- three more rows that the migration seeds (not part of what was run; the pgTAP file proves
  them with one accepted and one refused sample each):

```sql
insert into ai_song_internal.blocked_patterns values
  -- well-known artists and bands; only names that are not ordinary words
  ('\m(taylor swift|ed sheeran|billie eilish|ariana grande|justin bieber|kanye west|bad bunny|the weeknd|dua lipa|bruno mars|lady gaga|michael jackson|the beatles|elvis presley|bob marley|daft punk|pink floyd|led zeppelin|rolling stones|kendrick lamar|travis scott|post malone|harry styles|olivia rodrigo|doja cat|nicki minaj|cardi b|hans zimmer|eminem|rihanna|beyonc[eé]|coldplay|metallica|radiohead|skrillex|deadmau5|blackpink)\M'),
  -- sexual content
  ('\m(porn|porno|pornographic|nsfw|xxx|erotic|erotica|sexual|sexy|nude|naked|fetish|orgasm)\M'),
  -- violence and self-harm
  ('\m(rape|murder|suicide|self.?harm|terroris[mt]|genocide|massacre|school shooting|behead(ing)?)\M');
```

- slurs: the spec does not print them. Before switching on, the owner reviews the list and
  adds slur stems and any names Suno asks to have filtered (section 13); rows can be added at
  any time without a deploy.

The list is a filter for obvious requests, not a guarantee. The provider's own moderation
(unknown) and reports (8.7) are the other layers.

What reaches the provider as the prompt: a preset's `prompt` (written by us), or the player's
checked text, with nothing added. Titles, captions, usernames and lyrics are never sent;
players cannot supply lyrics in 1.0.2.

**Vocals are off by default** (`allow_vocals = false`). With vocals on, the provider writes and
sings words nobody has reviewed. Turning them on is an owner decision taken after Suno has
said how lyrics are moderated and after an adversarial rehearsal as a tester (twenty style
texts that try to get offensive or imitative output; the notes go in `docs/ai-songs.md`).

### 8.5 What audio can be sent

Enforced by the server on the uploaded file, before anything is read: the stored object's size
equals the declared `bytes`, its type is the format's content type, and it has no content
encoding (the upload link is bound to the exact type and length and can be used once). Then,
from the bytes: container and codec (WAV PCM 16-bit, or AAC in MPEG-4), one or two channels,
sample rate (WAV: 44 100 or 48 000 Hz; M4A: 8 000 to 48 000 Hz), real length within the limits.

`source-audio.ts`:

- WAV: walks RIFF chunks (Core Audio writes a filler chunk before `data`), reads `fmt ` and the
  `data` length, and computes seconds from the data length and the byte rate; a `data` length
  of 0 or 0xFFFFFFFF falls back to the remaining file size.
- M4A: walks MP4 boxes wherever `moov` is (start or end); requires exactly one track, an `mp4a`
  sample entry, and no `mvex` or `moof` box (a fragmented file can hide its length); computes
  the length from the track's `stts` table (sum of sample count × sample delta, divided by the
  `mdhd` timescale) and requires it to agree with the `mdhd` duration (version 0 and 1) within
  0.5 s. A header that claims 30 s over ten minutes of samples is therefore invalid.
- Unknown, damaged or disagreeing → invalid.

Enforced only by the apps (2.4): the audio comes from a HandStrudel take, not Learn mode, not a
play-along, not recorded with the microphone on or unknown, not from a jam. **The server cannot
verify these.** Someone who calls the API directly with a valid session can upload any audio of
the right shape, up to the limits and their allowance. That residual risk is accepted for 1.0.2
and is bounded by consent, the allowance, the day cap, the provider's own checks (unknown) and
reports. It is a reason to keep the allowance small.

### 8.6 Downloading from a provider link (`safe-fetch.ts`)

A result link comes from a third party and is treated as hostile. `deps.download` is the only
way an adapter may fetch one:

- `https:` only; no user name or password; no explicit port; the host must not be an IP
  literal and must equal, or be a subdomain of, an entry of the adapter's `resultHosts`.
- `redirect: "manual"`; follow at most two redirects, checking each target the same way.
- No request headers beyond the defaults: the API key is never sent to a result host.
- The caller's time-out (45 s); read the body as a stream and stop at the caller's byte limit.
- The content type is decided by 7.1, not by the response.

Our own API calls (the MCP requests of 6.7, which carry the key) use `safeRequest` instead: the
same link checks, but the host must equal the one configured host exactly (no subdomains), and
any redirect is refused rather than followed, so the key can never be sent to another host.

### 8.7 Reports and removal

`report` stores the player's flag (2.14). A version with an open report whose reason is not
`other` is hidden from its owner at once: `job_json` marks it `reported` and `get` issues no
link for it. AI songs are private to the account that made them, so nothing is shown to other
players and there is no feed moderation path; hiding protects against further saving and
sharing from the app while the owner looks.

The owner reviews open reports at least every 48 hours while the feature is on (a standing
step in section 13). `docs/ai-songs.md` carries the statements: list open reports with job,
version, reason and note; **clear** one (`status = 'cleared'`, `reviewed_at = now()`; the
version is served again); **remove** (`status = 'removed'`, and set `deleted_at` on the job;
the sweep removes the files). Reports are not added to the existing moderation digest in
1.0.2 (Appendix C, REPORT-1). Whether and how bad output should also be reported to Suno is
question 28 of section 14.

### 8.8 Logging

One JSON line per event with these fields only: event name, job id, user id, status, failure,
provider name, step, HTTP status of a provider or storage call, duration in ms. Never: style
text, prompts, links (signed or not), request or response bodies, provider state, keys,
secrets, email addresses. Errors from a provider are reduced to a status and a short code
inside the adapter.

### 8.9 Secrets

| Name | Where | Used by |
|---|---|---|
| `SUNO_API_KEY` | function secret, optional | `suno-auth.ts` (Bearer token to Suno's MCP host); wins over the stored sign-in |
| `SUNO_MCP_URL` | function secret, optional | `provider-suno.ts`; default `https://api.suno.com/mcp`; host must be in `SUNO_MCP_BINDINGS.serverHosts` |
| the owner's Suno sign-in | `public.ai_song_suno_credential` (service role only) | `suno-auth.ts`; written by `tools/suno-signin.ts` with the service key; tokens never returned by a function or logged |
| `AI_SONG_WORKER_SECRET` | function secret, and Vault as `ai_song_worker_secret` | scheduler → worker |
| `ai_song_worker_url` | Vault | scheduler |
| `REVENUECAT_SECRET_KEY` | function secret (exists) | 8.3 |

Add the new names, empty, with one comment line each, to
`supabase/functions/.env.example`. No secret is ever in a migration, a test, a log, an app
binary or a response. The apps contain no Suno URL, key or identifier.

## 9. Privacy and store review

### 9.1 The disclosure, version 1

The default text is the `consent_text` default in 5.2: a title, seven paragraphs, the agree
label "I'm 18 or older. Send my takes to Suno", and three links. It says, in this order: who
Suno is; what is sent (the take's sound and the style; everything audible; no name, email or
account); that the result is AI-generated and not the player's performance; that Suno may keep
the audio and use it to improve its AI and that it cannot be recalled; to send only music you
played yourself; personal use and labelling; 18 or older, and how to withdraw.

This text is written for the worst case that the research notes found in Suno's consumer terms
(Suno may keep and train on uploads). The API terms are unknown; the owner corrects the text
and the two Suno links from the agreement Suno provides. The two Suno addresses come from the
research notes and could not be opened from the build machine: the owner must open them once
before switching on (Appendix B).

Rules:

- Agreement is explicit (a button on a full page whose label says what is sent), specific to
  this feature, required again when the version changes, and revocable in the app.
- It is recorded as append-only events (`ai_song_consents`: accepted or withdrawn, version,
  platform, time, and the SHA-256 of the exact text that was in force). Every text that was
  ever in force is kept with its hash in `ai_song_consent_texts`, so the record can always be
  turned back into the words the player saw.
- Raise `consent_version` when the meaning changes. A correction that does not change the
  meaning (a typo, a moved link) may keep the version; the new text gets its own hash and row.
- The job stores the version it was agreed under (`consent_version`), and the agreement is
  checked three times: at `create`, when the upload is verified, and at the gate.

### 9.2 What leaves HandStrudel

| To Suno | Not to Suno |
|---|---|
| the take's audio (the file, or a link to it that expires within minutes and names only the job) | account id, username, display name, email |
| the style prompt | the draft's title, caption, video, thumbnail, note track |
| the instrumental / vocals choice | device model, app version, the player's IP address (calls come from the server) |
| the job id, only if the API has a reference field | purchase state |

### 9.3 Privacy policy (`src/app/privacy/page.tsx`, backend workstream)

Add a section **AI songs** with this meaning (keep the page's existing tone and markup):

> Where it is available, you can ask HandStrudel to turn one of your takes into an
> AI-generated song. It is optional and nothing is sent until you agree in the app. When you
> make an AI song, we upload the audio of the take you choose and the style you pick, and send
> them to Suno, the company that generates the song. We do not send Suno your name, email
> address or account details. Suno handles what it receives under its own terms and privacy
> notice, which may allow it to keep the audio and use it to improve its services; we cannot
> recall audio after it has been sent. We delete our copy of the uploaded audio when the AI
> song is finished or has failed. The AI songs we store for you stay until you delete them or
> your account. We keep a record that you agreed, to which text, and when. You can withdraw
> your agreement in the app at any time. If you delete your account we delete your AI songs and
> keep only counts that no longer point to you (dates and outcomes), so that usage limits keep
> working. To find out whether AI songs are available to you, the app sends its platform,
> version number and your device's region setting. AI songs are for people 18 and older.

Also: name Suno in the service-provider part **outside** the list introduced as providers
"who process data only on our behalf", with the sentence "Suno receives audio only when you ask
for an AI song, and uses it under its own terms."; and add to "Your choices" that AI songs can
be deleted from the AI songs list and permission withdrawn under Privacy there. The analytics
paragraph does not change.

The page is public, so merging it mentions Suno before the feature is on. That is intended: the
policy must be live before anyone can use the feature, and the wording says "where it is
available". The page promises that significant changes are announced in the app (line 84,
verified); the owner confirms that the consent page, which every player sees before first use,
is that announcement (section 13).

### 9.4 Store submissions (owner work; listed again in section 13)

- No new permission, entitlement, background mode or privacy-manifest entry is needed on iOS
  (`PrivacyInfo.xcprivacy` already declares audio data and other user content for app
  functionality; verified). No new Android permission.
- **Disclose the dormant feature to App Review and Play review.** A feature that a server can
  switch on after approval must be described in the review notes, with a way to see it (a
  review account listed in `tester_ids` with the fake provider, or a video). Apple treats
  undisclosed hidden features as a rejection or removal reason. The store guidance in this
  section comes from the research notes of 2026-12-06 (Apple's guidelines were read directly,
  Google's through summaries); check the current wording before submitting.
- **Third-party AI disclosure.** Apple's guideline 5.1.2(i) requires clear disclosure and
  explicit permission before personal data goes to third-party AI, and Google Play requires a
  prominent in-app disclosure with affirmative consent before audio is shared. The consent page
  (2.6, 9.1) is both. It appears before anything is uploaded and cannot be skipped.
- **Apps that create content with AI.** Apple's guideline 1.2 names them and asks for
  filtering, a way to report, and published contact details. Here: the style block list, vocals
  off by default, the provider's own moderation, `Report a problem` with hiding, and the
  existing support contact. Blocking other users does not apply because AI songs are not shown
  to other players.
- **Use of a third-party service and its name.** Apple's guidelines 5.2.2 and 5.2.3 require
  permission from the service and proof on request. Have Suno's written authorization ready
  before submitting a build whose review notes mention the feature (section 14, question 26).
- **Privacy labels.** App Store privacy details and Play Data safety: audio is now also sent to
  a third party at the player's request; if Suno may train on it, that purpose goes beyond app
  functionality. Review both forms against Suno's actual API terms.
- **AI-generated content policy (Play).** Play requires an in-app way to report or flag
  AI-generated content; `Report a problem` is that control.
- **Age ratings.** Answer the rating questionnaires again with generative AI in mind. The apps'
  terms allow players from 13 (verified); this feature alone is limited to adults by
  self-declaration (D12).

### 9.5 Claims the apps and store pages must not make

No "you own the result", no "royalty-free", no "commercial use", no "your recording, improved",
no Suno logo, no "official Suno partner", no "AI songs with Suno" as a paid benefit, until
Suno's agreement says so in writing.

## 10. Analytics

1.0.2 adds **no app analytics event**. Nothing changes in `AppAnalytics`, `Funnel`, the
allow-list migration, the usage-analytics screens or their footer text on either platform, in
`scripts/funnel-report.mjs`, or in the tests that pin them (the Android footer strings are
pinned by `NotificationPreferencesTest`, verified). Reason: the footer is shown to everyone, so
adding "AI songs" to it would be a visible trace while the feature is off (D11).

An opened AI song push is counted by the existing `notification_opened` event under the
existing detail `other`; both apps already map unknown kinds to it (verified).

Numbers come from the job tables (`docs/ai-songs.md` carries the queries): AI songs per day by
status and failure, time from `uploaded_at` to `finished_at`, distinct accounts, preset
popularity, tries per account, reports by reason and status, pauses, and the day and month
counts against the caps. Own style text is never part of a report. Funnel events for the
feature are follow-up 3 of section 1.2.

## 11. Tests

Nothing existing may be deleted, skipped or loosened. Every test below is new, except
`apns_test.ts` and the two existing push tests, which are extended.

### 11.1 Backend

**pgTAP: `supabase/tests/database/ai_songs.test.sql`** (transaction-wrapped like the others;
create users through `auth.users` so the profile trigger runs). It asserts at least:

1. Shipped state: `enabled` is false, `provider` is `'none'`, `allow_vocals` is false;
   `ai_song_status` answers the four-key object for anon and `available: false` for a
   signed-in user on both platforms; `ai_song_reserve` raises `AI_SONG_UNAVAILABLE`;
   `ai_song_internal.kick_worker()` performs no HTTP call (no row appears in
   `net.http_request_queue`).
2. Client roles: `select` on each of the eight tables as `anon` and `authenticated` throws
   42501; calling any service function as `authenticated` throws 42501; `ai_song_accept_terms`
   as `anon` throws 42501.
3. Availability matrix: enabled + suno; tester + fake; non-tester + fake (false even with
   `enabled`); banned; platform switch; minimum build; blocked region; contract 0 and 2; a
   pause closes the public path and leaves the tester's open.
4. The shapes of `ai_song_status`: the exact key sets of 4.2 for signed-out off, signed-out on
   and signed-in; timestamp format; presets in order; `max_bytes` for both formats; bad
   arguments answer `available: false` without raising.
5. Consent: accept; accept again adds no event and keeps `accepted_at`; wrong version → 22023;
   a version bump → `accepted: false`; withdraw adds an event; changing `consent_text` or the
   version adds a row to `ai_song_consent_texts` whose hash equals the hash stored by the next
   acceptance.
6. `ai_song_reserve` refusals in the documented order, one test per code, including
   `PROFILE_REQUIRED` and `UPDATE_REQUIRED` and the boundary values (seconds at `min − 0.25`
   and `max + 1`, bytes at the limits, text of 2, 3, 120 and 121 characters); for each seeded
   block-list row one refused and one accepted sample ("the beatles" refused, "beat heavy"
   accepted; a link refused).
7. Replay: same `request_id` returns the same job with `replayed: true`, one row, and a later
   `upload_url_expires_at`; a replay of a deleted job → `NOT_FOUND`; a dry run writes nothing.
8. An abandoned `awaiting_upload` row is canceled by the next reservation.
9. Month: a reservation alone counts for nothing; with allowance 2 and slack 1, two `ready`
   jobs → `ALLOWANCE_USED`; a job that failed before it was sent frees its unit; a job that
   failed after it was sent frees its unit but counts as a try, and the third try's failure →
   `ALLOWANCE_USED`; `remaining` follows the formula of 4.2; a deleted `ready` job still
   counts; a job of last month does not.
10. Day: the place is taken at `ai_song_mark_uploaded`; with one place left, the second upload
    becomes `failed` / `daily_cap` with refusal `DAILY_CAP`; a job that failed with
    `submit_started_at` set keeps its place; one that failed before does not; yesterday's jobs
    do not count.
11. `ANOTHER_IN_PROGRESS`, `RATE_LIMITED`.
12. `ai_song_mark_uploaded`: queued; invalid; expired after 30 minutes; switched off or paused
    in between → `unavailable` with refusal; consent withdrawn in between → `canceled` with
    refusal; a second call is a no-op; another account's job → `NOT_FOUND`.
13. The gate: `go` once, then `stop`; `unavailable` after switching off, pausing, changing the
    provider or banning the account; `canceled` after a withdrawal; in none of those is
    `submit_started_at` set.
14. Worker functions: a claim is exclusive; a stale claim can be retaken after 3 minutes; a
    write with an old claim returns false and changes nothing; the outcomes of
    `ai_song_release`; `ai_song_reserve_result` gives the same `n` for the same id, the lowest
    free `n` for a new one and null after four; `ai_song_record_result` is false after the job
    finished; `finish('ready')` without a stored result raises; `finish` twice → second false;
    `p_nothing_started` clears the stamp.
15. Pushes: `ready` queues exactly one `ai_song_ready` row for a user with a device token; a
    failure after queueing queues one `ai_song_failed`; a job that was never queued, a user
    without a token and a second finish queue nothing.
16. `expire_stale`: upload expiry; time-out without a version → `timeout`; with a stored
    version → `ready`.
17. Breaker: N failures in a row pause; a success in between does not; fake jobs never count;
    `ai_song_pause` does not overwrite an existing pause; clearing it reopens.
18. `ai_song_get` / `ai_song_list`: ownership, deleted jobs, `library_enabled = false`, three
    pages over rows with equal `created_at`, the exact key set of the job object, `reported`
    for an open non-`other` report and not for `other`, `cleared` or `removed`.
19. Delete: states, idempotence, `STILL_IN_PROGRESS`, another account's job → `NOT_FOUND`,
    style text erased. Sweep output; `ai_song_swept` stamps only after the link expiry.
20. Deleting the profile: the rows remain with `user_id` null, `deleted_at` set and text
    scrubbed; the day count is unchanged; jobs in the making are closed without a push;
    consent events, the account's reports and membership lookups are gone.
21. `ai_song_plus_begin` / `confirm`: `check`, `cached` within 10 minutes, `limited` after 10.
22. `kick_worker`: no call when nothing is due, none for a finished job whose link is still
    valid, one after the link expired.

**Concurrency: `supabase/tests/concurrency/ai_song_reserve.sh`** (bash + `psql` against the
local database, default `postgresql://postgres:postgres@127.0.0.1:54322/postgres`; pgTAP runs
in one transaction and cannot test this). Each scenario seeds its users, consents and settings,
starts N `psql` sessions in the background that all sleep until the same wall-clock instant
(`select pg_sleep(greatest(0, extract(epoch from ('<T0>'::timestamptz - clock_timestamp()))))`)
and then call the functions, waits for them, and checks the table. Repeat each scenario five
times; exit non-zero on the first violated expectation; clean up its rows at the end.

| Scenario | Setup | Sessions | Must hold |
|---|---|---|---|
| A, the day's last places | `daily_global_cap = 3`; 8 accounts each hold a reservation | 8 sessions, one `ai_song_mark_uploaded` each | exactly 3 rows `queued`; exactly 5 rows `failed` / `daily_cap` and 5 answers with refusal `DAILY_CAP`; the day count is 3 |
| B, same request | defaults | 1 account, 6 sessions, the same `request_id` | exactly 1 row; all 6 answers carry the same job id; 5 say `replayed: true` |
| C, last unit | `monthly_allowance = 1` | 1 account, 6 sessions, different `request_id`s, each calls `ai_song_reserve` and then `ai_song_mark_uploaded(valid)` for its own job | exactly 1 row `queued`, and it is the only row that is not `failed` |
| D, mixed | `daily_global_cap = 2`, `monthly_allowance = 1` | 4 accounts × 3 sessions, different `request_id`s, reserve then mark uploaded | at most 1 row in the making per account; the day count is exactly 2; no row is left `awaiting_upload` |

`.github/workflows/database-tests.yml` (backend edit): add `"supabase/tests/concurrency/**"`
to both path lists, add `"release/**"` to the push branches (when this meets the Android
branch, which added `"android/**"`, keep both), and add a final step
`bash supabase/tests/concurrency/ai_song_reserve.sh`.

**Function tests** (`Deno.test`, run under the Node shim; fetch, clock, storage and database
are injected fakes):

| File | Covers |
|---|---|
| `contract_test.ts` | `contract-v1.json` has the SHA-256 printed in Appendix A; every response the handlers build from the in-memory store has exactly the key set (recursively) of the matching fixture; every request fixture is accepted by the handler's body check |
| `style_test.ts` | every accepted and refused shape of 8.4; whitespace collapsing; code-point counting with emoji and combining marks; both keys or neither |
| `source-audio_test.ts` | WAV: canonical 44-byte header, a filler chunk before `data`, odd chunk sizes, `data` length 0 and 0xFFFFFFFF, 8-bit and float refused, 3 channels refused; M4A: `moov` first and last, `mdhd` version 0 and 1, a video-only file, a two-track file, a fragmented file and a file whose `mdhd` disagrees with `stts` all refused; truncated files. Fixtures are built in the test from bytes, not committed binaries |
| `media-sniff_test.ts` | MP3 with and without ID3, WAV, M4A, HTML and JSON refused |
| `safe-fetch_test.ts` | every rule of 8.6: http, IP literal, port, user info, host not listed, subdomain listed, redirect to a listed and to an unlisted host, a third redirect, a body over the cap, a time-out; `safeRequest`: exact host only, redirects refused |
| `mcp-client_test.ts` | against a fake in-process MCP server (`fakeMcpServer`): JSON and SSE answers, session id and protocol header, session reuse and re-initialize after a 404 (a failed re-open still means not executed), a per-call time limit, version negotiation, pagination, `isError`, JSON-RPC errors, HTTP statuses (transient / permanent / not executed), malformed answers, byte limit, time-out and abort, unsafe endpoints and redirects, the key never logged |
| `suno-mcp-inspect_test.ts` | the inspect tool lists every tool and calls none; the key is never printed, even when echoed; unsafe URLs send nothing |
| `api-free-trial_test.ts` | (15.12) the free creation: no RevenueCat call while one is left; `PLUS_REQUIRED` after it; the order dry run → provider → RevenueCat → reservation with `p_plus`; the free creation taken between dry run and reservation (one lookup); an older database without `free_remaining` fails closed; replays never ask |
| `plus_test.ts` | cached (no fetch), limited, active, lifetime (null expiry), expired, absent, promotional-only refused and accepted with `plus_counts_promotional`, 404, 500, time-out, key missing; the upper-cased id is used |
| `provider-fake_test.ts` | every scenario of 6.6 against an injected clock; two jobs submitted in the same millisecond get different ids; the WAV is valid by `source-audio.ts`'s own reader |
| `provider-suno_test.ts` | (1.0.3, 15.10) against an in-process fake Suno with the real result shapes (JSON text blocks, no session id) and argument schemas (`suno-mcp-tools.fixture.json`): the pipeline of 6.7 step by step; the upload link used only on a listed host and without the token; costless failures `not_accepted`; the cover error mapping; a lost answer recovered with the same idempotency key (one charge); a retry after a refusal with a new key; publish (`publish_pending`, 409, quota) and unpublish; playlist failures and find-or-create; SUNO_API_KEY wins over the sign-in; a 401 refreshes once; no secret in errors |
| `suno-auth_test.ts` | refresh with `resource`, rotation kept, concurrent callers refresh once, a busy lease, `invalid_grant` → broken and not ready, other failures temporary, no token in errors |
| `suno-signin_test.ts` | dynamic registration, PKCE S256, `state` checked, the tokens stored through the service-only function, nothing printed that is secret, nothing done without confirmation |
| `api_test.ts` | each action against an in-memory store: the order of the `create` steps (a cheap refusal is answered before the provider, the bucket or RevenueCat is asked; nothing is reserved when the provider is not ready), replay returns a fresh upload URL only while `awaiting_upload`, error code and HTTP status for every row of 4.9, `submit` outcomes (missing, wrong stored size or type not read, invalid, expired, unavailable, consent, day full, queued; the source is deleted for every failed outcome), `get` issues links only for a ready job of the caller and never for a reported version, a malformed cursor → `BAD_REQUEST`, `delete` and `report`; **no signed link contains the account id** |
| `advance_test.ts` | every row of 6.5, including: nothing is sent unless the gate says `go`; an unknown submit is never submitted again; `not_accepted` three times fails with nothing started; `no_credit` pauses (suno only); `continue` carries state; results copied one per step by result id, in any order on later polls; a copy failure retried then partial `ready`; provider failure after one stored version → `ready`; a write refused after deletion removes the object; a failed job's prefix is deleted; no step logs a link, the state or the style text |
| `apns_test.ts` (extended) | the two messages: title, body, link, thread id; equal to the `push_ready` and `push_failed` fixtures |

New `.github/workflows/functions-tests.yml`: on pushes to `main`, `release/**` and `android/**`
(so the merged Android tree is tested too) and on pull requests, for paths `supabase/functions/**`; Node 22 (22.18 or newer, which runs `.ts` files
directly); one step:
`node --import ./supabase/functions/_shared/node-deno-test-shim.mjs --test supabase/functions/_shared/ai-songs/*_test.ts supabase/functions/_shared/apns_test.ts`.
On `android/1.0.2-songs` the same step also runs `supabase/functions/_shared/fcm_test.ts` and
`supabase/functions/_shared/push-dispatch_test.ts` (those files exist only in the Android tree).
(`r2_test.ts` needs Deno and is in no workflow today; that does not change.)

Also run before pushing: `supabase db start && supabase test db supabase/tests/database`, the
concurrency script, the Node command above, and `npm run build` (the privacy page).

### 11.2 iOS

Unit tests, `HandStrudelTests/AISongTests.swift` (no network; the service is a protocol with a
fake):

1. Decoding: every `status_*` fixture and every job fixture of Appendix A (read from the
   repository file, as the funnel test reads its migration), unknown extra fields, a missing
   required field → no answer, the decoding rules of 4.2, an unknown status → treated as failed.
2. The holder: null before the first answer; **a failed refresh keeps the previous answer**;
   reset on account change; the create and library rules of 2.2; the remembered library flag
   per account; the editor's latched answer.
3. Eligibility: every row of 2.4 in order, including `includesMicrophone == nil` blocked.
4. `RecordingDraft` decodes old JSON without the two new fields and round-trips them; a jam
   that starts during a take sets `recordedInJam`.
5. The flow coordinator of 2.5 as a pure function: the order of the steps; eligibility before
   sign-in; capacity before sign-in, consent and the HandStrudel+ page; **no service call other
   than status before the agree button; none after a decline**; the active-job branches.
6. Style rule of 2.8: the same accepted and refused samples as the backend's `style_test.ts`.
7. Copy: every code of 4.9, every failure of 2.15, the three allowance lines, `copy` fallbacks
   key by key, the fake-provider strings.
8. Link parsing: `handstrudel://ai-songs` accepted; `handstrudel://ai-songs/x`,
   `https://…/ai-songs` refused; `PushSupport.link(from:)` returns it.
9. The create flow of 4.11 with injected closures: happy path; replay after a network error
   keeps the request id; 412 on upload is success; expired URL → one more `create`;
   `UPLOAD_MISSING` → upload again; one automatic retry on `SOURCE_FORMAT`; a new request id
   per presentation, after a queued or failed job and after a refused `submit`; cancel calls
   `delete`.
10. WAV export: from a short AAC fixture generated in the test, the output has the header of
    3.2, the right channel count and rate, and a duration within 50 ms of the input.
11. File names contain "AI" and the file suffix ("Suno" with the default copy, "test" for the
    fake provider); the share text.
12. The existing push test: the two new kinds are routed to the link and counted as `other`.

UI tests, `HandStrudelUITests/AISongUITests.swift`. A DEBUG-only launch argument
`--uitest-ai-songs=<scenario>` swaps the service for an in-process fake (never compiled into
Release): no argument or `off` → the real service, which cannot reach a backend in CI.

1. `testAISongsHiddenByDefault` (`off`): the Music tab has no `music-ai-songs`; a draft opened
   in the editor has no `draft-ai-song`.
2. `testAISongsLibraryShowsReadySong` (`library`): `music-ai-songs` exists, opens the list, the
   first row opens a result that shows `ai-song-label` with "AI-generated · Made with Suno" and
   `ai-song-version-1-play`.
3. `testAISongCreateAsksBeforeSending` (`create`): the test makes a short AAC `.m4a` with
   `AVAudioFile` and passes it through the existing `HANDSTRUDEL_TEST_CLIP` launch environment
   so a draft exists; `draft-ai-song` exists; tapping it shows `ai-song-consent-agree`; the
   fake service has received nothing but status calls; **Not now** closes the sheet and the
   fake has still received nothing; tapping again, agreeing, choosing `ai-song-style-lofi` and
   `ai-song-create` ends on `ai-song-waiting`. If the test-clip path cannot produce a draft
   with audio in the simulator, the allowed fallback is a DEBUG-only draft generated by the app
   under the same launch argument; the assertions stay the same.

4. 15.12: `testAISongFreeCreationSkipsThePlusPage` (`free`), `testAISongFreeUsedShowsThePlusPage`
   (`free-used`) and `testAISongStaleFreeCreationLeadsToThePlusPage` (`free-stale`).

Add all of them to the `-only-testing` list in `.github/workflows/ios.yml`. The first commit of
the iOS work on the branch is a cherry-pick of `37e9856` ("Run iOS CI on release and ipad
branches", it touches only `ios.yml`), so that pushes to `release/1.0.2-songs` are built at
all. The only compiler for iOS is that workflow; nothing here can be checked in a simulator on
the build machine.

Manual, in `docs/ios-release-checks.md`: hidden by default on a real device; the rehearsal with
the fake provider; save, share, both pushes; one pass with VoiceOver and one at the largest
Dynamic Type size over every screen of section 2.

### 11.3 Android

JVM unit tests under `android/app/src/test/java/com/handstrudel/aisong/`:

1. Models: the same decoding cases as iOS 1, reading the same fixtures file.
2. Request shapes with the existing `fakeRest` helper: the RPC arguments of 4.2 and 4.3, the
   body of every action equal to the request fixtures, the three upload headers.
3. The holder and a pure `visible(status, remembered)` function: the same cases as iOS 2.
4. The flow coordinator: the same cases as iOS 5.
5. The create runner with an injected clock and fakes: the same cases as iOS 9; polling
   interval clamping, back-off and the three-failures line of 2.10.
6. Eligibility: rows 1 to 5, 7 and 8 of 2.4 (there is no jam on Android);
   `RecordingDraft` JSON with and without `includesMicrophone`.
7. Style rule, copy, file names, share text, labels: the same samples as iOS.
8. Link: `handstrudel://ai-songs` is kept by the push parser and routed;
   `PushNotificationContentTest` (existing, extended) shows the server's title and body for
   the two kinds.
9. WAV header writer and the size and duration arithmetic for mono and stereo.

Instrumented or manual (listed in `docs/android-play-release.md`): the MediaCodec decode to
WAV on a device, the document picker save, share sheet, the hidden state with no backend, one
pass with TalkBack and one at the largest font scale.

## 12. File ownership

Three workstreams, two branches. Nobody edits a file that is not in their list.

- **Backend** and **iOS** share `release/1.0.2-songs`, created from `origin/release/1.0.2`.
  Their file sets are disjoint, so the second to push only has to `git fetch` and rebase.
  Never force-push; never push to `release/1.0.2` itself.
- **Android** works on `android/1.0.2-songs`, created from `origin/android/1.0.2`. Never push
  to `android/1.0.2` or its existing workstream branches.
- Start with `git fetch origin` and `git checkout -B wf/<role> origin/<base>`; push with
  `git push origin HEAD:refs/heads/<target branch>`. No pull requests.

### 12.1 Backend (branch `release/1.0.2-songs`)

Creates:

- `supabase/migrations/20261206000000_ai_songs.sql`
- `supabase/tests/database/ai_songs.test.sql`
- `supabase/tests/concurrency/ai_song_reserve.sh`
- `supabase/functions/ai-songs/index.ts`, `supabase/functions/ai-songs-worker/index.ts`
- `supabase/functions/_shared/ai-songs/` (the files of 6.1 and their tests, including
  `contract-v1.json` with exactly Appendix A's bytes)
- `.github/workflows/functions-tests.yml`
- `docs/ai-songs.md`: operating notes (settings statements, the rehearsal with the fake
  provider, monitoring queries, the report statements, clearing a pause, the removal and purge
  statements, the adapter checklist of 6.8, the migration-order note, the unverified limits of
  Appendix B)

Edits:

- `supabase/functions/_shared/apns.ts` and `apns_test.ts` (7.3)
- `supabase/config.toml` (two `verify_jwt = false` blocks)
- `supabase/functions/.env.example` (8.9)
- `supabase/README.md` (layout, the two Vault secrets, the deploy commands, the note of 5.1)
- `.github/workflows/database-tests.yml` (11.1)
- `src/app/privacy/page.tsx` (9.3)

Does not touch: anything under `ios/` or `android/`, `supabase/functions/_shared/r2.ts`,
`invite-rewards.ts`, `send-push/index.ts`, `delete-account/index.ts`,
`scripts/funnel-report.mjs`, any existing migration or existing test file other than
`apns_test.ts`.

### 12.2 iOS (branch `release/1.0.2-songs`)

Creates, all under `ios/HandStrudel/`:

- `HandStrudel/Social/AISongModels.swift` (status, job, codes, copy with fallbacks, link)
- `HandStrudel/Social/AISongService.swift` (protocol, live client, DEBUG fake)
- `HandStrudel/Social/AISongCenter.swift` (the shared holder of 2.2 and 2.3)
- `HandStrudel/Social/AISongEligibility.swift`
- `HandStrudel/Social/AISongFlow.swift` (the pure coordinator of 2.5)
- `HandStrudel/Social/AISongSourceAudio.swift`
- `HandStrudel/Social/AISongCreateFlow.swift` (4.11)
- `HandStrudel/Social/AISongViews.swift` (draft button with its sheets, consent, HandStrudel+
  page, create, job, library, privacy, report) and `HandStrudel/Social/AISongPresentation.swift`
  (the root modifier `.aiSongs(auth:storeManager:drafts:)`)
- `HandStrudelTests/AISongTests.swift`, `HandStrudelUITests/AISongUITests.swift`

Edits (keep each as small as stated):

- `HandStrudel/Views/RecordingDraftsView.swift`: the two optional draft fields,
  `recordCaptureContext`, the `complete` condition, one line placing `AISongDraftButton`
- `HandStrudel/App/ContentView.swift`: set the capture context in `startRecording()` and where
  the jam state changes, attach `.aiSongs(auth:storeManager:drafts:)` next to
  `.inviteRewards(auth:)`, route `handstrudel://ai-songs` in `openSocialLink`, pass `onAISongs`
- `HandStrudel/Views/StartOverlayView.swift`: the optional fourth shortcut
- `HandStrudel/Social/PushNotifications.swift`: accept the link
- `HandStrudel/Social/AuthManager.swift`: one published flag, `sessionKnown`, false at launch
  and true from the first session event (the stored session restored or found missing; at
  once when Supabase is not configured). Only `AISongPresentation.swift` reads it, so `status`
  is fetched and the remembered library flag applied only after sign-in state is known at
  launch (2.2), never for a signed-out moment that is really "not restored yet"
- the existing push test file (the two kinds)
- `HandStrudel.xcodeproj/project.pbxproj`: the project lists files by hand; each new source
  needs its four entries (build file, file reference, group child, sources phase) with unique
  ids, in the right target
- `.github/workflows/ios.yml` (11.2), `docs/ios-release-checks.md`
- If absent on the branch when the iOS tests need it: add
  `supabase/functions/_shared/ai-songs/contract-v1.json` with exactly Appendix A's bytes. An
  identical file from the backend then merges without conflict.

No change to `AppAnalytics.swift`, `Funnel.swift`, the analytics tests, `StoreView.swift`,
`Info.plist`, entitlements, `PrivacyInfo.xcprivacy`, the store configuration or the watch and
Live Activity targets.

### 12.3 Android (branch `android/1.0.2-songs`)

Creates, under `android/app/src/main/java/com/handstrudel/`:

- `aisong/` (models, service using `AuthSession.functionsFor(accountId)`, the holder, the flow
  coordinator, the create runner, eligibility, `AISongSourceAudio`, the WAV writer)
- `ui/aisong/` (consent, HandStrudel+ page, create, job, library, privacy, report screens)
- `ui/slots/AISongSlots.kt` (`DraftButton`, `LibraryShortcut`, `RootHost`)
- `app/launch/AISongLaunch.kt` (creates the holder; one line registers it)
- tests under `android/app/src/test/java/com/handstrudel/aisong/`
- `supabase/functions/_shared/ai-songs/contract-v1.json` with exactly Appendix A's bytes (the
  model tests read it). No other file under `supabase/`.

Edits:

- `capture/drafts/RecordingDraft.kt`, `capture/drafts/RecordingDrafts.kt`,
  `capture/CaptureControllerImpl.kt` (the `includesMicrophone` field and parameter)
- `ui/capture/DraftEditor.kt`, `ui/studio/home/MusicHome.kt`, `ui/HandStrudelApp.kt` (one slot
  call each)
- `app/AppServices.kt` (the one launch-hook line), `app/LinkHooks.kt` (the link)
- `push/PushNotifications.kt` (keep the link)
- `ui/store/StoreEntryPoints.kt` (the opener of 2.7)
- `ui/studio/common/StudioComponents.kt`: `StudioSheet` gains two optional parameters,
  `canDismiss` (the Android form of iOS `interactiveDismissDisabled`, asked before a swipe or a
  tap outside hides the sheet) and `onBack` (Back handled by the caller, so a step of the flow
  sheet can go back instead of closing it). Both default to null, which keeps every existing
  caller exactly as it was; only the AI song sheets pass them.
- `app/src/test/…/push/PushNotificationContentTest.kt`
- `docs/android-play-release.md`

No change to `app/AppAnalytics.kt`, `app/Funnel.kt`, `ui/settings/UsageAnalyticsScreen.kt` or
the tests that pin them.

The Android engineer builds against the contract of section 4 with fakes. Until the backend
branch is deployed somewhere, the real calls fail and the feature stays hidden, which is the
shipped behaviour.

### 12.4 What makes the three parts fit

| Shared thing | Fixed in |
|---|---|
| names, keys, link, kinds | section 0 |
| every string a player sees, every identifier, accessibility | section 2 |
| the source file | section 3 |
| requests, responses, codes, the client algorithm | section 4 |
| one example of every payload, as a file all three test against | Appendix A |
| the push messages | 7.3 |

The only path that exists on both branches is `contract-v1.json`, with identical bytes. If
something needed is missing from the table above, decide it in the way that keeps the feature
hidden and write the decision at the top of the workstream's final report; do not ask another
workstream to change.

## 13. Owner checklist, in order

Only the owner can do these. Nothing here was done by the agents: no production database,
function, secret or Suno call was touched.

1. **Ask Suno** (send the questions of section 14). The ones that block everything: is
   HandStrudel admitted to the developer API and where is its documentation; can the 10,000
   credits be spent through the API at all (the research notes say Suno describes credits as
   non-transferable); will Suno give written authorization for this use that can be shown to
   Apple and Google.
2. **Decide when the apps carry the feature.** Shipping 1.0.2 with the dormant feature means
   the review notes must describe it (9.4) and a reviewer may ask for Suno's authorization. If
   that authorization is not in hand, either wait or accept that question.
3. **Make one tree.** Merge `release/1.0.2-songs`, `android/1.0.2-songs` and their base
   branches the way release branches are normally merged (the agents open no pull requests).
   `_shared/apns.ts` differs between the bases: keep both new push kinds. `contract-v1.json`
   must be the same file on both sides. `release/1.0.2-songs` is already merged into
   `android/1.0.2-songs`, so Database Tests has run there on the ai_songs migrations together
   with the Android push-token and diagnostics migrations. That merge also settled
   `.github/workflows/database-tests.yml`, which both sides had changed: the push trigger keeps
   `main`, `release/**` and `android/**`, and the AI songs concurrency path and step stay. Take
   that version when the bases meet. `.github/workflows/functions-tests.yml` ("Function
   Tests") also runs on pushes to `android/**`, so the edge-function tests (including the
   Android push tests) have run on the merged Android tree; keep that trigger. On
   `android/1.0.2-songs` its command also runs `_shared/fcm_test.ts` and
   `_shared/push-dispatch_test.ts`; take that version of the command when the bases meet. From then on deploy functions **only from the merged
   tree**, so iOS and Android pushes both know the new kinds.
4. **Deploy the backend while it is off.** Run `supabase migration list`; if migrations with
   earlier stamps are pending, apply with `supabase db push --include-all`. Deploy `ai-songs`,
   `ai-songs-worker` and `send-push`. Set the function secret `AI_SONG_WORKER_SECRET` to a long
   random value; store the same value in Vault as `ai_song_worker_secret` and the worker's URL
   as `ai_song_worker_url`. Check: `select public.ai_song_status('ios', 0, 1);` answers
   `"available": false`. **Confirm in the Cloudflare dashboard that the private bucket
   (`handstrudel-video-staging`, `R2_VIDEO_STAGING_BUCKET`) has no object lifecycle rule left
   that expires objects** (the former one-day expiry, docs/video-upload-release.md): with it,
   every stored version disappears after a day while its row still says `ready`, and `get`
   hands out links that answer 404.
5. **Confirm the off state on real devices.** Install the release-candidate builds on an
   iPhone and an Android phone: no button in a draft, no fourth shortcut, nothing new in
   settings, the usage-analytics screen unchanged.
6. **Rehearse with the fake provider on both devices.** Put your own account id in
   `tester_ids`, set `provider = 'fake'`. Make an AI song from a new take, leave the app, get
   the push, play, save, share, report (the version hides), delete. Try `fake-reject`,
   `fake-fail` and `fake-steps` as your own style text and see the failed push and the
   allowance line. Withdraw permission and see the consent page return. Delete a test account
   and confirm its files are gone and its rows no longer carry the account. Do one pass with
   VoiceOver and one with TalkBack. Then set `provider = 'none'` again.
   To confirm the files are gone, do not rely on `cron.job_run_details` alone: run the
   scheduler checks of 15.4 and see that the worker answered **200** to its recent calls, no
   cron run failed, and no object has been waiting to be deleted for more than 15 minutes.
7. **Publish the privacy policy** (9.3) before submitting builds whose review notes mention
   the feature. Confirm that the consent page is the in-app announcement the policy promises
   for significant changes.
8. **Confirm the decisions that affect players**: 18 or older (D12); only takes recorded with
   "Include microphone" off, and none recorded before this version (D8); the library stays
   reachable while the feature is off (D15); deleting an account keeps anonymous counts (D14);
   vocals off (8.4).
9. **Submit the builds** with review notes that describe the feature and how it is switched
   on. Decide how a reviewer sees it: either a review account listed in `tester_ids` with
   `provider = 'fake'` for the length of the review, or a screen recording of the rehearsal of
   step 6 attached to the notes (then nothing is switched). A review account in `tester_ids`
   bypasses `enabled` and any pause, but not the limits: it can make `monthly_allowance`
   (default 5; 3 before 20261207000200) AI songs a month (while `requires_plus` is true, only
   its free creation without a sandbox HandStrudel+ subscription), at most `hourly_attempts` (6) reservations an hour, and its
   jobs take places in the public `daily_global_cap`. Raise `monthly_allowance` for the length
   of the review if the reviewer may need more, and put them back afterwards. Answer the age-rating
   questionnaires and review the privacy labels (9.4). After approval remove the review account
   from `tester_ids` and set `provider = 'none'`.
10. **Connect Suno** (6.8): deploy 1.0.3, run the one-time Suno sign-in
    (`tools/suno-signin.ts`), set `provider = 'suno'` with `enabled` still false, and rehearse
    as a tester. One cover call costs 10 credits and makes two songs (2026-12-06).
11. **Before switching on, set everything from Suno's answers**: the consent text and links
    (open both Suno links; raise `consent_version` if the meaning changed); `copy` (the
    attribution wording Suno wants); `source_format`; `allow_save`, `allow_share`;
    `blocked_regions`; `monthly_allowance`, `failure_slack` and `daily_global_cap` from the
    real price; `generation_timeout_minutes` from the real latency. **Review and extend the
    block list** (slurs, names Suno wants filtered). **Decide vocals** only after Suno's answer
    on lyric moderation and the adversarial rehearsal of 8.4. **Set `requires_plus = true`
    only with Suno's written yes** (question 14) that AI songs may be offered as a feature of a
    paid subscription with one free creation per account, and then fix `plus_note` to the
    approved wording. The owner decision of 2026-12-07 (15.12) is launched with exactly:

    ```sql
    update public.ai_song_settings set requires_plus = true, free_creations = 1, monthly_allowance = 5;
    ```

    Run it only after every pending migration (including `20261207000200_ai_songs_free_trial.sql`)
    and then `ai-songs` from 1.0.3 are deployed (6.8 step 1, 15.12).

    Everyone keeps one free AI song for life; after it, HandStrudel+ members make 5 a UTC
    month; the one-time Pro purchase does not count. Without Suno's written yes keep
    `requires_plus = false`: AI songs are then free for everyone within the month's allowance. Update the store forms and, if it mentions the
    feature, the listing text (only wording Suno approved).
12. **Open to a small group first.** Add ten to twenty accounts to `tester_ids` with
    `provider = 'suno'` and `enabled` still false, for several days. Size `daily_global_cap`
    from what you see. Then `update public.ai_song_settings set enabled = true;` Do this last:
    switching on before step 10 shows the button to everyone and every attempt answers "AI
    songs aren't available right now."
13. **Standing work while it is on**: read open reports at least every 48 hours and clear or
    remove them (8.7); watch the queries in section 15.4, the credit balance at Suno and
    `paused_reason` (a pause needs you to look and clear it; 15.5).
14. **Switches for a bad day**: `enabled = false` stops new AI songs at once (jobs already sent
    finish; jobs not yet sent fail as `unavailable`); `library_enabled = false` stops serving
    results; the purge statement in section 15.6 removes them. After more than 30 days
    off, raise `consent_version` before switching on again.

## 14. Open questions for Suno, and what the spec does until they are answered

None of these blocks building. Each has a decision that is safe if the answer is the
unfavourable one.

| # | Question | Until answered |
|---|---|---|
| 1 | Access: is HandStrudel admitted to Suno's MCP server, what is its URL and authentication, what remains to be done, who is the contact, what is the timeline? | The adapter is not implemented and reports not ready; the feature cannot be switched on for real |
| 2 | Documentation: API reference, authentication, a test mode that spends no credits, example payloads, versioning and change notices? | Nothing about the API is written into code; the fake provider stands in |
| 3 | The 10,000 credits: are they on an API account or a consumer account, do they expire, what does a credit cost? | Assume they may not be usable through the API; no budget is planned on them |
| 4 | Cost per request for a new version of uploaded audio, with and without vocals; per request or per version; are failed or blocked requests charged? | 3 AI songs and at most 5 requests per account per month, 20 per day; every request that reached the provider counts for the day and as a try, even a failed one |
| 5 | Which operations and controls exist for uploaded audio, and which does Suno recommend for a short instrumental clip? | One operation, two controls (style text, vocals on or off, vocals switched off); everything else is a follow-up |
| 6 | Upload path (bytes or link, one call or several), accepted formats and codecs, sample rates, channels, minimum and maximum length and size? | The server names the format; default WAV, 6 to 60 s, 12 MiB; the interface offers bytes and a short-lived link, and multi-step flows (`continue`) |
| 7 | How many versions per request, how is each identified, and can one be requested? | Store up to four, keyed by the provider's result id; copy says "one or two versions" |
| 8 | Completion by callback, polling or both; signing and retries; job states; typical and worst latency? | Polling only; no callback path exists; 20 minute time limit; copy says "a few minutes" |
| 9 | Is there an idempotency key; can a queued job be cancelled and refunded? | A request whose outcome is unknown is never repeated; no cancel button |
| 10 | Result formats and bitrates; how long links live; may results be copied to HandStrudel storage and served from there indefinitely? | Results are copied at once and links never stored; type decided from the bytes; `library_enabled` and `result_retention_days` can stop or limit storage |
| 11 | Do the consumer download limits or any per-download fee apply to API output; may users save and share the file, or only stream it? | `allow_save` and `allow_share` are server switches, on by default, set before switching on |
| 12 | Rate limits, concurrent jobs, any beta quota, how throttling and "no credit" are signalled? | One job per account, 20 per day, the worker handles one job at a time; "busy" answers are retried three times; "no credit" pauses the feature |
| 13 | What causes a rejection, are reasons distinguishable, does Suno want a stable per-user identifier, what should be pre-filtered? | One generic rejection message; no user identifier is sent; names, links, imitation phrases and obvious sexual or violent requests are filtered before sending |
| 14 | May a third-party consumer app offer this through one server-side key; may it sit behind a paid subscription; any revenue share? | Free for signed-in players within the allowance; `requires_plus` (with `free_creations`, one free AI song per account, 15.12) exists, is off, and is not to be turned on without a written yes that covers the subscription and the free creation |
| 15 | Who owns the output, what licence do app and user get, commercial use or personal only? | "For personal use." and no ownership claim anywhere |
| 16 | May a result be posted in HandStrudel's public feed, and combined with the take's video? | Not built; follow-up 1 in section 1.2 |
| 17 | Required or preferred attribution wording or logo; brand guidelines; use of the name in the app, the store listings, screenshots and release notes? | Text label "AI-generated · Made with Suno", changeable on the server; no logo, no store-listing mention until approved |
| 18 | Is output watermarked or does it carry content credentials; must the original bytes be preserved, or may it be transcoded? | Bytes are stored and delivered unchanged; no transcoding anywhere |
| 19 | Is uploaded audio retained, for how long, used for training; can API submissions be excluded; is there a deletion endpoint, a data processing agreement, a list of storage locations? | The disclosure says Suno may keep the audio and train on it and that it cannot be recalled; HandStrudel deletes its own copy at the end of the job |
| 20 | Must users accept Suno's terms and privacy notice; minimum age; excluded countries? | The disclosure links both; 18 or older by self-declaration; `blocked_regions` exists and is empty |
| 21 | May the audio contain the player's voice or incidental voices of others? | Takes recorded with the microphone on, or with its state unknown, are not eligible |
| 22 | If a player performs a well-known melody, is the upload allowed, how is it detected, what happens? | Learn-mode and play-along takes are not eligible; the disclosure says to send only your own music |
| 23 | Is API output also saved in a Suno library, whose, private by default, deletable through the API? | Assume it may exist at Suno; the disclosure says sent audio cannot be recalled; nothing is promised about deletion at Suno |
| 24 | Can end users connect their own Suno account so generations spend their credits? | Not built; follow-up 5 in section 1.2 |
| 25 | Status page, incident contact, notice before a model is retired, what happens to in-flight and stored results then? | The master switch and the breaker pause the feature; in-flight jobs time out |
| 26 | Will Suno give a short written authorization for Apple and Google? | Owner step 1; submitting with the feature described is the owner's call (step 2) |
| 27 | May Suno be named as a partner in announcements, and does Suno want to review them? | No announcement, no "partner" wording (9.5) |
| 28 | With vocals on, how are generated lyrics moderated; and how should an app report offensive or infringing output back to Suno? | Vocals are off; reports stay inside HandStrudel and hide the version; nothing is sent to Suno about them |

## 15. As built, and operating notes

### 15.1 What the backend workstream built

On `release/1.0.2-songs`:

- `supabase/migrations/20261206000000_ai_songs.sql`, `supabase/tests/database/ai_songs.test.sql`,
  `supabase/tests/concurrency/ai_song_reserve.sh` (section 5; see the note after 5.5).
- `supabase/functions/_shared/ai-songs/`: `types.ts`, `style.ts`, `media-sniff.ts`,
  `source-audio.ts`, `safe-fetch.ts`, `plus.ts`, `provider-fake.ts`, `provider-suno.ts`
  (exactly 6.7: not ready, no wire details), `providers.ts`, `advance.ts` (6.5, the worker
  loop and the sweep), `api.ts` (section 4 actions, request parsing, errors), `store.ts` (the
  only file that touches Supabase and R2, and the one that wires the RevenueCat fetch and key
  into `plus.ts`, which builds the RevenueCat subscriber request; the fetch is injected, so
  `plus_test.ts` runs without a network), `contract-v1.json` (Appendix A, same
  bytes), `test-support.ts` (in-memory database, storage, clock and provider for tests), and
  one `*_test.ts` per module.
- `supabase/functions/ai-songs/index.ts` and `supabase/functions/ai-songs-worker/index.ts`,
  both `verify_jwt = false` in `config.toml` (`ai-songs` checks the session itself, the worker
  its secret in `x-ai-song-worker-secret`).
- `_shared/apns.ts`: the kinds `ai_song_ready` and `ai_song_failed` (7.3), with a test against
  the contract's push fixtures.
- `.env.example`: `SUNO_API_KEY`, `AI_SONG_WORKER_SECRET`. `supabase/README.md`: deploy steps.
- `.github/workflows/functions-tests.yml` ("Function Tests"): runs `_shared/ai-songs/*_test.ts`
  and `_shared/apns_test.ts` under Node 22 through `_shared/node-deno-test-shim.mjs`, on pushes
  to `main`, `release/**` and `android/**` that touch `supabase/functions/**` or the workflow. The
  "Database Tests" workflow now also runs on `release/**` and runs the concurrency script.
- `src/app/privacy/page.tsx`: the AI songs section of 9.3.

Run the function tests locally with
`node --import ./supabase/functions/_shared/node-deno-test-shim.mjs --test supabase/functions/_shared/ai-songs/*_test.ts supabase/functions/_shared/apns_test.ts`
(Node 22.18 or newer). The files they cover import nothing from npm or jsr, so they run
unchanged under Deno too. `store.ts` and the two `index.ts` files are not covered by tests:
they were type-checked but never run against a real Supabase project or R2 bucket, so the
fake-provider rehearsal (owner step 6) is their first real run.

### 15.2 Settings

All settings are one row; change them in the SQL Editor. They take effect on the next request.

```sql
select * from public.ai_song_settings;
-- rehearsal for one account (owner step 6)
update public.ai_song_settings
   set provider = 'fake', tester_ids = array['<your account id>']::uuid[], updated_at = now();
-- back to dormant
update public.ai_song_settings set provider = 'none', tester_ids = '{}', updated_at = now();
-- switch on for everyone (owner step 12, last)
update public.ai_song_settings set enabled = true, updated_at = now();
-- stop new AI songs at once
update public.ai_song_settings set enabled = false, updated_at = now();
```

Change `consent_version` and `consent_text` in one statement. A trigger records every
version and text pair in `ai_song_consent_texts`, so earlier agreements can still be shown
as the text that was agreed to.

### 15.3 Rehearsing with the fake provider

With `provider = 'fake'`, a job whose style is the player's own text starting with one of
these words behaves as named (a preset's prompt never starts with them, so presets give the
normal case: two versions about 15 seconds after the submit, plus the worker's polling
interval):

| Style text | What happens |
|---|---|
| `fake-one` | one version after about 15 s |
| `fake-slow` | two versions after about 2 minutes |
| `fake-steps` | submit takes three steps (`continue`), then the normal case |
| `fake-reject` | refused at submit: failed `rejected` |
| `fake-busy` | "busy" three times, about 30 s and 60 s apart: failed `provider_error`, marked as nothing started, so it does not count against the day's cap |
| `fake-fail` | failed `provider_error` after about 15 s |
| `fake-stuck` | never finishes: failed `timeout` after `generation_timeout_minutes` |

The fake's versions are short sine-wave WAV files made on the server; nothing leaves Supabase.

### 15.4 Watching it

```sql
-- jobs by status and failure, last 7 days
select status, failure, count(*) from public.ai_song_jobs
 where created_at > now() - interval '7 days' group by 1, 2 order by 1, 2;
-- today's count against the global cap (the same function the cap uses)
select ai_song_internal.day_count() as today,
       (select daily_global_cap from public.ai_song_settings) as cap;
-- anything stuck: unfinished and not looked at for 10 minutes
select id, status, submit_attempts, checks, copy_failures, next_check_at, claimed_at
  from public.ai_song_jobs
 where status in ('queued', 'generating') and next_check_at < now() - interval '10 minutes';
-- objects still waiting to be deleted, and how long the oldest has waited
-- (alert when the oldest is more than about 15 minutes: the scheduler -> Vault -> worker chain is
-- the only clean-up path for failed jobs, retention and deleted accounts)
select count(*), now() - min(coalesce(deleted_at, finished_at)) as oldest
  from public.ai_song_jobs
 where (status = 'failed' or deleted_at is not null) and objects_deleted_at is null
   and upload_url_expires_at < now() - interval '1 minute';
-- the scheduler's last runs ("failed" with "worker is not configured": the Vault secrets are missing)
select status, start_time, return_message from cron.job_run_details
 where jobid = (select jobid from cron.job where jobname = 'advance-ai-song-jobs')
 order by start_time desc limit 10;
-- the worker's answers to the scheduler's calls in the last hour (pg_net keeps answers for
-- 6 hours): anything but 200 needs a look; 401 means AI_SONG_WORKER_SECRET and the Vault
-- secret differ, 503 that the function secret is not set; no answer row at all, a time-out
select coalesce(r.status_code::text, r.error_msg, 'no answer yet') as answer, count(*)
  from ai_song_internal.worker_calls w left join net._http_response r on r.id = w.request_id
 where w.called_at > now() - interval '1 hour'
 group by 1 order by 2 desc;
```

Function logs carry one JSON line per event with the fields of 8.8 only (event, job, user,
status, failure, provider, step, HTTP status, duration). Search them by job id.

### 15.5 A pause

`paused_reason` is set by the breaker (`'breaker'`: the last `breaker_failures` Suno jobs
that reached the provider all failed with `provider_error` or `timeout`; 0 turns the breaker
off) or by the worker (`'no_credit'`: Suno said it is out of credit). Both apply only to
`provider = 'suno'`. While paused the feature is unavailable to everyone but `tester_ids`:
new AI songs are refused, jobs not yet sent fail as `unavailable`, and jobs already sent
finish. Look at the logs and the provider, then clear it:

```sql
update public.ai_song_settings set paused_reason = null, paused_at = null, updated_at = now();
```

### 15.6 Reports, removal and purge

```sql
-- open reports, oldest first
select r.id, r.created_at, r.job_id, r.version_n, r.reason, r.note, j.style_label, j.style_text
  from public.ai_song_reports r join public.ai_song_jobs j on j.id = r.job_id
 where r.status = 'open' order by r.created_at;
-- clear one (the version is served again)
update public.ai_song_reports set status = 'cleared', reviewed_at = now() where id = '<report id>';
-- remove: the whole AI song goes; the sweep deletes its files within minutes
with r as (
  update public.ai_song_reports set status = 'removed', reviewed_at = now()
   where id = '<report id>' returning job_id)
update public.ai_song_jobs j
   set deleted_at = coalesce(j.deleted_at, now()), style_text = null, style_prompt = null
  from r where j.id = r.job_id;
-- purge every finished AI song (after enabled = false and library_enabled = false;
-- run again once jobs still in flight have finished)
update public.ai_song_jobs
   set deleted_at = now(), style_text = null, style_prompt = null
 where deleted_at is null and status in ('ready', 'failed');
```

Deleted jobs keep their row without style text for 90 days so the day's cap and the month's
allowance keep counting, then the sweep removes them. Account deletion is automatic (the
`ai_song_purge_account` trigger on `profiles`, 5.10).

### 15.7 Where the build departs from the text above

- No callback path exists (6.9), so the "forged callback" test of 11.1 became tests that the
  worker refuses a missing or wrong `x-ai-song-worker-secret` (401) and answers 503 when
  `AI_SONG_WORKER_SECRET` is unset.
- `source-audio.ts` also accepts WAVE_FORMAT_EXTENSIBLE files whose sub-format is PCM, still
  16-bit, mono or stereo, 44.1 or 48 kHz (some recorders write that header for plain PCM).
- The envelope is checked in this order: an object with a string `action` and an integer `v`
  (else `BAD_REQUEST`), then `v` (`UPDATE_REQUIRED`), then the action name (`BAD_REQUEST`).
- Error messages for codes whose wording 4.9 leaves open were chosen in `types.ts`
  (`ERROR_CODES`); for every code in 4.9 the apps show their own text (2.15) and do not
  display these. Only for a code the app does not know does it show the server's `error`
  string (2.15, first paragraph).
- `style.ts` treats a `preset` of `null` the same as a missing one.
- iOS edits `Social/AuthManager.swift`, which 12.2 first did not list: the published
  `sessionKnown` flag, read only by `Social/AISongPresentation.swift`, so the app acts on AI
  songs only once sign-in state is known at launch (2.2).
- The client decoding rules of 4.2 were made explicit for incomplete parts (copy key by key,
  arrays item by item, the job, style and upload defaults) after the two apps were found to
  differ; iOS `AISongTests.testLenientPartsMatchAndroid` and Android
  `AISongParityTest.lenientPartsDecodeItemByItem` check the same JSON.
- `test-support.ts` is an extra file, used only by tests.
- `ai_song_reserve`, `ai_song_get` and `ai_song_claim` return a few more fields than 5.5's
  reference (see the note there).
- Review fixes (after the first build, no change to what clients send or receive): `list`
  refuses a cursor that is not a real date and `create` / `report` refuse strings Postgres
  cannot store, both as `BAD_REQUEST` instead of `INTERNAL`; the body limit holds for a body
  without `Content-Length`; a repeated `submit` answers a `ready` job while `library_enabled`
  is false (`ai_song_get(…, p_for_submit)`); an oversized `continue` state ends the job as
  "nothing started"; the adapter may declare its own submit limit and gets an abort signal;
  the notifications kind check is added `NOT VALID` and validated in its own migration; own
  text of never-queued reservations is erased after an hour (own hourly cron job) and those rows are forgotten after
  90 days; the scheduler has partial indexes, fails visibly without its Vault secrets and
  records its calls for 15.4.

### 15.8 1.0.3

AI songs was merged into `release/1.0.3` unchanged in behaviour: it still ships switched off
(`enabled = false`, `provider = 'none'`, the Suno adapter not ready). What the merge changed:

- **Music tab shortcuts (iOS).** 1.0.3 adds a fourth shortcut, **Instruments**
  (`my-instruments-button`), so the 2.3 rule now reads: without AI songs the layout is 1.0.3's
  single row (three or four shortcuts); with AI songs and no Instruments shortcut the four form
  the 2 x 2 grid; with both, five shortcuts sit three over two (Drafts, Presets, Loops /
  Instruments, AI songs). At accessibility sizes every shortcut is one column.
- **Links (iOS).** `openSocialLink` checks an opened instrument file first, then
  `handstrudel://ai-songs`, then invites and post links; the two new kinds of link cannot
  overlap (a file URL vs the `handstrudel` scheme).
- **Remote config.** AI songs is not a remote config key. Its availability stays the server's
  `ai_song_status` (5.3, 5.4); 1.0.3's `app_config` flags neither gate nor reveal it.
- **Drafts.** A take keeps 1.0.3's `playedInstrument` next to `includesMicrophone` and
  `recordedInJam`; eligibility (2.4) ignores the instrument.
- **Backend.** `20261206000000_ai_songs.sql` sorts after the 1.0.3 migrations (remote config,
  AI instruments, post instruments) and touches none of their functions; `config.toml` and
  `.env.example` list `generate-instrument` and both AI song functions.
- **CI.** `ios.yml` runs the AI song UI tests next to 1.0.3's instrument and remote config UI
  tests. With the longer list, `testAISongCreateAsksBeforeSending` once timed out waiting for
  Make AI song to enable after the style tap (it passed on a re-run of the same commit), so it
  now checks the tapped style is selected, tapping once more if the first tap landed while the
  page was settling, and gives the button 10 s.
- **Android (`android/1.0.3`).** The same rules as iOS. Music home: `MusicHome` shows the
  Instruments shortcut (`SharingSlots.showsMyInstrumentsShortcut`) and AI songs together,
  three over two, with the 2 x 2 grid only when Instruments is hidden and one column at
  accessibility sizes. Links: the navigator asks `LinkHooks.instrumentFile`, then
  `inviteCapture`, whose getter tries the AI songs hook before growth's invite hook. Launch:
  `AISongLaunch` runs after the 1.0.3 hooks (Instruments, Remote, Sharing, Ai). Drafts keep
  `playedInstrument` and `includesMicrophone`. Push content and `StudioSheet` are unchanged by
  1.0.3, so the AI songs link and the sheet's dismiss guards carry over as they were.
  `docs/android-play-release.md` lists the AI songs device checks as section 13.

### 15.9 Suno through MCP

The owner learned that HandStrudel's Suno access will be through Suno's MCP server, not a REST
API. On `release/1.0.3-suno-mcp` the dark adapter was reworked to speak MCP; it still ships
switched off and nothing a client sends or receives changed:

- `mcp-client.ts`: a dependency-free MCP Streamable HTTP client written from the public MCP
  specification (6.7). `safe-fetch.ts` gained `safeRequest` and an `exact` host check (8.6).
  `types.ts` gained `ProviderCallError` (transient or permanent, `notExecuted`).
- `provider-suno.ts`: `submit` / `poll` / `fetchResult` / `recover` are `tools/call`s whose tool
  names, arguments and result mappings live in the one binding table `SUNO_MCP_BINDINGS`,
  shipped unbound; `IMPLEMENTED` is still false; ready also needs `SUNO_MCP_URL` on a listed
  host. Nothing about Suno's tools was taken from community MCP servers.
- `tools/suno-mcp-inspect.ts`: prints a server's `tools/list` so the table can be filled from
  the server's own self-description (6.8 step 2).
- `SUNO_MCP_URL` is a new function secret (8.9, `.env.example`); leave it unset until 6.8 is done.
- Tests: `mcp-client_test.ts` (JSON and SSE answers, session id, pagination, `isError`, JSON-RPC
  errors, time-outs, unsafe hosts and redirects, the key never logged), `provider-suno_test.ts`
  (shipped state not ready; invented test bindings round-trip through a fake MCP server),
  `suno-mcp-inspect_test.ts`, and an `advance_test.ts` case that runs a job from submit to
  `ready` through the MCP adapter with the test bindings.
- Review fixes: `submit`'s MCP calls are bounded by the submit window (`submitTimeoutMs`) rather
  than the client's 15 s default; each provider call closes its MCP session (`DELETE`); poll,
  recover and the status lookup run in an 18 s step window and the download gets only what is
  left of its limit; a failed re-open after an expired session counts as not executed (6.7).

### 15.10 Suno live (1.0.3, `release/1.0.3-suno-live`)

The Suno adapter is real, built from the live test of 2026-12-06 against Suno's own MCP server
(6.7, 6.8). It ships dark: `enabled = false`, `provider = 'none'`, and no sign-in is stored.

- **Migration** `20261207000000_ai_songs_suno_live.sql`:
  - settings `suno_songs_playlist_id`, `suno_uploads_playlist_id`, `suno_upload_hosts`,
    `suno_auth` (`oauth` / `api_key`, 6.8 step 7); `daily_global_cap` default 45 (a row still at
    the old default of 20 is moved to 45);
  - `ai_song_reserve_result` gains `p_playback` (an embed is marked at reservation);
  - `ai_song_results` gains `playback` (`audio` / `embed`), `title`, `style`, `song_url`,
    `cover_image_url`, and `ai_song_record_embed_result(...)` records an embed version (links
    checked again in SQL: `suno.com/song/<id>`, images on `suno.ai` / `suno.com` only);
  - `job_json` adds the six additive keys of 4.5 to every version;
  - `ai_song_suno_credential` (service role only, RLS on) and its functions
    `ai_song_suno_store_credential`, `ai_song_suno_status` (no tokens),
    `ai_song_suno_begin_refresh` / `finish_refresh` / `refresh_failed`,
    `ai_song_suno_invalidate_access`, `ai_song_suno_config`; `open_to` closes Suno while the
    sign-in is `broken` and `suno_auth = 'oauth'`; `finish_refresh` keeps a rotation by lease or
    by compare-and-swap on the spent refresh token;
  - the unpublish queue `ai_song_unpublish` (reasons `deleted`, `reported`, `failed`,
    `discarded`; 6.7 "Unpublishing") with its triggers, `ai_song_unpublish_claim`,
    `ai_song_unpublish_done`, and `kick_worker` waking for it;
  - a reported version has no `embed_url`, `song_url` or `clip_id`. Reports of kind `other` hide
    nothing and so unpublish nothing (the owner reviews them, 15.6).
- **Contract 1, additive**: `versions[].playback`, `clip_id`, `title`, `style`, `song_url`,
  `cover_image_url` (4.5). Audio-file fields are null for Suno versions; `get` presigns only
  audio versions. `contract-v1.json` gained the keys and the fixture `get_response_ready_embed`
  (Appendix A; 18310 bytes now). Apps that predate 1.0.3 see Suno versions without a link.
- **Code**: `suno-auth.ts` (API key or stored sign-in, serialized refresh, `invalid_grant` →
  broken); `provider-suno.ts` (the pipeline of 6.7: upload, cover with an idempotency key,
  poll, publish, unpublish, recover with the same key); `advance.ts` (async `ready()`, the
  attempt on each request, `quota` → `daily_cap` and `unavailable` → `unavailable`, both
  uncharged, the embed publish path, `unpublishDue` in the worker); `api.ts` (delete and report
  start unpublishing); `provider-fake.ts` (`fake-embed`); `mcp-client.ts` (`errorHint`: a
  JSON-RPC error keeps only a fixed-vocabulary word as `ProviderCallError.detail`);
  `tools/suno-signin.ts` (the owner's one-time sign-in, 6.8).
- **No audio from Suno**: no stream, no `audio-download` (it spends the owner's download
  credits), no fetching Suno pages. The apps play `playback.embed_url` (Suno's player) in a web
  view.
- **Limits**: Suno publishes 100 songs a UTC day; a 429 `quota_exceeded` on the cover call ends
  the job as `daily_cap` (the existing "try again tomorrow" state), uncharged; on the publish
  call the worker looks again in 15 minutes until the job's time limit.
- **Tests**: `suno-auth_test.ts` (refresh, rotation, concurrency, busy lease, `invalid_grant`,
  no secret in errors), `provider-suno_test.ts` (the whole pipeline against an in-process fake
  Suno that answers with the real result shapes and checks every argument against
  `suno-mcp-tools.fixture.json`; idempotency on retry and recover; `publish_pending` and 409;
  playlist failures; unpublish; error mapping; API key wins), `suno-signin_test.ts`, new cases
  in `advance_test.ts`, `api_test.ts`, `contract_test.ts`, `provider-fake_test.ts`,
  `mcp-client_test.ts`, and `supabase/tests/database/ai_songs_suno.test.sql`.
- **Not done here**: the consent and copy wording for public songs. The embed players are in
  15.11 (iOS) and 15.13 (Android).

### 15.11 iOS: Suno's embed player (1.0.3, `release/1.0.3-suno-embed`)

Embed versions (4.5) play inside the app in Suno's own player. Nothing else changes for audio
versions.

- **Decoding** (`AISongModels.swift`, the rules Android follows too): `versions[].playback`
  missing or null → `audio` (a 1.0.2 answer); `{kind: "audio"}` → `audio`; `{kind: "embed"}` →
  embed with `embed_url` only when it is exactly `https://suno.com/embed/<uuid>` (lowercase
  scheme and host; no port, credentials, trailing slash, query or fragment; the id's hex digits
  in either case, rebuilt lowercased), else embed without a player; any other `kind`, a `kind`
  that is not a string, or a `playback` that is not an object → `unavailable`. A bad version
  never drops its neighbours (`AISongLossyArray`). `url` / `url_expires_at` are ignored unless
  the version is `audio`. `song_url` is kept only as exactly `https://suno.com/song/<uuid>`,
  `cover_image_url` only as `https` on `suno.ai` / `suno.com` or their subdomains with the
  default port, no credentials, query or fragment and a path other than `/`, `clip_id` only as a
  UUID; `title` and `style` are trimmed, blank → null. These are the same rules as Android's
  `AISongEmbed` (the shared test vectors are in `SunoEmbedTests` and `AISongEmbedTest`). A
  `reported` version keeps no player, `song_url`, `clip_id`, cover, title or style
  (`AISongVersion.hideReported()`, also used by the fake's report), and its card shows only
  "Version {n}" and the reported line.
- **The player** (`SunoEmbedPlayer.swift`): a `WKWebView` in a 120 pt card (up to 160 pt with
  large text) on the palette's background, inline playback, no autoplay
  (`mediaTypesRequiringUserActionForPlayback = .all`), no picture in picture, link previews or
  back/forward gestures, a non-persistent website data store shared by all embeds. States:
  loading ("Loading the Suno player…"), failed ("You're offline. Connect to the internet to play
  this version." or "Couldn't load the Suno player.", with **Try again**), and gone ("This
  version isn't available on Suno anymore.", no Try again). A top-level HTTP status follows
  Android's `AISongEmbed.httpFailure`: 408, 429 and 5xx are failed (retry), any other 4xx is
  gone (the clip is private, deleted or unpublished). A crashed web content process is failed.
  While the player first loads, every error of that load fails the card, including a redirect
  the policy blocked (WebKit 102, e.g. a removed clip sent to suno.com or a sign-in page) and a
  cancelled load (-999); once loaded, those two are ignored. Only the latest load's
  `WKNavigation` moves the card, so a load superseded by Try again never fails the new one. The
  card's accessibility label is "Suno player for {title}".
- **Navigation policy** (`SunoEmbedPolicy`, pure and unit-tested): the top level may only load
  exactly `https://suno.com/embed/<the same clip id>`, at most with a fragment (no query), as on
  Android; everything else is blocked, so the SUNO logo and other links do nothing. Frames inside the
  page may load https, `about:blank` and `about:srcdoc`, but a link tapped inside a frame is
  blocked. `target="_blank"` and `window.open` never open a window.
- **Audio**: WebKit plays through the app's audio session. The AI song screens already pause
  the instrument while they are up and call `restoreInstrumentAudio()` when they close (2.11).
  Every embed pauses (page script pausing `audio`/`video` plus `pauseAllMediaPlayback`) when its
  card goes away, when another embed starts (a page script reports `play`), when a native
  version starts, and when the last AI song screen hands the instrument back. The native
  `AISongPlayer` pauses when an embed starts (`.sunoEmbedStartedPlaying`), so one version plays
  at a time either way.
- **Result screen**: an embed version's card shows the cover image, title, style and
  "Version {n} · m:ss" natively, the label, the player, and "Plays from Suno"
  (`ai-song-version-<n>-plays-from-suno`). Save and the native play button are not shown (there
  is no file); Share (when `status.share`) shares `song_url` with the share text. An
  `unavailable` version or an embed without a player shows "This version can't be played here.
  Updating HandStrudel may help." (`ai-song-version-<n>-unavailable`). Library rows of Suno
  songs show the cover. The screen keeps its 520 pt column on iPad.
- **Tests**: `SunoEmbedTests` (the fixture `get_response_ready_embed`, lenient decoding, link
  checks, the navigation policy, error mapping, the fake); UI test
  `AISongUITests/testAISongEmbedPlaysInsideTheApp` (`--uitest-ai-songs=embed`: the player loads a
  local stand-in page at the embed's address, so no network; tapping its SUNO link leaves it in
  place). Added to the iOS CI list.

### 15.12 One free AI song, then HandStrudel+ (1.0.3, `release/1.0.3-ai-free-trial`)

Owner decision of 2026-12-07: AI songs are a HandStrudel+ feature (subscription, RevenueCat
entitlement `plus_features`; the one-time Pro purchase does not count). Every account gets
exactly one free AI song for its lifetime; after that creating needs HandStrudel+, whose members
get 5 AI songs per UTC calendar month. Ships with nothing switched (`requires_plus = false`).

- **Migration** `20261207000200_ai_songs_free_trial.sql`:
  - setting `free_creations` (integer, default 1, 0 to 1000); `monthly_allowance` defaults to 5,
    and a row still at the old shipped default 3 is moved to 5 (an allowance the owner chose is
    kept);
  - `ai_song_jobs.free_trial` (whether the reservation took the free path; for the owner's
    queries, nothing counts by it);
  - `ai_song_internal.free_remaining(settings, user)`: 0 unless `requires_plus`; else
    `max(0, min(free_creations − made, free_creations + failure_slack − sent))` over the account's
    whole life, with the counting rules of 5.7 (`made`: queued and not failed, deleted ones
    included; `sent`: `submit_started_at` set, any outcome). So a free creation that failed before
    or without a song (expired, canceled, invalid file, paused, day full, "nothing started",
    timeout or provider failure) is given back, but failures that reached the provider are
    bounded at `1 + failure_slack` tries. An AI song made while a member also counts, so
    cancelling HandStrudel+ never restores a free creation;
  - `ai_song_internal.plus_seen(user)`: the newest `ai_song_plus_checks` row of the last day is
    positive;
  - `ai_song_reserve` gains `p_plus boolean default false` (old signature dropped, grants to
    `service_role` only). After every earlier refusal (so after `ALLOWANCE_USED` and
    `DAILY_CAP`), a dry run answers `free_remaining` too; a real reservation with
    `requires_plus` on, `p_plus` false and no free creation left raises `PLUS_REQUIRED`. The
    check runs under the account lock in the inserting transaction (5.6), so concurrent requests
    cannot both take the one free creation. The monthly allowance applies to the free path too.
  - `ai_song_status` adds `free_remaining` and `plus_active` to the signed-in answer (19 keys).
    The signed-out answers keep their exact 4 and 8 keys.
- **`ai-songs` create** (`api.ts`): RevenueCat is asked only when `requires_plus` and the dry
  run's `free_remaining` is 0 or missing; a confirmed membership reaches the reservation as
  `p_plus`. When the real reservation answers `PLUS_REQUIRED` without a lookup (the free
  creation was taken in between), one lookup and one more reservation.
- **Contract 1, additive**: the two status keys (4.2), the fixtures `status_signed_in_free_trial`,
  `status_signed_in_free_used`, `status_signed_in_plus_member` and
  `error_response_plus_required`; the existing signed-in status fixtures gained
  `"free_remaining": 0, "plus_active": false` and are otherwise unchanged (their allowance stays
  3, as an example). Appendix A: 24587 bytes now.
- **What the apps do** (2.3, 2.5 step 8, 2.7, 2.15, 4.11): with `requires_plus` and
  `free_remaining > 0` there is no HandStrudel+ page and no PLUS capsule, and the create page
  says it is the free AI song; with `free_remaining == 0` the HandStrudel+ page (device's
  purchase state) as before; `PLUS_REQUIRED` from `create` refreshes `status` and shows 2.7.
  Never gate on `plus_active`.
- **Testers** (`tester_ids`) behave as before: they bypass the switch and pauses, not the
  limits, and so not the HandStrudel+ rule either (their free creation, then a membership).
- **Tests**: `supabase/tests/database/ai_songs_free_trial.test.sql` (settings and defaults,
  privileges, the free creation used once, given back by failures that made nothing, the
  try bound, two reservations for one free creation, members' 5 a month, no return when
  HandStrudel+ ends, `free_creations` 0 and 2, signed-out shapes, testers, `plus_active`,
  replays); concurrency scenario E (six simultaneous requests, one free creation: exactly one
  queued, the next refused `PLUS_REQUIRED`); `api-free-trial_test.ts`; contract cases.
- **Deploy order**: apply all pending migrations, including
  `20261207000200_ai_songs_free_trial.sql`, before deploying `ai-songs` (6.8 step 1). A new
  `ai-songs` against an old database fails every create (no `ai_song_reserve` with `p_plus`); an
  old `ai-songs` against a new database with `requires_plus` on refuses members who have used
  their free creation. Run the launch statement only once `ai-songs` from this tree is deployed.
- **iOS** (`release/1.0.3-ai-free-trial-ios`): `AISongStatus` decodes `free_remaining` and
  `plus_active` leniently (4.2). `AISongPlusOffer` (in `AISongFlow.swift`) is the pure decision:
  `none` (`requires_plus` off, or signed out), `member` (device says HandStrudel+: the month's allowance),
  `free(remaining:)` (entry label, free note, no HandStrudel+ page) or `needsPlus(usedFree:)`
  (PLUS capsule, HandStrudel+ page); it also picks the account line of the create page, the
  library and a failed job, and what `PLUS_REQUIRED` leads to. UI-test scenarios `free`,
  `free-used` and `free-stale` (with `--uitest-store-state=none`) cover the three states.
- **Signed out**: `free_remaining` and `plus_active` are missing from both signed-out answers (and
  from servers before 20261207000200); the apps read them as 0 and false (4.2).
- **Owner**: launch with the statement of section 13 step 11 (also 6.8 step 5), only with
  Suno's written yes, and only after the deploy order above. How many creations took the free
  path:
  `select count(*) from public.ai_song_jobs where free_trial and uploaded_at is not null and status in ('queued', 'generating', 'ready');`
  `free_trial` means "reserved on the free path" (`free_remaining > 0`, so RevenueCat was not
  asked), not "made by a non-member": a HandStrudel+ member's first AI song also takes the free
  path and is counted here, and such a member's `plus_active` stays false until a later create
  looks the membership up. Entitlements are unaffected; only these counts and the display are.

### 15.13 The Android embed player (1.0.3, `android/1.0.3-suno-embed`)

What Android does with `versions[].playback` (4.5). iOS is to follow the same rules and words.

- **Rollout**: iOS (15.11) and Android both decode embed versions as of 1.0.3, so the 1.0.3 clients are ready; the server still ships with AI songs switched off.
- **Decoding** (`AISongVersion.decode`, item by item as in 4.2): `playback` missing or null is
  `audio` (a 1.0.2 server); an object with `kind` `"audio"` or `"embed"` is that kind; anything
  else (an unknown or missing `kind`, `playback` not an object) is *unknown*. An embed version
  never uses `url`. `embed_url` is kept only when it is exactly `https://suno.com/embed/<uuid>`
  and the version is not reported; `song_url` only when exactly `https://suno.com/song/<uuid>`
  and not reported; `cover_image_url` only when `https` on `suno.ai`/`suno.com` (or a
  subdomain), default port, no user info, query or fragment. Blank `title`/`style` read as null.
  A bad value drops only that field, never the version. Rules and tests:
  `aisong/AISongEmbed.kt`, `AISongEmbedTest.kt`.
- **States of a version card** (2.11): reported → the reported text, as before; unknown kind, or
  an embed without a usable `embed_url` → "This version can't be played in this version of
  HandStrudel." (`ai-song-version-<n>-unavailable`); an embed → Suno's cover art (56 dp,
  decorative), title and style shown natively, then the player, then the note **Plays from
  Suno** where Save would be (`ai-song-version-<n>-plays-from-suno`) and **Share** when
  `status.share` and `song_url` are there: plain text, `copy.share_text` (or the test text), a
  space and `song_url`. No Save, no download, no native play button. Audio versions are
  unchanged. The library row shows the first unreported version's cover (44 dp) when it has one.
- **The player** (`ui/aisong/SunoEmbedPlayer.kt`, `ai-song-version-<n>-embed`, TalkBack "Suno
  player for version <n>"): an `AndroidView` WebView, 160 dp tall, dark background; JavaScript
  and DOM storage on, `mediaPlaybackRequiresUserGesture` true (the person taps Suno's play
  button), no file or content access, no multiple windows, no mixed content, no JavaScript
  interface. It loads only an `embed_url` that passes the check above. Navigation
  (`AISongEmbed.navigation`): the main frame may only reload the same clip's embed (a fragment
  is allowed); everything else, a tapped Suno logo or song link included, is blocked and
  nothing opens outside the app; frames inside the embed may load `https` only. While loading:
  a spinner and "Loading the player…"; a main-frame error, HTTP 408, 429 or ≥ 500, TLS error or
  a dead renderer: "Couldn't load the player. Check your connection and try again." and **Try
  again** (`ai-song-version-<n>-embed-retry`), which builds a fresh WebView; any other HTTP 4xx
  on the embed page (the clip is private, deleted or unpublished on Suno's side,
  `AISongEmbed.httpFailure`): "This version can't be played in this version of HandStrudel."
  without Try again (`ai-song-version-<n>-embed-gone`). Until the page has loaded, the loading
  or failure overlay takes every touch and the WebView is hidden from TalkBack; the TalkBack
  name is set once, on the card's player box, not on the WebView. **One thing plays at a time**
  (as 2.11 for audio): touching one embed player pauses the media of every other embed player on
  the screen (the pause script only; they stay loaded) and the native audio player, and starting
  the native player pauses every embed player. This needs no JavaScript interface: the WebView's
  touch listener sees the touch and never consumes it. A player started by TalkBack (no touch)
  does not stop the others. On `ON_STOP` the page's
  media is paused (a script pauses every `audio`/`video`) and the WebView paused; on `ON_START`
  it is resumed (without playing). Leaving the composition (screen closed, delete) pauses,
  stops and destroys it. `WebView.pauseTimers()` is never called: it is process-wide and
  would stop the instrument's WebView.
- **Tests**: JVM only (`AISongEmbedTest`: the fixture `get_response_ready_embed`, lenient
  decoding, link checks, navigation policy, HTTP errors, share text). iOS mirrors the decoding
  and link cases in `SunoEmbedTests` (15.11). The app has no Compose UI test setup
  (no Robolectric or `ui-test` dependency), so the screens are not UI-tested.

### 15.14 Android: one free AI song (1.0.3, `android/1.0.3-ai-free-trial`)

What the Android app does with 15.12; the rules and words are those of 2.7, shared with iOS
(`release/1.0.3-ai-free-trial-ios`, `AISongPlusOffer`).

- **Decoding** (`AISongStatus.decode`): `free_remaining` is a JSON number that is a
  non-negative integer (1.0 counts as 1), else 0 and `freeRemainingKnown` false (missing, null, a
  string, a boolean, a fraction, a negative number, an object or an array); `plus_active` is a
  JSON boolean, else false. A bad value never fails the answer. The cases are the shared table
  `_shared/ai-songs/status-lenient-cases.json` (12 for `free_remaining`, 8 for `plus_active`,
  the union of what both apps tested before), read by `AISongFreeTrialTest`; iOS is to read the
  same file in `AISongTests`.
- **The decision** (`aisong/AISongPlusGate.kt`, pure, as iOS `AISongPlusOffer`): signed out or
  `requires_plus` false → `NotRequired`, nothing about HandStrudel+; the device says
  HandStrudel+ → `Member`, the allowance line; `free_remaining > 0` → `Free(n)`; otherwise
  `PlusNeeded(usedFree = freeRemainingKnown)`. `plus_active` is never read. `badge` (the draft
  button: `Free(n)`, `Plus` or none), `accountLine` (free note, allowance line or none) and
  `saysFreeUsed` (the Plus page's first line) follow from it. `PLUS_REQUIRED` from `create`: the
  device says HandStrudel+ → the "isn't linked" text and a store button, as before; it says no →
  refresh `status`, show the HandStrudel+ page and announce its title with "You've used your
  free AI song."
- **Words** (`res/values/strings.xml`, the 2.7 text): `ai_song_free_label` (the badge,
  `draft-ai-song-free`, TalkBack reads the same text), `ai_song_free_note` (`ai-song-free-note`),
  `ai_song_plus_free_used` (`ai-song-plus-free-used`), `ai_song_free_used`, the page title, the
  store button, the PLUS capsule (`draft-ai-song-plus`, read as "Needs HandStrudel+"). The badge
  wraps under the button's title when both do not fit.
- **Tests**: JVM only, `AISongFreeTrialTest` (the three new fixtures, signed-out and older
  answers, the shared lenient table, the gate, the badge, the account line, the Plus page's first
  line without a known `free_remaining`, `PLUS_REQUIRED`, the tap order and the month's allowance
  on the free path).

## Appendix A. `supabase/functions/_shared/ai-songs/contract-v1.json` (exact bytes)

One example of every request and response of section 4, one per line. The file is the text of
the block below followed by a single newline (LF line endings, UTF-8, no byte-order mark):
24587 bytes, SHA-256
`4a0425e20dce58d3919527da8c7b15a2b077c6363de6175d599bec944f192ba2` (since 15.12; 18310 bytes
before).
Whoever adds the file copies it exactly and checks the hash (`contract_test.ts` does it on the
backend); the backend, iOS and Android tests all read this one file. The storage addresses in
it are made-up examples of HandStrudel's own storage. The Suno addresses are the public terms
page among the consent links (unverified, Appendix B) and, in `get_response_ready_embed`
(15.10), the public embed player, song page and cover image of an example song; nothing in it
describes Suno's API.

```json
{
"contract": 1,
"status_signed_out_unavailable": {"contract": 1, "available": false, "signed_in": false, "library": false},
"status_signed_out_available": {"contract": 1, "available": true, "signed_in": false, "library": false, "daily_capacity": "open", "daily_resets_at": "2026-12-11T00:00:00.000Z", "source": {"format": "wav", "content_type": "audio/wav", "min_seconds": 6, "max_seconds": 60, "max_bytes": 12582912}, "copy": {"label": "AI-generated · Made with Suno", "share_text": "AI-generated song made with HandStrudel and Suno.", "file_suffix": "Made with Suno", "button_note": "AI-generated with Suno", "send_note": "Sends this take's sound to Suno.", "create_note": "Suno makes a new AI version inspired by your take. It can sound different from what you played. It usually takes a few minutes and comes back as one or two versions.", "vocals_note": "Off makes an instrumental. On, the AI version can include sung vocals.", "waiting_note": "Suno is working on it. This usually takes a few minutes.", "rights_note": "For personal use. AI songs are generated by Suno and can differ from what you played.", "plus_note": "Make up to {limit} AI songs a month, inspired by your takes. A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro."}},
"status_signed_in_first_use": {"contract": 1, "available": true, "signed_in": true, "library": false, "requires_plus": false, "free_remaining": 0, "plus_active": false, "consent": {"version": 1, "accepted": false, "accepted_at": null, "title": "Before you make an AI song", "body": ["AI songs are made by Suno, a separate company that makes music with AI.", "Second paragraph."], "agree": "I'm 18 or older. Send my takes to Suno", "links": [{"label": "Suno Terms of Service", "url": "https://suno.com/terms-of-service"}, {"label": "HandStrudel Privacy Policy", "url": "https://handstrudel.com/privacy"}]}, "allowance": {"limit": 3, "used": 0, "remaining": 3, "resets_at": "2027-01-01T00:00:00.000Z"}, "daily_capacity": "open", "daily_resets_at": "2026-12-11T00:00:00.000Z", "active_job": null, "vocals": false, "save": true, "share": true, "source": {"format": "wav", "content_type": "audio/wav", "min_seconds": 6, "max_seconds": 60, "max_bytes": 12582912}, "style": {"text_min": 3, "text_max": 120, "presets": [{"id": "lofi", "label": "Lo-fi"}, {"id": "pop", "label": "Pop"}]}, "copy": {"label": "AI-generated · Made with Suno", "share_text": "AI-generated song made with HandStrudel and Suno.", "file_suffix": "Made with Suno", "button_note": "AI-generated with Suno", "send_note": "Sends this take's sound to Suno.", "create_note": "Suno makes a new AI version inspired by your take. It can sound different from what you played. It usually takes a few minutes and comes back as one or two versions.", "vocals_note": "Off makes an instrumental. On, the AI version can include sung vocals.", "waiting_note": "Suno is working on it. This usually takes a few minutes.", "rights_note": "For personal use. AI songs are generated by Suno and can differ from what you played.", "plus_note": "Make up to {limit} AI songs a month, inspired by your takes. A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro."}, "poll_seconds": 5},
"status_signed_in": {"contract": 1, "available": true, "signed_in": true, "library": true, "requires_plus": false, "free_remaining": 0, "plus_active": false, "consent": {"version": 1, "accepted": true, "accepted_at": "2026-12-10T18:03:11.000Z", "title": "Before you make an AI song", "body": ["AI songs are made by Suno, a separate company that makes music with AI.", "Second paragraph."], "agree": "I'm 18 or older. Send my takes to Suno", "links": [{"label": "Suno Terms of Service", "url": "https://suno.com/terms-of-service"}, {"label": "HandStrudel Privacy Policy", "url": "https://handstrudel.com/privacy"}]}, "allowance": {"limit": 3, "used": 1, "remaining": 2, "resets_at": "2027-01-01T00:00:00.000Z"}, "daily_capacity": "open", "daily_resets_at": "2026-12-11T00:00:00.000Z", "active_job": null, "vocals": false, "save": true, "share": true, "source": {"format": "wav", "content_type": "audio/wav", "min_seconds": 6, "max_seconds": 60, "max_bytes": 12582912}, "style": {"text_min": 3, "text_max": 120, "presets": [{"id": "lofi", "label": "Lo-fi"}, {"id": "pop", "label": "Pop"}]}, "copy": {"label": "AI-generated · Made with Suno", "share_text": "AI-generated song made with HandStrudel and Suno.", "file_suffix": "Made with Suno", "button_note": "AI-generated with Suno", "send_note": "Sends this take's sound to Suno.", "create_note": "Suno makes a new AI version inspired by your take. It can sound different from what you played. It usually takes a few minutes and comes back as one or two versions.", "vocals_note": "Off makes an instrumental. On, the AI version can include sung vocals.", "waiting_note": "Suno is working on it. This usually takes a few minutes.", "rights_note": "For personal use. AI songs are generated by Suno and can differ from what you played.", "plus_note": "Make up to {limit} AI songs a month, inspired by your takes. A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro."}, "poll_seconds": 5},
"status_signed_in_making": {"contract": 1, "available": true, "signed_in": true, "library": true, "requires_plus": false, "free_remaining": 0, "plus_active": false, "consent": {"version": 1, "accepted": true, "accepted_at": "2026-12-10T18:03:11.000Z", "title": "Before you make an AI song", "body": ["AI songs are made by Suno, a separate company that makes music with AI.", "Second paragraph."], "agree": "I'm 18 or older. Send my takes to Suno", "links": [{"label": "Suno Terms of Service", "url": "https://suno.com/terms-of-service"}, {"label": "HandStrudel Privacy Policy", "url": "https://handstrudel.com/privacy"}]}, "allowance": {"limit": 3, "used": 2, "remaining": 1, "resets_at": "2027-01-01T00:00:00.000Z"}, "daily_capacity": "open", "daily_resets_at": "2026-12-11T00:00:00.000Z", "active_job": {"id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "source_id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "created_at": "2026-12-10T18:04:00.000Z"}, "vocals": false, "save": true, "share": true, "source": {"format": "wav", "content_type": "audio/wav", "min_seconds": 6, "max_seconds": 60, "max_bytes": 12582912}, "style": {"text_min": 3, "text_max": 120, "presets": [{"id": "lofi", "label": "Lo-fi"}, {"id": "pop", "label": "Pop"}]}, "copy": {"label": "AI-generated · Made with Suno", "share_text": "AI-generated song made with HandStrudel and Suno.", "file_suffix": "Made with Suno", "button_note": "AI-generated with Suno", "send_note": "Sends this take's sound to Suno.", "create_note": "Suno makes a new AI version inspired by your take. It can sound different from what you played. It usually takes a few minutes and comes back as one or two versions.", "vocals_note": "Off makes an instrumental. On, the AI version can include sung vocals.", "waiting_note": "Suno is working on it. This usually takes a few minutes.", "rights_note": "For personal use. AI songs are generated by Suno and can differ from what you played.", "plus_note": "Make up to {limit} AI songs a month, inspired by your takes. A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro."}, "poll_seconds": 5},
"status_signed_in_off_with_library": {"contract": 1, "available": false, "signed_in": true, "library": true, "requires_plus": false, "free_remaining": 0, "plus_active": false, "consent": {"version": 1, "accepted": true, "accepted_at": "2026-12-10T18:03:11.000Z", "title": "Before you make an AI song", "body": ["AI songs are made by Suno, a separate company that makes music with AI.", "Second paragraph."], "agree": "I'm 18 or older. Send my takes to Suno", "links": [{"label": "Suno Terms of Service", "url": "https://suno.com/terms-of-service"}, {"label": "HandStrudel Privacy Policy", "url": "https://handstrudel.com/privacy"}]}, "allowance": {"limit": 3, "used": 1, "remaining": 2, "resets_at": "2027-01-01T00:00:00.000Z"}, "daily_capacity": "open", "daily_resets_at": "2026-12-11T00:00:00.000Z", "active_job": null, "vocals": false, "save": true, "share": true, "source": {"format": "wav", "content_type": "audio/wav", "min_seconds": 6, "max_seconds": 60, "max_bytes": 12582912}, "style": {"text_min": 3, "text_max": 120, "presets": [{"id": "lofi", "label": "Lo-fi"}, {"id": "pop", "label": "Pop"}]}, "copy": {"label": "AI-generated · Made with Suno", "share_text": "AI-generated song made with HandStrudel and Suno.", "file_suffix": "Made with Suno", "button_note": "AI-generated with Suno", "send_note": "Sends this take's sound to Suno.", "create_note": "Suno makes a new AI version inspired by your take. It can sound different from what you played. It usually takes a few minutes and comes back as one or two versions.", "vocals_note": "Off makes an instrumental. On, the AI version can include sung vocals.", "waiting_note": "Suno is working on it. This usually takes a few minutes.", "rights_note": "For personal use. AI songs are generated by Suno and can differ from what you played.", "plus_note": "Make up to {limit} AI songs a month, inspired by your takes. A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro."}, "poll_seconds": 5},
"status_signed_in_free_trial": {"contract": 1, "available": true, "signed_in": true, "library": false, "requires_plus": true, "free_remaining": 1, "plus_active": false, "consent": {"version": 1, "accepted": false, "accepted_at": null, "title": "Before you make an AI song", "body": ["AI songs are made by Suno, a separate company that makes music with AI.", "Second paragraph."], "agree": "I'm 18 or older. Send my takes to Suno", "links": [{"label": "Suno Terms of Service", "url": "https://suno.com/terms-of-service"}, {"label": "HandStrudel Privacy Policy", "url": "https://handstrudel.com/privacy"}]}, "allowance": {"limit": 5, "used": 0, "remaining": 5, "resets_at": "2027-01-01T00:00:00.000Z"}, "daily_capacity": "open", "daily_resets_at": "2026-12-11T00:00:00.000Z", "active_job": null, "vocals": false, "save": true, "share": true, "source": {"format": "wav", "content_type": "audio/wav", "min_seconds": 6, "max_seconds": 60, "max_bytes": 12582912}, "style": {"text_min": 3, "text_max": 120, "presets": [{"id": "lofi", "label": "Lo-fi"}, {"id": "pop", "label": "Pop"}]}, "copy": {"label": "AI-generated · Made with Suno", "share_text": "AI-generated song made with HandStrudel and Suno.", "file_suffix": "Made with Suno", "button_note": "AI-generated with Suno", "send_note": "Sends this take's sound to Suno.", "create_note": "Suno makes a new AI version inspired by your take. It can sound different from what you played. It usually takes a few minutes and comes back as one or two versions.", "vocals_note": "Off makes an instrumental. On, the AI version can include sung vocals.", "waiting_note": "Suno is working on it. This usually takes a few minutes.", "rights_note": "For personal use. AI songs are generated by Suno and can differ from what you played.", "plus_note": "Make up to {limit} AI songs a month, inspired by your takes. A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro."}, "poll_seconds": 5},
"status_signed_in_free_used": {"contract": 1, "available": true, "signed_in": true, "library": true, "requires_plus": true, "free_remaining": 0, "plus_active": false, "consent": {"version": 1, "accepted": true, "accepted_at": "2026-12-10T18:03:11.000Z", "title": "Before you make an AI song", "body": ["AI songs are made by Suno, a separate company that makes music with AI.", "Second paragraph."], "agree": "I'm 18 or older. Send my takes to Suno", "links": [{"label": "Suno Terms of Service", "url": "https://suno.com/terms-of-service"}, {"label": "HandStrudel Privacy Policy", "url": "https://handstrudel.com/privacy"}]}, "allowance": {"limit": 5, "used": 1, "remaining": 4, "resets_at": "2027-01-01T00:00:00.000Z"}, "daily_capacity": "open", "daily_resets_at": "2026-12-11T00:00:00.000Z", "active_job": null, "vocals": false, "save": true, "share": true, "source": {"format": "wav", "content_type": "audio/wav", "min_seconds": 6, "max_seconds": 60, "max_bytes": 12582912}, "style": {"text_min": 3, "text_max": 120, "presets": [{"id": "lofi", "label": "Lo-fi"}, {"id": "pop", "label": "Pop"}]}, "copy": {"label": "AI-generated · Made with Suno", "share_text": "AI-generated song made with HandStrudel and Suno.", "file_suffix": "Made with Suno", "button_note": "AI-generated with Suno", "send_note": "Sends this take's sound to Suno.", "create_note": "Suno makes a new AI version inspired by your take. It can sound different from what you played. It usually takes a few minutes and comes back as one or two versions.", "vocals_note": "Off makes an instrumental. On, the AI version can include sung vocals.", "waiting_note": "Suno is working on it. This usually takes a few minutes.", "rights_note": "For personal use. AI songs are generated by Suno and can differ from what you played.", "plus_note": "Make up to {limit} AI songs a month, inspired by your takes. A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro."}, "poll_seconds": 5},
"status_signed_in_plus_member": {"contract": 1, "available": true, "signed_in": true, "library": true, "requires_plus": true, "free_remaining": 0, "plus_active": true, "consent": {"version": 1, "accepted": true, "accepted_at": "2026-12-10T18:03:11.000Z", "title": "Before you make an AI song", "body": ["AI songs are made by Suno, a separate company that makes music with AI.", "Second paragraph."], "agree": "I'm 18 or older. Send my takes to Suno", "links": [{"label": "Suno Terms of Service", "url": "https://suno.com/terms-of-service"}, {"label": "HandStrudel Privacy Policy", "url": "https://handstrudel.com/privacy"}]}, "allowance": {"limit": 5, "used": 3, "remaining": 2, "resets_at": "2027-01-01T00:00:00.000Z"}, "daily_capacity": "open", "daily_resets_at": "2026-12-11T00:00:00.000Z", "active_job": null, "vocals": false, "save": true, "share": true, "source": {"format": "wav", "content_type": "audio/wav", "min_seconds": 6, "max_seconds": 60, "max_bytes": 12582912}, "style": {"text_min": 3, "text_max": 120, "presets": [{"id": "lofi", "label": "Lo-fi"}, {"id": "pop", "label": "Pop"}]}, "copy": {"label": "AI-generated · Made with Suno", "share_text": "AI-generated song made with HandStrudel and Suno.", "file_suffix": "Made with Suno", "button_note": "AI-generated with Suno", "send_note": "Sends this take's sound to Suno.", "create_note": "Suno makes a new AI version inspired by your take. It can sound different from what you played. It usually takes a few minutes and comes back as one or two versions.", "vocals_note": "Off makes an instrumental. On, the AI version can include sung vocals.", "waiting_note": "Suno is working on it. This usually takes a few minutes.", "rights_note": "For personal use. AI songs are generated by Suno and can differ from what you played.", "plus_note": "Make up to {limit} AI songs a month, inspired by your takes. A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro."}, "poll_seconds": 5},
"accept_terms_request": {"p_version": 1, "p_platform": "ios"},
"accept_terms_response": {"version": 1, "accepted": true, "accepted_at": "2026-12-10T18:03:11.000Z"},
"create_request": {"v": 1, "action": "create", "request_id": "7f1e2d3c-4b5a-4c6d-8e9f-0a1b2c3d4e5f", "platform": "ios", "build": 44, "region": "US", "style": {"preset": "lofi"}, "instrumental": true, "source": {"kind": "draft", "id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "format": "wav", "bytes": 7497644, "seconds": 42.5}},
"create_request_own_style": {"v": 1, "action": "create", "request_id": "7f1e2d3c-4b5a-4c6d-8e9f-0a1b2c3d4e60", "platform": "android", "build": 12, "region": null, "style": {"text": "dreamy synth pop"}, "instrumental": true, "source": {"kind": "draft", "id": null, "format": "wav", "bytes": 7497644, "seconds": 42.5}},
"create_response": {"job": {"id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "status": "awaiting_upload", "failure": null, "provider": "suno", "created_at": "2026-12-10T18:04:00.000Z", "finished_at": null, "style": {"preset": "lofi", "label": "Lo-fi", "text": null}, "instrumental": true, "source": {"kind": "draft", "id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "seconds": 42.5}, "versions": []}, "upload": {"method": "PUT", "url": "https://example-account.r2.cloudflarestorage.com/example-bucket/ai-songs/0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11/source.wav?X-Amz-Signature=example", "headers": {"Content-Type": "audio/wav", "Content-Length": "7497644", "If-None-Match": "*"}, "expires_at": "2026-12-10T18:14:00.000Z"}},
"create_response_replay_after_upload": {"job": {"id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "status": "queued", "failure": null, "provider": "suno", "created_at": "2026-12-10T18:04:00.000Z", "finished_at": null, "style": {"preset": "lofi", "label": "Lo-fi", "text": null}, "instrumental": true, "source": {"kind": "draft", "id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "seconds": 42.5}, "versions": []}, "upload": null},
"submit_request": {"v": 1, "action": "submit", "id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11"},
"submit_response": {"job": {"id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "status": "queued", "failure": null, "provider": "suno", "created_at": "2026-12-10T18:04:00.000Z", "finished_at": null, "style": {"preset": "lofi", "label": "Lo-fi", "text": null}, "instrumental": true, "source": {"kind": "draft", "id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "seconds": 42.5}, "versions": []}},
"get_request": {"v": 1, "action": "get", "id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11"},
"get_response_ready_embed": {"job": {"id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "status": "ready", "failure": null, "provider": "suno", "created_at": "2026-12-10T18:04:00.000Z", "finished_at": "2026-12-10T18:06:41.000Z", "style": {"preset": "lofi", "label": "Lo-fi", "text": null}, "instrumental": true, "source": {"kind": "draft", "id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "seconds": 42.5}, "versions": [{"n": 1, "content_type": null, "ext": null, "bytes": null, "seconds": 55.16, "reported": false, "url": null, "url_expires_at": null, "playback": {"kind": "embed", "embed_url": "https://suno.com/embed/c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b"}, "clip_id": "c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b", "title": "HandStrudel AI song", "style": "lo-fi, warm keys", "song_url": "https://suno.com/song/c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b", "cover_image_url": "https://cdn2.suno.ai/image_c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b.jpeg"}, {"n": 2, "content_type": null, "ext": null, "bytes": null, "seconds": 137.12, "reported": true, "url": null, "url_expires_at": null, "playback": {"kind": "embed", "embed_url": null}, "clip_id": null, "title": "HandStrudel AI song", "style": "lo-fi, warm keys", "song_url": null, "cover_image_url": "https://cdn2.suno.ai/image_8e75a127-da75-401d-b7a7-c90bc567ad2a.jpeg"}]}},
"get_response_generating": {"job": {"id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "status": "generating", "failure": null, "provider": "suno", "created_at": "2026-12-10T18:04:00.000Z", "finished_at": null, "style": {"preset": "lofi", "label": "Lo-fi", "text": null}, "instrumental": true, "source": {"kind": "draft", "id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "seconds": 42.5}, "versions": []}},
"get_response_ready": {"job": {"id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "status": "ready", "failure": null, "provider": "suno", "created_at": "2026-12-10T18:04:00.000Z", "finished_at": "2026-12-10T18:06:41.000Z", "style": {"preset": "lofi", "label": "Lo-fi", "text": null}, "instrumental": true, "source": {"kind": "draft", "id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "seconds": 42.5}, "versions": [{"n": 1, "content_type": "audio/mpeg", "ext": "mp3", "bytes": 3145728, "seconds": 131.2, "reported": false, "url": "https://example-account.r2.cloudflarestorage.com/example-bucket/ai-songs/0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11/v1.mp3?X-Amz-Signature=example", "url_expires_at": "2026-12-10T18:21:41.000Z", "playback": {"kind": "audio", "embed_url": null}, "clip_id": null, "title": null, "style": null, "song_url": null, "cover_image_url": null}, {"n": 2, "content_type": "audio/mpeg", "ext": "mp3", "bytes": 3009912, "seconds": null, "reported": false, "url": "https://example-account.r2.cloudflarestorage.com/example-bucket/ai-songs/0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11/v2.mp3?X-Amz-Signature=example", "url_expires_at": "2026-12-10T18:21:41.000Z", "playback": {"kind": "audio", "embed_url": null}, "clip_id": null, "title": null, "style": null, "song_url": null, "cover_image_url": null}]}},
"get_response_ready_one_reported": {"job": {"id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "status": "ready", "failure": null, "provider": "suno", "created_at": "2026-12-10T18:04:00.000Z", "finished_at": "2026-12-10T18:06:41.000Z", "style": {"preset": "lofi", "label": "Lo-fi", "text": null}, "instrumental": true, "source": {"kind": "draft", "id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "seconds": 42.5}, "versions": [{"n": 1, "content_type": "audio/mpeg", "ext": "mp3", "bytes": 3145728, "seconds": 131.2, "reported": false, "url": "https://example-account.r2.cloudflarestorage.com/example-bucket/ai-songs/0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11/v1.mp3?X-Amz-Signature=example", "url_expires_at": "2026-12-10T18:21:41.000Z", "playback": {"kind": "audio", "embed_url": null}, "clip_id": null, "title": null, "style": null, "song_url": null, "cover_image_url": null}, {"n": 2, "content_type": "audio/mpeg", "ext": "mp3", "bytes": 3009912, "seconds": 127.9, "reported": true, "url": null, "url_expires_at": null, "playback": {"kind": "audio", "embed_url": null}, "clip_id": null, "title": null, "style": null, "song_url": null, "cover_image_url": null}]}},
"get_response_failed": {"job": {"id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "status": "failed", "failure": "rejected", "provider": "suno", "created_at": "2026-12-10T18:04:00.000Z", "finished_at": "2026-12-10T18:06:41.000Z", "style": {"preset": null, "label": "Your own", "text": "dreamy synth pop"}, "instrumental": true, "source": {"kind": "draft", "id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "seconds": 42.5}, "versions": []}},
"list_request": {"v": 1, "action": "list", "limit": 20, "before": null},
"list_response": {"jobs": [{"id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "status": "ready", "failure": null, "provider": "suno", "created_at": "2026-12-10T18:04:00.000Z", "finished_at": "2026-12-10T18:06:41.000Z", "style": {"preset": "lofi", "label": "Lo-fi", "text": null}, "instrumental": true, "source": {"kind": "draft", "id": "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10", "seconds": 42.5}, "versions": [{"n": 1, "content_type": "audio/mpeg", "ext": "mp3", "bytes": 3145728, "seconds": 131.2, "reported": false, "url": null, "url_expires_at": null, "playback": {"kind": "audio", "embed_url": null}, "clip_id": null, "title": null, "style": null, "song_url": null, "cover_image_url": null}, {"n": 2, "content_type": "audio/mpeg", "ext": "mp3", "bytes": 3009912, "seconds": 127.9, "reported": false, "url": null, "url_expires_at": null, "playback": {"kind": "audio", "embed_url": null}, "clip_id": null, "title": null, "style": null, "song_url": null, "cover_image_url": null}]}], "next": "2026-12-10T18:04:00.000Z|0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11"},
"list_response_empty": {"jobs": [], "next": null},
"delete_request": {"v": 1, "action": "delete", "id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11"},
"delete_response": {"deleted": true},
"report_request": {"v": 1, "action": "report", "id": "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "version": 1, "reason": "offensive", "note": null},
"report_response": {"reported": true},
"error_response": {"error": "You've made your AI songs for this month.", "code": "ALLOWANCE_USED"},
"error_response_plus_required": {"error": "AI songs need HandStrudel+.", "code": "PLUS_REQUIRED"},
"push_ready": {"kind": "ai_song_ready", "title": "Your AI song is ready", "body": "Tap to listen to the versions made from your take.", "link": "handstrudel://ai-songs"},
"push_failed": {"kind": "ai_song_failed", "title": "Your AI song didn't work", "body": "Tap to see what happened.", "link": "handstrudel://ai-songs"}
}
```

Checked: the text parses as JSON; `status_signed_in` and the job objects have the key sets
that the reference SQL of section 5 produced when it was run; the SHA-256 above was computed
from the generated file.

## Appendix B. Platform facts that were not verified

These were recalled, not measured or read in current documentation. The design avoids
depending on any of them; whoever deploys should still confirm them.

| Assumption | If it is wrong |
|---|---|
| A Supabase edge function may keep working for a while after it has answered (`EdgeRuntime.waitUntil`, already used by `publish-upload`), within a wall-clock limit of a few minutes | Jobs advance only from the per-minute worker and from client polling; results arrive up to a minute later |
| A function invocation has a small CPU-time budget (seconds) and a memory limit of a few hundred megabytes | Copying a 25 MiB result or reading a 12 MiB WAV may fail; lower the result cap, use `m4a` as the source format |
| `pg_net` gives up after the 55 s it is told to wait, while the function it called runs on | No effect; the next minute's call continues |
| R2 honours `If-None-Match: *` and the signed `Content-Length` on presigned uploads, and reports an object's size, type and content encoding on a metadata request | The first is used by the existing video upload; if the metadata is not reported as assumed, `submit` reads the object and relies on `source-audio.ts` alone |
| `supabase db push --include-all` applies pending migrations whose stamps are earlier than the newest applied one | Apply the earlier files by hand in stamp order before this migration |
| RevenueCat's subscriber lookup answers within 4 s, and marks promotional grants with a product identifier that starts with `rc_promo` | `PLUS_CHECK_FAILED` appears more often (raise the time-out); promotional weeks count as HandStrudel+ (confirm with one real lookup before turning `requires_plus` on) |
| Both platforms report upload progress for a `PUT` of a file | The upload shows a spinner instead of a bar (2.9 allows it) |
| Suno's two public policy addresses in the consent text are current | The owner corrects the links in `consent_text` |
| What the research notes say about Suno's consumer product (upload formats, age rule, credits, terms) | Each use is paired with a server setting or an owner step that corrects it |

## Appendix C. Review notes

Two reviews raised 39 issues (SEC-01 to SEC-18, OFF-1, OFF-2, IOS-1, FLOW-1 to FLOW-4, PAY-1,
PRIV-1, LABEL-1, SAFE-1, A11Y-1, TEST-1, OWNER-1, AND-1, CONSENT-1, UPLOAD-1, REPORT-1, COPY-1,
SCOPE-1, LIB-1). Each was checked against the code of both branches. All were valid in
substance and are fixed in the text above. Six suggestions were not taken as written:

- **SEC-01, carrying the monthly allowance over to a recreated account by a hash of the
  identity.** Not taken. Keeping a value derived from the identity after deletion contradicts
  the deletion promise. Job rows now survive without the account, so the day cap bounds the
  cost of delete-and-recreate; the fresh month per new account is accepted (8.2).
- **IOS-1, sharing the availability holder through `@EnvironmentObject`.** Not taken. The
  review sheet is presented outside the root modifier's scope, a missing environment object is
  a fatal error at run time, and nothing can be run in a simulator on the build machine. A
  shared holder (`AISongCenter.shared`, like `InviteManager.shared`) is used instead; the rest
  of the issue (the button owns its sheets inside the editor) is adopted.
- **CONSENT-1, a trigger that forces `consent_version` up on any text change.** Not taken: a
  typo fix would ask every player again. The record instead stores the hash of the text agreed
  to, and every text is kept (9.1).
- **CONSENT-1, deleting agreements after a long pause.** Not taken: agreements are evidence and
  are append-only. The owner raises `consent_version` after more than 30 days off (5.10).
- **REPORT-1, adding AI song reports to `moderation_report_digest`.** Not taken: that function
  belongs to the existing moderation flow and is defined on both branches; redefining it would
  collide. Hiding, report status, the queries and a standing 48-hour owner step are adopted.
- **SEC-14, authenticating the provider callback per job.** Resolved by removing the callback
  from 1.0.2 (SCOPE-1); 6.9 records the requirement for a later one.

Two accepted issues remove things the draft had: the five funnel events, their allow-list
migration and the analytics footer change (OFF-1, SCOPE-1; the footer is unconditional and
pinned by tests on both platforms), and the edit to `delete-account/index.ts` (SEC-01, SEC-06;
keys no longer contain the account id and a trigger handles the rows).
