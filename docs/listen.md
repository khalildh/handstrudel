# Listen: design spec for HandStrudel 1.0.3

Status: design, revision 3. **Revision 3 (2026-12-07): consent is opt-out.** The owner decided on 2026-12-07: "include everyone by default, allow people to opt-out". This supersedes the opt-in design of revision 2 everywhere in this document (L4, section 3.2, 3.3, 4, 6, 7, 9, 10 and Appendix A). Revision 2 was ready to build. Base: `origin/release/1.0.3` @ 24b53f2 (iOS + backend), `origin/android/1.0.3` @ 7853c7b (Android). Inputs: backend audit, client audit, web research, and three critiques (all in this workflow run). Appendix C lists the critique suggestions that were not taken, with reasons.

What changed in revision 3 (owner decision, 2026-12-07):
- **Consent is opt-out.** A creator's public posts are in Listen by default: no `listen_preferences` row means included. A creator opts out for all their posts with "Include my posts in Listen" (now on by default) or for one post with the post's Listen toggle. Play-alongs stay excluded. Migration `20261207000900_listen_opt_out.sql` changes `include_posts`' default to `true` and `listen_creator_included()` to `coalesce(..., true)`; the original Listen migration is not edited.
- **Creators are told.** The privacy policy says so, and each signed-in creator with at least one post sees a one-time notice the first time Listen is enabled for them (section 3.2).

What changed from revision 1:
- ~~**Consent is opt-in.**~~ Superseded by revision 3 (opt-out). Revision 2 had made Listen opt-in in place of revision 1's opt-out backfill.
- **The publish path is untouched.** There is no composer toggle, no `publish_screened_video` redefinition, no `publish-upload` change and no new payload field. The per-post control is an opt-out flag set after posting.
- **Two server switches.** `listen.creator_controls` shows only the creator settings. `listen.enabled` shows the player and is enforced on the server. The server switch now honours app version.
- **Smaller UI.** No "Up next" list, no iPad two-column player and no funnel events (B5 dropped).
- **Fixes to escapes and z-order.** Report, block, sign-in and "View post" are hosted inside Listen. Listen closes itself for deep links, push taps and session starts. There is a single Listen instance per app.
- **The queue is a snapshot.** iOS uses `AVQueuePlayer` to remove gaps between tracks. "New" is renamed "Latest". Titles use the app's existing fallback, and a null duration is handled.
- **Review and testing.** App Review / Play review disclosure replaces "nothing new". There are no production test rows before launch.

## 1. Summary and decisions

Listen is a SoundCloud-style audio feed. Each track is the sound of a **posted, public** HandStrudel video whose creator has not opted out (creators are included by default). It streams from the video's existing media URL with the video track off.

Two server switches control it, and both are **off by default**:
- `listen.creator_controls` shows the creator settings only.
- `listen.enabled` shows the listening surface, and the server enforces it.

With both off, 1.0.3 looks and behaves exactly as it does today:
- no new UI
- no change to the publish payload or publish SQL
- no change to audio session, background or manifest behaviour

Fixed owner decisions:
- **D1.** Tracks come only from posted public videos. The server builds them from `feed_videos`, so these never appear: drafts, pending, held, rejected, hidden, banned, blocked and reported posts.
- **D2.** No generic audio uploads.
- **D3.** Ship in 1.0.3 with a tight scope and low risk, behind a switch, with no behaviour change when it is off.

Design decisions made in this spec. The owner can overturn any of them; see section 9, O1.

