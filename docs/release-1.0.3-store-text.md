# HandStrudel 1.0.3: App Store text (draft)

Draft for App Store Connect. Edit before submitting; nothing here is sent anywhere automatically.

## What's New (release notes)

> Reply to any performance with your own take, and see every take on a sound on its new sound page.
> Play the daily sound to build a streak, learn a post's notes in Learn mode, and choose triads or 7ths
> for wheel chords. Every take now carries the instrument it was played on: tap it to play it yourself,
> save it to My instruments, or remix it and post your own. New: save just the audio of any take as an
> M4A file with Save audio. Get notified when people play along, comment or reply, and invite friends
> to earn rewards.

Optional sentences, only if the matching server switch is on at launch:

- `instruments.surfaces_enabled`: "Try new instruments beyond the wheel: grids, keys, pads, arcs and floating orbs."
- `ai_instruments.enabled`: "Describe an instrument and HandStrudel makes it for you."

Do not mention Listen or AI songs: both ship switched off (`listen.enabled`, AI songs `enabled=false`).

## App Review notes

> Sign-in: use the dedicated review account below. Sign in with the email-code flow; the code is sent
> to the review inbox [REVIEW INBOX / or describe how the reviewer receives the code].
>
> Where things are:
> - Post a take: Music → record → Review take → Post.
> - Report or block: the ••• menu on any post or profile.
> - Restore purchases: Store → Restore Purchases.
> - Delete account: Profile → Settings (gear) → Delete account.
> - Save audio (new): Drafts → open a take → Save audio (saves an M4A via the Files sheet).
>
> Features present in the binary but switched off by server configuration, and not reachable in this
> review build:
> - "Listen", an audio-only feed of the sound from public posts whose creators have opted in.
>   Creators opt in from Settings; individual posts can be excluded. It will be enabled later by
>   server configuration. A screen recording from our staging environment is attached.
> - "AI songs", which turns a user's own recorded take into a song using Suno, with a consent screen
>   first. It will be enabled later by server configuration. A screen recording is attached.
> - "Make an instrument" (AI-generated instrument layouts) and extra instrument surfaces, also
>   server-switched.
>
> Downloaded and posted instruments are JSON data that the app's own code renders; no code is
> downloaded (Guideline 2.5.2).

Attach: staging/DEBUG screen recordings of Listen (`--force-listen`) and AI songs (fake provider).

## Checklist before Submit

- [ ] Version 1.0.3, build 44 unused in App Store Connect.
- [ ] Archive built from the final `release/1.0.3` commit (Release configuration).
- [ ] Backend steps in `docs/ios-release-checks.md` done in production (migrations, functions, secrets).
- [ ] No production `listen.*` config rows; AI songs `enabled=false`.
- [ ] Privacy answers reviewed (user-generated content, opt-in usage counter). Add Suno/Anthropic data
      sharing only when AI songs / Make an instrument are switched on.
- [ ] Age rating answers reviewed (user-generated content, social features).
- [ ] Review account works end to end (post, report, block, restore, delete account).
- [ ] Support inbox and report queue have an owner.
- [ ] TestFlight build checked on a real iPhone per `docs/ios-release-checks.md`.
