# HandStrudel 1.0.3: App Store text (draft)

Draft for App Store Connect. Edit before submitting; nothing here is sent anywhere automatically.

Launch plan (owner decisions, 2026-12-07): 1.0.3 ships the native iPad app, Listen, and AI songs,
all switched on at launch. Listen includes the audio of public posts by default and creators can opt
out. Every account gets 1 free AI song; after that AI songs come with HandStrudel+ (5 a month).

## What's New (release notes)

> HandStrudel now has a native iPad app, built for the bigger screen.
>
> New: Listen. An audio-only feed of the sounds people are making. Put it on and play. Want your
> posts left out? Turn it off in Settings → Listen, or for one post from its menu.
>
> New: AI songs. Turn one of your takes into a full song. Your first AI song is free, and
> HandStrudel+ includes 5 AI songs a month.
>
> Also: reply to any performance with your own take, and see every take on a sound on its new sound
> page. Play the daily sound to build a streak, learn a post's notes in Learn mode, and choose triads
> or 7ths for wheel chords. Every take carries the instrument it was played on: tap it to play it
> yourself, save it to My instruments, or remix it. Save just the audio of any take as an M4A file
> with Save audio. Get notified when people play along, comment or reply, and invite friends to earn
> rewards.

Optional sentences, only if the matching server switch is on at launch:

- `instruments.surfaces_enabled`: "Try new instruments beyond the wheel: grids, keys, pads, arcs and floating orbs."
- `ai_instruments.enabled`: "Describe an instrument and HandStrudel makes it for you."

## App Review notes

> Sign-in: use the dedicated review account below. Sign in with the email-code flow; the code is sent
> to the review inbox [REVIEW INBOX / or describe how the reviewer receives the code].
>
> Where things are:
> - Post a take: Music → record → Review take → Post.
> - Report or block: the ••• menu on any post or profile.
> - Restore purchases: Store → Restore Purchases.
> - Delete account: Profile → Settings (gear) → Delete account.
> - Save audio: Drafts → open a take → Save audio (saves an M4A via the Files sheet).
> - Listen: the headphones button at the top of the feed (also in the feed options menu). It plays the audio of public posts. Creators can leave
>   all their posts out (Settings → Listen) or one post (the post's ••• menu → Listen). Posts that
>   play along with another creator's track are never included.
> - AI songs: Drafts → open one of your takes → Make an AI song. A consent screen explains that the take is
>   sent to our music partner, Suno, to make the song, and that finished songs are public on Suno.
>   The review account has its free AI song available [and a HandStrudel+ grant for further songs].
>   A song takes about a minute. It plays inside the app in Suno's official embedded player; the
>   app doesn't download or re-host Suno audio. Delete or report a song from its ••• menu.
>
> iPad: the app is native on iPad (sidebar layout), with the same features as on iPhone.
>
> HandStrudel+ is an auto-renewing subscription. It includes 5 AI songs a month and other features
> listed on the store screen. Restore Purchases is on the store screen.
>
> Downloaded and posted instruments are JSON data that the app's own code renders; no code is
> downloaded (Guideline 2.5.2).

## Checklist before Submit

- [ ] Version 1.0.3 with a new build number (45 or later). Do not upload build 44: it predates the
      Suno embed, the free AI song, Listen opt-out and the iPad app.
- [ ] Archive built from the final `release/1.0.3` commit (Release configuration), with iPad as a
      supported destination and iPad screenshots (11-inch and 13-inch) uploaded.
- [ ] Production backend done: all migrations through `20261207000900_listen_opt_out`; functions
      `ai-songs`, `ai-songs-worker`, `generate-instrument` deployed; secrets `REVENUECAT_SECRET_KEY`,
      `AI_SONG_WORKER_SECRET` (and `ANTHROPIC_API_KEY` if Make an instrument is on) set; Suno
      sign-in stored with `suno-signin.ts`.
- [ ] Tester rehearsal on TestFlight against production: free song, then the HandStrudel+ page,
      then a Plus account making a song; Listen plays, opt-out removes posts, the one-time notice shows.
- [ ] At launch: `update public.ai_song_settings set enabled = true, requires_plus = true,
      free_creations = 1, monthly_allowance = 5;` and `listen.creator_controls` + `listen.enabled`
      on for 1.0.3 and later (docs/listen.md, docs/ai-songs.md 6.8).
- [ ] Review account: free AI song unused; optional RevenueCat promotional HandStrudel+ grant.
- [ ] App Privacy answers updated: audio (user content) shared with Suno to make AI songs, and
      songs public on Suno; Anthropic for Make an instrument if on; user-generated content; the
      opt-in usage counter. Privacy policy (handstrudel site, updated December 7, 2026) is live.
- [ ] Age rating answers reviewed (user-generated content, social features).
- [ ] Review account works end to end (post, report, block, restore, delete account, AI song, Listen).
- [ ] Support inbox and report queue have an owner; someone watches Suno credits (Pro plan,
      2,500 credits a month, 10 per song request) and the 45-requests-a-day cap.
- [ ] TestFlight build checked on a real iPhone and a real iPad per `docs/ios-release-checks.md`.
