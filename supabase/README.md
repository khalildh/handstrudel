# HandStrudel backend (Supabase + Cloudflare R2)

Accounts, profiles, posts, likes, follows, reports and blocks live in Supabase
Postgres (`migrations/`). New videos and thumbnails live in private Cloudflare
R2 and are served by `clips.handstrudel.com` only while the post is public.
Legacy clips and profile photos keep using `media.handstrudel.com`.

## Layout
- `migrations/20261113000000_accounts_feed.sql`: tables, triggers (like counts, auto-hide after 3 reports), RLS, and the `feed_videos` view.
- `migrations/20261114000000_video_sound_setups.sql`: optional public sound setup metadata on posts; existing posts have no setup.
- `migrations/20261114010000_video_comments.sql`: text comments, one-level replies, per-post controls, filtering, rate limits, and private reports.
- `migrations/20261114020000_creator_tools.sql`: private comment/reply activity inbox, public profiles, Following, and creator-approved backing audio.
- `migrations/20261114020100_keep_remix_reuse_restricted.sql`: prevents remixes from being opted in as new backing tracks, even after their source is deleted.
- `migrations/20261114030000_bookmarks_and_weekly_challenges.sql`: private saved performances and a manually curated play-along challenge.
- `migrations/20261114030100_use_server_challenge_submission_time.sql`: uses server publication time for challenge eligibility.
- `migrations/20261114030200_match_challenges_to_their_source.sql`: checks that a challenge's own source is publicly visible and opted in.
- `migrations/20261114040000_comment_likes.sql`: one reaction per account per comment or reply, with public counts and private reaction rows.
- `migrations/20261114050000_like_notifications.sql`: groups new likes by video, comment, or reply in the private in-app inbox. No historical backfill or push alerts. Older clients keep the comment/reply inbox.
- `migrations/20261114060000_profile_avatars.sql`: exposes avatar keys on public creator profiles and restricts writes to the server.
- `migrations/20261120000000_video_note_tracks.sql`: "Learn to play" note tracks (`videos.note_track`, at most 600 notes / 32 KB), written only by screened publication and only with a shared sound setup; feeds expose `has_note_track`.
- `migrations/20261120010000_locked_sound_events.sql`: adds opt-in daily counters for Pro sounds opened from the feed (`locked_sound_tapped`) and unlocked from that screen (`locked_sound_unlocked`).
- `migrations/20261121000000_push_notifications.sql`: push notifications. `device_tokens` (each account manages only its own), `notification_preferences` (per type, all on by default), and the `notifications` queue/log, filled by triggers on new posts, play-alongs, comments, likes (batched to one push per post per hour), and weekly challenges when their window opens. A pg_cron job wakes `send-push` every minute when something is due. Take replies call `push_internal.notify_take_reply(reply_video, replied_to_video)` from their own trigger.
- `migrations/20261201000000_android_push_tokens.sql`: Android push. `device_tokens.platform` (`ios` or `android`), `register_device_token(p_token, p_environment, p_platform default 'ios')` (FCM tokens keep their case and are always stored as `production`), and `claim_push_notifications` returns the recipient's FCM tokens in a new last column, `android_tokens`, next to the APNs `tokens`.
- `migrations/20261201010000_app_diagnostics_android.sql`: `app_diagnostics.platform` also accepts `android`.
- `functions/send-push`: drains the queue through APNs for iOS (token-based .p8 auth, ES256 JWT, HTTP/2) and FCM HTTP v1 for Android (service-account OAuth token, data messages), skips blocked pairs, turned-off types and your own actions, and deletes tokens APNs reports as gone (410 or `BadDeviceToken`) or FCM reports as unregistered, malformed or from another project. Each transport is optional; see [Push notifications setup](#push-notifications-setup-one-time).
- `migrations/20261121040000_daily_sound_streaks.sql`: the daily sound, its takes, posting streaks with a weekly freeze, streak badges and the 7-day hand theme loan. See [Daily sound](#daily-sound).
- `migrations/20261121030000_invite_rewards.sql`: personal invite codes, one redemption per new account, the reward queue (`invite_reward_grants`) filled by a trigger on an invited account's first screened post, and private abuse signals in the `invite_internal` schema. See [Invite rewards](#invite-rewards).
- `functions/grant-invite-rewards`: grants queued rewards through RevenueCat. `publish-upload` also tries right after publishing.
- `migrations/20261123010000_ai_instruments.sql`: "Make your own instrument": the private generation log, with daily quotas read live from remote config (`ai_instruments.daily_limit_*`). Saved instruments live in `my_instruments` (post_instruments migration). See [docs/ai-instruments.md](../docs/ai-instruments.md).
- `functions/generate-instrument`: signed-in prompt → instrument file through Claude (`ANTHROPIC_API_KEY`), with validation, one repair retry, fallback to the nearest built-in, moderation and quotas. Its logic lives in `functions/_shared/instrument-ai/` and is tested offline with `npm run test:instrument-ai`.
- `tests/database/feed.test.sql`: pgTAP tests for RLS and triggers. Run them with `supabase test db`.
- `tests/database/comments.test.sql`: pgTAP tests for comment permissions, thread visibility, and moderation.
- `functions/sign-upload` and `functions/publish-upload`: reserve a private R2 upload and publish only after Sightengine clears the video and thumbnail. Set up the private bucket, secrets, and cutover using the [video upload release checklist](../docs/video-upload-release.md).
- `functions/delete-video`: deletes one of the caller's own videos and its R2 files.
- `functions/delete-account`: deletes the caller's R2 files and auth user, and the user's rows cascade. Required by App Store Guideline 5.1.1(v).
- `migrations/20261206000000_ai_songs.sql`: AI songs (Suno), switched off. Settings row, consent events, jobs, results, reports, the per-account month and the global day cap, the worker functions, the two push kinds and the `advance-ai-song-jobs` cron job. See [AI songs](#ai-songs).
- `functions/ai-songs` and `functions/ai-songs-worker`: the apps' AI song actions, and the scheduler's worker. Shared code in `functions/_shared/ai-songs/`.
- `tests/database/ai_songs.test.sql` and `tests/concurrency/ai_song_reserve.sh`: pgTAP tests for the AI songs schema, and simultaneous requests against a real database.
- `migrations/20261207000000_ai_songs_suno_live.sql` (with `tests/database/ai_songs_suno.test.sql`): the live Suno adapter's settings, embed results, unpublish queue and the owner's Suno sign-in row. See [AI songs](#ai-songs).
- `functions/profile-avatar`: authenticates photo changes, validates and re-encodes square JPEGs, and replaces or removes the user's public R2 avatar. Deploy the migration and this function before shipping the upload UI. Previously shared avatar URLs may remain in CDN caches until they expire.

## Local development
```bash
supabase start          # Docker; prints the local API URL + anon key
supabase test db        # run the RLS tests
cp functions/.env.example functions/.env   # fill in R2 credentials
supabase functions serve
```
To use the local stack, set `SUPABASE_URL`, `SUPABASE_ANON_KEY`, `MEDIA_BASE_URL` and `CLIP_MEDIA_BASE_URL` in the Xcode scheme's environment. DEBUG builds read them in `Social/SocialConfig.swift`.

## Production setup (one time)
1. Create the Supabase project, then `supabase link --project-ref <ref>` and `supabase db push`.
2. Set function secrets with `supabase secrets set --env-file functions/.env`, then deploy with `supabase functions deploy sign-upload publish-upload delete-video delete-account profile-avatar grant-invite-rewards generate-instrument`.
3. Auth providers:
   - **Apple:** add the bundle ID `com.handstrudel.app` as a client ID (native sign-in needs no Services ID or key).
   - **Email:** enable it, and change the "Magic Link" email template to include `{{ .Token }}`, so users get a 6-digit code for the in-app code entry.
4. Cloudflare:
   - Create the R2 bucket `handstrudel-media`, plus an API token with Object Read & Write.
   - Connect the custom domain `media.handstrudel.com` (the zone must be on Cloudflare).
   - Add a CORS rule allowing `PUT` (only needed for web clients).
5. Put the project URL and anon key into `ios/HandStrudel/HandStrudel/Social/SocialConfig.swift`. Social features stay hidden until those values are filled in.

## Push notifications setup (one time)
Do these in order. Nothing is sent until step 4 is done.

1. **APNs key (Apple Developer portal):** in Certificates, Identifiers & Profiles → Keys, create a key with **Apple Push Notifications service (APNs)** enabled (environment: Sandbox & Production; scope: team). Download `AuthKey_<KEY_ID>.p8` (it can be downloaded only once) and note the Key ID. Then in Identifiers → `com.handstrudel.app`, enable **Push Notifications** and regenerate the app's provisioning profiles so they carry `aps-environment`.
2. **Function secrets:** generate a dispatch secret with `openssl rand -hex 32`, then:
   ```bash
   supabase secrets set APNS_KEY_ID=<KEY_ID> APNS_TEAM_ID=TVAG3T3Y65 APNS_BUNDLE_ID=com.handstrudel.app APNS_ENV=production PUSH_DISPATCH_SECRET=<secret>
   supabase secrets set APNS_PRIVATE_KEY="$(cat AuthKey_<KEY_ID>.p8)"
   ```
   `APNS_ENV=production` delivers to App Store and TestFlight installs. Use `sandbox` to test with builds run from Xcode; the app records which environment each token belongs to, and the function only sends to tokens that match.
3. **Migration and function:** preview with `supabase db push --dry-run`, apply with `supabase db push`, then `supabase functions deploy send-push` (its `verify_jwt = false` is in `config.toml`; it checks `PUSH_DISPATCH_SECRET` instead).
4. **Turn on the cron wake-up:** in the SQL Editor, store the function URL and the same secret in Vault:
   ```sql
   select vault.create_secret('https://eygrtqbtbhktptphqdnn.supabase.co/functions/v1/send-push', 'push_dispatch_url');
   select vault.create_secret('<secret>', 'push_dispatch_secret');
   ```
   Until both exist, the `send-push-notifications` cron job does nothing.
5. **Check:** sign in on a device, post or follow someone, and allow notifications. Confirm a row in `public.device_tokens`, have a second account like the post, and watch `public.notifications` move from `pending` to `sent` within a minute. Failures keep the APNs or FCM reason in `last_error`; `select * from cron.job_run_details order by start_time desc limit 5` shows the wake-ups.

### Android (FCM)
`send-push` sends to Android devices through FCM HTTP v1 when three more secrets are set. APNs and FCM are independent: with only the `APNS_*` secrets it sends to iOS only, with only the `FCM_*` secrets to Android only, and with neither it answers 500. Devices of a platform whose secrets are missing are left alone: nothing is sent to them, their tokens are kept, and a notification whose only devices are on that platform is recorded as `failed` with `APNs is not configured` or `FCM is not configured`. `PUSH_DISPATCH_SECRET` is always required. An `APNS_ENV` that is neither `sandbox` nor `production` turns APNs off (the function logs `APNS_ENV must be sandbox or production`) and leaves FCM running; with FCM not configured either, the function answers 500 with that reason.

1. **Firebase project:** create one (or use an existing one) and add an Android app with package `com.handstrudel.app`. In Google Cloud, make sure **Firebase Cloud Messaging API (V1)** is enabled for the project. The app side (four Gradle properties, no `google-services.json`) is in [docs/android-push-diagnostics.md](../docs/android-push-diagnostics.md).
2. **Service account:** Firebase console → Project settings → Service accounts → Generate new private key (or create a service account with the role **Firebase Cloud Messaging API Admin** and add a JSON key). Set the three fields of that JSON as secrets; do not commit the file:
   ```bash
   supabase secrets set FCM_PROJECT_ID=<project_id> FCM_CLIENT_EMAIL=<client_email>
   supabase secrets set FCM_PRIVATE_KEY="$(jq -r .private_key service-account.json)"
   ```
   `FCM_PRIVATE_KEY` is the PEM text (`-----BEGIN PRIVATE KEY-----` …). Real newlines and `\n` escapes both work.
3. **Migration and function:** apply `20261201000000_android_push_tokens.sql` with `supabase db push` and deploy `send-push`. Either order is safe: the new function treats a claim without `android_tokens` as having none, and the old function ignores the extra column.
4. **Check:** sign in on an Android build that has the Firebase values, allow notifications, and confirm a row in `public.device_tokens` with `platform = 'android'`. Have a second account like a post and watch the notification move to `sent`. A token FCM rejects for good (`UNREGISTERED`, an invalid token, `SENDER_ID_MISMATCH`) is deleted; other failures keep `FCM <status> <code>` in `last_error`. A 404 that does not carry `UNREGISTERED` (for example a wrong `FCM_PROJECT_ID`) is such a failure: it shows as `FCM 404 NOT_FOUND` and no token is deleted.

Android messages are data-only (`title`, `body`, `kind`, and when present `link` and `collapse`), high priority, with a one-day lifetime. The app builds the notification itself, so the text is the same as on iOS and likes on one post replace each other. That replacing is done in the app, by the `collapse` value; the message has no FCM `collapse_key`, because FCM keeps at most four different collapse keys for a device that is offline and would drop like pushes beyond that.

## Comment moderation
Before enabling public comments, assign a reviewer to check `public.comment_reports` in the Supabase dashboard and monitor the community support inbox. Reports are never visible to clients. Three reports from distinct accounts hide a comment and its replies; moderators can set `comments.hidden` to hide or restore a comment after reviewing it. The server checks links and configured harmful phrases in `comment_internal.blocked_patterns` before posting. Treat this as a starter filter, not a replacement for review.

## Creator tools rollout
Bookmarks (including the Saved library) and comment/reply notifications require the creator tools migrations. Verify the linked project and run `supabase migration list --remote` before deploying. If the original accounts/feed migration was applied manually, first confirm its tables, policies, triggers, and functions already exist. Only then use `supabase migration repair --remote --status applied 20261113000000` to reconcile the history. Do not rerun the initial schema on a database with live accounts and posts.

After the moderation reviewer is assigned, preview the remaining changes with `supabase db push --remote --dry-run --skip-vault`. The pending migrations enable public comments and replies, creator profiles, Following, the private notification inbox and bookmarks, and support for the weekly challenge. Apply only after reviewing that list. Verify with two test accounts: save and reopen a post, confirm the other account cannot read the bookmark, then leave a comment and confirm that only the recipient sees its notification. The rollout does not send push notifications.

## Weekly play-along pilot
Choose a source clip with the creator's approval and with play-along already enabled. In the dashboard, add a row to `public.weekly_challenges` with its video ID, a short title and prompt, a one-week UTC window, and `featured = true`. Only one featured window can be active at a time. During the window, attributed public takes on that source appear automatically. Leave the table empty to keep the pilot hidden; revoking the source's opt-in also hides the challenge.

## Daily sound
One sound is featured per **UTC day** (00:00 to 00:00 UTC, for everyone). The Music home shows it with a countdown, today's takes and the player's streak.

**Picking.** If the owner scheduled a post for the day, that post's sound is used. Otherwise the first request of the day picks one automatically: a visible, unreported post with a shared playable preset that a player without Pro can open (the allowlist in the migration's `FREE SOUND VALUES` block, checked against the app catalog by `DailySoundTests`). Posts from the last 30 days come first, then creators not featured in the past week, then sounds not featured recently, then likes, views and remixes. A sound (same instrument, key, scale and progression) is not repeated within 30 days unless nothing else is left. The day keeps a copy of the sound, so it stays playable if the post is later deleted. If the post is hidden or its creator is blocked, the card shows the sound without the creator.

**Schedule a sound** (SQL Editor, or any service-role connection). Find the post's ID in `public.videos`; it needs a shared playable preset:

```sql
-- Feature a post on a UTC date (today or later). Title (≤ 60 chars) and note (≤ 240) are optional.
select * from public.schedule_daily_sound('2026-12-01', '<video uuid>', 'Night Drive', 'Keep the left hand on the root.');
-- A Pro-only sound is refused unless you opt in; free players would see "Unlock".
select * from public.schedule_daily_sound('2026-12-02', '<video uuid>', p_allow_pro => true);
-- Remove a future schedule (the day then picks automatically).
select public.unschedule_daily_sound('2026-12-01');
-- What's coming up and what ran.
select day, source, title, video_id from public.daily_sounds order by day desc limit 30;
```

Scheduling replaces an automatic pick for today only while nobody has posted a take yet (`DAILY_SOUND_HAS_TAKES`). Past days can't change.

**Takes.** A screened post counts as a take when its upload was reserved during the day's window (server time, from `sign-upload`) and it either shares the same sound (tempo, mode and mix may differ) or plays along with the featured post. A take submitted just before midnight still counts for that day if screening finishes within six hours. The card lists visible takes only: hidden posts, posts the viewer reported, and blocked accounts are left out.

**Streaks.** One take per day extends the streak. One freeze per ISO week (Monday to Sunday, UTC) covers a single missed day; two missed days in the same week reset it. Deleting or hiding a take after it counted keeps the credited day (`daily_streak_days`); a moderator can delete that row to remove it. Badges are earned once at 3, 7 and 30 days. Reaching 7 also lends one HandStrudel+ hand theme for 7 days (`daily_theme_grants`, rotating through the five premium themes). The app only times the loan from the server's grant. No device clock is involved.

**Push notification hooks** (service role only; nothing sends notifications yet):
- `select * from public.daily_sound_live();` at 00:00 UTC returns the new day's sound (picking it if needed) for a "Today's sound is live" push.
- `select * from public.daily_streaks_at_risk(interval '3 hours');` returns players with a live streak and no take today whose deadline is within the interval, with `ends_at` and `freeze_would_cover` (true when missing today would only use this week's freeze).

## Optional app usage metrics
In the project SQL Editor, view UTC daily totals with:

```sql
select day, event, events from public.app_usage_daily order by day desc, event;
```

`active_day` counts one foreground day per opted-in install. `return_day` counts an active day after any earlier observed day on the same install; it is not a Day 1 or Day 7 cohort. `first_note` counts once per opted-in install. Recording events count successful starts, completed private drafts, and posts confirmed by the app. These are best-effort client signals, not exact totals or user histories.

Since 1.0.2, rows also have a `detail` (`''` for most events): the product (`pro`, `plus_monthly`, `plus_yearly`) for `purchase_started`/`purchase_completed`, and the push type for `notification_opened`. The funnel events and their allow-list are in `20261121070000_crash_diagnostics_funnel.sql`; `AppAnalytics.Event` must match it (a unit test reads the migration). For step-by-step conversion over a date range:

```sh
SUPABASE_URL=https://<project>.supabase.co SUPABASE_SERVICE_ROLE_KEY=… node scripts/funnel-report.mjs --from 2026-11-21 --to 2026-12-05
```

## Crash and hang reports
Opted-in installs upload MetricKit crash, hang, CPU and disk-write diagnostics to `public.app_diagnostics` (insert-only for the app; only the service role can read). Summarise them, optionally symbolicating app frames with the build's dSYM from the archive:

```sh
SUPABASE_URL=https://<project>.supabase.co SUPABASE_SERVICE_ROLE_KEY=… node scripts/diagnostics-report.mjs --version 1.0.2 --dsym ~/Library/Developer/Xcode/Archives/…/dSYMs/HandStrudel.app.dSYM
```

Android installs upload to the same table with `platform = 'android'`: uncaught exceptions (`crash`), native crashes (`crash`) and ANRs (`hang`), with class names and stack frames but no exception messages. `--platform ios|android` limits the report to one platform. Android frames from a release build are obfuscated; read them with that release's `mapping.txt` (see [docs/android-push-diagnostics.md](../docs/android-push-diagnostics.md)):

```sh
SUPABASE_URL=https://<project>.supabase.co SUPABASE_SERVICE_ROLE_KEY=… node scripts/diagnostics-report.mjs --platform android --version 1.0.2
```

To prune old reports: `delete from public.app_diagnostics where received_at < now() - interval '180 days';`

## iOS Universal Links
Deploy the site with `public/.well-known/apple-app-site-association` and `vercel.json`, and verify the file returns HTTPS 200 with JSON and no redirect. Enable Associated Domains for the iOS app ID in Apple's developer portal, then rebuild with a matching provisioning profile and test a `https://handstrudel.com/watch?v=…` link from Messages on a physical iPhone. The website remains the fallback.

## Invite rewards
Each account has an invite link, `https://handstrudel.com/invite?c=<CODE>`. Posts shared by their creator also carry it as `&invite=<CODE>`. When a new account enters the code and then publishes a first take that passes screening, the trigger queues 7 days of HandStrudel+ for both people. The queue is granted through RevenueCat's promotional API (`plus_features` and `pro`, `duration=weekly`). `pro` is also granted so 1.0.1 clients, which only check `pro`, unlock Pro sounds too.

Rules enforced by `redeem_invite_code`. Anti-abuse is intentionally light, at the owner's request:
- No self-invites.
- One introducer per account, recorded once.
- Before the account's first post, since that post is what triggers the reward.
- One reward per redemption, granted idempotently.
- At most `invite_reward_limit()` (10) rewarded weeks per inviter. That function is the single place to change the cap. Friends can still join past the cap: they get their own week and still count as intros.
- The introducer can be named by code (link, typed or pasted) or by picking their @username. The same rules apply to both.

Intro tracker: every redemption counts toward the inviter's tally, with no cap. A trigger stores milestone badges in `invite_milestones` at 1, 5, 10 and 25 intros (Spark, Bandleader, Connector, Headliner). These are kept once earned. `intro_stats(profile_id)` is public and returns only the count and the highest badge. `my_intros()` lists your own intros, and `my_introducer()` returns who introduced you. Both lists are visible only to the two people involved.

Setup:
1. Apply the migration with `supabase db push` after reviewing `supabase db push --dry-run`.
2. In RevenueCat, create a secret API key (v1, `sk_…`) for the project. Then run `supabase secrets set REVENUECAT_SECRET_KEY=sk_…`. Without it, rewards stay queued and nothing is lost.
3. Deploy with `supabase functions deploy grant-invite-rewards publish-upload`.
4. Optional retry sweep: set `INVITE_WORKER_TOKEN`, then schedule a `POST` to `grant-invite-rewards` with the header `X-Invite-Worker-Token`. The app already retries each time its owner opens it.

Monitor stuck grants with:

```sql
select status, count(*), max(last_error) from public.invite_reward_grants group by status;
```

## AI songs
A player can turn one of their takes into an AI-generated song made by Suno. The design, the client contract, the operating notes and the owner's checklist are in [`docs/ai-songs.md`](../docs/ai-songs.md). The feature ships **off**: the migration creates `public.ai_song_settings` with `enabled = false` and `provider = 'none'`, so `ai_song_status` answers `available: false`, nothing can be created, and the cron job makes no HTTP call. The Suno adapter (`functions/_shared/ai-songs/provider-suno.ts`) speaks MCP to Suno's own MCP server (upload the take, make a cover, publish it, play it in the apps through Suno's embed player) and reports itself not ready until a Suno sign-in or key exists.

**Migration order.** `20261206000000_ai_songs.sql` is newer than migrations on other branches (`android/1.0.2` has `20261201…`, `release/1.0.3` has `20261122…` and `20261123…`) that may not be applied yet where this one is. Run `supabase migration list` first; if earlier-stamped migrations are pending, apply them with `supabase db push --include-all`.

**Deploy while it is off**, only from the tree where the iOS and Android branches are merged, so both apps' pushes know the new kinds:

```bash
supabase db push --dry-run && supabase db push        # or --include-all, see above
supabase secrets set AI_SONG_WORKER_SECRET=$(openssl rand -hex 32)
supabase functions deploy ai-songs ai-songs-worker send-push
```

Then store the worker's address and the same secret in Vault (SQL Editor). Until both exist the `advance-ai-song-jobs` cron job does nothing, and jobs only move while an app polls `get`:

```sql
select vault.create_secret('https://<project>.supabase.co/functions/v1/ai-songs-worker', 'ai_song_worker_url');
select vault.create_secret('<the same secret>', 'ai_song_worker_secret');
```

Check: `select public.ai_song_status('ios', 0, 1);` answers `"available": false`.

**Connecting Suno (1.0.3).** `migrations/20261207000000_ai_songs_suno_live.sql` adds the Suno settings (playlist ids, upload hosts, `daily_global_cap` 45), embed results, the unpublish queue and `public.ai_song_suno_credential`, the owner's Suno sign-in (service role only; no function returns a token). The adapter needs either the function secret `SUNO_API_KEY` (wins when set) or that sign-in, made once by the owner on their own computer:

```bash
SUPABASE_URL=https://<project>.supabase.co SUPABASE_SERVICE_ROLE_KEY=<service key> \
  node supabase/functions/_shared/ai-songs/tools/suno-signin.ts
```

It asks for the project's host to be typed back, prints a Suno sign-in address (OAuth with PKCE), takes the `http://localhost:8976/callback?...` address the browser ends on, and stores the tokens with `ai_song_suno_store_credential`; it never prints a token. Check with `select public.ai_song_suno_status();`. If it later shows `"status": "broken"` (Suno refused the refresh token), Suno AI songs close by themselves until the sign-in is run again. Steps, settings and rehearsal: "Connecting Suno" (6.8) in `docs/ai-songs.md`. `SUNO_MCP_URL` is optional (default `https://api.suno.com/mcp`).

**Tests.** `supabase test db` runs `tests/database/ai_songs.test.sql`; `bash supabase/tests/concurrency/ai_song_reserve.sh` (against `supabase db start`) runs the simultaneous-request scenarios; the function logic runs without Deno, from the repository root: `node --import ./supabase/functions/_shared/node-deno-test-shim.mjs --test supabase/functions/_shared/ai-songs/*_test.ts supabase/functions/_shared/apns_test.ts`. The "Database Tests" and "Function Tests" workflows run both on pushes to `release/**`.

## Listen
An audio feed of posted, public videos; creators are included by default and can opt out ([`docs/listen.md`](../docs/listen.md), L4, owner decision 2026-12-07). `20261207000100_listen.sql` is purely additive: `videos.listen_excluded` (per-post opt-out, owners may change it), the owner-only `listen_preferences` table (`include_posts`) and the RPC `listen_tracks(platform, app_version, mode, …)`, which is built on `feed_videos` and leaves out play-alongs. `20261207000900_listen_opt_out.sql` makes it opt-out: `include_posts` defaults to true and no row means included (`listen_creator_included`); explicit rows keep their value. No Edge Function changes.

**It ships off.** `listen_tracks` raises `LISTEN_OFF` unless the highest-priority enabled `listen.enabled` row in `app_config` for the caller's platform and app version is `true` (rollout is ignored on the server; it only gates the apps' UI). `listen.creator_controls` only shows the creator settings in the apps. Add no production `listen.*` row before launch: `app_config` cannot target testers. Launch steps (creator controls first, then listeners) and the kill switch are in `docs/listen.md` section 9.

Check after deploy: `select public.listen_enabled_for('ios', '1.0.3');` answers `false`. **Tests:** `supabase test db` runs `tests/database/listen.test.sql`; its `-- case:<id>` blocks match `shared/listen/contract.json`.