| # | Decision | Why |
|---|---|---|
| L1 | **Playback is foreground-only in 1.0.3.** No `UIBackgroundModes audio`, no Now Playing or lock-screen controls, no Android `MediaSessionService` or media notification. Listen pauses when the app goes to the background (iOS `scenePhase == .background`, Android `ON_STOP`). It does not pause for `.inactive` (Control Center, Notification Center, Face ID, call banner). **Platform difference, accepted:** iOS keeps the app's `.playback` + `.mixWithOthers` session, so Listen plays alongside Music or Spotify. Android uses `handleAudioFocus = true`, so starting Listen pauses other apps. | Background playback is a static binary change that a server switch cannot gate. iOS `audio` background mode would let the always-alive Strudel WKWebView and the `AVAudioEngine`s keep sounding with Listen off. Now Playing needs dropping `.mixWithOthers`, which changes the instrument's session. Android would need `media3-session`, a `mediaPlayback` FGS type and permission, and a Play Console declaration. Changing the iOS category just for Listen is deferred with the rest to 1.0.4 (Appendix B). Android keeps the platform norm because focus handling also pauses for calls. |
| L2 | **Audio streams from the existing post MP4** (`SocialConfig.mediaURL(video_key)`). No extraction, no new storage, no new R2 keys, no Worker change. | Screened keys go through the `clips.handstrudel.com` Worker. It supports Range/HEAD and re-checks `can_play_screened_media` (`not hidden`) on every request, so hide and delete stop a screened track mid-stream. Legacy (non-`screened`) keys are served from `mediaBaseURL` without that check. For them, hide and delete take effect at the next list load. Cost: the whole file downloads (about 15 MB at most for a clip of 60 s or less) and there is no HTTP cache (`no-store`). |
| L3 | **Listen is a full-screen surface opened from the Feed** (header icon and Feed options menu) and from a profile's "Play tracks". It has no 4th tab. The mini player docks at the bottom of every Listen screen. Closing Listen stops playback. There is **one Listen instance per app**: opening it again while it is open pushes the new list into the open instance. | A tab or a root-level mini player would mean editing the root views that ipad/native rewrites and the frozen Android `HandStrudelApp.kt` / `DestinationTabs.kt`. |
| L4 | **Consent is opt-out, decided at read time** (owner decision 2026-12-07, "include everyone by default, allow people to opt-out"; supersedes revision 2's opt-in). `listen_preferences.include_posts` (account setting, default **on**, and on when there is no row) keeps all of a creator's posts, old and new, in Listen; turning it off takes them all out. `videos.listen_excluded` (NOT NULL, default `false`) takes a single post out. A post is a track when `coalesce(include_posts, true) and not listen_excluded and not is_play_along`. Nothing is backfilled; explicit rows keep their value; publishing is unchanged. Creators are told by the privacy policy and a one-time in-app notice (section 3.2). | Owner decision (2026-12-07). Every post in Listen is already public in the video feed, and both opt-outs take effect at the next list load. Deciding at read time needs no composer change and no edit to the publish pipeline (`publish_screened_video`, `publish-upload`, `VideoPostFields`). Jam takes and mic takes are included unless their creator opts out; the settings footer says so. |
| L5 | **Play-alongs (`is_play_along`) are always excluded** in 1.0.3. | Their audio contains another creator's backing. Without this rule, opting the source out would not keep its audio out of Listen. |
| L6 | **A Listen play does not call `record_video_view`.** | `view_count` is public and means "watched". |
| L7 | **Ranking:** **Top** = last 30 days by `like_count`. **Latest** = chronological. **Following** = chronological, people you follow. **Creator** = one creator, chronological (profile "Play tracks" and @username). All use keyset cursors. No creator-diversity reordering in 1.0.3 (Appendix C). | It is cheap. "Latest" matches the feed's naming. |
| L8 | **Silent posts.** The server cannot tell whether a post has audio. Clients skip any item with no audio track or with a load error, and mark that row "No sound". | No composer logic, no server change. |
| L9 | **No analytics events in 1.0.3.** The funnel allow-list migration (formerly B5) is dropped. | It would redefine `record_app_usage_event` and `app_usage_daily_event_check` and repoint path-pinned tests on three platforms (iOS `DiagnosticsFunnelTests`, Android `FunnelTest` and `FunnelAllowListTest`). Ship it with 1.0.4, including `listen_track_completed`. |
| L10 | **Server enforcement.** `listen_tracks()` raises `LISTEN_OFF` unless the highest-priority enabled `listen.enabled` row matching the caller's platform **and app version** (min/max) is `true`. Rollout percentage is ignored on the server. | It is a real kill switch even with a stale client cache (up to 15 min). It is version-aware, so a row scoped to `min_app_version 1.0.4` does not open the RPC to 1.0.3 clients. It follows the `instrument_generation_limit()` precedent. |
| L11 | **AI songs are not in Listen.** | They are not `videos` rows. |
| L12 | Web is out of scope. | `p_platform` accepts only `ios` and `android`. |

## 2. Scope

### In scope for 1.0.3
- **Remote config keys** (bool, default `false`), added to `shared/remote-config/keys.json`, iOS `RemoteConfigKeys` and Android `RemoteConfigKeys` / `RemoteValues`:
  - `listen.enabled`: listening surface plus server switch.
  - `listen.creator_controls`: creator settings only. The creator UI shows when `creator_controls || enabled`.
- **Two migrations.** `supabase/migrations/20261207000100_listen.sql`, containing:
  - `videos.listen_excluded` and its owner column grant
  - the `listen_preferences` table and its touch trigger
  - `listen_creator_included()`, `listen_enabled_for()` and `listen_tracks()`
  - Nothing else. No redefinition of any existing function, view or constraint.

  and `supabase/migrations/20261207000900_listen_opt_out.sql` (revision 3), which sets `include_posts`' default to `true` and replaces `listen_creator_included()` so no row means included.
- **iOS and Android Listen** (shown only when `listen.enabled`):
  - modes Top / Latest / Following, plus creator mode
  - paging, pull to refresh
  - empty, offline, error and off states
  - docked mini player
  - full player: scrubber, previous / play-pause / next, like, View post, @username (creator mode), More (Report, Block)
  - creator-mode header with Follow
  - auto-advance with paging
- **Entry points** (when `listen.enabled`):
  - Feed header headphones icon
  - "Listen" item in the Feed options menu
  - profile "Play tracks" button
- **Creator controls** (when `creator_controls || enabled`):
  - Account settings "Listen" screen with "Include my posts in Listen" (on by default)
  - a "Listen" item in the owner's post menu, which opens a small sheet with "Include this post in Listen"
- **iPad on release/1.0.3:** 640 pt readable width for the list and mini player. No two-column layout.
- **Android tablets:** `widthIn(max = 640.dp)`, centred.
- **Accessibility:** VoiceOver and TalkBack labels, adjustable scrubber, Dynamic Type / font scale, 44 pt / 48 dp targets, Reduce Motion.
- **Tests:** pgTAP, iOS unit and UI tests, Android unit tests, and a shared contract fixture.

### Out of scope for 1.0.3 (later)
- Background playback, lock screen, Control Center, headset remote commands, Android media notification and `MediaSessionService`. A non-mixing iOS session (Appendix B).
- A persistent app-wide mini player outside Listen. A 4th tab.
- Generic audio uploads (D2). AI songs in Listen.
- Composer toggle, "Up next" list, iPad two-column player, funnel events.
- Waveforms, timed comments, loudness normalisation, AAC renditions, server-side `has_audio`, creator-diversity ranking.
- Playlists, reposts from Listen, shuffle and repeat, downloads or offline caching, `handstrudel://listen` deep link, web.
- Counting Listen plays as views (L6). A production tester allowlist.

## 3. UX

### 3.1 Shared behaviour (both platforms)

**Entry points** (only when `listen.enabled`):
- A headphones icon button in the Feed header action row. Its accessibility label is "Listen".
- A "Listen" item (headphones icon plus text) in the existing Feed options menu (`feed-options`), for a labelled path.
- A "Play tracks" button on a profile, which opens creator mode.

Opening Listen pauses the video feed. The header row must be checked at 320 pt width with AX text sizes. If the icon does not fit, it is dropped at that size class, and the options menu item remains.

**Listen screen**
- Title "Listen", close button "Close".
- Segmented control "Top", "Latest", "Following". The first open shows Top. The last segment is remembered locally per device.
- **Track row:**
  - thumbnail (48 pt / 48 dp, rounded)
  - title, one line
  - "@username"
  - duration "0:42" on the right, omitted when `duration_s` is null
  - a playing indicator on the current row (animated bars; static when Reduce Motion is on)
  - unplayable rows are dimmed and show "No sound"
- **Title fallback** (the app's existing rule, extended): caption if it is not empty, else `instrument_spec_name`, else `instrument`, else "Performance".
- Pull to refresh. Load more when within 3 rows of the end.

**Queue semantics**
- Tapping a row plays from that row. The queue becomes a **snapshot of the list the row was in**, from its first loaded row.
- The queue extends only through that source list's pagination.
- Switching segment, pulling to refresh or pushing creator mode does not change the queue or stop playback.
- Tapping a row in another list replaces the queue with that list.
- The playing indicator shows in any visible list that contains the current id.
- Rows are de-duplicated by `id` when pages merge.
- After a Report or Block, the reported item, or that creator's items, leave the queue and every loaded list. Playback skips if the current item is affected.

**Mini player.** Docked above the bottom safe area on every Listen screen once something has played. It shows:
- thumbnail, title, @username
- play/pause
- next
- a thin progress line

Tapping the body opens the full player.

**Full player** (sheet, large detent):
- **Artwork:** the post thumbnail, square, with a blurred backdrop of the same image.
- **Text:**
  - title (2 lines)
  - "@username" button, which pushes creator mode for that creator inside Listen
  - instrument name, if set
- **Scrubber:** elapsed "0:12" and remaining "-0:30". When the duration is unknown, the total comes from the player once loaded.
- **Transport:** previous, play/pause, next.
- **Like** (heart with count): the same write path as the feed.
- **"View post":**
  - Pauses Listen, fetches the full post with the existing fetch-by-id (iOS `FeedService.video(id:)`, Android equivalent), and presents the existing post detail **inside Listen** (iOS `CreatorVideoView`, Android `CreatorVideoSheet`).
  - If the post is gone (404 or no row), the row is removed.
  - Closing the post returns to Listen, paused.
  - Actions in the post detail that start the stage (Play along, Try sound / Use sound, Remix, `onStart`) first stop Listen and close it, then forward to the host's existing start path (the same `afterDismiss` pattern FeedView uses). A host that has no such path passes `nil`, and those buttons hide as they do today.
- **More:** "Report post" and "Block @username". These use a Listen-local dialog that reuses `FeedService.ReportReason`, the block call and the existing feed strings. Optionally extract a shared `ReportDialog` modifier into a new file, without editing the FeedView body.

**Signed out.**
- Like, Report, Block, Follow and the Following segment need an account.
- They present the existing sign-in UI with the existing reason strings.
- iOS presents `SignInView` from inside the Listen cover.
- On Android, if sign-in is reachable only through the root navigator, Listen closes first (section 3.6 close rules) and the sign-in flow opens.

**Creator mode.**
- Title "@username". No segmented control. Rows are chronological.
- Header: avatar, display name, and a **Follow / Following** button using the existing follow service. It is hidden on your own profile.
- Empty states:
  - Someone else: "No tracks yet".
  - Your own profile: "Your posts aren't in Listen", with a "Listen settings" button that opens the settings screen.

**Empty states**
- **Top:** "Nothing in Top this month" with a "See Latest" button.
- **Latest:** "Nothing to listen to yet" / "Posts show up here as people share them."
- **Following:**
  - The first empty page runs a limit-1 `follows` probe for the user, the same idea as `FeedService.followingPage`'s `confirmedNoFollows`.
  - No follows: "Follow creators to hear their new posts here."
  - Follows but no rows: "No tracks from people you follow yet" with a "Browse Top" button.
- **Signed out (Following):** "Sign in to hear people you follow." with "Sign in".

**Previous.** If more than 3 s have played, restart the current track. Otherwise go to the previous track. At index 0, restart.

**End of track.**
- Advance to the next track.
- At the end of the loaded queue, load the source list's next page and continue.
- With no more pages, stop on the last track. Play then starts again from the first track in the queue.

**Failure.**
- An item that fails to load, returns 404/410 (hidden or deleted mid-queue), or has no audio track is marked "No sound" and skipped. On 404/410 the row is removed.
- After 3 consecutive failures, stop and show the inline error "Couldn't play these tracks." with "Try again".

**Lifecycle**
- Pause when the app goes to the background. Never auto-resume.
- Pause on an audio interruption that begins (calls, alarms) or on headphones unplug.
- Stop and release the player when Listen closes.

**Listen closes itself when the app routes elsewhere.** Listen closes before any of the following is shown:
- the engine starts running: any path, including Siri, a jam, a deep link that starts a session, Play along, Try sound
- a deep link or push tap is opened
- (Android) the root navigator shows a sheet or changes destination

Sections 3.4 and 3.6 give the mechanism.

**Switch turned off while open.** When the RPC returns `LISTEN_OFF`:
- Show the full-screen state "Listen isn't available right now." with "Close", and stop playback.
- The entry points disappear at the next remote-config refresh.

### 3.2 Creator controls (both platforms; visible when `creator_controls || enabled`)

**Account settings.** A "Listen" row in the profile gear menu (iOS `ProfileView` menu, Android `AccountSettings` `AccountSheet.LISTEN`).
- Signed out, iOS still shows the row and the sheet asks the user to sign in. Android shows the row only when signed in, because it has no signed-out Listen settings state in 1.0.3. Both hide it while both switches are off.
- It opens a settings screen built on the `NotificationSettingsView` / `NotificationSettingsScreen` template. The toggle is disabled until loaded, and errors show an alert.
- **Toggle** "Include my posts in Listen". **Default on** (opt-out, L4): with no `listen_preferences` row the toggle shows on. Turning it on or off upserts `listen_preferences` with `{include_posts}` only.
- Footer: "Your public posts' audio is in Listen unless you turn this off. Play-alongs are never included. To leave one post out, use Listen in that post's menu. Posts recorded in a jam include the other players' sound."

**Owner post menu.** One new item, "Listen", in the owner menus that already hold "Delete post": the feed `FeedActionRail` owner menu and the own-profile post menu (`ProfileView`, Android equivalents).
- The item is not shown on a hidden post (`video.hidden == true`), which can never be a track.
- It opens `ListenPostSheet` (a new file), which loads its state on appear from `videos?select=listen_excluded,is_play_along&id=eq.<id>` plus the account setting:
  - **Play-along:** shows "Play-alongs aren't included in Listen." There is no toggle.
  - **Account setting off** (an explicit `include_posts = false`; no row counts as on): shows "Your posts aren't in Listen. Turn it on in Settings → Listen." with a "Listen settings" button. There is no toggle.
  - **Otherwise:** a toggle "Include this post in Listen" (on = `listen_excluded = false`). It PATCHes `videos?id=eq.<id>` with `{listen_excluded}`. A PATCH that changes 0 rows, or that fails, shows "Couldn't save. Try again." and reverts the toggle.
- The menu needs no state at open time; SwiftUI `Menu` has no reliable on-open hook.

**One-time notice** (revision 3, opt-out). Creators must be told their posts are in Listen.
- **Who:** a signed-in user with at least one post (any post they own in `videos`; a limit-1 select on `videos?user_id=eq.<uid>&select=id&limit=1`, or a post count the client already has).
- **When:** only while `listen.enabled` is true for this client (the same gate as the entry points; `creator_controls` alone does not show it). The first time all conditions hold for that user on this device, at a calm moment: when the feed / home appears. Never over capture or recording (wait while the engine is running or the stage, composer or a sheet is up), never blocking launch, never on a cold-start path that waits for the network.
- **Copy:** title "Your posts are in Listen"; body "Listen plays the audio from public posts. You can turn this off for all your posts in Settings → Listen, or for one post from its menu."; buttons "Settings" (opens the Listen settings screen) and "OK" (dismisses).
- **Once:** remembered locally per signed-in user id (iOS `UserDefaults`, Android `SharedPreferences`), e.g. key `listen.notice_shown.<userId>`, set when the notice is shown. Another account signing in on the same device gets its own notice. Reinstalling may show it again; that is accepted.
- **Server:** none. No new table, column or notification kind.
- **Tests:** the decision is a pure function of `(enabled, signed_in, has_posts, shown_for_user, capturing)`; both platforms unit-test it against `notice_cases` in the contract (Appendix A).

### 3.3 Exact strings

Both platforms use the same strings, pinned in the contract fixture (Appendix A, `strings`). Report, block, sign-in and follow-error strings reuse the existing feed strings.

| id | String |
|---|---|
| `open_button_label` | Listen |
| `title` | Listen |
| `close` | Close |
| `mode_top` / `mode_latest` / `mode_following` | Top / Latest / Following |
| `fallback_title` | Performance |
| `no_sound` | No sound |
| `empty_title` | Nothing to listen to yet |
| `empty_body` | Posts show up here as people share them. |
| `empty_top_title` | Nothing in Top this month |
| `see_latest` | See Latest |
| `following_none_body` | Follow creators to hear their new posts here. |
| `empty_following_title` | No tracks from people you follow yet |
| `browse_top` | Browse Top |
| `signed_out_following` | Sign in to hear people you follow. |
| `sign_in` | Sign in |
| `error_title` | Couldn't load tracks |
| `error_body` | Check your connection and try again. |
| `try_again` | Try again |
| `play_failed` | Couldn't play these tracks. |
| `off_title` | Listen isn't available right now. |
| `creator_empty` | No tracks yet |
| `creator_empty_own` | Your posts aren't in Listen |
| `open_settings` | Listen settings |
| `follow` / `following_button` | Follow / Following |
| `play` / `pause` / `next` / `previous` | Play / Pause / Next track / Previous track |
| `open_player_hint` | Opens the player |
| `view_post` | View post |
| `like` / `unlike` | Like / Unlike |
| `play_tracks` | Play tracks |
| `post_menu_item` | Listen |
| `post_toggle` | Include this post in Listen |
| `post_play_along` | Play-alongs aren't included in Listen. |
| `post_account_off` | Your posts aren't in Listen. Turn it on in Settings → Listen. |
| `settings_row` | Listen |
| `settings_title` | Listen |
| `settings_toggle` | Include my posts in Listen |
| `settings_footer` | Your public posts' audio is in Listen unless you turn this off. Play-alongs are never included. To leave one post out, use Listen in that post's menu. Posts recorded in a jam include the other players' sound. |
| `save_failed` | Couldn't save. Try again. |
| `notice_title` | Your posts are in Listen |
| `notice_body` | Listen plays the audio from public posts. You can turn this off for all your posts in Settings → Listen, or for one post from its menu. |
| `notice_settings` / `notice_ok` | Settings / OK |

### 3.4 iPhone
- **Single instance.** A new `@MainActor final class ListenPresence: ObservableObject` with a `static let shared`, the same pattern as `AISongCenter.shared`. It owns:
  - the one `ListenPlayer`
  - the navigation path (lists, creator mode)
  - `hostID` (which view presents the cover)
  - pending like changes
- **Hosting.**
  - `FeedView` and `ProfileView` each apply a one-line `.listenHost(id:onStart:)` modifier, defined in a Listen file.
  - Only the host whose id equals `presence.hostID` presents the `fullScreenCover`.
  - `ListenPresence.open(.creator(id))` while Listen is open pushes onto the existing `NavigationStack` and does not present again.
- **Feed playback.** `FeedView`'s `allowsFeedPlayback` gains `&& !ListenPresence.shared.isPresented`, and opening calls `feedPlaybackGate.select(nil)` (an instance method on the view's gate).
- **Routing escape.** One line at the top of `ContentView.openSocialLink(_:)`, which serves both `.onOpenURL` and `PushManager.pendingLink`:

  ```swift
  if ListenPresence.shared.closeThen({ openSocialLink(url) }) { return }
  ```

  - If Listen is not presented, `closeThen` returns `false` and does nothing, so behaviour is unchanged when the switch is off.
  - If Listen is presented, it stops playback, dismisses the cover and runs the closure from the cover's `onDismiss`, so ContentView-level sheets present cleanly.
  - Listen also closes itself when `engine.isRunning` becomes true. That covers Siri presets and modes, jam start, `.playPostInstrument`, `.learnToPlayPost` and `.replyWithTake`. As built, this is a second one-line hook, `ListenPresence.shared.close()`, at the top of ContentView's existing `.onChange(of: engine.isRunning)` `if running` branch (the engine is not reachable from `ListenView`). It does nothing unless Listen is open.
- **Hosted inside the cover:** the full player sheet (`.sheet` with `.presentationDetents([.large])`), the "View post" `CreatorVideoView`, the report dialog, the block confirm and `SignInView`.
- **Like sync.** Successful likes in Listen are recorded in `presence.likeChanges[id] = (liked, count)`. On close, the host modifier passes them to an optional `onListenClose` closure. FeedView's one-line hook applies them to `FeedModel.videos`.
- **Report and Block sync.** Posts reported and creators blocked in Listen are passed to `onListenClose` with the likes (`ListenCloseChanges`). FeedView's same hook removes them from `FeedModel.videos`, as the feed's own Report and Block do. Other hosts (profiles) reload on their next open.
- **Accessibility identifiers:**
  - `listen-open`, `listen-options-item`, `listen-close`
  - `listen-mode-top|latest|following`
  - `listen-row-<videoId>`
  - `listen-mini`, `listen-mini-play`, `listen-mini-next`
  - `listen-player`, `listen-player-play`, `listen-player-next`, `listen-player-previous`, `listen-player-scrubber`, `listen-player-like`, `listen-player-view-post`
  - `listen-creator-follow`
  - `listen-empty`, `listen-error`, `listen-off`
  - `listen-post-item`, `listen-post-toggle`
  - `listen-settings-row`, `listen-settings-toggle`
  - `profile-play-tracks`

### 3.5 iPad

On release/1.0.3 the app runs full-screen in portrait (`UIRequiresFullScreen`).
- The Listen list and mini player use `.frame(maxWidth: 640)`, centred. The full player uses the same width. There is no two-column layout.
- Hard-code the numbers. `LayoutMetrics` does not exist on release/1.0.3. Add `// TODO(ipad/native): use .readableWidth()`.

When ipad/native and ipad/native-social merge:
- That team swaps in `.readableWidth()` and keeps Listen out of `Destination`, `NavRail` and `AppCommand`.
- They test compact widths (Split View, Slide Over), because ipad/native drops `UIRequiresFullScreen`.

### 3.6 Android
- **Single instance.** A process-scoped `object ListenController` (new file) holds:
  - the open state and host token
  - the navigation stack
  - one `ListenPlayer`, created lazily with the application context and released on close
- **Hosting.**
  - `ListenSlots.Host(hostKey)` is called from `FeedTab` and the creator profile screens.
  - It renders only when `controller.hostToken == hostKey`.
  - It uses the existing `SocialScreen` wrapper (`ui/social/SocialUi.kt:154`, already a full-screen `Dialog` with `decorFitsSystemWindows = false` and keyboard handling).
  - Opening creator mode while open pushes onto the existing stack.
- **Close rules.** The host observes the following and closes Listen (stopping playback) when any of them changes:
  - `navigator.sheet` becomes non-null
  - `navigator.destination` changes
  - `engine.isRunning` becomes true

  This keeps root sheets (deep links, push taps, `openPerformance`, `prepareBacking` → Music) from opening invisibly under the Dialog.
  - As built, three more hooks cover what the host cannot observe: `ListenSlots.Host` closes Listen when it leaves composition (`AccountTab` is removed when the destination changes or the engine starts), `DefaultAppNavigator.openLink` calls `ListenController.close()` first (instrument files, invites and post links), and a root error alert appearing (`navigator.error`) is a close signal.
- **Hosted inside the Listen dialog:** the full player (`ModalBottomSheet`, `skipPartiallyExpanded = true`), a standalone `CreatorVideoSheet` for "View post" (never `navigator.openPerformance`), the report sheet and the block confirm.
- **Back.** Back closes the post, then the full player, then Listen.
- **Feed playback.** `allowsFeedPlayback` in `FeedTab` gains `&& !listenOpen`.
- **Like sync.** Same as iOS. On close, `FeedTab` applies `ListenController.likeChanges` to its loaded items.
- **Layout.** List and mini player use `widthIn(max = 640.dp)`, centred, which covers tablets and letterboxed foldables.
- **Test tags.** The same ids as iOS.
- **TalkBack.** Rows merge descendants. The scrubber uses `progressBarRangeInfo` with 5 s steps.

### 3.7 Accessibility (both platforms)
- **Row label:**
  - "<title>, by @username, 0:42", or "<title>, by @username" when the duration is null
  - "Playing" or "No sound" is appended when relevant
- **Play/pause:** one control whose label flips between Play and Pause.
- **Scrubber:** adjustable. Increment and decrement move ±5 s. Its value reads "0:12 of 0:42".
- **Targets:** at least 44 pt / 48 dp.
- **Type:** Dynamic Type and font scale up to AX3 / 200%. Rows grow, and titles wrap to 2 lines. No meaning is carried by colour alone.
- **Motion:** the playing animation respects Reduce Motion / animator duration scale.
- **Announcements:** on a track change triggered by VoiceOver or TalkBack, announce "Now playing <title> by @username".

## 4. Data model and migration

The migration is `supabase/migrations/20261207000100_listen.sql`. It sorts after `20261206000001_ai_songs_validate_notification_kinds.sql` on both branches. Its version is `20261207000100`, not `20261207000000`, because the AI-songs Suno branches already use `20261207000000_ai_songs_suno_live.sql` and Supabase keys `schema_migrations` on the version prefix. The two migrations touch disjoint objects, so they can apply in either order. It is **purely additive**. It redefines no existing function, view, trigger or constraint, so `publish_screened_video`, `feed_videos`, the funnel and `protect_video_columns` are untouched.

**Revision 3 (opt-out).** The SQL below is `20261207000100_listen.sql` as shipped, with the opt-in default. It is not edited. A second migration, `20261207000900_listen_opt_out.sql`, applies the owner's 2026-12-07 decision:

```sql
alter table public.listen_preferences alter column include_posts set default true;
create or replace function public.listen_creator_included(p_user uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select coalesce((select lp.include_posts from public.listen_preferences lp where lp.user_id = p_user), true)
$$;
-- grants re-stated unchanged: revoke from public, anon, authenticated; execute to anon, authenticated, service_role
```

`listen_tracks()` reads consent only through `listen_creator_included()`, so it is not redefined. Explicit rows keep their value.

```sql
-- 1. Per-post opt-out. Fast default (no table rewrite). Owners may change it.
alter table public.videos add column listen_excluded boolean not null default false;
grant update (listen_excluded) on public.videos to authenticated;   -- owner policy accounts_feed.sql:175 applies

-- 2. Account setting. Owner-only table, mirroring notification_preferences (push_notifications.sql:49-80).
--    No row = not included. (Revision 3: default true, and no row = included; see 20261207000900.)
create table public.listen_preferences (
  user_id uuid primary key default auth.uid() references public.profiles (id) on delete cascade,
  include_posts boolean not null default false,
  updated_at timestamptz not null default now()
);
alter table public.listen_preferences enable row level security;
revoke all on public.listen_preferences from public, anon, authenticated;
grant select on public.listen_preferences to authenticated;
grant insert (include_posts), update (include_posts) on public.listen_preferences to authenticated;
grant all on public.listen_preferences to service_role;
create policy "read own listen preferences"   on public.listen_preferences for select to authenticated using (user_id = (select auth.uid()));
create policy "create own listen preferences" on public.listen_preferences for insert to authenticated with check (user_id = (select auth.uid()));
create policy "change own listen preferences" on public.listen_preferences for update to authenticated
  using (user_id = (select auth.uid())) with check (user_id = (select auth.uid()));
create function public.listen_touch_preferences() returns trigger
language plpgsql set search_path = '' as $$ begin new.updated_at := now(); return new; end $$;
revoke execute on function public.listen_touch_preferences() from public, anon, authenticated;
create trigger touch_listen_preferences before update on public.listen_preferences
  for each row execute function public.listen_touch_preferences();

-- 3. Whether a creator is included. Definer so listeners can evaluate it without reading the table.
--    (Revision 3 replaces the coalesce default false with true.)
--    It reveals only what Listen itself shows (whether a creator's tracks can appear).
create function public.listen_creator_included(p_user uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select coalesce((select lp.include_posts from public.listen_preferences lp where lp.user_id = p_user), false)
$$;
revoke all on function public.listen_creator_included(uuid) from public, anon, authenticated;
grant execute on function public.listen_creator_included(uuid) to anon, authenticated, service_role;

-- 4. Server switch: highest-priority enabled row for this platform and app version.
--    Rollout is ignored (it is applied on the device). Reuses app_config_for (definer).
create function public.listen_enabled_for(p_platform text, p_app_version text) returns boolean
language sql stable security definer set search_path = '' as $$
  select coalesce((select (c.value #>> '{}')::boolean
     from public.app_config_for(p_platform, p_app_version) c
    where c.key = 'listen.enabled' and jsonb_typeof(c.value) = 'boolean'
    order by c.priority desc, c.id desc limit 1), false)
$$;
revoke all on function public.listen_enabled_for(text, text) from public, anon, authenticated;
grant execute on function public.listen_enabled_for(text, text) to anon, authenticated, service_role;

-- 5. Tracks. Built on feed_videos, so visibility == the video feed (hidden, ban, blocks both ways,
--    reported_by_me, username set). security invoker: RLS and auth.uid() of the caller apply.
--    One branch per ordering so each has a plain ORDER BY and row comparison.
create function public.listen_tracks(
  p_platform text, p_app_version text, p_mode text, p_creator uuid default null,
  p_after_likes integer default null, p_after_created_at timestamptz default null, p_after_id uuid default null,
  p_limit integer default 20)
returns table (id uuid, user_id uuid, username text, display_name text, avatar_key text,
               video_key text, thumb_key text, caption text, instrument text, instrument_spec_name text,
               duration_s real, like_count integer, liked_by_me boolean, created_at timestamptz)
language plpgsql stable security invoker set search_path = '' as $$
declare lim int := least(greatest(coalesce(p_limit, 20), 1), 30);
begin
  if p_platform is null or p_platform not in ('ios', 'android')
     or public.app_version_parts(p_app_version) is null
     or p_mode is null or p_mode not in ('top', 'latest', 'following', 'creator')
     or (p_mode = 'creator') <> (p_creator is not null)
     or (p_after_id is null) <> (p_after_created_at is null)
     or (p_mode = 'top' and (p_after_id is null) <> (p_after_likes is null))
     or (p_mode <> 'top' and p_after_likes is not null) then
    raise exception 'LISTEN_BAD_REQUEST' using errcode = 'P0001';
  end if;
  if not public.listen_enabled_for(p_platform, p_app_version) then
    raise exception 'LISTEN_OFF' using errcode = 'P0001';
  end if;
  if p_mode = 'top' then
    return query
    select f.id, f.user_id, f.username, f.display_name, f.avatar_key, f.video_key, f.thumb_key, f.caption,
           f.instrument, f.instrument_spec_name, f.duration_s, f.like_count, f.liked_by_me, f.created_at
      from public.feed_videos f join public.videos v on v.id = f.id
     where not v.listen_excluded and not v.is_play_along and public.listen_creator_included(f.user_id)
       and f.created_at > now() - interval '30 days'
       and (p_after_id is null or (f.like_count, f.created_at, f.id) < (p_after_likes, p_after_created_at, p_after_id))
     order by f.like_count desc, f.created_at desc, f.id desc
     limit lim;
  else
    return query
    select f.id, f.user_id, f.username, f.display_name, f.avatar_key, f.video_key, f.thumb_key, f.caption,
           f.instrument, f.instrument_spec_name, f.duration_s, f.like_count, f.liked_by_me, f.created_at
      from public.feed_videos f join public.videos v on v.id = f.id
     where not v.listen_excluded and not v.is_play_along and public.listen_creator_included(f.user_id)
       and (p_mode <> 'creator' or f.user_id = p_creator)
       and (p_mode <> 'following' or exists (select 1 from public.follows fo
              where fo.follower_id = (select auth.uid()) and fo.followee_id = f.user_id))
       and (p_after_id is null or (f.created_at, f.id) < (p_after_created_at, p_after_id))
     order by f.created_at desc, f.id desc
     limit lim;
  end if;
end $$;
revoke all on function public.listen_tracks(text, text, text, uuid, integer, timestamptz, uuid, integer) from public, anon, authenticated;
grant execute on function public.listen_tracks(text, text, text, uuid, integer, timestamptz, uuid, integer) to anon, authenticated;
```

Notes:
- **Column types.** These match `feed_videos`:
  - `like_count int not null`
  - `duration_s real`, **nullable**
  - `instrument_spec_name` is `left(..., 40)` text
  - the rest are text, uuid or timestamptz

  The builder confirms against `\d public.feed_videos`. pgTAP pins the result with `pg_get_function_result(...) = 'TABLE(...)'`, because `function_returns` only reports `setof record`.
- **Following for anonymous users.** `auth.uid()` is null, so following mode returns no rows. Clients never call it signed out.
- **Cursors.**
  - Latest, following and creator send `p_after_created_at` + `p_after_id` from the last row.
  - Top also sends `p_after_likes`.
  - A partial cursor raises `LISTEN_BAD_REQUEST` instead of silently returning an empty page.
  - Likes can change between Top pages, which can **duplicate or skip** rows. Clients de-duplicate by `id`. Skips are accepted for a ranking list.
- **Plans and scale.** The non-top branch has a plain `order by created_at desc, id desc` that the planner can serve from `videos_feed_idx`. The per-row `is_blocked_between` / `reported_by_me` / `listen_creator_included` calls still run until enough rows pass. Top scans 30 days of the visible feed and sorts. Both are fine at current volume and are a known limit at scale. The builder records an `EXPLAIN` of each branch on staging in the branch notes. A `(like_count, created_at, id)` index is a later optimisation.
- **Page size.** Clients pass `feed.page_size` (remote config, 5–30). The server clamps to 1–30.
- **Likes.** Unchanged: insert or delete on `likes`, exactly as `FeedService` does today.
- **Account and post edits.**
  - The account toggle upserts `listen_preferences` (`on_conflict=user_id`, body `{include_posts}` only, never `user_id`).
  - The post toggle is `PATCH videos?id=eq.<id>` with `{listen_excluded}`. The owner policy limits it to the caller's own posts. Another user's post matches 0 rows, which clients treat as `save_failed`.
- **Unchanged:**
  - `feed_videos`, `following_videos` and every other view
  - `publish_screened_video`, `publish-upload`, sign-upload, delete-video, delete-account
  - the Worker, the R2 code and `protect_video_columns`

  `listen_excluded` is deliberately not pinned in `protect_video_columns`: owners may change it.
- **Old clients.** Existing `videos` selects get one extra key (`listen_excluded`) only where they select `*`. Both clients ignore unknown keys. No insert path writes the column.

### Server switches

| Name | Type | Default | Read by |
|---|---|---|---|
| `listen.enabled` | bool | `false` | Clients through `app_config_for` (UI gate, with rollout and min/max version honoured). Server through `listen_enabled_for(platform, app_version)` (kill switch: priority, platform, enabled, version; no rollout). |
| `listen.creator_controls` | bool | `false` | Clients only. Shows the settings row and post item. Nothing to enforce on the server: writing your own preference or opt-out is harmless while Listen is off. |

`keys.json` doc strings:
- `listen.enabled`: "Show Listen (audio feed of posted public videos; creators can opt out) and serve listen_tracks. Off by default; the server refuses listen_tracks while off for that platform and app version."
- `listen.creator_controls`: "Show the creator's Listen settings and per-post Listen item, so creators can opt out before Listen opens. Implied by listen.enabled."

## 5. Playback architecture

### 5.1 iOS (`Social/ListenPlayer.swift`)

`@MainActor final class ListenPlayer: ObservableObject`, owned by `ListenPresence.shared`. It publishes:
- `queue: [ListenTrack]`
- `index: Int?`
- `playing`
- `current`
- `duration: Double?`
- `failedIDs: Set<UUID>`
- `error: ListenPlaybackError?`

**Engine.** One `AVQueuePlayer` with no `AVPlayerLayer`.
- It always holds the current item and the next one, so the next item buffers and transitions are near-gapless.
- Each item is `AVPlayerItem(url: SocialConfig.mediaURL(track.videoKey))`.
- When an item is `.readyToPlay`:
  - disable its video tracks
  - check audio with `try await asset.loadTracks(withMediaType: .audio)` (iOS 16 target)
  - if there are no audio tracks, mark it failed and advance
- **Previous / jump** rebuilds the queue: `removeAllItems()`, then insert the target and its successor.
- **Acceptance (manual QA):** on Wi-Fi the next track starts within about 1 s.

**Playback.**
- `automaticallyWaitsToMinimizeStalling = true`.
- Time is observed through `addPeriodicTimeObserver` at 0.25 s.
- `AVPlayerItemDidPlayToEndTime` advances, then enqueues the following item, or requests the next page.
- `status == .failed` or `AVPlayerItemFailedToPlayToEndTime` skips (section 3.1 failure rules).

**Audio session.**
- No category change. Before `play()`, call the existing `restoreInstrumentAudio()` (`.playback` + `[.mixWithOthers]`), as the AI song player does.
- With mixing, iOS does not send interruptions when another app starts playing, so Listen plays alongside it (L1).
- Nothing differs when the switch is off, because Listen code never runs.

**Interruptions.**
- `interruptionNotification`: on `.began`, pause. On `.ended` with `.shouldResume`, resume only if Listen was playing before and the scene is active.
- `routeChangeNotification` with `.oldDeviceUnavailable`: pause.
- Observers are added in `ListenPlayer.start()` and removed in `stop()`.

**Feed and engine coexistence.**
- `allowsFeedPlayback` includes `!ListenPresence.shared.isPresented`.
- "View post" pauses the player before presenting `CreatorVideoView`, whose own player takes over.
- `ListenView` observes the engine's running state (injected) and closes Listen when it becomes true. The `openSocialLink` hook closes it for links and pushes (section 3.4).
- Recording happens only on the stage, so ReplayKit can never capture Listen.

**Lifecycle.**
- `.onChange(of: scenePhase)`: `.background` pauses. `.inactive` does nothing.
- Closing Listen calls `stop()`: `removeAllItems()` and remove the observers.
- The idle timer is already disabled app-wide; no change.

**Service.**
- `Social/ListenService.swift`, `protocol ListenServicing`. The live implementation:
  - calls `rpc("listen_tracks", …)` with `p_app_version` = the bundle short version
  - reads and upserts `listen_preferences`
  - reads `videos?select=listen_excluded,is_play_along` and PATCHes `listen_excluded`
  - runs the limit-1 `follows` probe
- `LISTEN_OFF` maps to `.off`.
- **DEBUG fixture.** When `HANDSTRUDEL_LISTEN_FIXTURE` is set in the launch environment, a DEBUG fixture service is used:
  - The value is either a JSON array of tracks, or `"off"`, which makes every call throw `.off`.
  - Playback goes through a `ListenPlaybackEngine` protocol. The live implementation is the `AVQueuePlayer` engine. `FixturePlaybackEngine` advances a fake clock.

**Remote config.**
- `RemoteConfigKeys.listen = "listen.enabled"` and `RemoteConfigKeys.listenCreatorControls = "listen.creator_controls"`, with `.bool(false)` definitions.
- Accessors: `var listenEnabled: Bool`, and `var listenCreatorControls: Bool` (true when either key is on).
- DEBUG builds force both on with the launch argument `--force-listen` or the user default `forceListen`, matching `--force-ai-instruments` (RemoteConfig.swift:96-101).

### 5.2 Android (`com.handstrudel.ui.listen` / `com.handstrudel.social.listen`)

`ListenPlayer` is a plain class owned by `ListenController`, holding one `ExoPlayer`:
- `OkHttpDataSource.Factory(<the shared social OkHttpClient>)` built in `ListenPlayer`, as `FeedPlayerPool.standalone` does (`FeedPlayerPool.dataSource` is private)
- `setAudioAttributes(AudioAttributes(USAGE_MEDIA, AUDIO_CONTENT_TYPE_MUSIC), handleAudioFocus = true)` (L1)
- `setHandleAudioBecomingNoisy(true)`
- `trackSelectionParameters = …buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)`, so no hardware video decoder is used
- `REPEAT_MODE_OFF`
- the queue as `setMediaItems` / `addMediaItems` with `mediaId = videoId`; ExoPlayer pre-buffers the next item by default

**Errors and missing audio.**
- `onPlayerError` marks the item failed and calls `seekToNextMediaItem()`.
- `onTracksChanged` with no `C.TRACK_TYPE_AUDIO` group marks the item failed and skips.
- After 3 consecutive failures, pause and show the error.

**State.** `StateFlow<ListenState>` (queue, index, playing, positionMs, durationMs, failedIds, error), with a 250 ms position loop like `AISongJobScreen`. The queue and paging logic is a pure `ListenQueue` reducer, so it is JVM-testable.

**Engine coexistence.**
- The engine never requests audio focus (`NativeAudioOutput`).
- Listen closes when `engine.isRunning` becomes true (section 3.6 close rules), so `AppAudioCapture` can never capture it.

**Lifecycle.**
- A `LifecycleEventObserver` pauses on `ON_STOP`.
- `ListenController.close()` calls `release()`.

**No new manifest entries.** No service, no permission and no `media3-session` dependency.

**Service.**
- `social/listen/ListenService.kt`: the RPC with `p_app_version = BuildConfig.VERSION_NAME`, preferences, the post opt-out, and the follows probe.
- `ListenTrack` is `@Serializable` with `durationS: Double? = null` and `instrumentSpecName: String? = null`.
- `LISTEN_OFF` maps to `ListenError.Off`.
- "View post" fetches the full `Video` by id with the existing feed service before showing `CreatorVideoSheet`.

**Remote config.**
- `RemoteConfigKeys.LISTEN = "listen.enabled"` and `LISTEN_CREATOR_CONTROLS = "listen.creator_controls"`, each `Definition(Kind.Bool, JsonPrimitive(false))`.
- `RemoteValues.listenEnabled` and `listenCreatorControls` both default to `false`.

## 6. Privacy, deletion and moderation

**Visibility.** A track is visible exactly when all of these hold:
- its post is visible in the video feed to that viewer
- the creator has not opted out (`include_posts`, true when there is no row)
- the post is not excluded
- the post is not a play-along

For screened media, the Worker re-checks `hidden` on each request, so hide, ban and delete stop playback mid-stream and the client skips. Legacy keys take effect at the next list load (L2).

**Consent and opt-out** (revision 3, owner decision 2026-12-07; supersedes opt-in).
- Every creator's public posts are included by default. A creator opts out by turning off "Include my posts in Listen", or per post.
- Creators are told: the privacy policy (handstrudel.com/privacy, "Listen") says so, and each signed-in creator with at least one post sees the one-time notice (section 3.2) the first time Listen is enabled for them.
- Play-alongs are never included.
- **Account:** turning the setting off removes every post from new lists at once.
- **Per post:** the post sheet's toggle removes that post from new lists at once.
- **Already-loaded lists and queues** keep an opted-out post until that list next loads a page or is refreshed. The Worker does not check `listen_excluded` (no Worker change in 1.0.3).
- `listen_excluded` on `videos` is publicly readable. It reveals only whether a post can be in Listen.
- `listen_preferences` is owner-only. `listen_creator_included()` reveals only what Listen itself shows (whether a creator opted out, which is also visible from their posts being absent).

**Jam and mic takes.** Unless their creator opts out, a creator's jam takes, which include other players' audio, are tracks. The settings footer says so, and the creator can exclude any post. The server has no jam flag. Jam partners are not asked; they can report a post, as in the feed.

**Delete a post.** `delete-video` hides the post (it drops out of Listen at once), deletes the media, then deletes the row. No function change.

**Delete an account.** `auth.admin.deleteUser` cascades `profiles` → `videos` and `profiles` → `listen_preferences`. No function change. There is a pre-existing window: `delete-account` deletes R2 media before `deleteUser`. If `deleteUser` fails, the rows stay listed with dead media until the retry. Listen shows them as "No sound" or removes them on 404, as the video feed does. This is accepted for 1.0.3.

**Moderation, reports and blocks.** All are inherited from `feed_videos`. Report and Block are reachable from the full player (App Store guideline 1.2, Play UGC policy), hosted inside Listen, so they are visible above it.

**Data minimisation.** Listen stores no listening history and sends no analytics events in 1.0.3.

## 7. Tests

### 7.1 Shared contract fixture

The fixture is `shared/listen/contract.json` (Appendix A). It is read by:
- the iOS unit tests, through a private copy of the `json("…")` helper that `RemoteConfigTests` uses on `shared/`
- the iOS UI tests, in the **test process** via `#filePath`. They pass `sample_page` as JSON in `app.launchEnvironment["HANDSTRUDEL_LISTEN_FIXTURE"]`, or `"off"`.
- the Android unit tests, through `SharedFiles.file("shared/listen/contract.json")`

Both iOS `ListenTests` and Android `ListenContractTest` also check that every `visibility_cases[].id` appears as `-- case:<id>` in `supabase/tests/database/listen.test.sql`. That replaces the function test, since no Edge Function changes.

### 7.2 pgTAP: `supabase/tests/database/listen.test.sql`

Each case is tagged `-- case:<id>` to match the fixture.

**Schema and grants**
- `videos.listen_excluded` is NOT NULL with default `false`. Existing rows read `false`.
- `listen_preferences` has RLS on. anon can't select it. User B can't read or update A's row.
- Upsert twice as the owner with only `{include_posts}` works.
- `include_posts` defaults to `true`; a row created without a value is included. `listen_creator_included` stays security definer with an empty `search_path`.
- No row → included; explicit `include_posts=false` → excluded; a creator with no row who opts out (upsert `false`) loses every post, old and new, and turning it back on restores them; per-post exclusion keeps the creator's other posts; a play-along by a creator with no row is excluded.
- An insert with a forged `user_id` is rejected.
- A client can't write `updated_at`. An update touches `updated_at`.
- The column grant on `videos` includes `listen_excluded`.
- `listen_tracks`, `listen_enabled_for` and `listen_creator_included` are executable by anon and authenticated.
- The result shape is pinned with `pg_get_function_result`.

**Switch**
- No row → `LISTEN_OFF`.
- Disabled row or non-boolean value → `LISTEN_OFF`.
- An `all=true` row serves rows.
- A higher-priority `ios=false` row beats `all=true` for ios but not for android.
- Rollout 0% is ignored on the server.
- **Version:** a `min_app_version 1.0.4` row → `LISTEN_OFF` for `1.0.3` and served for `1.0.4`. `max_app_version` is honoured the same way.
- A `listen.creator_controls=true` row alone → `LISTEN_OFF`.

**Bad requests.** Each of these raises `LISTEN_BAD_REQUEST`:
- unknown platform
- invalid app version
- unknown mode, including `new`
- creator mode without a creator, or a creator id in another mode
- `p_after_id` without `p_after_created_at`, and vice versa
- top with `p_after_id` but no `p_after_likes`
- `p_after_likes` in a non-top mode

**Visibility.** These must match the fixture `visibility_cases`:
- `public_included`
- `creator_no_row_included` (no preferences row: included, revision 3)
- `creator_opted_out_excluded` (row with `include_posts=false`)
- `post_excluded`
- `play_along_excluded`
- `hidden_excluded`
- `owner_hidden_excluded`
- `banned_excluded`
- `blocked_by_viewer_excluded`
- `blocked_viewer_excluded`
- `reported_by_me_excluded`
- `no_username_excluded`
- `pending_upload_absent`
- `deleted_absent`: delete the video; also `listen_preferences` cascades on profile delete
- `switch_off_refused`

**Owner edits**
- The owner can update `listen_excluded` on their own post. Another user's update changes 0 rows.
- `protect_video_columns` still pins `hidden`, `like_count` and the other columns.
- Publishing through `publish_screened_video` (unchanged) gives `listen_excluded=false`.

**Modes**
- Top excludes posts older than 30 days and orders by likes, then created_at, then id.
- Latest is chronological.
- Following shows only followees, and anon gets 0 rows.
- Creator mode returns only that creator.
- Keyset paging returns no duplicates and no gaps across 3 pages in every mode, with likes held constant.
- `p_limit` is clamped to 30, and 0 becomes 1.

**Existing suites.** All existing suites must stay green and unedited. None should need edits, since nothing existing is redefined.

### 7.3 iOS

**Unit tests:** `HandStrudelTests/ListenTests.swift`.
- **Keys.** `RemoteConfigTests.testDefaultsMatchSharedKeys` covers both keys. `listenEnabled` and `listenCreatorControls` default to false. `creator_controls` is implied by `enabled`.
- **Decoding.** `ListenTrack` decodes the fixture `sample_page`, including the null `duration_s` row.
- **Cursors.** Top uses a 3-tuple and the others a 2-tuple. Duplicate ids are dropped on merge.
- **Labels.** Title fallback and row labels match `sample_row_labels`.
- **Player state machine** on `FixturePlaybackEngine`: every `player_cases` entry, including the queue-snapshot cases.
- **Errors.** The `LISTEN_OFF` PostgREST error maps to `.off`.
- **`ListenPresence`:**
  - `closeThen` returns `false` and does not run the closure when closed.
  - When open, it closes and runs the closure once, after dismissal.
  - A second `open(.creator)` while open pushes instead of re-presenting.
- **Contract.** Visibility case ids are present in `listen.test.sql`.
- **One-time notice** (revision 3). Every `notice_cases` entry; shown once per user id (a second user on the device still sees it); "Settings" opens the Listen settings screen.

**UI tests:** `HandStrudelUITests/ListenUITests.swift`. Each one is added to `.github/workflows/ios.yml` as an `-only-testing:` line after the AIInstrumentUITests line.
- `testListenHiddenByDefault`: both keys off. None of `listen-open`, `listen-options-item`, `profile-play-tracks`, `listen-settings-row` or `listen-post-item` exist.
- `testCreatorControlsWithoutListen`: `creator_controls` on, `enabled` off. `listen-settings-row` exists, and `listen-open` does not.
- `testListenPlaysAndAdvances`: switch on, open, rows listed, tap row 1, the mini player shows it, next goes to row 2, the full player opens, close.
- `testListenOffShowsUnavailable`: fixture `"off"`, so `listen-off` is shown.
- `testDeepLinkClosesListen`: open Listen, then `app.open(URL(string: "handstrudel://reply/…")!)` as HandStrudelUITests.swift:671 does. Assert that `listen-player` and `listen-mini` are gone and the linked sheet is shown.

The UI tests do not assert on thumbnails, which do not load in CI. "View post → Play along closes Listen" is covered by the `ListenPresence` unit test and manual QA (O5), because the post fetch needs network.

**Xcode project.** Register the new files in `project.pbxproj`, one contiguous block per section, with unique 24-hex IDs:
- `ListenPresence.swift`
- `ListenService.swift`
- `ListenPlayer.swift`
- `ListenViews.swift`
- `ListenPostSheet.swift`
- `ListenSettingsView.swift`
- `ListenHooks.swift`
- `ListenTests.swift`
- `ListenUITests.swift`

### 7.4 Android

Unit tests live in `app/src/test/java/com/handstrudel/`.
- `RemoteConfigKeysTest` / `RemoteKeysTest` pass with both keys added. `RemoteValues()` defaults are false.
- `listen/ListenContractTest`:
  - `ListenTrack` decodes `sample_page`, including the null duration
  - cursors and labels are correct
  - the UI strings equal the fixture `strings`
  - visibility case ids are present in `listen.test.sql`
  - the one-time notice decision matches every `notice_cases` entry and is remembered per user id (revision 3)
- `listen/ListenQueueTest`: every `player_cases` entry against the `ListenQueue` reducer.
- `listen/ListenControllerTest`:
  - the close rules: a navigator sheet, a destination change or `isRunning` closes Listen
  - a second open pushes instead of opening a second host
  - only the token's host renders
- `listen/ListenGatesTest`: the Android counterpart of `testListenHiddenByDefault` and `testCreatorControlsWithoutListen`, at gate level. Every `ListenSlots` hook (`listen-open`, `listen-options-item`, `profile-play-tracks`, `listen-settings-row`, `listen-post-item`) reads `ListenGates`, and with default `RemoteValues` every gate is false. The app has no Robolectric or Compose UI test dependency, and 1.0.3 adds none, so no test renders `FeedTab` or the gear menu. A rendered check is listed for 1.0.4 (Appendix B).

Build with the command in the task brief: `:app:assembleDebug :app:testDebugUnitTest`.

## 8. Workstreams and file ownership

Branches (never push to protected branches):
- **Backend and iOS:** `release/1.0.3-listen`, cut from `origin/release/1.0.3`. Database Tests run on pushes to `release/**` that touch `supabase/migrations/**` or `supabase/tests/database/**`. iOS CI runs on `release/**`.
- **Android:** `android/listen-1.0.3`, cut from `origin/android/1.0.3`, with `release/1.0.3-listen` merged in once B is green.
- **Merge order for the orchestrator:**
  - When `release/1.0.3` (with Listen) is next merged into `android/1.0.3`, `android/listen-1.0.3` must be merged first or in the same push. Otherwise `RemoteConfigKeysTest` fails on `android/1.0.3`, because `keys.json` would have keys that the Kotlin table lacks.
  - Database Tests do not run on `android/**`.

### Backend (B). Owns `supabase/**` and `shared/**`
- **B1.** `supabase/migrations/20261207000100_listen.sql` (section 4).
- **B2.** `shared/remote-config/keys.json` (both keys) and `shared/listen/contract.json` (Appendix A).
- **B3.** `supabase/tests/database/listen.test.sql`.

No Edge Function changes. `functions-tests.yml` is untouched.

### iOS (I). Owns `ios/**`, on the same branch as B, after B2 lands

**New files** (all logic lives here):
- `Social/ListenPresence.swift`
- `Social/ListenService.swift`
- `Social/ListenPlayer.swift`
- `Social/ListenViews.swift`
- `Social/ListenPostSheet.swift`
- `Social/ListenSettingsView.swift`
- `Social/ListenHooks.swift`: `ListenHooks.headerButton`, `.optionsMenuItem`, `.postMenuItem(video:)`, `.settingsRow`, `.playTracksButton(user:)`, and the `.listenHost` modifier
- tests

**One-line hooks.** Each hook is a single call into `ListenHooks`, so a merge conflict is one line. Anchors are given on release/1.0.3 and on ipad/native-social:

| File | Hook | release/1.0.3 | ipad/native-social |
|---|---|---|---|
| `Models/RemoteConfig.swift` | two keys, definitions, accessors (block) | key table | same |
| `App/ContentView.swift` | `closeThen` line at top of `openSocialLink` | :801 | carry over |
| `App/ContentView.swift` | `ListenPresence.shared.close()` in `.onChange(of: engine.isRunning)` when running | :406 | carry over |
| `Social/FeedView.swift` | `allowsFeedPlayback` term | :83 | :101 |
| `Social/FeedView.swift` | header button in `feedActions` | ~:485-515 | ~:921 |
| `Social/FeedView.swift` | options-menu item | near `feed-options` :482 | same menu |
| `Social/FeedView.swift` | `.listenHost` + `onListenClose` like sync | FeedView body | same |
| `Social/FeedView.swift` | owner item in `FeedActionRail` | near "Delete post" :2348 | moves to `FeedCell.swift` (docs/ipad-native.md §4.2) |
| `Social/ProfileView.swift` | gear menu row, "Play tracks", own-post menu item (:631), `.listenHost` | | ProfileView rewrite |
| `HandStrudel.xcodeproj/project.pbxproj` | contiguous blocks | | |
| `.github/workflows/ios.yml` | 5 `-only-testing` lines | | |

The ipad-social team takes these lines in their next merge. When `FeedActionRail` moves to `FeedCell.swift`, the owner-item line moves with it.

**Do not edit** `Info.plist`, `HandStrudelApp.swift`, the audio session code, `PostComposerView.swift`, `VideoUploader.swift` or `VideoPostFields`.

### Android (A). Owns `android/**`, on `android/listen-1.0.3`

**New files:**
- `ui/slots/ListenSlots.kt` (`Host`, `SettingsRow`, `PlayTracksButton`, `HeaderIcon`, `OptionsItem`, `PostMenuItem`)
- `ui/listen/ListenScreen.kt`, `ListenPlayerSheet.kt`, `MiniPlayer.kt`, `ListenSettingsScreen.kt`, `ListenPostSheet.kt`
- `social/listen/ListenService.kt`, `ListenModels.kt`, `ListenQueue.kt`, `ListenPlayer.kt`, `ListenController.kt`
- tests: `ListenContractTest`, `ListenQueueTest`, `ListenControllerTest`

**Small hooks:**
- `remote/RemoteConfigKeys.kt` and `remote/RemoteKeys.kt`
- `ui/social/feed/FeedTab.kt`: header icon, options item, `allowsFeedPlayback`, slot host, like sync on close
- `ui/social/feed/FeedActionRail.kt`: owner "Listen" item; the own-profile post menu equivalent
- `ui/social/account/AccountSettings.kt`: `AccountSheet.LISTEN` and the row
- `ui/social/account/AccountTab.kt`: one `AccountSheet.LISTEN -> ListenSlots.SettingsSheet(...)` branch in the exhaustive `when (sheet)` (:178-190)
- `ui/social/feed/PublicCreatorScreen.kt` / `account/CreatorProfileHeader.kt`: "Play tracks" and the slot host

**Do not edit:**
- `ui/HandStrudelApp.kt`, `ui/nav/DestinationTabs.kt`, `AndroidManifest.xml` or `build.gradle.kts`
- `capture/**` or `PostComposerSheet.kt`

No new dependencies.

### Order
1. B1–B3, then Database Tests green on `release/1.0.3-listen`.
2. I in parallel once B2 is pushed. Then iOS CI green. Known flake: re-run `SocialTests.testAccessibleWheelReusesFocusAndReleasesAnActivatedNote` once.
3. A merges `release/1.0.3-listen` into `android/listen-1.0.3`, adding both Kotlin keys in the same push. Then the Android build and unit tests go green locally and in CI. A Maven Central 429 is infrastructure: re-run.

## 9. Owner steps
- **O1. Confirm or overturn the product decisions:**
  - L4: **decided 2026-12-07: opt-out** ("include everyone by default, allow people to opt-out"), with the privacy policy update and the one-time in-app notice.
  - Jam and mic takes included unless a creator opts out.
  - L5 play-alongs excluded.
  - L6 plays not counted as views.
  - L7 30-day Top.
  - L1 foreground-only, including the iOS-mixes / Android-pauses-others difference.
- **O2. Deploy.**
  - After the orchestrator merges, apply the migration to staging, then production. No Edge Function deploy is needed.
  - Before `supabase db push` to production, check whether the Android `20261201*` migrations are already applied there. If not, they now sort before already-applied 202612* files and need `--include-all`. This is a pre-existing ordering issue; Listen adds one migration after it.
- **O3. Review and testing.**
  - Do **not** add any production `listen.*` row before launch. `app_config` cannot target users, so a `listen.enabled` row with `min_app_version 1.0.3` would turn Listen on for every 1.0.3 user, App Review included.
  - Test internally on staging, or with a DEBUG build using `--force-listen`.
  - In the 1.0.3 App Review notes and Play review notes, next to AI songs, describe Listen and the creator controls as dormant features switched on later by server configuration. Attach a short screen recording made on staging or DEBUG, since reviewers cannot switch it on.
- **O4. Launch** (recommended two phases).
  - **Phase A (creators, optional).** Add `listen.creator_controls = true` (platform `all`, `min_app_version 1.0.3`) so creators who want out can opt out before anyone listens. Announce it, for example a changelog line or a social post. There is no new inbox notice kind in 1.0.3. With opt-out (revision 3) Listen is not empty at launch, so this phase can be short.
    - Publish the updated privacy policy (Listen section) before Phase B.
  - **Phase B (listeners).** Add `listen.enabled = true`.
    - **Recommended:** scope it `min_app_version 1.0.4` and ship with the 1.0.4 background-playback build (Appendix B). A foreground-only audio feed with the screen kept on is weak value.
    - The owner may instead launch on 1.0.3 as-is.
  - **Kill.** Set the row to `false` or disable it. The server refuses within one request, and clients hide the entry within 15 min.
  - **Rollout.** `rollout_percent` gates only the UI; the server ignores it.
- **O5. Manual QA before Phase B:**
  - a deep link and a push tap while Listen is open
  - View post → Play along closes Listen and opens the stage
  - next track starts within about 1 s on Wi-Fi
  - the Feed header at 320 pt with AX sizes
  - Android tablet width
  - Report and Block visible above Listen on both platforms
- **O6. Store declarations.** Play Console and App Store Connect declarations do not change in 1.0.3 (no new permission, background mode or FGS). The review-notes text is O3.

## 10. Risks

| Risk | Mitigation |
|---|---|
| Creators surprised to find their audio in a new surface | Opt-out (L4, owner decision 2026-12-07). Only posts already public in the feed are listed. The privacy policy discloses it, and each creator with a post sees the one-time notice when Listen is enabled for them, with a direct "Settings" button. Both opt-outs take effect at the next list load. Phase A (creator controls) can come before Phase B. |
| Empty Listen at launch | Mostly moot with opt-out: every public post is a track by default. Top falls back to "See Latest". |
| Jam takes carry other players' audio | Disclosed in the settings footer. The per-post opt-out applies. A server jam flag comes later. |
| Listen hides app routing (deep links, push, Siri, jam) | `ListenPresence.closeThen` in `openSocialLink`, plus self-close on `engine.isRunning` (iOS). Android close rules on navigator sheet, destination and `isRunning`. UI test `testDeepLinkClosesListen` and `ListenControllerTest`. |
| Report / Block / View post invisible under Listen | All are hosted inside Listen on both platforms. Manual QA (O5). |
| Two Listen players at once | One `ListenPresence` / `ListenController` per process. A second open pushes. Unit-tested. |
| `keys.json` lockstep breaks Android unit tests | Android adds both keys in the push that merges the backend branch. Merge order in section 8. |
| iPad merge conflicts (ipad/native-social rewrites FeedView +749, ProfileView +216; ipad/native changes the pbxproj by +260) | All logic is in `Listen*.swift`. Each hook is one line with anchors on both branches. Contiguous pbxproj blocks. The ipad team is told which lines to carry. `ContentView` gets two one-line hooks (`openSocialLink` and `engine.isRunning`). |
| Stale remote-config cache shows the entry after the kill switch | The server raises `LISTEN_OFF`, and the UI shows the unavailable state. |
| Gaps between short tracks | `AVQueuePlayer` keeps the next item buffered. ExoPlayer pre-buffers by default. Manual QA target about 1 s. |
| Bandwidth: a full MP4 per track (plus one buffered ahead) | Clips are 60 s or less. AAC renditions come later. |
| No HTTP caching (`no-store`) | Replays download again. Acceptable for 1.0.3. |
| Silent or legacy posts in lists | The client skips them and marks them "No sound". |
| Opt-out not instant for already-loaded queues | Lists drop the post at their next page or refresh (section 6). The Worker is not changed in 1.0.3. |
| iOS Listen plays over other apps' audio | Accepted (L1). Non-mixing session in 1.0.4. |
| Listen audio captured by a recording | Listen closes on `engine.isRunning` on both platforms. Recording happens only on the stage. |
| Hidden feature at review (guideline 2.3.1) | Disclosed in the review notes with a recording (O3). |
| Top / feed scan cost at scale | Branching query with plain ordering. `EXPLAIN` recorded on staging. An index later. |
| Account deletion window with dead media | Pre-existing. Rows show "No sound" or are removed on 404. |

## Appendix A: `shared/listen/contract.json`

```json
{
  "version": 2,
  "switches": {
    "enabled": { "key": "listen.enabled", "type": "bool", "default": false, "server_enforced": true },
    "creator_controls": { "key": "listen.creator_controls", "type": "bool", "default": false, "server_enforced": false, "implied_by": "listen.enabled" }
  },
  "rpc": {
    "name": "listen_tracks",
    "params": ["p_platform", "p_app_version", "p_mode", "p_creator", "p_after_likes", "p_after_created_at", "p_after_id", "p_limit"],
    "platforms": ["ios", "android"],
    "modes": ["top", "latest", "following", "creator"],
    "limit": { "default": 20, "min": 1, "max": 30 },
    "top_window_days": 30,
    "columns": ["id", "user_id", "username", "display_name", "avatar_key", "video_key", "thumb_key", "caption", "instrument", "instrument_spec_name", "duration_s", "like_count", "liked_by_me", "created_at"],
    "nullable_columns": ["display_name", "avatar_key", "thumb_key", "caption", "instrument", "instrument_spec_name", "duration_s"],
    "cursor": {
      "top": ["like_count", "created_at", "id"],
      "latest": ["created_at", "id"],
      "following": ["created_at", "id"],
      "creator": ["created_at", "id"]
    },
    "errors": { "off": "LISTEN_OFF", "bad_request": "LISTEN_BAD_REQUEST" }
  },
  "consent": {
    "account_table": "listen_preferences",
    "account_column": "include_posts",
    "account_default": true,
    "post_column": "listen_excluded",
    "post_default": false,
    "account_no_row": true,
    "track_when": "coalesce(include_posts, true) and not listen_excluded and not is_play_along"
  },
  "notice": {
    "show_when": "listen.enabled and signed_in and has_posts and not shown_for_user and not capturing",
    "remember": "per signed-in user id, on the device (UserDefaults / SharedPreferences); set when the notice is shown",
    "moment": "a calm moment such as the feed or home appearing; never over capture or recording; never blocks launch",
    "strings": ["notice_title", "notice_body", "notice_settings", "notice_ok"],
    "settings_opens": "the Listen settings screen"
  },
  "notice_cases": [
    { "id": "shows_once", "enabled": true, "signed_in": true, "has_posts": true, "shown_for_user": false, "capturing": false, "expect_show": true },
    { "id": "already_shown", "enabled": true, "signed_in": true, "has_posts": true, "shown_for_user": true, "capturing": false, "expect_show": false },
    { "id": "switch_off", "enabled": false, "signed_in": true, "has_posts": true, "shown_for_user": false, "capturing": false, "expect_show": false },
    { "id": "signed_out", "enabled": true, "signed_in": false, "has_posts": false, "shown_for_user": false, "capturing": false, "expect_show": false },
    { "id": "no_posts", "enabled": true, "signed_in": true, "has_posts": false, "shown_for_user": false, "capturing": false, "expect_show": false },
    { "id": "capturing_waits", "enabled": true, "signed_in": true, "has_posts": true, "shown_for_user": false, "capturing": true, "expect_show": false }
  ],
  "visibility_cases": [
    { "id": "public_included", "expect_listed": true },
    { "id": "creator_no_row_included", "expect_listed": true },
    { "id": "creator_opted_out_excluded", "expect_listed": false },
    { "id": "post_excluded", "expect_listed": false },
    { "id": "play_along_excluded", "expect_listed": false },
    { "id": "hidden_excluded", "expect_listed": false },
    { "id": "owner_hidden_excluded", "expect_listed": false },
    { "id": "banned_excluded", "expect_listed": false },
    { "id": "blocked_by_viewer_excluded", "expect_listed": false },
    { "id": "blocked_viewer_excluded", "expect_listed": false },
    { "id": "reported_by_me_excluded", "expect_listed": false },
    { "id": "no_username_excluded", "expect_listed": false },
    { "id": "pending_upload_absent", "expect_listed": false },
    { "id": "deleted_absent", "expect_listed": false },
    { "id": "switch_off_refused", "expect_error": "LISTEN_OFF" }
  ],
  "player": {
    "previous_restart_threshold_s": 3,
    "max_consecutive_failures": 3,
    "load_more_within_rows": 3,
    "scrubber_step_s": 5,
    "buffered_ahead_items": 1
  },
  "player_cases": [
    { "id": "previous_restarts_after_threshold", "queue": 3, "index": 1, "position_s": 4.0, "action": "previous", "expect_index": 1, "expect_position_s": 0 },
    { "id": "previous_goes_back_before_threshold", "queue": 3, "index": 1, "position_s": 2.0, "action": "previous", "expect_index": 0, "expect_position_s": 0 },
    { "id": "previous_at_start_restarts", "queue": 3, "index": 0, "position_s": 1.0, "action": "previous", "expect_index": 0, "expect_position_s": 0 },
    { "id": "end_advances", "queue": 3, "index": 0, "action": "ended", "expect_index": 1, "expect_playing": true },
    { "id": "end_of_queue_requests_page", "queue": 3, "index": 2, "has_more": true, "action": "ended", "expect_load_more": true },
    { "id": "end_of_last_page_stops", "queue": 3, "index": 2, "has_more": false, "action": "ended", "expect_index": 2, "expect_playing": false },
    { "id": "no_audio_skips", "queue": 3, "index": 0, "action": "no_audio", "expect_index": 1, "expect_failed": [0] },
    { "id": "three_failures_stop", "queue": 4, "index": 0, "action": "fail_x3", "expect_playing": false, "expect_error": "play_failed" },
    { "id": "background_pauses_no_resume", "queue": 2, "index": 0, "playing": true, "action": "background_then_foreground", "expect_playing": false },
    { "id": "inactive_keeps_playing", "queue": 2, "index": 0, "playing": true, "action": "inactive_then_active", "expect_playing": true },
    { "id": "interruption_resumes_if_was_playing", "queue": 2, "index": 0, "playing": true, "action": "interruption_should_resume", "expect_playing": true },
    { "id": "interruption_no_resume_if_paused", "queue": 2, "index": 0, "playing": false, "action": "interruption_should_resume", "expect_playing": false },
    { "id": "gone_removes_row", "queue": 3, "index": 1, "action": "http_404", "expect_queue": 2, "expect_index": 1 },
    { "id": "switch_mode_keeps_queue", "queue": 3, "index": 1, "playing": true, "action": "switch_mode", "expect_queue": 3, "expect_index": 1, "expect_playing": true },
    { "id": "refresh_keeps_current", "queue": 3, "index": 1, "playing": true, "action": "refresh_source_list", "expect_index": 1, "expect_playing": true },
    { "id": "tap_in_other_list_replaces_queue", "queue": 3, "index": 1, "action": "tap_row_0_of_other_list_of_2", "expect_queue": 2, "expect_index": 0, "expect_playing": true },
    { "id": "creator_blocked_leaves_queue", "queue": 3, "index": 0, "action": "block_creator_of_index_0", "expect_queue_excludes_creator": true, "expect_index": 0 }
  ],
  "sample_page": [
    { "id": "00000000-0000-4000-8000-000000000001", "user_id": "00000000-0000-4000-8000-0000000000a1", "username": "lina", "display_name": "Lina", "avatar_key": null, "video_key": "videos/00000000-0000-4000-8000-0000000000a1/screened/00000000-0000-4000-8000-000000000001.mp4", "thumb_key": "thumbs/00000000-0000-4000-8000-0000000000a1/screened/00000000-0000-4000-8000-000000000001.jpg", "caption": "night wheel", "instrument": "Glass Pad", "instrument_spec_name": null, "duration_s": 42.5, "like_count": 12, "liked_by_me": false, "created_at": "2026-12-01T10:00:00+00:00" },
    { "id": "00000000-0000-4000-8000-000000000002", "user_id": "00000000-0000-4000-8000-0000000000a2", "username": "omar", "display_name": null, "avatar_key": "avatars/00000000-0000-4000-8000-0000000000a2/a.jpg", "video_key": "videos/00000000-0000-4000-8000-0000000000a2/screened/00000000-0000-4000-8000-000000000002.mp4", "thumb_key": "thumbs/00000000-0000-4000-8000-0000000000a2/screened/00000000-0000-4000-8000-000000000002.jpg", "caption": "", "instrument": null, "instrument_spec_name": null, "duration_s": 15, "like_count": 3, "liked_by_me": true, "created_at": "2026-11-30T09:30:00+00:00" },
    { "id": "00000000-0000-4000-8000-000000000003", "user_id": "00000000-0000-4000-8000-0000000000a1", "username": "lina", "display_name": "Lina", "avatar_key": null, "video_key": "videos/00000000-0000-4000-8000-0000000000a1/legacy.mp4", "thumb_key": null, "caption": "", "instrument": "Pad", "instrument_spec_name": "Night Glass", "duration_s": null, "like_count": 0, "liked_by_me": false, "created_at": "2026-11-29T08:00:00+00:00" }
  ],
  "sample_next_cursor": {
    "top": { "p_after_likes": 0, "p_after_created_at": "2026-11-29T08:00:00+00:00", "p_after_id": "00000000-0000-4000-8000-000000000003" },
    "latest": { "p_after_created_at": "2026-11-29T08:00:00+00:00", "p_after_id": "00000000-0000-4000-8000-000000000003" }
  },
  "sample_row_labels": [
    "night wheel, by @lina, 0:43",
    "Performance, by @omar, 0:15",
    "Night Glass, by @lina"
  ],
  "ui_fixture": {
    "launch_env": "HANDSTRUDEL_LISTEN_FIXTURE",
    "tracks": "sample_page",
    "off_value": "off",
    "fake_duration_s": 3,
    "note": "The UI test process reads this file via #filePath and passes the sample_page JSON (or \"off\") in the launch environment; the app never reads repo files."
  },
  "accessibility_ids": ["listen-open", "listen-options-item", "listen-close", "listen-mode-top", "listen-mode-latest", "listen-mode-following", "listen-row-<videoId>", "listen-mini", "listen-mini-play", "listen-mini-next", "listen-player", "listen-player-play", "listen-player-next", "listen-player-previous", "listen-player-scrubber", "listen-player-like", "listen-player-view-post", "listen-creator-follow", "listen-empty", "listen-error", "listen-off", "listen-post-item", "listen-post-toggle", "listen-settings-row", "listen-settings-toggle", "profile-play-tracks"],
  "strings": {
    "open_button_label": "Listen", "title": "Listen", "close": "Close",
    "mode_top": "Top", "mode_latest": "Latest", "mode_following": "Following",
    "fallback_title": "Performance", "no_sound": "No sound",
    "empty_title": "Nothing to listen to yet", "empty_body": "Posts show up here as people share them.",
    "empty_top_title": "Nothing in Top this month", "see_latest": "See Latest",
    "following_none_body": "Follow creators to hear their new posts here.",
    "empty_following_title": "No tracks from people you follow yet", "browse_top": "Browse Top",
    "signed_out_following": "Sign in to hear people you follow.", "sign_in": "Sign in",
    "error_title": "Couldn't load tracks", "error_body": "Check your connection and try again.", "try_again": "Try again",
    "play_failed": "Couldn't play these tracks.", "off_title": "Listen isn't available right now.",
    "creator_empty": "No tracks yet", "creator_empty_own": "Your posts aren't in Listen", "open_settings": "Listen settings",
    "follow": "Follow", "following_button": "Following",
    "play": "Play", "pause": "Pause", "next": "Next track", "previous": "Previous track", "open_player_hint": "Opens the player",
    "view_post": "View post", "like": "Like", "unlike": "Unlike", "play_tracks": "Play tracks",
    "post_menu_item": "Listen", "post_toggle": "Include this post in Listen",
    "post_play_along": "Play-alongs aren't included in Listen.", "post_account_off": "Your posts aren't in Listen. Turn it on in Settings → Listen.",
    "settings_row": "Listen", "settings_title": "Listen", "settings_toggle": "Include my posts in Listen",
    "settings_footer": "Your public posts' audio is in Listen unless you turn this off. Play-alongs are never included. To leave one post out, use Listen in that post's menu. Posts recorded in a jam include the other players' sound.",
    "save_failed": "Couldn't save. Try again.",
    "notice_title": "Your posts are in Listen",
    "notice_body": "Listen plays the audio from public posts. You can turn this off for all your posts in Settings → Listen, or for one post from its menu.",
    "notice_settings": "Settings", "notice_ok": "OK"
  }
}
```

**Duration formatting.** `m:ss`, rounded half up, so 42.5 s shows as 0:43. When `duration_s` is null, the label has no time. `sample_row_labels` pins both cases.

## Appendix B: background playback and launch (1.0.4, not in 1.0.3)

**iOS**
- Add `UIBackgroundModes = audio`.
- Before shipping, make the stage and Strudel engine explicitly stop or pause on `.background`, so behaviour with Listen off is unchanged. Test the WKWebView.
- While Listen plays, use a session without `.mixWithOthers` (`setCategory(.playback, options: [])`). Restore `restoreInstrumentAudio()` on pause or close. This also makes iOS match Android's pause-other-apps behaviour.
- Add `MPNowPlayingInfoCenter` metadata, updated on play, pause, seek and item change, with rate 0 when paused.
- Add an `MPRemoteCommandCenter` for play, pause, toggle, next, previous and changePlaybackPosition. Use `MPNowPlayingSession` on iOS 16+.
- App Review notes describe Listen and its switch, with a recording or a review-account path.

**Android**
- Add `media3-session` and a `ListenPlaybackService : MediaSessionService` with:
  - `foregroundServiceType="mediaPlayback"`
  - `FOREGROUND_SERVICE_MEDIA_PLAYBACK`
  - an exported intent filter
  - `onTaskRemoved` → `pauseAllPlayersAndStopSelf()`
- The UI connects via `MediaController`. Leave playback resumption off.
- Complete the Play Console FGS declaration with a demo video.
- This also lifts Listen into a persistent app-wide mini player, which needs the root slot hosts (`ListenSlots.RootHost()`) that 1.0.3 avoids.

**Shared**
- Funnel events `listen_opened`, `listen_track_played` and `listen_track_completed`, in a funnel migration that updates iOS `DiagnosticsFunnelTests` (split event and detail helpers) and Android `FunnelTest` + `FunnelAllowListTest` (event file path, count) together.
- Optionally a server jam flag, an AAC rendition, creator-diversity ranking in Top, and a Top index.
- Android: a Robolectric or Compose UI test that renders the feed header and the gear menu with default `RemoteValues` and asserts the five Listen tags are absent, matching iOS `testListenHiddenByDefault`. 1.0.3 covers this at gate level only (`ListenGatesTest`, section 7.4).
- Optionally align the signed-out Listen settings row (section 3.2: iOS shows it and asks to sign in, Android hides it).

## Appendix C: critique suggestions not taken

Every other issue in the three critiques was valid and is fixed in the text above. These were not taken as written:

1. **Dropping `.mixWithOthers` while Listen plays in 1.0.3 (C2 ios-mixes-android-ducks).**
   - **Not taken.** It changes the shared `AVAudioSession` category at run time while the instrument's WKWebView and `AVAudioEngine`s are alive. That is risky for D3, and it cannot be compiled or exercised on the build machine.
   - **Kept for 1.0.4** (Appendix B), where the session work happens anyway. The difference is stated in L1 instead.
2. **Setting Android `handleAudioFocus = false` for parity (C1 MIX-INTERRUPTIONS option).**
   - **Not taken.** Without focus handling, Listen would keep playing through calls and other apps on Android. The platform norm is kept, and the difference is documented (L1).
3. **A production tester allowlist (`listen_testers`) with a client RPC (C1 TESTER-GATING, C3 option).**
   - **Not taken for 1.0.3.** It adds a table, an RPC and a second client gate.
   - Internal testing uses staging or DEBUG `--force-listen`. Review gets a screen recording, which the AI-songs plan also allows. O3 forbids production rows before launch.
4. **`listen_tracks` returning `setof public.feed_videos` (C3 issue 6, option b).**
   - **Not taken.** It ties the function to the view's row type, which every later `create or replace view feed_videos` would have to respect.
   - Option (a) is used: an explicit column list, plus a fetch by id for "View post".
5. **C1 CONSENT-DEFAULT option (a) as written (backfill `false`, composer sends an explicit value) and option (b) / C2 backfill-consent (opt-out plus a notice).**
   - Revision 2 superseded both with a read-time opt-in.
   - **Revision 3 (owner decision 2026-12-07) takes opt-out plus a notice**, decided at read time (no backfill, no composer change): no row means included, and a one-time in-app notice plus the privacy policy tell creators.
6. **Composer rules for silent recordings, play-alongs and an unknown `hasAudio` (C1 SILENT-DETECTION, C2 play-along-composer-rule, C3 issue 10).** Moot: the composer toggle is cut (C2 scope-not-tight).
7. **Loading the post flag on menu open or with each page (C2 owner-menu-fetch-pattern, C3 issue 11).** Superseded: the menu item opens `ListenPostSheet`, which loads its own state. The fetch wording is corrected.
8. **Splitting the funnel test helpers (C3 issue 1) and adding `listen_track_completed` (C2 analytics-too-thin).** Moot for 1.0.3, because B5 is dropped (L9). Both are recorded for 1.0.4 in Appendix B.
9. **Adding `listen_test.ts` to `functions-tests.yml` (C3 issue 9).** Moot: no Edge Function changes, so there is no function test. The contract-to-pgTAP id check moved into the iOS and Android unit tests.
10. **A Follow button in the full player (C2 no-follow-in-listen, part).** Not taken, to keep the player small. Follow is in the creator-mode header, one tap away through @username.
11. **Creator-diversity reordering of Top (C2 top-empty-and-diversity, part).**
    - **Not taken.** Client-side reordering per page conflicts with keyset cursors and the queue snapshot, and needs a ranking port on Android.
    - The Top empty state and the "Latest" rename are taken.
12. **A first-run tooltip or badge on the headphones icon (C2 entry-point-discoverability, part).** Not taken: it adds local state and UI. The labelled Feed options menu item is taken.
13. **A dim mode, or re-enabling the idle timer while Listen is open (C2 foreground-only-value, part).**
    - **Not taken.** If the screen sleeps, the app goes to the background and Listen pauses anyway.
    - The launch-timing recommendation (Phase B with 1.0.4) is taken.
14. **A limit-1 probe to hide "Play tracks" on others' profiles (C2 own-profile-empty-and-feedback, part).** Not taken: it would add a request on every profile view. The own-profile empty state with a settings button is taken.
15. **Rendering Listen as an in-composition overlay instead of a Dialog on Android (C1 ANDROID-DIALOG-ZORDER, first option).** Not taken. The alternative the critique also offered is used: close rules plus in-dialog hosting, on the existing `SocialScreen` wrapper.
16. **Hiding the user's videos before media deletion in `delete-account` (C1 ACCOUNT-DELETE-WINDOW, optional part).** Not taken: no function changes in 1.0.3. The window is documented (section 6).
17. **A Slide Over / compact-width test on release/1.0.3 (C2 ipad-merge-surface, part).** Not applicable: release/1.0.3 has `UIRequiresFullScreen`. It is handed to the ipad team (section 3.5).
18. **An automated "View post → Play along" UI test (C2 view-post-escape-hatches, part).** Replaced by a `ListenPresence` unit test plus manual QA (O5). The post fetch needs network, which the Listen UI fixture does not provide.
