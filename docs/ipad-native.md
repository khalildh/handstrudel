# HandStrudel on iPad: native layout spec

Status: the foundation (section 4) and the three workstreams are built and merged into `ipad/native` ("Integration status" below). Sections 1 to 3 and 6 are the plan they built. Where the foundation's code differs from the plan, this file has been corrected, and the differences are listed in "Foundation status" below.
Base: `origin/release/1.0.3` at commit `487962a`. All line numbers refer to that commit.
Paths are relative to `ios/HandStrudel/HandStrudel/` unless they start with another folder.
Integration branch: `ipad/native`. Workstream branches: `ipad/native-stage`, `ipad/native-social`, `ipad/native-home`.
A review of the draft raised 30 issues (R-01 to R-30). What was decided for each is in "Decisions reviewed" at the end.

## Integration status (read this first)

**Second verification round (`ec482ae`)**

- ipad-16: the post composer puts the clip (180 pt wide) beside the caption and options in regular width and adds a Post button (`.confirmationAction`) to its bar, so Post publicly and the moderation note are visible in the form sheet in both orientations. iPhone unchanged.
- ipad-11: on the bars stage in regular width (iPad portrait) the Make-an-instrument panel sits above the bottom controls instead of replacing them, so record and Loops stay in reach. iPhone still swaps them.
- ipad-10: in the trailing sound column (Music home, wide) the Instrument, Scale and Chords pickers open beside the column (`arrowEdge: .trailing`) with the window's full height, instead of being squeezed below the lower rows.
- ipad-3: in a regular-width window shorter than 900 pt the store drops its hero badge and uses a title-sized headline, so the plan cards and Subscribe fit the landscape page sheet without scrolling. Restore and the legal text still scroll.
- ipad-4: `W375-Stage-Grid` and `W375-Account-Signed-In` are shot (iPad portrait). Still missing: `Post-Instrument` (S66 needs `FIXTURE_INSTRUMENTS=1`, which changes the feed fixture for every other screen), `Feed-Wide-Clip` (S68 needs `wide-clip.mp4` in the fixture server) and the iPhone landscape shots (the iPhone is portrait-locked in Info.plist, so they would only show the portrait UI).
- ipad-14: the social shots wait up to 20 s for Account to settle (Sign in or the profile) before signing in, and `launchToSession` waits 15 s for the stage; both flakes were timeouts right after a cold launch. New flakes on `ec482ae`, each in one attempt of the iPad smoke job and in code this round did not touch: `IPadSmokeTests.testFinishingTakeNeverBlocks` ("the name sheet" did not open within 5 s of the Rename tap) and `testStageRotates` (the stage did not appear within 10 s of the Start tap). In both a tap right after launch or a presentation seems to be dropped; the cause is not known.
- Not changed: ipad-5, ipad-15 and ipad-17 need a real iPad (Gate A; iPadOS 16/17); ipad-12 (decision 1.12 item 8) and ipad-18 (refreshing `ci-screens/iphone-baseline`) need the user's decision; ipad-8 stays as decided.

**Verification fixes (after the iPad review of the published screenshots)**

- iPhone regressions fixed: the Appearance sheet's Done (Music home) and the stage settings pickers' Done (Presets, Instrument, Scale, Chords) were white instead of lime. Cause: the presentations had moved from the screen's root onto the controls, inside `.foregroundStyle(palette.ink)`, and an inherited foreground style overrides the tint of toolbar buttons. They are now attached at the root with `anchoredPresentation` (outside the foreground style, as in 1.0.3) and still point at their controls on iPad. The same fix brings back the lime Cancel and the grey disabled Save & Use of the Custom Scale editor on iPad. Rule for new code: never attach a sheet or popover under a view that sets `foregroundStyle`; attach it at the root with `anchoredPresentation`.
- `screenshot_publish.py` reports any changed pixel on a gating iPhone screen, with its bounding box. The old 0.2% share hid the Done colour change (0.08% of the image).
- Share sheets in regular width are popovers on their controls for Review take (Share, Challenge), AI song share and loop audio export. The feed, profile, invite and My-instruments share sheets already used `sharePresenter` in regular width (their `.sheet` is the compact path). The delete-draft dialog sits on its button.
- Review take is a page sheet in regular width with the take at its own shape beside the controls (3.2). Store, paywalls and the post detail sheets are page sheets (a paywall sheet takes no detents in regular width, because detents kept it form-sized; a Pro row in a picker popover closes the popover and Music home presents the paywall from its root, because a sheet presented from a popover stays form-sized); the invite reward sheet opens at full height in regular width. Picker, Presets and Loops popovers use the raised surface in regular width. The update banner takes its own band at the top in regular width instead of covering the trailing column.
- New screenshots: `Post-Composer`, `My-Instruments`, `Instrument-Editor` (with `Tools/fixtures/surface.handstrudel-instrument`), `Stage-Instrument-Surface`, `W375-Feed`, `W320-Feed`, `W700-Feed`. `Feed-Offline` waits for the offline error. Still missing: `Post-Instrument`, `Feed-Wide-Clip`, `Performance-Detail-Share`, the W375 shots of Stage-Grid and Account-Signed-In, and the iPhone landscape (portrait-lock) shots.
- Flaky tests: `testRotateOnEveryTab` now waits for the tapped tab to be selected before turning the device, and `testMusic_privateDraftsOpensWithoutAccount` waits for the shortcut to be hittable before tapping.
- Not changed, and why: decision 1.12 item 8 still needs the user's sign-off; the landscape reframe (Gate A items 3, 4, 18) and the iOS 16/17 rotation path need a real device; the iPad stage chrome sizes in portrait, the Grid/Learn lane bottoms in landscape and the Make-an-instrument card over the bottom bar in portrait are left as they are (minor).

`ipad/native` now holds the foundation, the three workstreams and the AI songs work of `release/1.0.3`, merged in this order: `origin/release/1.0.3` at `24b53f2`, `ipad/native-stage` at `85f769b`, `ipad/native-social` at `557c0d0`, `ipad/native-home` at `395b1f3`. Each workstream head was green on both CI jobs before the merge. The CI result of the merged head is in "CI and screenshots" below.

**What the integration changed**

- AI songs (`release/1.0.3`) carried into the split root: the `AISongCenter` holder, the instrument pause and resume closures and the jam mark live in `App/ContentView.swift`; `.aiSongs(...)` and the AI song link in `ContentView+SocialLinks.swift`; the library shortcut in `AppShell.swift`; the capture context of a take in `ContentView+Recording.swift`; the sample take in `ContentView+DebugHooks.swift`. `RecordingDraft` keeps both the AI song fields (`includesMicrophone`, `recordedInJam`) and the reframe fields. `LoopSharingManager.swift` stays deleted, as the foundation decided.
- Music home: the AI songs shortcut (shown only when `AISongCenter.showsLibrary`) is a fifth library tile in regular width, as it is a fifth shortcut on the phone. The AI song library, its link alert and its dialogs count as root presentations, so Store, Open Instrument and Start Session wait for them (`rootSheetOpen`).
- AI song dialogs (delete, remove, withdraw) are attached to the buttons that open them, so on iPad their popovers point at the control (section 4.4).
- `DailySoundCard.thumbnailCount(rowWidth:)` counts through `HomeColumns.dailyThumbnailCount(cardWidth:mode:)`: one rule, the seam of 5.2. Results unchanged: 4 on phones, 4 to 6 in regular width.
- The Account settings Store row already sends `AppCommand.openStore` (social), so the Store opens the same way from the menu and from Account.
- CI: the "Screenshots" job is now four jobs that run side by side, "Screenshots (iPad smoke tests)", "Screenshots (iPhone, portrait)", "Screenshots (iPad 11-inch, portrait)" and "Screenshots (iPad 11-inch, landscape)", each 75 minutes at most, and a "Publish screenshots" job (Ubuntu) that collects their images, writes `index.md` and replaces `ci-screens/<branch>` as before. One after the other, the merged suite no longer fit in 90 minutes (each workstream's single job already took 70 to 80).
- `Tools/screenshot_pass.sh` starts `scripts/daily-sound-ui-fixture.mjs` on the port after the feed fixture and passes `TEST_RUNNER_HANDSTRUDEL_DAILY_FIXTURE_URL`, so `Daily-Sound-Card` is shot.
- `Tools/screenshot_nongating.txt` lists every moving screen the workstreams named (live stage, playing clip, dated content, countdown).

**Done**

- Universal app, every orientation, every window size from 320 x 480 up, no `UIRequiresFullScreen`; one layout tree driven by `LayoutContext` (compact, regular, wide), never by device checks.
- Navigation: the rail in regular width, the bottom bar in compact. Menu bar and Command-key list through `AppCommands`; each owner (shell, home, stage, feed) enables only what it can do right now. The shortcuts do not clash: one table in `Layout/AppCommands.swift`, plus Command-Return in the comment field and the post composer, and `.cancelAction` / `.defaultAction` on Done, Cancel and Start.
- Stage (section 2): `StageLayout`, `StageProjection` for every landmark consumer, camera rotation and mirroring by `CameraOrientation`, rails in landscape, the inline settings panel and popovers instead of sheets over the stage, take framing (`TakeFramer`) with reframing to a portrait video and the scaled watermark.
- Feed and social (section 3.3): `FeedLayout` stage with the rail outside or inside, the inspector column with comments, creator and sound, theater mode, anchored share and confirmation popovers.
- Home, store and account (section 3.1): Music home in one, one-with-panel and two columns, library tiles, the store and paywall in form sheets, popovers for the pickers, drag and drop of instrument files and loops.

**Partial or not done** (each is also in the workstream notes; none blocks a TestFlight build)

1. Stage: the optional iOS 26 orientation lock during a take and the Funnel event `take_reframe_fallback` are not built. `DemoDirector` (promo only) still reads `UIScreen` and corrects x only.
2. Stage: the iPhone chord-melody overlay draws its lanes with padding 0.15 / 0.15 while the engine maps 0.15 / 0.20. This predates the iPad work and the iPhone pixels were kept on purpose (`chordMelodyLanePadding`). **Needs a decision.**
3. Decision 1.12 item 8 (condensed stage top bar under 375 pt, which also reaches iPhones in Display Zoom) **still needs the user's sign-off.**
4. Social: a two-column `PerformanceDetail` in wide width, a Share context menu on one's own profile tiles, and the single header of `SoundPageView` inside the inspector are not done.
5. Social: the screens `Performance-Detail-Share`, `Feed-Wide-Clip` (S68, needs the fixture server to serve `wide-clip.mp4`), `Post-Instrument` (S66, needs `FIXTURE_INSTRUMENTS=1`, which would also change the sound of the feed fixture's clip on every other screen) and `Stage-Instrument-Surface` (S19, needs an instrument fixture file) have no screenshot. `Deep-Link-Comments` checks that the sheet opens, not that the fixture's root comment shows: for a signed-out viewer the thread loads empty in the simulator, cause unknown.
6. Home: in wide landscape the draft notice, centred on the content area, overlaps the top of the trailing column while it is shown (spec 3.1 asks for top centre). In regular width with one column, Music home shows the sound panel and the library inline and keeps a "Change sound" button that scrolls to the panel (the frozen `ScreenshotSuite.test11` taps it); section 3.1 said wide has no such button. The code is the reference.
7. `AdaptivePresentation` has no arrow-edge or minimum-height option: a popover anchored low on the screen (the Chords chip in the portrait sound sheet) can push its navigation bar out of view.
8. Two flaky UI tests, both seen again on the merged head `6e3a5ef` and green when the failed jobs were run again: `IPadSmokeTests.testRotateOnEveryTab` ("tab-feed is still the selected destination in regular"; also at `25ec29a`) and `HandStrudelUITests.testMusic_privateDraftsOpensWithoutAccount` (the drafts sheet did not appear within 5 s of the tap, iPhone 16). Neither was changed; both need a look at what can delay a root sheet or a destination change right after launch.

**CI and screenshots**

At `6e3a5ef` (the iOS head of this integration) every job is green, Build & Test and the smoke tests after one re-run of the failed jobs (item 8 above). At `545f1ca` every job was green on the first attempt: Build & Test, the four screenshot passes (iPad smoke tests; 63 suite tests per pass with 0 failures, the window-size tests skip on iPhone and the 375 to 720 windows in landscape by design) and Publish screenshots, in about 70 minutes. `ci-screens/ipad-native` holds 229 images of 81 screens; every screen has an iPad image in both orientations except the window-size screens (`Stage-Scale-W*`, `W*-Music-Home`, iPad only, in the orientation they are defined for) and `Finishing-Take` (iPad only). iPhone against the baseline: no screen that is not moving changed ("iPhone screens that changed ... none"); the new screens have no baseline yet. The only merge fault CI found was a duplicate `dismissPopover()` in `IPadSmokeTests` (stage and home both added one), fixed by renaming home's. Integration also added `AI-Songs-Library` and `AI-Song` (test98) so the AI songs screens have iPad pictures. To make the new iPhone screens gating, replace `ci-screens/iphone-baseline` with a published commit of this branch (7.4) once the user has accepted them.

**Checklist for a person with a real iPad, in order**

Run section 6.3 in its order: Gate A (items 1 to 4) first, and stop at the first failure. Then add these, which only a device shows:

1. Gate A items 1 to 4 (camera upright and mirrored, landmarks on the fingertips, `take-capture-readout` full screen and windowed). Also turn the iPad end over end during a session (`RotationCoordinator`, item 9).
2. Hardware keyboard attached: the software-keyboard lift on the stage (Make an instrument, preset name) and in the feed composer; then every shortcut of 1.8 and the menu bar of 1.9 (items 16, 23, 27). Check Return on Music home starts a session only when nothing covers it, and that Escape closes the inline panel without ending the session.
3. Inline settings panel: pause and resume while it opens and closes, and popover arrows on the rails (items 13 to 15).
4. Record and post from portrait, landscape wheel and landscape grid; open each on an iPhone (items 18 to 21).
5. Every share sheet and confirmation dialog points at its control, including the AI song delete, remove and withdraw dialogs and the AI song share (items 24, 25).
6. AI songs on iPad (when the feature is switched on for the tester): open the library from the Music home tile in landscape and portrait, make one from a draft, play, share, export, delete. The sheets are form sheets and nothing covers the stage while it plays.
7. Drag an instrument file onto the app and a loop out of the shelf; Cmd-O; arrow keys on the carousel (items 31, 32).
8. Pointer hover on rail items, tiles and rows (item 29).
9. The rest of 6.3 in order, finishing with the Mac pass (item 38) and the iPhone pass (item 39).

## Foundation status

What exists on `ipad/native` after the foundation, and where it differs from the plan that was written before any code. The rest of the document has been corrected to match; this list is the summary.

**Built as planned**

- Project and `Info.plist` (1.1): universal app, no `UIRequiresFullScreen`, four orientations on iPad, one scene, indirect input events. `project.yml` says the same.
- `Layout/` (4.3, 4.4): `LayoutContext`, `LayoutMode`, `LayoutMetrics`, `layoutRoot()`, `WindowReader`, `adaptivePopover`, `adaptiveSheetSizing`, `readableWidth`, `popoverAnchorSource`, `anchoredPresentation`, `TrailingPanelLayout`, `sharePresenter`, `hoverHighlight`, `hoverLift`, `regularContextMenu`, `plainKey`, `KeyboardFocusMonitor`, `DeviceCopy`, `AppCommand`, `AppCommandRouter`, `AppCommands`.
- The pure geometry, with unit tests of every table in this document: `StageLayout`, `StageProjection`, `TakeFramer` (with `PendingReframe`), `CameraOrientation`, `FeedLayout`.
- The split of `App/ContentView.swift` and `App/ControlSheetView.swift` (4.2), the two models `StageUIModel` and `HomeUIModel`, the three `...Presentations` functions and the three `...UITestRoute` functions.
- Root wiring (4.5): the navigation rail in regular width, the bottom bar only in compact, the feed's `navigation:` view empty in regular width, `StageUIModel.layout` kept up to date and handed to `engine.updateStageLayout`, the first-note coach framed to the canvas, the system overlays, the menu commands, the 320 x 480 minimum window size, the two test-window hooks and `layout-mode-probe`.
- Every stub file a workstream will need is in the Xcode project, with a first line that names its owner.

**Different from the plan**

| Plan | What exists | Where |
|---|---|---|
| Screenshots published to `refs/ci/shots/<slug>/<run>`, baseline in `refs/ci/baseline/iphone/<n>`, four CI jobs, a separate publishing job | One job, "Screenshots". It publishes to the branch `ci-screens/<source branch, "/" as "-">` (one parentless commit, replaced by each run). The baseline is the branch `ci-screens/iphone-baseline`. | 4.7, 7 |
| 68 named screens (`S01-...`) written by the foundation, shot sets, contact sheets, `screenshot_diff.py` | 25 screens written by the foundation, named without a number (`Music-Home`, `Stage-Scale`, ...). The comparison with the baseline is in `screenshot_publish.py` and is a report in `index.md`; it does not fail the job. Workstreams add the remaining screens of 6.2 in their own files. | 4.8, 6.2, 7 |
| `Social/FeedView.swift` split into eight files by the foundation | Not split. The seven other files (`FeedModel.swift`, `FeedSheets.swift`, `PerformanceDetail.swift`, `PerformanceLibraryView.swift`, `FeedCell.swift`, `PagedFeed.swift`, `FeedPlayback.swift`) are in the project as empty files. All eight belong to social, so no other workstream edits `FeedView.swift`; social moves the types of 4.2 into them when it wants to, without touching the project file. | 4.2 |
| `NavRail` on `.ultraThinMaterial`, selected item a capsule | Solid `palette.background` with a 1 pt trailing border; the selected item is a rounded rectangle (radius 18) in the accent colour at 18%. The rail has the identifier `nav-rail`, the bottom bar `nav-bar`. | 1.5, 4.5 |
| Onboarding overlay placed with `.frame` and `.position` | `framedToStageCanvas(_:)` in `ContentView`: `.frame` and `.offset`, and nothing at all when the canvas is the whole stage, so the coach does not move on any iPhone. | 4.5 |
| `TakeFixture.write` written by the foundation | A stub that throws `WriteError.notImplemented`. Stage writes the body together with the fake recorder, its first caller. `TakeFramer.reframe` is a stub that throws `ReframeError.notImplemented`, as planned. | 4.6 |
| `--uitest-open` knows 21 routes | It knows `drafts`, `review` (stage), `loops`, `presets`, `instruments` (home), `feed`, `account` (social). Each owner adds its other routes to its own `...UITestRoute` function. | 4.6 |
| `--uitest-reset-state` also signs out; every screenshot test passes it | It removes the app's `UserDefaults` domain and the drafts and My-instruments folders. It does not sign out. The 25 existing screenshot tests do not pass it (their order is arranged instead, 7.1); the iPad smoke tests do. | 4.6 |
| `--uitest-fake-recorder`, `--uitest-reframe`, `stage-layout-probe`, `feed-layout-probe`, `recording-watermark`, `take-capture-readout` | Not built: they belong to the code stage and social write. `layout-mode-probe`, `--uitest-window`, `--uitest-window-cycle`, `--uitest-no-auto-review` and `HANDSTRUDEL_TEST_OPEN_URL` exist. | 4.6 |
| Fixtures `loop.wav`, `surface.handstrudel-instrument`; fixture server serves a second, wide clip | Committed: `phone-clip.mp4`, `phone-thumb.jpg`, `wide-clip.mp4`. The fixture server is unchanged and serves one clip. Home adds the loop fixture, social the instrument fixture and the second clip, when they write the shots that need them (send the files and the server change to the integrator: they are frozen, 5.1). | 4.6 |
| Six UI-test call sites switched to `openAccountSetting` | The two in `HandStrudelUITests.swift` are switched (L2253 to `waitForAccountSettings`, L3366 to `openAccountSetting`). The four in `PushNotificationUITests.swift` and `ModerationUITests.swift` are social's own files and are left to social, who writes the list. | 3.1, 5.1 |
| `testModeChangesKeepState` reads the feed and stage probes | The core test checks what exists: the selected destination and a running session survive a window resized across 640 pt and a rotation, and the rail and the bar swap. The assertions on the feed's clip, the search text and `stage-layout-probe` are added by social and stage in their own smoke-test files. | 4.8 |
| iPad job also runs the unit tests and the seven UI tests | The unit tests and the seven UI tests run on iPhone 16 in "Build & Test", as before. On iPad the "Screenshots" job runs `IPadSmokeTests` and the screenshot suite. The layout unit tests are pure functions, so the device does not matter. | 4.7 |
| Branches `ipad/native-stage`, `-social`, `-home` created by the foundation (F6) | Not created. Each workstream agent creates its own from the head of `ipad/native` with its first push. | 4.1 |
| A take is left alone when its region is the whole window and no wider than 0.5625 (9:16) | The limit, `TakeFramer.widestPlainAspect`, is 0.565. The unit test of "every iPhone" found that a 320 x 568 window (an iPhone in Display Zoom) is 0.5634 and would have been letterboxed. | 2.7 |

## 0. Words used in this document

| Word | Meaning |
|---|---|
| window | The app's one `UIWindow`. On iPad it can be any size from 320 x 480 pt up to the full screen. |
| layout mode | One of `compact`, `regular`, `wide`. Chosen from the window's width and horizontal size class (section 1.4). Never from the device model. |
| "regular width" | `regular` or `wide`. |
| stage | The view shown while a session is running (`performanceView`, `App/ContentView.swift` L1127-1493). |
| stage container | The whole rectangle the stage view gets (the window, edge to edge). |
| canvas | The rectangle inside the stage container where the camera picture and the play surface are drawn. Camera, hand skeleton, wheels, lanes and touch layers all use exactly this rectangle. |
| chrome | Where the stage buttons sit: `bars` (top and bottom, as on iPhone) or `rails` (left and right of the canvas). |
| take | One recorded video. |
| take region | The part of the window that ends up in the take. |
| integrator | The one agent that merges workstream branches into `ipad/native` and is the only editor of frozen files (section 5.1). |
| inspector | The 380 pt column on the trailing edge of the Feed tab in regular width that shows comments, a creator, a sound or an instrument beside the playing clip (3.3). |
| covered | The feed is covered when anything is presented over it: a sheet, a full-screen cover, a share popover, a dialog. The inline inspector does not cover it. |
| Gate A | The first four items of the device checklist (6.3): camera rotation and mirroring, and what ReplayKit really captures. |

The rule for iPhone: in `compact` mode the app looks and behaves exactly as it does at `487962a`. The only exceptions are the eight items in section 1.12. If a change in this spec would alter compact mode and is not in 1.12, the spec is wrong there: stop and ask the integrator.

## 1. Decisions

### 1.1 Device family and build settings

| Setting | Today (checked) | Decision |
|---|---|---|
| `TARGETED_DEVICE_FAMILY`, app target | `1` (`project.pbxproj` L943 Debug, L1102 Release) | `"1,2"` in both configurations. Test targets already have `"1,2"`. |
| `IPHONEOS_DEPLOYMENT_TARGET` | `16.0` | Stays `16.0`. Anything newer is behind `if #available`. |
| `UIRequiresFullScreen` | `true` (`Info.plist` L74-75) | Key removed. |
| `UISupportedInterfaceOrientations` | portrait only (L76-79) | Unchanged. This is what iPhone keeps. |
| `UISupportedInterfaceOrientations~ipad` | missing | Added: `Portrait`, `PortraitUpsideDown`, `LandscapeLeft`, `LandscapeRight`. |
| `UIApplicationSceneManifest` | missing | Added with `UIApplicationSupportsMultipleScenes = false`. No scene configurations. |
| `UIApplicationSupportsIndirectInputEvents` | missing | Added, `true`. |
| `UIDesignRequiresCompatibility` | `true` (L70-71) | Unchanged. |
| `UILaunchScreen` | empty dict (L72-73) | Unchanged. |
| App icon | one universal 1024 px image | Unchanged. No iPad icon work. |
| Entitlements | no multitasking-camera key | Unchanged in this release (see 1.10, shell question 10). |
| `project.yml` (stale XcodeGen file) | portrait only, full screen, family `"1"` | Updated to match the four rows above so a regeneration cannot undo the work. Its header already says the `.xcodeproj` is the source of truth; keep that. |

### 1.2 Orientations

- iPhone: portrait only, as today. Upside-down and landscape stay off. Nothing rotates.
- iPad: all four orientations, on every screen including the stage and during a take (with the lock in 2.7).
- No view may read `UIDevice.current.orientation` or `userInterfaceIdiom` to choose a layout. Layout comes from the size of the container and the layout mode. Two idiom checks are allowed, and neither changes a layout: wording (`DeviceCopy.name`, 4.4) and whether the system overlays stay hidden outside a session (4.5).

### 1.3 Multitasking and window sizes

- Supported: full screen, Split View (all ratios), Slide Over, Stage Manager, and iPadOS 26 freely resizable windows.
- One window only. A second window is not offered (reason in 1.10).
- Smallest window the app must handle: **320 x 480 pt**. 320 pt is the Split View and Slide Over width on 11-inch class iPads. It is also the width of an iPhone in Display Zoom (320 x 568 and 320 x 693), so the compact layouts already run at 320 pt wide today; what is new on iPad is the 480 pt height. Compact layouts must be checked at 320 x 480.
- The app asks the system for that minimum: `windowScene.sizeRestrictions?.minimumSize = CGSize(width: 320, height: 480)`, set once from the root view through `WindowReader` (4.4). No maximum is set.
- Largest size to check: 1376 x 1032 pt (13-inch iPad Pro, landscape).
- When the window changes size while something is on screen: sheets stay up; popovers and inline side panels close if the new layout mode is `compact` (they are not re-presented as sheets); a presentation keeps the style it opened with (a sheet stays a sheet when the window grows); a running take follows the rule in 2.7. What survives a change of mode is listed in 1.5.

### 1.4 Layout modes

One pure function decides the mode. It is the only place these numbers live.

```swift
static func mode(width: CGFloat, horizontalSizeClass: UserInterfaceSizeClass?) -> LayoutMode {
    guard horizontalSizeClass == .regular, width >= 640 else { return .compact }
    return width >= 1000 ? .wide : .regular
}
```

| Mode | Rule | Typical windows |
|---|---|---|
| `compact` | size class is compact, or width < 640 | every iPhone; Slide Over (320, 375); Split View thirds; half split on 11-inch (590); two-thirds split in portrait (504, 639) |
| `regular` | size class regular and 640 <= width < 1000 | iPad mini portrait (744); 11-inch portrait (820, 834); half split on 13-inch landscape (678); two-thirds split in landscape (782-981) |
| `wide` | size class regular and width >= 1000 | every iPad in landscape full screen (1133-1376); 13-inch portrait (1024, 1032) |

Two more rules:

1. The mode chooses navigation and presentation style. Column counts inside a container come from that container's own width (adaptive grid items or a width check), because a sheet or side panel is much narrower than the window.
2. The stage adds one test of its own: chrome is `rails` when the mode is not `compact` and the stage container is wider than it is tall; otherwise `bars` (2.1).

In section 3, "regular, portrait" means mode `regular`, and "regular, landscape" means mode `wide`. A 13-inch iPad in portrait is `wide` and gets the landscape column of every screen whose layout depends only on width.

Shared numbers (`LayoutMetrics`, 4.3):

| Name | Value (pt) | Used for |
|---|---|---|
| `navRailWidth` | 88 | leading navigation rail |
| `windowControlsClearance` | 52 | blank space at the top of any leading-edge chrome in regular width, so iPadOS 26 window controls never sit on a button |
| `readableWidth` | 640 | single-column text, forms and lists |
| `sidePanelWidth` | 380 | stage settings panel, feed inspector |
| `homeTrailingColumn` | 400 | Music home second column |
| `accountLeadingColumn` | 340 | Account profile and settings column |
| `stageRailWidth` | 96 | each stage rail |
| `gutter` | 16 compact, 24 regular, 32 wide | outer horizontal padding |
| `minHitTarget` | 44 | smallest control in regular width |
| `pickerPopover` | 400 x 560 | instrument, progression, scale pickers; loops and presets on stage |
| `smallPopover` | 360 x 460 | appearance picker |
| `editorPopover` | 420 x 600 | custom scale editor |
| `renamePopover` | 360 x 200 | draft name editor |

### 1.5 Navigation model

The three destinations stay as they are: `Destination.feed`, `.music`, `.account` (`App/ContentView.swift` L41 area). One `@State var destination` remains the single source of truth.

| | Compact | Regular and wide |
|---|---|---|
| Chrome | Today's bottom pill bar, `destinationTabs(overVideo:)` (L543-598), max width 520, unchanged. On the Feed tab it is still drawn by `FeedView` through its `navigation:` closure so it looks identical. | A leading rail, `NavRail`, 88 pt wide, full height, drawn as an overlay on the leading edge while the content gets 88 pt of leading padding (4.5; the view tree is the same in every mode). The bottom bar is not drawn. `FeedView` receives an empty `navigation:` view and uses 0 for the navigation overlay height (today's default is 66, `Social/FeedView.swift` L79). |
| Items | icon + label | Three buttons, each 64 x 64 pt (icon 22 pt, label 11 pt), 8 pt apart, starting 52 pt (`windowControlsClearance`) below the top safe area. Selected item: a rounded rectangle (radius 18) filled with `palette.accent` at 18% opacity, icon and label in the accent colour. |
| Identifiers | `tab-feed`, `tab-music`, `tab-account`; container label "Main navigation", container identifier `nav-bar` | The same button identifiers and label, so UI tests work in both. The container identifier is `nav-rail`, so a test can tell which chrome is drawn. |
| Hidden when | session running, feed full screen | The same two conditions hide the rail. |
| Keys | none | Cmd-1, Cmd-2, Cmd-3 (also work in compact). |

Why a custom rail and not `TabView.sidebarAdaptable`: that API needs iOS 18, the app supports iOS 16, and the app already draws its own bar from the same enum. Why a rail and not a wide sidebar: there are only three destinations; a 240 pt sidebar would be mostly empty.

Mapping when the window changes mode: the same `destination` value drives both chromes and the view tree has the same structure in every mode (4.5). These survive a change of mode in either direction: the selected tab, every open sheet, the feed's current clip and its playback position, a running session and the stage's state. Not promised: the scroll offset of Music home and of Account when the window crosses 1000 pt (their columns are rearranged), and popovers and inline panels when the window becomes compact (1.3). `IPadSmokeTests.testModeChangesKeepState` checks the first list (4.8).

### 1.6 Presentation rules

"Form sheet" means a normal `.sheet` plus `adaptiveSheetSizing(.form)` (4.4): 540 pt wide on iOS 18 and later, the system page sheet on iOS 16 and 17. "Page sheet" means `.sheet` with `adaptiveSheetSizing(.page)`.

| Screen (where presented) | Compact: today | Regular and wide |
|---|---|---|
| Stage settings, `ControlSheet` (ContentView L1483-1492) | sheet, `[.large]`, engine paused while open | Inline trailing panel 380 pt wide beside the live canvas, engine keeps running, when `StageLayout.panelPresentation == .inline` (2.1). Otherwise the same sheet as compact. |
| Presets on stage, `SoundSetupsView` (button `studio-presets-button`, ContentView L1597; today it sets the same `showSetups` flag as Music home, and the sheet at L260-277 branches on `engine.isRunning`) | sheet, engine paused | Popover 400 x 560 anchored to `studio-presets-button`. Engine keeps running. Presented by `stagePresentations` from `stageUI.showPresets` in every width (4.2). |
| Loops on stage, `LoopShelfView` (button `stage-loop-shelf`, L2123; today the shared `showLoops` sheet, L255-259) | sheet `[.large]` | Popover 400 x 560 anchored to `stage-loop-shelf`. Presented by `stagePresentations` from `stageUI.showLoops` in every width (4.2). |
| Learn song picker (L1477) | sheet | Form sheet. |
| Make an instrument panel (L1415-1419) | inline at the bottom of the stage | Inline, bottom centre of the canvas, max width 520. |
| Review take (`reviewingDraft` sheet, L312-326) | sheet, engine paused | Page sheet, two columns (3.2), engine paused. |
| Private drafts (L250) | sheet, list pushes editor | Page sheet. `wide`: list 320 pt + editor side by side. `regular`: push, as compact. |
| Draft name editor (`PrivateDraftNameEditor`) | as today | Popover 360 x 200 anchored to `rename-private-draft`. |
| Post composer | sheet | Form sheet. |
| Change sound (`soundsSheet`, StartOverlayView L92-96) | sheet `[.large]` | `wide`: no sheet; the same content is the trailing column of Music home. `regular`: form sheet. |
| Instrument, progression and scale pickers (StartOverlayView L190/196/202, ControlSheetView L69/74/79) | sheet on top of a sheet | Popover 400 x 560 anchored to the row that opened it. Every popover's height is `min(its height, window height - 80)` and its content scrolls. |
| Custom scale editor (StartOverlayView L997) | sheet | Popover 420 x 600 anchored to the row or the "New scale" button. |
| Appearance (`StudioThemePicker`) | sheet | Popover 360 x 460 anchored to its trigger. |
| Loops, Presets, My instruments from Music home | sheets | Form sheets. |
| Store and every paywall | sheet | Form sheet. Plan cards two across when the sheet content is at least 500 pt wide. |
| Every share action (list in 4.4) | `.sheet { ShareSheet(...) }` | `UIActivityViewController` shown as a popover anchored to the control that was tapped (`sharePresenter`, 4.4). The completion handler is kept. The two `ShareLink` call sites (ProfileView L345, SoundPageView L220) anchor themselves and do not change. |
| Every `confirmationDialog` (list in 4.4) | action sheet from the bottom | Popover anchored to the control that was tapped. The modifier sits on that control, or, when the control is a `Menu` item or one of many rows sharing one state, on an invisible view laid over it by `anchoredPresentation` (4.4). iPhone still shows the same action sheet. |
| Feed: comments, sound page, creator profile, instrument detail (FeedView L252-294) | sheets with today's detents | Inspector: a trailing column 380 pt wide beside the playing clip, when the feed content is at least 700 pt wide; otherwise form sheets. In `wide` the inspector is open by default on comments. Full contract in 3.3. |
| Feed: source detail (`sourceVideo`, a second player) | sheet | Form sheet; the feed pauses. Never shown in the inspector. |
| Feed: search, saved, activity, challenge takes, remixes, challenge a friend, sign in | sheets | Form sheets. |
| Profile clip player (ProfileView L160) | `fullScreenCover` | `fullScreenCover`, video drawn with the feed stage rule (3.3). |
| Account settings (gear `Menu`, ProfileView L206-233, six sheets) | menu, then a sheet | A settings list in the Account leading column with every item the gear menu has, including Sign out and Delete account (3.1). Each row opens its existing screen as a form sheet or runs its existing action. The gear menu is hidden in regular width. |
| Sign in, profile setup, edit profile, blocked users, notifications, usage analytics | sheets | Form sheets, content max width 420 (sign in) or 640. |
| Moderation | sheet | Page sheet. |
| Invite reward sheet (InviteRewards L666-717) | sheet | Form sheet. |
| SharePlay invitation (ContentView L332) | sheet | Form sheet. |
| Alerts | alerts | Unchanged. |
| Update banner, update-required blocker | overlays | Banner max width 520, centred at the top. Blocker content max width 420. |

In regular width a picker never opens as a sheet on top of a sheet: a picker opened from a sheet, a popover or the inline panel is a popover. A second sheet above a sheet is allowed only for these, which are whole tasks and not pickers: the post composer and sign in above Review take or Private drafts; the Store or a paywall above anything; comments above the profile clip player or a deep-linked performance. Nothing opens a third sheet.

### 1.7 Pointer

| Element | Effect |
|---|---|
| Nav rail items, stage rail buttons, toolbar buttons, list rows, settings rows, menu labels | `.hoverEffect(.highlight)` through `hoverHighlight()` (4.4) |
| Cards: instrument cards, clip tiles, song cards, plan cards, daily sound card, library shortcut tiles | `.hoverEffect(.lift)` through `hoverLift()` |
| Record button, Start button | `.hoverEffect(.lift)` |
| Wheels, lanes, drum zones, instrument surface zones | No hover effect. A pointer click or click-drag plays exactly like a finger (the touch layers already receive pointer touches once `UIApplicationSupportsIndirectInputEvents` is true). |
| Feed paging | A two-finger trackpad scroll or a mouse wheel moves one clip per gesture and always comes to rest on a clip (3.3). |
| Secondary click (context menu), regular width only | Loop shelf row: Rename, Share, Delete. Scale row: Edit, Delete. Saved list row: Remove. Draft row: Rename, Delete. Preset row: keeps today's menu. Own clip tile on Account: Share, Delete. |
| Text fields | Standard I-beam; nothing custom. |

Hover effects are added in every width. They do nothing without a pointer, and they never change where a tap lands (`hoverHighlight()` sets only the hover shape, 4.4). Context menus are added only in regular width so iPhone long-press behaviour does not change.

### 1.8 Keyboard shortcuts

One command has one key. Cmd-R is Record on the stage; refreshing the feed is Cmd-Shift-R. (The shell audit proposed Cmd-R for record and the feed audit proposed Cmd-R for refresh. Record wins the plain key because it is the app's main action and two menu items cannot share a key.) Cmd-. is the system's cancel key on iPad and Mac, so it is never given to a command of its own: it does exactly what Escape does.

| Key | Action | Active when |
|---|---|---|
| Cmd-1 / Cmd-2 / Cmd-3 | Feed / Music / Account | no session running |
| Cmd-, | Settings: opens stage settings when a session is running; otherwise goes to the Account tab | always |
| Cmd-O | Open Instrument... (file importer for `.handstrudel-instrument`) | no session running |
| Return | Start session. It is only the default action of `start-button` (`.keyboardShortcut(.defaultAction)`); the menu item has no key. | Music home visible, no sheet or popover open, no text field focused |
| Left / Right arrow | previous / next instrument in the home carousel | Music home visible, plain-key rule below |
| Cmd-R | Record take: start countdown, or stop the take | session running |
| Cmd-L | Record loop: start or stop | session running, no take in progress |
| Cmd-Shift-L | Loops | session running, no take in progress |
| Cmd-Shift-P | Presets | session running, no take in progress |
| Cmd-I | Make an instrument | session running, feature available |
| Cmd-] / Cmd-[ | next / previous camera filter | session running |
| Cmd-K | Randomize sound (what a shake does today) | session running, no take in progress |
| Cmd-Shift-E | End session | session running, no take, no countdown, no loop being recorded |
| Escape or Cmd-. | In this order: close the top popover, sheet or inline panel; else cancel a record countdown; else leave feed theater mode. It never ends a session and never stops a take. | always |
| Cmd-Down / Cmd-Up | next / previous clip (the keys of the two menu items) | Feed visible and not covered |
| Down or J / Up or K | next / previous clip | Feed visible, plain-key rule below |
| Space | play / pause | same |
| M | mute / unmute (`feedMuted`) | same |
| L | like | same |
| C | comments: opens the inspector or the sheet; focuses the composer when the inspector is already open | same |
| F | theater mode on / off | same |
| Cmd-F | Search | Feed visible |
| Cmd-Shift-R | Refresh feed | Feed visible |
| Cmd-Shift-S | Share clip... | Feed visible |
| Cmd-Return | send (comment composer, post composer "Post") | that field or sheet focused |

Plain-key rule. Keys without a modifier (arrows, J, K, Space, M, L, C, F) are never menu shortcuts. They are hidden buttons made with `plainKey(_:enabled:perform:)` (4.4) inside the screen that owns them, and they are off whenever any of these is true: a sheet, popover or dialog is open; a text field has focus; `UIFocusSystem.focusSystem(for: window)?.focusedItem` is not nil. The last test is how the app notices Full Keyboard Access and Tab-key focus (there is no public flag for either), so Space, Tab and the arrows keep their system meaning there.

Not in this release: playing notes from the keyboard, and a Delete key for list rows (the lists have no selection). Both are follow-ups.

Every sheet's Done, Cancel or Close button gets `.keyboardShortcut(.cancelAction)` so Escape and Cmd-. close it.

### 1.9 Menu bar

Built with SwiftUI `.commands` on the `WindowGroup` (`AppCommands`, 4.5). iPadOS 26 shows it as a menu bar; earlier versions show the same items in the Cmd-hold shortcut list; on a Mac it is the app's menu bar. Items are disabled when the "active when" column in 1.8 is false. Every key that appears in a menu has the Cmd modifier.

| Menu | Items (key) |
|---|---|
| App menu | Settings... (Cmd-,), Store... |
| File | Open Instrument... (Cmd-O) |
| Go (new) | Feed (Cmd-1), Music (Cmd-2), Account (Cmd-3) |
| Stage (new) | Start Session (no key), Record Take / Stop Recording (Cmd-R), Record Loop / Stop Loop (Cmd-L), Half-Speed Recording (toggle, no key), divider, Loops (Cmd-Shift-L), Presets (Cmd-Shift-P), Make an Instrument (Cmd-I), divider, Next Filter (Cmd-]), Previous Filter (Cmd-[), Randomize Sound (Cmd-K), divider, End Session (Cmd-Shift-E) |
| Feed (new) | Next Clip (Cmd-Down), Previous Clip (Cmd-Up), Play/Pause (no key), divider, Search (Cmd-F), Refresh Feed (Cmd-Shift-R), Share Clip... (Cmd-Shift-S), Theater Mode (no key) |

### 1.10 Hard questions from the audits, answered

Shell and home audit:

| # | Question | Answer | Reason |
|---|---|---|---|
| 1 | Navigation shell in regular width | Custom leading rail from the existing `Destination` enum; bottom bar in compact. | Works on iOS 16, keeps one source of truth, three items do not need a sidebar. Revisit the system tab bar when the minimum is iOS 18. |
| 2 | Stage settings | Inline trailing panel beside the live stage in regular width; sheet in compact. | On iPad the point of settings is to hear and see the change while playing; a sheet covers the stage and pauses the engine. |
| 3 | Orientation | iPhone portrait only; iPad all four. | iPhone unchanged; iPad multitasking requires all four. |
| 4 | Multiple windows | Single scene, stated in the manifest. | One camera, one audio engine, one screen recorder; two windows would fight over all three. |
| 5 | Shape of a take | Always a portrait frame for the phone feed (2.7). | The feed is portrait and most viewers are on phones. |
| 6 | Home layout | Two columns in `wide`; one 640 pt column in `regular`. | Uses the width without stretching controls. |
| 7 | Pickers and paywalls | Pickers are popovers in regular width; the paywall is the only sheet allowed above another sheet. | Removes sheet-on-sheet without changing picker internals, so the stage and home workstreams do not depend on each other. |
| 8 | Escape on the stage | Closes the top panel, then cancels a countdown; never ends the session, never stops a take. | A stray key press must not lose a performance. |
| 9 | Compact widths on iPad | Treated exactly like iPhone. Minimum window 320 x 480. | One compact layout to maintain; 320 is forced by the system, so it is the real minimum (the audit's 375 x 600 cannot be guaranteed). |
| 10 | Camera while multitasking | Allowed where the session reports support (the code already turns it on, `Engine/HandTrackingManager.swift` L210-212). Where it is not supported the stage falls back to touch with a clear banner. No entitlement change now. | The entitlement needs a signing change CI cannot check (`CODE_SIGNING_ALLOWED=NO`). It is a follow-up after the device checklist records which iPads report support. |
| 11 | `UIDesignRequiresCompatibility` | Keep `true`. | Dropping it restyles every iPhone screen; out of scope. |
| 12 | Deployment target | Stay on 16.0. | No user is dropped; newer APIs are behind availability checks. |
| 13 | Account settings | A settings list in the Account leading column in regular width, built from the same array of items as the iPhone gear menu, so nothing (Sign out, Delete account, the legal links) can be in one and missing from the other. Each row opens a form sheet or runs its action. Gear menu on iPhone. | One level of presentation, no new container shared between two workstreams, and account deletion stays reachable on every device, which App Review requires. |

Stage audit:

| # | Question | Answer | Reason |
|---|---|---|---|
| 1 | What an iPad take contains | The take region (2.7), reframed after capture, in the background while the review sheet is already open, into a 720 x 1560 portrait video with a blurred fill above and below when the region is wider than 9:16. iPhone takes are untouched. | Keeps the whole wheel visible and fills a phone screen without the feed cropping it. |
| 2 | Rotation and resize during a take | Rotation is locked from countdown to stop where the system allows it; if the stage container still changes size, the take stops cleanly, is kept as a draft, and a notice says why. | A take with two different framings cannot be reframed. |
| 3 | Extreme window shapes | The canvas aspect is clamped to between 0.42 and 4:3; the rest of the container is black. Minimum window 320 x 480. | Below 0.42 the camera crop leaves too little of the picture; above 4:3 the camera would be cropped top and bottom. 0.42 is below every iPhone screen so no iPhone is affected. |
| 4 | HUD placement | Rails when the container is wider than tall in regular width; bars otherwise. In bars chrome the canvas is inset by the bars when the window is too short for its width, so a wheel never sits under a bar (2.1). Decided from size. | Keeps the buttons off the wheel in landscape. |
| 5 | Settings container | Our own trailing column, not `.inspector`. Presets and Loops are popovers. | `.inspector` needs iOS 17 and its width is not ours to compute; the stage layout must be a pure function we can unit-test. |
| 6 | Camera rotation | Applied on the capture connections using the interface orientation (iOS 17+: `RotationCoordinator.videoRotationAngleForHorizonLevelPreview`; iOS 16: `videoOrientation` from the window scene, re-read on size changes and on device-orientation notifications). Not the gravity-based capture angle. | Buffers must arrive upright relative to what is on screen, or landmarks do not match the picture. |
| 7 | Center Stage | The app takes control and turns it off when the capture session is configured. Nothing is restored afterwards. | Center Stage moves and zooms the picture, which moves the hands relative to the wheel. The control mode belongs to this app only, so there is no setting of the user's or of another app to put back. |
| 8 | Wheel size | Fills the canvas; labels scale; no cap. | A capped wheel would leave the large screen unused. |
| 9 | Keyboard on stage | Transport shortcuts and menu now; note keys later. | Note keys need a per-mode mapping design. |
| 10 | Scenes | Single scene; the stage finds its own window from its view (`WindowReader`). | No `connectedScenes.first` assumptions. |
| 11 | iPads with the camera on the short edge | Nothing special. The wheel stays centred; no hint. | The mapping is correct either way and the app has no size-based way to know where the camera is. On the device checklist. |
| 12 | Feed handling of non-phone videos | Every player fits a clip over a blurred fill when its shape differs too much from the viewport (3.3). | Safety net for takes that could not be reframed and for old clips. |

Feed audit:

| # | Question | Answer | Reason |
|---|---|---|---|
| 1 | Feed layout | A centred portrait video stage, as tall as the window and 9:19.5 wide, with controls grouped around it and a side column for detail. | Phone clips fill it exactly; nothing is cropped. |
| 2 | iPad takes on phones | Always posted as a portrait frame, plus the fit-over-blur rule. | See stage question 1. |
| 3 | Navigation | Rail in regular width; `FeedView` stops drawing the tab bar there. | See 1.5. |
| 4 | Comments, sound, creator, instrument | Trailing inspector 380 pt that keeps the video playing, when the content is at least 700 pt wide; open by default in `wide`. | On a large screen there is room to read comments while watching. |
| 5 | Sharing | One anchored presenter (`sharePresenter`, 4.4) that keeps the completion handler. | One place to get the popover anchor right; the feed needs the completion to count shares (`Social/FeedView.swift` L1846). |
| 6 | Account tab | Profile and settings in a 340 pt leading column, clips in an adaptive grid (`GridItem(.adaptive(minimum: 150, maximum: 220))`). | Fills the width; tiles stay near phone size. |
| 7 | Feed shortcuts | Table in 1.8. Refresh is Cmd-Shift-R. Single-letter keys are off while a text field has focus. | Avoids the Cmd-R clash with Record. |
| 8 | Scenes | Single scene. | As above. |
| 9 | Full screen button | Theater mode inside the window: rail, header and captions hidden, video fitted on black. | An iPad window cannot make itself full screen. |
| 10 | Content screens in tests | CI starts `scripts/notification-ui-fixture.mjs` with `FIXTURE_CLIP=ios/HandStrudel/Tools/fixtures/phone-clip.mp4` and passes its address as `SUPABASE_URL`, `MEDIA_BASE_URL`, `CLIP_MEDIA_BASE_URL`; CI creates iPad simulators (4.7). | The only offline way to reach feed, comments, sound page and a signed-in account. |

### 1.11 Audit claims checked in the code

All of these were confirmed at `487962a`.

| Claim | Where |
|---|---|
| App target is iPhone only | `project.pbxproj` L943, L1102 |
| Full screen and portrait only | `Info.plist` L74-79 |
| Camera connections pinned to portrait; rotation coordinator used only on Mac | `Engine/HandTrackingManager.swift` L239-243, L258-273 (`videoOrientation = runsOnMac ? .landscapeRight : .portrait`, L267) |
| `UIScreen.main.bounds` used for stage maths in four places | `Engine/HandTrackingManager.swift` L599 (DEBUG), `Engine/InstrumentSurfacePlayer.swift` L429, `Engine/GridModeController.swift` L14-15, `Engine/EngineController.swift` L1656 |
| Wheel maths undo only the horizontal camera crop | `Engine/ChordMelodyModeManager.swift` L211-220 (`visibleX`), L254-268 (`radialVector`, raw `y`) |
| Grid and drum lanes use raw `y` while the highlight is crop-corrected | `Engine/GridModeManager.swift` L92-100, `Engine/DrumModeManager.swift` L45-51, `App/ContentView.swift` L1872-1988 |
| `GridModeManager.videoAspect` / `screenAspect` are set but never read | `Engine/GridModeManager.swift` L89-90 |
| Engine uses 0.92 for Split and Scale wheels; drawing and touch use `geometry.radius` (1.0) | `Engine/ChordMelodyModeManager.swift` L254-268; `Views/SplitChordMelodyOverlayView.swift` L68, L77; `Views/SplitTouchOverlay.swift` L112 |
| Gesture distances are measured in unequal x and y units | `Engine/HandTrackingManager.swift` L369-410 |
| Watermark is a fixed-frame view on the first window of the first scene | `App/ContentView.swift` L2505-2510, `Engine/WatermarkManager.swift` |
| A take is the whole window, written straight to the draft file | `App/ContentView.swift` L2512, L2558 |
| Upload keeps the source aspect at 720 wide | `Social/VideoUploader.swift` L36, L177-181 |
| Composer preview assumes 9:19.5 | `Social/PostComposerView.swift` L80-83 |
| Settings sheet pauses the engine and closes with `dismiss()` | `App/ContentView.swift` L1483-1492, `App/ControlSheetView.swift` L239 |
| `FeedView` owns the tab bar overlay; defaults 100 / 66 | `Social/FeedView.swift` L49, L79 |
| Feed video fills the whole window unless full screen | `Social/FeedView.swift` L2152-2155 |
| Share sheets are wrapped in `.sheet` | `App/UIKitBridges.swift`; call sites in 4.4 |
| Two sharing managers are dead code with unanchored presenters | `Engine/LoopSharingManager.swift`, `Engine/iMessageManager.swift` have no references outside their own files |
| CI builds and tests on one iPhone 16 simulator only | `.github/workflows/ios.yml` |
| The gear menu is the only way to reach Sign out, Delete account, Blocked users, Moderation, the two legal links, the App Store review link and Get help | `Social/ProfileView.swift` L206-233; the alert at L125-129 tells the user to use "Get help in Account settings" |
| "Edit profile" is already a button in the profile header, outside the gear menu | `Social/ProfileView.swift` L273 |
| The stage's Presets and Loops buttons set the same two flags as Music home | `App/ContentView.swift` L1597 and L2123 (stage), L520-521 (home); sheets at L255-277 |
| The feed action rail is one fixed overlay in `FeedView`, not part of a collection-view cell; Share and More are `Menu`s | `Social/FeedView.swift` L145-150, L339-363, L2243-2374 |
| Feed playback pauses whenever one of its 13 sheet items is set; every sheet resumes through `onDismiss: resumePerformance` | `Social/FeedView.swift` L84-89, L215-294 |
| Two callers ask the player to fit, not fill, today | `Social/FeedView.swift` L1726 (detail player), L2154 (theater mode) |
| `ShareSheet` reports completion only on success, as `(() -> Void)?` | `App/UIKitBridges.swift` |
| `ControlSheet` closes itself in two places | `App/ControlSheetView.swift` L85 (after a Learn song is picked), L239 (Done) |
| `ContentView` has stored properties outside L39-152 | `@State` at L991, L1869-1870, L1992, L2171-2172; `private let drumLanes` L2002-2009 with the nested type `DrumLane` L1994-2000 |
| System overlays are hidden for the whole app | `App/HandStrudelApp.swift` L27 |
| Hand rotation is computed from raw buffer units | `Engine/HandTrackingManager.swift` L395-398 |
| Today's stage top bar needs about 390 pt (beat dots 43, title capsule about 120, chip, four 44 pt buttons, spacing) | `App/ContentView.swift` L1554-1624 |
| The `sound` deep link starts a session with that sound; it does not open the sound page | `App/ContentView.swift` L826-852 |
| In DEBUG a review sheet opens by itself when `HANDSTRUDEL_TEST_CLIP` is set | `App/ContentView.swift` L232-243 |
| The web test clip is 96 x 160, video only, 0.8 s; the fixture server sends no `width` / `height` | `tests/web/fixture.mp4`, `scripts/notification-ui-fixture.mjs` |
| The current workflow is one job of about 10.5 minutes (packages 66 s, build and test 8 min 52 s) | `.github/workflows/ios.yml`, run 47596388780 |

### 1.12 Intended changes in compact width (the complete list)

1. **Split and Scale wheel radius.** The engine uses `geometry.radius` (1.0) instead of 0.92 for the `.split` and `.scale` layouts, so a hand in the air triggers the ring it is drawn over. Wedge and ring boundaries for air hands move outward by 8.7%. Touch is unchanged. `.radial` keeps 0.92. `GEOM` in `promo/lib/choreo.mjs` is updated in the same commit (project rule).
2. **Clips of another shape.** In every player that fills (crops) today, a clip whose aspect ratio divided by the viewport's is outside 0.80 to 1.25 is shown fitted over a blurred fill instead of cropped. Phone-shaped clips on phone screens are inside that range (including 9:16 clips, and phone clips on a 375 x 667 screen), so they look exactly as today. Players that fit on black today (the detail player and theater mode) keep doing that.
3. **Post composer preview** uses the clip's real aspect instead of 9:19.5. Identical for phone takes.
4. **Camera interruption wording.** When the camera is taken away because another app is on screen (iPad only in practice) the banner says so (2.2).
5. **Hover effects and keyboard shortcuts** exist in every width. They do nothing without a pointer or a hardware keyboard.
6. **Instrument files can be dropped** onto the window in every width.
7. **Dead code removed:** `Engine/LoopSharingManager.swift`, `Engine/iMessageManager.swift`.
8. **Stage top bar below 375 pt wide.** The condensed top bar of 2.5 is used: no title capsule, no beat dots, the instrument chip as an icon, Presets and SharePlay inside a More menu. Today's bar needs about 390 pt and is squeezed at 320. This reaches iPhones in Display Zoom (320 pt wide) as well as narrow iPad windows. Every iPhone at its standard zoom is 375 pt or wider and keeps today's bar untouched.

Not changes, because the result on every iPhone is identical to today: where `confirmationDialog` modifiers are attached (iPhone shows the same action sheet); finding the window from the view (same window); routing lane and wheel maths through the shared projection (identical when the camera is only cropped left and right, which is always the case on iPhone: video 0.75 against screens of 0.46 to 0.56); the aspect factors in `makeHandData` (both are 1 for a 0.75 buffer); the watermark scale (exactly 1 when a take is not reframed, which is every iPhone take); the bar bands of 2.1 (no iPhone window is short enough for its width, checked for every iPhone size including Display Zoom); the background reframe (never scheduled when the plan is `.none`); Center Stage control (applied only when the camera format supports Center Stage).

### 1.13 Release rule and the Mac

- `ipad/native` is not merged into a release branch until the whole device checklist in 6.3, Gate A first, has passed on a real iPad. CI cannot see a camera or a ReplayKit capture, and iPad support cannot be taken away again in a later update once a version with it has shipped.
- The 13-inch key screenshots (6.2) are the source for the App Store iPad screenshots.
- The Mac. Today the app is offered to Apple silicon Macs as "Designed for iPhone" and has Mac-only camera code (`Engine/HandTrackingManager.swift` L191-205, L239-243; rotate-camera control at ContentView L2807-2808). With device family `1,2` the Mac runs the iPad version in a resizable window instead. It gets the regular-width layouts by the same size rules; no Mac-specific layout is written. What is kept and what is adjusted is in 2.2 item 7. The Mac pass is the last-but-one item of the device checklist; if nobody can run it, or it fails, the release owner unticks Mac availability in App Store Connect for this version instead of holding the iPad release.

## 2. The stage

### 2.1 Stage layout: one pure function

All stage geometry comes from `StageLayout.make` in the new file `Engine/StageLayout.swift`. The stage view calls it whenever its size, safe area, layout mode or panel state changes, and hands the result to the engine with `engine.updateStageLayout(_:)`. Nothing on the stage reads the screen size. The container size and safe area passed in are measured with the software keyboard ignored (4.3), so the keyboard never moves or resizes the canvas.

```swift
struct StageLayout: Equatable {
    enum Chrome { case bars, rails }
    enum PanelPresentation { case inline, sheet }
    enum Surface { case wheel, full }          // wheel: radial, split, scale layouts; full: everything else

    static let railWidth: CGFloat = 96
    static let panelWidth: CGFloat = 380
    static let topBarBand: CGFloat = 64        // height of the top bar with its padding
    static let bottomBarBand: CGFloat = 110    // height of the bottom controls with their padding

    var container: CGSize                      // the stage view, edge to edge
    var chrome: Chrome
    var barsOverCanvas: Bool                   // bars chrome with the bars drawn on top of the canvas (every iPhone)
    var panelPresentation: PanelPresentation   // how settings would open right now
    var panelOpen: Bool                        // true only for an open inline panel
    var canvas: CGRect                         // in container coordinates
    var topBar: CGRect                         // bars chrome: band for the top bar; .zero in rails chrome
    var bottomBar: CGRect                      // bars chrome: band for the bottom controls; .zero in rails chrome
    var leadingRail: CGRect                    // .zero in bars chrome
    var trailingRail: CGRect                   // .zero in bars chrome
    var panel: CGRect                          // .zero unless panelOpen
    var laneTop: CGFloat                       // fraction of canvas height kept clear above lanes
    var laneBottom: CGFloat                    // fraction kept clear below lanes
    var scale: CGFloat                         // size factor for labels, dots and strokes
    var barMaxWidth: CGFloat                   // max width of top and bottom bars in bars chrome
    var condensedTopBar: Bool                  // bars chrome and container narrower than 375 pt (2.5)
    var railOverflow: Bool                     // rails chrome and container shorter than 600 pt (2.5)

    static func make(container: CGSize, safeArea: EdgeInsets, mode: LayoutMode, panelOpen: Bool) -> StageLayout
    static let phone = make(container: CGSize(width: 390, height: 844), safeArea: .init(), mode: .compact, panelOpen: false)
}
```

Rules, in order:

1. `chrome = .rails` if `mode != .compact` and `container.width > container.height`; otherwise `.bars`.
2. Available rectangle `avail`: the whole container. In rails chrome, remove `96 + safeArea.leading` from the left and `96 + safeArea.trailing` from the right.
3. `panelPresentation = .inline` if `mode != .compact` and `avail.width - 380 >= 320`; otherwise `.sheet`.
4. If `panelOpen` and presentation is `.inline`: the panel is the last 380 pt of the container on the trailing side, full height; in rails chrome the trailing rail sits just left of it; `avail.width -= 380`.
5. Bar bands, bars chrome only. Let `top = safeArea.top + 64` and `bottom = safeArea.bottom + 110`. If `avail.height - avail.width < 2 * max(top, bottom)`, a wheel centred in `avail` would reach under a bar. In that case remove `top` from the top of `avail` and `bottom` from its bottom, and set `barsOverCanvas = false`. Otherwise `avail` keeps its full height and `barsOverCanvas = true`: the camera runs edge to edge under the bars, as on iPhone. In rails chrome `barsOverCanvas = false` and the top and bottom are never inset.
6. Canvas: start with `avail`. If `avail.width / avail.height > 4/3`, set `width = floor(avail.height * 4/3)` and centre it horizontally. If the ratio is below `0.42`, set `height = floor(avail.width / 0.42)` and centre it vertically. Origins are rounded half up to whole points.
7. `topBar` and `bottomBar` (bars chrome): the width of `avail`, heights `top` and `bottom` from rule 5, at the top and bottom edges of the container. They overlap the canvas when `barsOverCanvas` and lie outside it otherwise.
8. `laneTop, laneBottom` = `0.15, 0.20` when `barsOverCanvas` (today's numbers); `0.10, 0.16` otherwise.
9. `scale = min(max(min(canvas.width, canvas.height) / 390, 1.0), 1.6)`. In compact mode `scale` is always exactly `1.0`.
10. `barMaxWidth` = `.infinity` in compact mode (bars run edge to edge as today); `min(720, avail.width - 32)` in regular-width bars chrome.
11. `condensedTopBar = (chrome == .bars && container.width < 375)`. `railOverflow = (chrome == .rails && container.height < 600)`.

The area of the container outside the canvas, bars, rails and panel is filled with black. There is one camera preview layer and it is not blurred or duplicated. Everything that draws or measures on the stage (camera, skeleton, play surface, touch layer, first-note coach, take region) uses the one `canvas` rectangle. There is no second "surface" rectangle.

Expected results. Safe area is zero unless the row gives one as top / bottom. These are also the unit test table.

| Container | Mode | Panel | Chrome | Bars over canvas | Canvas (x, y, w, h) | Panel presentation | Lanes | Scale |
|---|---|---|---|---|---|---|---|---|
| 390 x 844 (iPhone) | compact | closed | bars | yes | 0, 0, 390, 844 | sheet | 0.15 / 0.20 | 1.0 |
| 390 x 844, safe 59 / 34 | compact | closed | bars | yes | 0, 0, 390, 844 | sheet | 0.15 / 0.20 | 1.0 |
| 375 x 667 (iPhone SE) | compact | closed | bars | yes | 0, 0, 375, 667 | sheet | 0.15 / 0.20 | 1.0 |
| 320 x 568 (iPhone, Display Zoom) | compact | closed | bars | yes | 0, 0, 320, 568 | sheet | 0.15 / 0.20 | 1.0 |
| 834 x 1194 (11-inch portrait) | regular | closed | bars | yes | 0, 0, 834, 1194 | inline | 0.15 / 0.20 | 1.6 |
| 834 x 1194 | regular | open | bars | yes | 0, 57, 454, 1080 | inline | 0.15 / 0.20 | 1.16 |
| 744 x 1133 (mini portrait) | regular | open | bars | yes | 0, 134, 364, 866 | inline | 0.15 / 0.20 | 1.0 |
| 1194 x 834 (11-inch landscape) | wide | closed | rails | no | 96, 0, 1002, 834 | inline | 0.10 / 0.16 | 1.6 |
| 1194 x 834 | wide | open | rails | no | 96, 0, 622, 834 | inline | 0.10 / 0.16 | 1.59 |
| 1366 x 1024 (13-inch landscape) | wide | closed | rails | no | 96, 0, 1174, 1024 | inline | 0.10 / 0.16 | 1.6 |
| 1133 x 744 (mini landscape) | wide | closed | rails | no | 96, 0, 941, 744 | inline | 0.10 / 0.16 | 1.6 |
| 1000 x 480 (short wide window, rail overflow) | wide | closed | rails | no | 180, 0, 640, 480 | inline | 0.10 / 0.16 | 1.23 |
| 700 x 600 (Stage Manager) | regular | closed | rails | no | 96, 0, 508, 600 | sheet | 0.10 / 0.16 | 1.30 |
| 640 x 480 (smallest regular, rail overflow) | regular | closed | rails | no | 96, 0, 448, 480 | sheet | 0.10 / 0.16 | 1.15 |
| 700 x 720 (near-square window) | regular | closed | bars | no | 0, 64, 700, 546 | inline | 0.10 / 0.16 | 1.40 |
| 782 x 834 (two-thirds split, landscape) | regular | closed | bars | no | 0, 64, 782, 660 | inline | 0.10 / 0.16 | 1.6 |
| 782 x 834, safe 24 / 20 | regular | closed | bars | no | 0, 88, 782, 616 | inline | 0.10 / 0.16 | 1.58 |
| 590 x 834 (half split, 11-inch) | compact | closed | bars | yes | 0, 0, 590, 834 | sheet | 0.15 / 0.20 | 1.0 |
| 590 x 834, safe 24 / 20 (what the device gives) | compact | closed | bars | no | 0, 88, 590, 616 | sheet | 0.10 / 0.16 | 1.0 |
| 600 x 480 | compact | closed | bars | no | 96, 64, 408, 306 | sheet | 0.10 / 0.16 | 1.0 |
| 320 x 1100 (Slide Over) | compact | closed | bars | yes | 0, 170, 320, 761 | sheet | 0.15 / 0.20 | 1.0 |
| 320 x 480 (minimum, condensed top bar) | compact | closed | bars | no | 0, 64, 320, 306 | sheet | 0.10 / 0.16 | 1.0 |

No iPhone screen is narrower than 0.42 or wider than 4:3, so rule 6 never changes an iPhone. No iPhone triggers rule 5 either: with its real safe area, `height - width` is at least `2 * max(top, bottom)` on every iPhone size from 320 x 568 to 440 x 956 (the unit test lists all twelve). So on every iPhone `canvas` is the whole window and `barsOverCanvas` is true, as today.

### 2.2 Camera preview: rotation and mirroring

Files: `Engine/HandTrackingManager.swift`, `Views/CameraView.swift`, new `Engine/CameraOrientation.swift`.

Today `configureVideoConnection` (L258-273) sets `connection.videoOrientation = runsOnMac ? .landscapeRight : .portrait` on both the data output and the preview connection. That stays for iPhone (which never rotates). For iPad:

1. **Which angle.** The capture connections follow the interface orientation of the window, not gravity.
   - iOS 17 and later: create `AVCaptureDevice.RotationCoordinator(device: camera, previewLayer: previewLayer)` in `setupAndStart()` for every non-Mac device as well (today it is created only `if runsOnMac`, L239-243). Observe `videoRotationAngleForHorizonLevelPreview` by key-value observation. On each change, on the session queue, set `videoRotationAngle` on both the preview connection and the video data output connection (after checking `isVideoRotationAngleSupported`).
   - iOS 16: `CameraOrientation.videoOrientation(for: windowScene.interfaceOrientation)`, applied to both connections on the session queue. `handTracker.interfaceOrientationChanged(_:)` is called from three places, because no single signal covers every rotation on iOS 16: the stage view's `onAppear`; every change of the stage container size; and `UIDevice.orientationDidChangeNotification` (the stage calls `beginGeneratingDeviceOrientationNotifications()` while it is on screen and the matching `end...` when it leaves). The notification is needed for a 180 degree turn, which changes neither the size nor the size class. It is only a trigger: the handler never uses the device orientation. It re-reads `windowScene.interfaceOrientation` on the next run-loop turn and once more 0.6 s later, after the rotation animation, and applies the value if it changed.

   ```swift
   enum CameraOrientation {
       /// Name-for-name: portrait -> .portrait, portraitUpsideDown -> .portraitUpsideDown,
       /// landscapeLeft -> .landscapeLeft, landscapeRight -> .landscapeRight, unknown -> .portrait.
       static func videoOrientation(for interface: UIInterfaceOrientation) -> AVCaptureVideoOrientation
   }
   extension HandTrackingManager {
       func interfaceOrientationChanged(_ orientation: UIInterfaceOrientation)   // no-op on Mac and on iOS 17+
   }
   ```
2. **Mirroring.** Unchanged and explicit on both connections: `automaticallyAdjustsVideoMirroring = false`, `isVideoMirrored = true` for the front camera. Rotation is applied first, mirroring second, by AVFoundation; the app does no extra flipping.
3. **Buffers.** With the connection rotated, pixel buffers arrive upright for the current interface orientation: 360 x 480 in portrait (aspect 0.75) and 480 x 360 in landscape (aspect 1.333) with the `.medium` preset. The capture delegate already copies the buffer size into `videoWidth` / `videoHeight` (L413-465), so `videoAspect` follows by itself. The Vision request keeps orientation `.up`. The chirality swap for mirrored video stays.
4. **Preview layer.** `CameraPreviewView.layoutPreview()` keeps `resizeAspectFill` and sets the layer frame to the view's bounds. The Mac-only rotation transform stays Mac-only. `CameraView` is framed to exactly `layout.canvas`, so preview, skeleton and play surfaces share one rectangle.
5. **Center Stage.** Once, when the capture session is configured in `setupAndStart()`, on the session queue, and only if `camera.activeFormat.isCenterStageSupported`: set `AVCaptureDevice.centerStageControlMode = .app`, then `AVCaptureDevice.isCenterStageEnabled = false`, in that order (setting the flag while the mode is `.user` raises an exception). Nothing is remembered and nothing is restored when the session stops. The mode belongs to this app, and handing it back to `.user` between sessions would let Control Centre switch Center Stage on again before the next one.
6. **Camera taken away by multitasking.** `captureInterrupted(_:)` (L317) reads `AVCaptureSessionInterruptionReasonKey`. For `.videoDeviceNotAvailableWithMultipleForegroundApps` it sets a new published flag `interruptedByMultitasking = true` (cleared when the interruption ends) and `cameraIssue = .interrupted` as today. `CameraRecoveryBanner` shows "Camera pauses while another app is on screen. You can still play by touch." when the flag is set, and today's `.interrupted` text otherwise. The session resumes by itself when the interruption ends; the code keeps `isMultitaskingCameraAccessEnabled = true` where supported (L210-212).
7. **Mac (Apple silicon, running the iPad version).** When `ProcessInfo.processInfo.isiOSAppOnMac` is true, today's Mac path is kept as it is: the rotation coordinator created at L239-243, the software rotation of the preview, the fixed `.landscapeRight` connection orientation (L267) and the rotate-camera control (ContentView L2807-2808). New on the Mac are only three things: `interfaceOrientationChanged(_:)` returns at once; the capture delegate passes the live buffer aspect to `makeHandData` like everywhere else (a Mac camera delivers 4:3 buffers, so gesture strengths there become what the same hand gives on an iPhone, which is the intent); and `DeviceCopy.name` returns "Mac". The window uses the iPad layouts at whatever size the user gives it.

### 2.3 Landmarks to the screen: one projection

New file `Engine/StageProjection.swift`. It is the only place that undoes the aspect-fill crop of the camera picture. It replaces `ChordMelodyModeManager.visibleX`, the private maths in `HandCanvasView.visionToScreen` (`Views/HandOverlayView.swift` L79-90), `InstrumentSurfaceModeController.screenPoint` (`Engine/InstrumentSurfacePlayer.swift` L465-478), the crop correction in `noteGridOverlay` (`App/ContentView.swift` L1872-1988) and the body of `LearnLaneLayout.cameraLane`.

```swift
struct StageProjection: Equatable, Sendable {
    var videoAspect: CGFloat      // upright camera buffer, width / height
    var stageAspect: CGFloat      // canvas, width / height
    init(videoAspect: CGFloat, stageAspect: CGFloat)
    init(videoSize: CGSize, canvasSize: CGSize)

    /// Camera-normalised point (0...1, top-left origin, already mirrored) to canvas-normalised point.
    /// Results outside 0...1 are off the canvas.
    func stage(fromCamera p: CGPoint) -> CGPoint
    func camera(fromStage p: CGPoint) -> CGPoint
    /// Same as stage(fromCamera:) but in points inside a canvas of the given size.
    func point(fromCamera p: CGPoint, in canvasSize: CGSize) -> CGPoint
    static let identity = StageProjection(videoAspect: 1, stageAspect: 1)
}
```

Maths of `stage(fromCamera:)`:

- If `videoAspect >= stageAspect` (the picture is cropped left and right): `f = stageAspect / videoAspect`; `x' = (x - 0.5) / f + 0.5`; `y' = y`.
- Otherwise (cropped top and bottom): `f = videoAspect / stageAspect`; `x' = x`; `y' = (y - 0.5) / f + 0.5`.

How each piece uses it:

| Piece | File and function | Change |
|---|---|---|
| Engine inputs | `Engine/EngineController.swift` | New `private(set) var stageLayout: StageLayout = .phone`, `func updateStageLayout(_ layout: StageLayout)`, and `var stageProjection: StageProjection` built from `handTracker.videoWidth / videoHeight` and `stageLayout.canvas.size`. `updateLearnViewport(_:)` (L913-916) stays and is called with the canvas size. `configureWheelManager()` (L1638-1658) sets `manager.videoAspect` and `manager.screenAspect` from the projection instead of `UIScreen.main.bounds` (L1656) and is called again from `updateStageLayout`. |
| Wheels (radial, split, scale) | `Engine/ChordMelodyModeManager.swift` | `videoAspect` and `screenAspect` stay as the manager's inputs (existing tests set them). `visibleX(_:)` (L211-220) becomes `private func visible(_ x: Double, _ y: Double) -> (x: Double, y: Double)` built on `StageProjection`. `radialVector(x:y:)` (L254-268) uses the projected `y` (`dyUp = 0.5 - visible.y`). The wheel radius becomes `min(0.5 * screenAspect, 0.5) * fraction`, where `fraction` is `Self.radialRadiusFraction` (0.92) for `.radial` and `geometry.radius` for `.split` and `.scale`. Delete the unused `splitRadiusFraction`. |
| Chord and melody halves | same file, `xToZoneIndex`, `yToMelodyLane` (L224-231), `yToOctaveShift` | Use the projected point. Lane padding comes from a new `var lanePadding: (top: Double, bottom: Double) = (0.15, 0.20)`. |
| Grid | `Engine/GridModeController.swift` L14-15, `Engine/GridModeManager.swift` L92-100 | The controller projects the hand first and passes the projected `y`. Remove the `UIScreen` line and the two dead properties. `yToNoteIndex` uses `lanePadding`, default `(0.15, 0.20)`. |
| Drums | `Engine/DrumModeController.swift`, `Engine/DrumModeManager.swift` L45-51 | Same as grid. |
| Learn | `Engine/LearnModeManager.swift`, `LearnLaneLayout.cameraLane` | Body uses `StageProjection`; gains `top:` and `bottom:` parameters defaulting to `LearnLaneLayout.top` / `.bottom`. |
| Instrument surface | `Engine/InstrumentSurfacePlayer.swift` L429, L465-478 | Uses `engine.stageLayout` and `engine.stageProjection`; the play rectangle comes from the shared function in 2.4. |
| Hand skeleton | `Views/HandOverlayView.swift` L79-90 | `visionToScreen` calls `StageProjection.point(fromCamera:in:)` with the view's own bounds (the view is framed to the canvas). |
| Lane managers | all of the above | `engine.updateStageLayout` copies `laneTop / laneBottom` into every manager's `lanePadding`. |
| Demo script (DEBUG) | `Engine/HandTrackingManager.swift`, `DemoDirector.tick()` L599 and `hand(at:)` L651-657 | Uses `engine.stageLayout.canvas.size` and `StageProjection.camera(fromStage:)` instead of `UIScreen.main.bounds` and an x-only correction. |

Gesture strength and hand rotation (`HandTrackingManager.makeHandData(landmarks:)`, L369-410). Distances between landmarks, and the hand's rotation (`atan2(dy, dx)`, L395-398), are computed in normalised buffer units, so the same hand reads differently in a landscape buffer. The function gains a parameter and scales every difference before it is used:

```swift
static func makeHandData(landmarks: [HandLandmark], videoAspect: CGFloat = 0.75) -> HandData
// kx = max(1, videoAspect); ky = min(1, 1 / videoAspect)
// distance(a, b) = hypot((a.x - b.x) * kx, (a.y - b.y) * ky)
// rotation       = atan2(dy * ky, dx * kx)
```

With the default 0.75 both factors are 1, so iPhone values and existing tests do not change. In a 4:3 buffer `kx = 1.333`, `ky = 0.75`, which gives the same spread, curl, pinch and rotation values for the same physical hand. The capture delegate passes the live aspect.

### 2.4 Play surfaces: size and placement

Every play surface and its touch layer is framed to `layout.canvas`. Font sizes, dot sizes and stroke widths marked "x scale" are multiplied by `layout.scale`.

| Surface | Files | Size and placement |
|---|---|---|
| Scale and Split wheels | `Views/SplitChordMelodyOverlayView.swift`, `Views/SplitTouchOverlay.swift` | Centre of the canvas. `outerR = min(canvas.w, canvas.h) / 2 * geometry.radius` (already the formula at L68/L77 and L112; it now receives the canvas instead of the screen). Fixed label font sizes x scale. No size cap. |
| Radial wheel | `Views/RadialChordMelodyOverlayView.swift` | Centre of the canvas, `min(w, h) / 2 * 0.92`, `ringSplitFraction` 0.60 unchanged. Labels x scale. |
| Chord and melody halves | `Views/ChordMelodyOverlayView.swift` | Split at the canvas mid-line; lanes between `laneTop` and `1 - laneBottom`. Labels x scale. |
| Note grid | `App/ContentView.swift` `noteGridOverlay` (moves to `App/ContentView+Stage.swift`), `Views/GridTouchView.swift` | Lanes fill the canvas width between `laneTop` and `1 - laneBottom`; `topPad` / `bottomPad` (0.15 / 0.20 today) read the layout. Label fonts x scale. Quick bar buttons 26 pt in compact, 44 pt in regular width. |
| Drum zones and XY pad | `drumZoneOverlay`, `drumXYPad` | Zones as the grid. XY pad: height 80 compact, 96 regular; max width 520, centred at the canvas bottom. |
| Instrument surface | `Views/InstrumentSurfaceView.swift`, `Models/InstrumentSurfaceGeometry.swift` | `InstrumentTouchView.playRect(bounds:safeArea:)` (L236-238) moves to the model as `static func playRect(canvas: CGSize, safeArea: EdgeInsets, barsOverCanvas: Bool) -> CGRect` and is called by both the view and `InstrumentSurfaceModeController`. Bars over the canvas: today's insets (top `safeArea.top + 96`, sides 14, bottom `safeArea.bottom + 140`). Otherwise (rails, or bars beside the canvas): 16 pt on every side. In regular width the result is then shrunk, centred, so its aspect stays between 0.60 and 1.50. `referenceRect` (340 x 480), `minimumZoneSide` (44) and `bandFraction` (0.28) do not change. |
| Learn lanes | `Views/LearnOverlayView.swift` | Lanes as the grid. `SongCompleteCard`: max width 420, centred (today `.padding(.horizontal, 32)`, L404, which stays in compact). |
| Melodic stage | `Views/WeaveView.swift`, `noteBadge`, `beatRing`, `codePill` | Weave fills the canvas. Note badge font x scale. |
| Hand skeleton | `Views/HandOverlayView.swift` | Dot sizes 12 / 8 / 4 and line widths 4 / 1.5, all x scale. Update rate unchanged (follow-up). |
| Backdrop without camera | `performanceBackdrop` (L1495-1513) | `RadialGradient` end radius `350 * scale`. |
| First-note coach | `Views/OnboardingView.swift` | Framed to the canvas rectangle by the root (the foundation does this in F5, 4.5), so `target(in:)` (`min(w, h) * 0.31`, L76) matches the wheel in both chromes. Card stays max width 430 at the bottom centre of the canvas. |

Not changed in this release: the number of simultaneous touch voices in grid mode, a touch layer for the radial, half-screen and melodic modes, and the skeleton refresh rate. They behave as on iPhone.

### 2.5 The HUD in each chrome

`bars` in compact mode at 375 pt or wider with `barsOverCanvas` true is today's layout, and that code path is not touched: this is every iPhone at standard zoom. The table gives the regular-width positions. `layout.topBar` and `layout.bottomBar` are used to place the bars only when the mode is not compact or `barsOverCanvas` is false.

| HUD piece (function in `App/ContentView.swift`) | Bars chrome, regular width (iPad portrait) | Rails chrome (iPad landscape) |
|---|---|---|
| `topBar` L1554-1624: beat dots, title, `StageInstrumentChip`, `make-instrument-button`, `studio-presets-button`, `JamButton`, `close-button` | Same row, centred, max width `barMaxWidth` | Leading rail, top to bottom after 52 pt clearance: `close-button`, beat dots, `StageInstrumentChip` (icon only, 56 pt), `make-instrument-button`, `studio-presets-button`, filter button (new, cycles filters), randomize button (new, dice icon), `JamButton`. Buttons 56 x 56, 8 pt apart. The title capsule is not shown. When `layout.railOverflow` is true the filter, randomize and SharePlay buttons move into one More button (`stage-rail-more`, a `Menu`) at the end of the rail. |
| `bottomControls` L2118-2169: loop button, `stage-loop-shelf`, `half-speed-recording`, `record-button`, `settings-button` | Same row, centred, max width `barMaxWidth` | Trailing rail, vertically centred: `settings-button`, `stage-loop-shelf`, loop record button, `half-speed-recording`, `record-button` (62 pt, at the bottom of the group). 12 pt apart. |
| Status stack L1355-1447: `JamStatus`, `backingControls`, `ReplyingToPill`, `cameraInputStatus`, `CameraRecoveryBanner`, `codePill` | Under the top bar, centred, max width 420 | Top-leading corner of the canvas, 12 pt inset, max width 200, stacked |
| `noteBadge`, `beatRing` | As today, relative to the canvas | Bottom-leading corner of the canvas, 12 pt inset |
| `gridQuickBar`, `drumXYPad` | Above the bottom bar, centred, max width 520 | Bottom centre of the canvas, 16 pt above the edge, max width `min(520, canvas.w - 32)` |
| `MakeInstrumentPanel` (replaces `bottomControls`, L1415-1419) | Bottom centre, max width 520 | Bottom centre of the canvas, max width `min(520, canvas.w - 32)`; the trailing rail stays visible |
| Toasts (loop toast offset -40, L2174-2234) | As today | Centred at the bottom of the canvas, 24 pt above the edge |
| Record countdown number | Centre of the canvas | Centre of the canvas |
| Camera filter swipe (L1450-1475) | Kept | Kept, plus the filter button and Cmd-] / Cmd-[ |
| Shake to randomize (`ShakeDetectorView`, L1130) | Kept | Kept, plus the randomize button and Cmd-K |

Rails are drawn on `.ultraThinMaterial` over black, full height, 96 pt wide. Every rail button has `hoverHighlight()` and keeps its existing accessibility identifier.

Rail heights, so they always fit. The leading rail with everything shown is 52 + 8 x 56 + 7 x 8 = 556 pt, which fits from 600 pt of height. With the More button it is 52 + 6 x 56 + 5 x 8 = 428 pt, which fits the 480 pt minimum. The trailing rail is 4 x 56 + 62 + 4 x 12 = 334 pt at every height.

Condensed top bar (`layout.condensedTopBar`: bars chrome under 375 pt wide, which means Slide Over, Split View thirds, the 320 pt minimum, and iPhones in Display Zoom; 1.12 item 8). Today's bar needs about 390 pt: beat dots 43, title capsule about 120, the instrument chip, four 44 pt buttons and the spacing between them. Under 375 pt it becomes, from the leading edge: `StageInstrumentChip(iconOnly: true)` (44 pt), `make-instrument-button` when the feature is available, a More button (`stage-top-more`, a `Menu` holding Presets and SharePlay with the same disabled rules as the buttons they replace), a spacer, `close-button`. That is at most 4 x 44 + 3 x 8 = 200 pt. The beat dots and the title capsule are not shown. The Presets menu item keeps the identifier `studio-presets-button`.

When `barsOverCanvas` is false in bars chrome (rule 5 of 2.1) the bars sit in their bands above and below the canvas, on black. The status stack, quick bar, XY pad, toasts and the Make-an-instrument panel are then placed against the canvas edges with the numbers of the rails column.

### 2.6 The control panel

- `ControlSheet` gains one parameter, `onClose: (() -> Void)? = nil`, and one private function `close()` that calls `onClose` when it is set and `dismiss()` otherwise. Both places that close the screen today use it: the Done button (`music-settings-done`, `App/ControlSheetView.swift` L239) and the Learn picker's `onDismiss` after a song has been picked (L85).
- Compact, or `panelPresentation == .sheet`: today's `.sheet` with `.presentationDetents([.large])`, `engine.pause()` on appear and `engine.resume()` on disappear (ContentView L1483-1492). No change.
- `panelPresentation == .inline`: the settings button toggles `stageUI.panelOpen`. The panel is a 380 pt column on the trailing edge, full height, `palette` background, 1 pt leading separator. The engine is not paused. The canvas is recomputed with `panelOpen: true` and the stage animates to it over 0.25 s. Escape, Cmd-. and Done close it. The panel's scroll view keeps normal keyboard avoidance, so the preset-name field (L762) scrolls above the software keyboard; the canvas does not move.
- Inside the 380 pt panel the content keeps its own `.frame(maxWidth: 620)` (L51, L190) and today's grid column counts (L898, L963, L1166, L1224): 380 pt is phone width, so the phone layout is correct there.
- Child screens opened from the panel (`App/ControlSheetView.swift` L60-95): the scale, instrument and progression pickers (L69, L74, L79) and the panel's own Presets entry (L63) are popovers anchored to their rows (1.6); the Store (L60) and the Learn picker (L84) are form sheets; audio export (L93) uses `sharePresenter`. A form sheet opened from the inline panel covers the live stage, so it pauses the engine while it is up and resumes it when it closes, exactly as the compact settings sheet does. Popovers do not pause.
- Settings that were only ever changed while the engine was paused are now changed live. The stage owner must check each setter the panel calls. If one is not safe while running, wrap that single change in `engine.pause()` / `engine.resume()` rather than pausing for the whole panel.
- Opening the panel is blocked while a take or countdown is in progress (the button is already disabled then, L2167).

### 2.7 Recording and posting

Goal: a take made on an iPad in any orientation looks right in a portrait phone feed, and iPhone takes are byte-for-byte what they are today.

New file `Engine/TakeFramer.swift`:

```swift
enum TakeFramer {
    enum Plan: Equatable {
        case none                                              // leave the file alone
        case crop(output: CGSize)                              // plain crop, then scale
        case letterbox(output: CGSize, inset: CGRect)          // region fitted at `inset` over a blurred fill
    }
    enum Capture: Equatable {                                  // what ReplayKit turned out to have recorded
        case window(crop: CGRect)                              // the app's window; crop in video pixels
        case screen(crop: CGRect)                              // the whole screen; crop in video pixels
        case unknown                                           // neither shape matches
    }
    static let phoneOutput = CGSize(width: 720, height: 1560)  // 9:19.5, the shape of an iPhone take
    static let widestPlainAspect: CGFloat = 0.565              // 9:16 (0.5625) with room for the 320 x 568 screen (0.5634)
    static let frameRate: Int32 = 30

    static func takeRegion(canvas: CGRect, surface: StageLayout.Surface) -> CGRect
    static func plan(region: CGRect, window: CGSize) -> Plan
    static func watermarkScale(plan: Plan, region: CGRect) -> CGFloat        // 1 for .none, else region.width / 390
    static func capture(_ pending: PendingReframe, videoSize: CGSize) -> Capture
    static func fallbackPlan(videoSize: CGSize) -> Plan                      // the whole frame; used for .unknown
    static func shouldEndTake(sizeAtStart: CGSize, sizeNow: CGSize) -> Bool
    static func reframe(source: URL, crop: CGRect, plan: Plan, to output: URL,
                        progress: @escaping (Double) -> Void) async throws
}

/// Everything needed to reframe a take later. Stored in the draft before capture starts.
struct PendingReframe: Codable, Equatable {
    var region: CGRect                 // take region, window points
    var windowSize: CGSize             // points
    var windowFrameInScreen: CGRect    // points, in the screen's coordinate space
    var screenSize: CGSize             // points
    var displayScale: CGFloat
    var attempts: Int = 0
}
```

1. **Take region** (`takeRegion`), in window coordinates:
   - canvas aspect <= 0.565 (`widestPlainAspect`): the whole canvas;
   - else if `surface == .wheel` and the canvas is wider than tall: the centred square with side `canvas.height`;
   - else: the whole canvas.
2. **Plan** (`plan`), with `a = region.width / region.height`:
   - `.none` if the region equals the whole window (each edge within 0.5 pt) and `a <= 0.565`. This is every iPhone, including the 375 x 667 screen (0.5622) and the 320 x 568 screen of Display Zoom (0.5634). The limit is 9:16 with room for screens that are 9:16 rounded to whole points; exactly 0.5625 would have reframed every take of a 320 x 568 iPhone.
   - `.crop(output: 720 x h)` if `a <= 0.565` otherwise, with `h = 720 / a` rounded to the nearest even number.
   - `.letterbox(output: 720 x 1560, inset: (0, (1560 - h) / 2, 720, h))` otherwise, same `h`.
3. **What the user sees while recording.** From the start of the countdown until the take stops, when the take region is smaller than the canvas, the canvas outside the region is dimmed with black at 45% and the region gets 2 pt corner brackets. Both are outside the region, so they are not in the video.
4. **Watermark.** `WatermarkManager.createWatermarkView(frame:credit:)` gains a parameter `scale: CGFloat = 1`. It is called with the take region instead of `window.bounds` (`App/ContentView.swift` L2505-2510) and with `TakeFramer.watermarkScale(plan:region:)`, and the view is added to the stage's own window obtained from `WindowReader`, not `connectedScenes...first?.windows.first`. Size and position: `w = (140 or 178) * scale`, `h = 50 * scale`, QR `34 * scale`, fonts and paddings `* scale`, `x = frame.maxX - w - 16 * scale`, `y = frame.minY + frame.height * 0.30`. The scale makes the mark the same fraction of the finished video as on an iPhone (140 / 390 of its width) once the region has been scaled to 720 px. On iPhone the plan is `.none`, the scale is exactly 1 and the region is the window, so the watermark is what and where it is today. In DEBUG the view gets the accessibility identifier `recording-watermark`.
5. **Capture.** Unchanged: `RPScreenRecorder.shared().startRecording` (L2512) and `stopRecording(withOutput: drafts.videoURL(for: draft.id))` (L2558). One addition before capture starts: when the plan is not `.none`, `drafts.begin` (which already writes the draft's metadata before capture) also stores a `PendingReframe` in a new optional field `RecordingDraft.pendingReframe`. Drafts saved by older versions decode with `nil`. For plan `.none` the field stays `nil` and nothing in item 6 runs.
6. **Reframe, in the background, never blocking the user.** The work is owned by the drafts store `RecordingDrafts` (`Views/RecordingDraftsView.swift`), not by the stage view, so it outlives the stage. The store gains `@Published private(set) var reframeProgress: [UUID: Double]` (draft id to 0...1, present only while a reframe runs), `func reframeIfNeeded(_ id: UUID)` and `func isFinishing(_ id: UUID) -> Bool` (true while `pendingReframe != nil`).
   - Start. `completeLiveRecording` calls `drafts.reframeIfNeeded(draft.id)` right after `drafts.complete`. All three places that stop a take go through `completeLiveRecording`, so a take stopped by the user, by the 60 s limit or by an interruption is treated the same. The review sheet opens at once, as today.
   - `reframeIfNeeded` does nothing when `pendingReframe` is nil or a task for that id is already running. Otherwise it starts a task inside `UIApplication.shared.beginBackgroundTask`; the background task is ended on every exit path, and its expiration handler cancels the export.
   - The task reads the recorded video's pixel size and calls `TakeFramer.capture(pending, videoSize:)`:
     - `.window(crop)`: the video's aspect is within 2% of the window's. `crop = region * (videoSize.width / windowSize.width)`.
     - `.screen(crop)`: the video's aspect is within 2% of the screen's. `crop = region.offsetBy(windowFrameInScreen.origin) * (videoSize.width / screenSize.width)`.
     - Both match (a full-screen window, where the two crops are equal anyway, or a smaller window with the screen's shape): take the one whose expected pixel width, `points * displayScale`, is closer to `videoSize.width`.
     - `.unknown`: neither matches. Use `fallbackPlan(videoSize:)`, which is the whole frame, letterboxed into 720 x 1560 when it is wider than 9:16 and left alone otherwise. The draft gets `reframeFallback = true` (new optional field) and a `Funnel` event `take_reframe_fallback` with the three sizes is logged.
   - `reframe` writes to a temporary file next to `take.mp4`, then replaces `take.mp4` atomically, clears `pendingReframe`, stores one line in the new optional field `RecordingDraft.captureNote` (the text of `take-capture-readout`, 4.6), regenerates the thumbnail and filmstrip, and removes the id from `reframeProgress`.
   - How `reframe` renders: `AVMutableVideoComposition(asset:applyingCIFiltersWithHandler:)` with `renderSize = plan.output` and `frameDuration = 1/30`. For `.letterbox`: the background is the cropped frame scaled down to a quarter of the output (180 x 390), `CIGaussianBlur` radius 9 on clamped edges, scaled back up, then 35% black; the foreground is the cropped frame scaled to 720 wide at `inset`. Audio is passed through untouched. Export preset `AVAssetExportPresetHighestQuality`, file type `.mp4`.
   - Speed budget: at most half the take's length on the slowest supported iPad (iPad, 5th generation), so 30 s for a 60 s take. Measured on the device checklist. If the budget is missed, replace the blurred background with plain black before changing anything else.
   - While `isFinishing(id)`: the review screen shows the player with the label "Finishing take" and the progress over it. Post, Share video, Share audio, Challenge a friend and the trim controls are disabled. Rename and Delete work; deleting cancels the task. The drafts list shows "Finishing" on the row.
   - Retry. `reframeIfNeeded` is also called when the review editor or the drafts list appears and when the app returns to the foreground. A reframe cut short because the app was killed or ran out of background time starts again from the untouched original.
   - Failure. If `reframe` throws, the original file is kept and `attempts` is incremented. After 2 failed attempts `pendingReframe` is cleared, `reframeFallback = true` and the `captureNote` is stored: the draft becomes an ordinary draft holding the raw capture, which every player shows fitted over blur (3.3). A draft can never stay locked.
   - DEBUG: `--uitest-reframe=hold` keeps the task waiting until the test taps `uitest-release-reframe`; `--uitest-reframe=fail` makes `reframe` throw (4.6).
7. **Lock during a take.** From the start of the countdown to the end of `finishRecordingUI`: on iOS 26 and later the stage's hosting controller asks for an orientation lock (`prefersInterfaceOrientationLocked`, behind `#available(iOS 26.0, *)`; if that symbol does not compile with Xcode 26.3, drop this step). On every version, `stageUI.sizeAtTakeStart` is recorded, and when the stage container size changes, `TakeFramer.shouldEndTake(sizeAtStart:sizeNow:)` (true when width or height differs by more than 1 pt) stops the take through the normal `stopRecording()` path. The take is kept as a draft and the "Recording" alert (L327) says: "Recording stopped because the window changed. Your take was saved." During the countdown a size change just cancels the countdown.
8. **Review and post.** `VideoUploader.renderSize(for:)` keeps the source aspect at 720 wide, so a reframed iPad take uploads at 720 x 1560 (or 720 x h for a narrow window) and fills a phone screen like an iPhone take. Posting waits for the reframe (item 6). Nothing else changes.

Results for common cases:

| Window | Chrome, surface | Take region | Plan | Watermark scale | Uploaded video |
|---|---|---|---|---|---|
| iPhone 390 x 844 | bars over canvas, any | whole window | none | 1 | as today (720 x 1558) |
| iPad 834 x 1194, portrait | bars over canvas, any | whole canvas (0.70) | letterbox, inset 720 x 1030 at y 265 | 2.14 | 720 x 1560 |
| iPad 1194 x 834, landscape, wheel | rails, wheel | 834 x 834 square at x 180 | letterbox, inset 720 x 720 at y 420 | 2.14 | 720 x 1560 |
| iPad 1194 x 834, landscape, grid | rails, full | canvas 1002 x 834 | letterbox, inset 720 x 600 at y 480 | 2.57 | 720 x 1560 |
| iPad 1366 x 1024, landscape, wheel | rails, wheel | 1024 x 1024 square at x 171 | letterbox, inset 720 x 720 at y 420 | 2.63 | 720 x 1560 |
| Slide Over 320 x 1100 | bars over canvas, any | canvas 320 x 761 at y 170 | crop to 720 x 1712 | 0.82 | 720 x 1712 |
| Half split 590 x 834, safe 24 / 20 | bars beside canvas, any | canvas 590 x 616 at y 88 | letterbox, inset 720 x 752 at y 404 | 1.51 | 720 x 1560 |
| 700 x 720 window, wheel | bars beside canvas, wheel | 546 x 546 square at (77, 64) | letterbox, inset 720 x 720 at y 420 | 1.40 | 720 x 1560 |
| 320 x 480 minimum, wheel | bars beside canvas, wheel | 306 x 306 square at (7, 64) | letterbox, inset 720 x 720 at y 420 | 0.78 | 720 x 1560 |

When the bars are over the canvas they are inside the take, as on iPhone. When they are beside it (bar bands) or the chrome is rails, they are outside the canvas and never in the take.

### 2.8 Narrow, short and changing windows

- Any size change runs `StageLayout.make` again and `engine.updateStageLayout`; wheels and lanes re-centre in the same frame. No session restart.
- Going from regular to compact closes an inline panel and any popover.
- Short windows: rule 5 of 2.1 moves the bars off the canvas, and `railOverflow` shortens the leading rail (2.5).
- Narrow windows: under 375 pt the condensed top bar is used (2.5). At the minimum 320 x 480 the stage is a 320 x 306 canvas between the two bar bands.
- Software keyboard: the canvas, rails and bars are laid out from sizes measured with the keyboard ignored, so they never move when it appears. Only three things move above the keyboard: the Make-an-instrument panel (it keeps today's keyboard avoidance and is limited to the height left above the keyboard), the inline settings panel's scroll content, and the feed inspector's composer (3.3).

### 2.9 Promo and demo script

`promo/lib/choreo.mjs` `GEOM` mirrors engine wheel geometry. When item 1 of 1.12 lands, add `wheelRadiusFraction: 1.0` to `GEOM`, use it in `polarToScreen` for Scale-mode choreography (today it uses `radialRadiusFraction` 0.92), and keep `radialRadiusFraction: 0.92` for the radial wheel. Owner: stage.

## 3. Screen by screen

"Regular, portrait" is layout mode `regular` (window 640-999 pt wide). "Regular, landscape" is layout mode `wide` (1000 pt or more; this includes a 13-inch iPad in portrait). "Compact" is every iPhone and every narrow iPad window.

Rules that apply to every row, so the rows stay short:

- **R1 Compact.** "As today" means no change at all from `487962a`. Existing width caps (520, 540, 560, 620, 650) stay in the code for compact; they never bind on a phone.
- **R2 Readable width.** In regular width a single scrolling column is centred and at most 640 pt wide (`readableWidth()`), unless the row gives another number.
- **R3 Grids.** In regular width a grid's column count comes from its container's width through `GridItem(.adaptive(minimum:maximum:))` with the numbers given in the row. In compact the fixed count stays.
- **R4 Targets.** In regular width no control is smaller than 44 x 44 pt.
- **R5 Sheets.** Presentation style is in 1.6. Inside a form sheet (540 pt) or a side panel (380 pt) the phone layout is used as it is, unless the row says otherwise.
- **R6 Dialogs and sharing.** Every `confirmationDialog` and every share is anchored to the control that opens it, in one of the two ways described in 4.4; every share uses `sharePresenter`.
- **R7 Keys and pointer.** Done / Cancel / Close has `.keyboardShortcut(.cancelAction)`; buttons and rows have `hoverHighlight()`; cards have `hoverLift()`.

### 3.1 Shell, home, store, account

| Screen (file) | Regular, portrait | Regular, landscape | Compact |
|---|---|---|---|
| App shell: root window and navigation (`App/ContentView.swift` `rootContent` L153-246, `destinations` L501-541, `destinationTabs` L543-598) | Nav rail 88 pt on the leading edge (an overlay; the content is padded by 88 pt). No bottom bar. Content width = window - 88. | Same. | As today: content with bottom pill bar, max width 520. |
| Music home (`Views/StartOverlayView.swift` L1-480) | One column, max width 640 (cap 520 at L115 becomes 640). Hero carousel height 300 (225 today, L315). 44 pt chevron buttons left and right of the carousel replace the "Swipe instruments" hint (L332). Library shortcuts in one row of four. Start column pinned at the bottom, max width 520 (L81). "Change sound" opens a form sheet. | Two columns, 24 pt apart, 32 pt gutters, the pair centred when there is spare width. Leading column (fills, max 640): title row with `music-appearance`, hero carousel height 340 with chevrons, Start column pinned at its bottom (max 520). Trailing column (400): the daily sound card when there is one (otherwise the column starts with the sound panel), the sound settings panel inline (the content of `soundsSheet`, L177-202, without its navigation bar), library shortcuts as a 2 x 2 grid of tiles at least 64 pt tall. `SoundArtwork` (L621, L664) is scaled by `min(heroHeight / 225, 1.5)`. | As today. Below 375 pt wide the hero keeps 225 pt and the title truncates. |
| Daily sound card (`Social/DailySoundCard.swift`, thumbnails 58 x 82 at L179) | Full column width. Thumbnail count = `min(6, max(4, Int((cardWidth - 32) / 66)))`. | In the 400 pt trailing column: 5 thumbnails by the same formula. | As today: 4 thumbnails. |
| Change sound (`soundsSheet`, StartOverlayView L92-96, L177-202) | Form sheet, content as today (cap 620 never binds at 540). | Not a sheet: inline in the home trailing column. The "Change sound" button is not shown, because the panel is already on screen; tapping `sound-artwork` scrolls the trailing column to the panel. | As today: sheet `[.large]`. |
| Instrument picker (`InstrumentPickerSheet`, StartOverlayView L766) | Popover 400 x 560 on the instrument row. | Same. | As today: sheet. |
| Progression picker (`ProgressionPickerSheet`, L851) | Popover 400 x 560 on the progression row. | Same. | As today. |
| Scale picker and custom scale editor (`ScalePickerSheet` L947, `CustomScaleEditor`, 3-column grid L1079) | Picker: popover 400 x 560 on `scale-picker`. Rows get a context menu (Edit, Delete) beside the swipe actions (L977). Editor: popover 420 x 600; note grid `adaptive(minimum: 72, maximum: 110)` (4 columns at 420). | Same. | As today: sheets, swipe actions, 3 columns. |
| Appearance picker (`Views/StudioTheme.swift` L99-165, cap 520 at L124) | Popover 360 x 460 on `music-appearance` (or on the settings row on Account). | Same. | As today: sheet. |
| Loop shelf (`LoopShelfView`, moves to `Views/LoopShelfView.swift`; cap 540) | From home: form sheet. Rows get a context menu (Rename, Share, Delete). Export share (L1520-1521) through `sharePresenter` and the delete dialog (L1531), both anchored to the row's own button through `anchoredPresentation` (one state serves all rows). Rows can be dragged out as audio files. | Same. | As today. |
| Presets (`SoundSetupsView`, moves to `Views/SoundSetupsView.swift`) | From home: form sheet. Import dialog (L1714) on the Import button. File importer and exporter unchanged. | Same. | As today. |
| My instruments and instrument editor (`Social/InstrumentViews.swift` L213-337, L343-435) | Form sheet. Share (L266) and dialog (L267) anchored to the row's button through `anchoredPresentation`. Editor: adds a Cancel button (`.cancellationAction`) next to Save (L395-399). | Same. | As today (no Cancel button). |
| Post instrument sheet (`Social/InstrumentViews.swift` L50-207, cap 480) | Form sheet; content max width 480 as today. | Same. | As today. |
| Store and paywalls (`Views/StoreView.swift` cap 560 L44, gradient radii 420 / 460 L83; `Views/PaywallOverlay.swift`) | Form sheet. `OfferCard`s two across when the content is at least 500 pt wide; gradient radii x 1.3. Reached from the settings list on Account and from the app menu ("Store..."). | Same. | As today: stacked cards. |
| Onboarding coach (`Views/OnboardingView.swift`) | Laid out inside the stage canvas. Card max width 430 at the bottom centre of the canvas, 24 pt above the bottom bar. | Inside the canvas between the rails; card at the bottom centre of the canvas. | As today. |
| Make an instrument panel (`Views/MakeInstrumentPanel.swift`; close button 32 x 32 at L67) | Bottom centre of the canvas, max width 520. Close button 44 x 44. Return in `ai-prompt-field` triggers `ai-make-button`. | Bottom centre of the canvas, max width `min(520, canvas.w - 32)`. | As today. |
| SharePlay invitation and root alerts (ContentView L307, L327, L332, L335) | Invitation: form sheet. Alerts unchanged. | Same. | As today. |
| Deep-link and notification destinations (`linkedChallenge` L287, `linkedPerformance` L293, `linkedComments` L302) | Form sheets. | Same. | As today. |
| Draft notice toast (ContentView L194-207, top padding 54) | Top centre of the content area, `safeArea.top + 16` from the top, max width 420. | Same. | As today: 54 pt. |
| Update banner and update-required blocker (`Views/RemoteUpdateGate.swift` L21-27, L88-121) | Banner: top centre, max width 520. Blocker: content max width 420, button cap 320 as today. | Same. | As today. |
| Account root, signed in (`Social/ProfileView.swift`: column cap 650 L149, gear menu L206-233, grid L641-643, tiles 3:4 L701) | One column, max width 720. Header with today's Edit profile button (L273), stats, invite card, then the settings list described below this table, then the clip grid `adaptive(minimum: 150, maximum: 220)`, spacing 5. Gear menu hidden. | Two columns. Leading 340 pt: header, stats, invite card, settings list; scrolls on its own. Trailing (fills): segmented control, clip grid `adaptive(minimum: 150, maximum: 220)`, spacing 5. Gear menu hidden. | As today: 650 cap, gear menu, 3 columns (2 at accessibility sizes). |
| Account when signed out, loading, or failed to load (ProfileView L118-134) | One centred column, max width 640: today's content for that state, then the settings list with the items a guest gets. No second column. | Same: one centred 640 pt column. | As today. |
| Sign in and profile setup (`Social/SignInView.swift` L6-97, L100-159) | Form sheet, content max width 420, centred. Return submits. | Same. | As today. |
| Edit profile (ProfileView L852-986) | Form sheet. Remove-photo dialog (L931) on the photo button. | Same. | As today. |
| Notifications (`Social/PushNotifications.swift` L207-296), Usage analytics (`App/AppAnalytics.swift` L185-206), Blocked users (ProfileView L989), Moderation | Form sheets (Moderation: page sheet). The three device strings use `DeviceCopy.name` (4.4), so an iPad says "iPad" and a Mac says "Mac". | Same. | As today; the strings still say "iPhone" on iPhone. |
| Account dialogs and alerts (delete post dialog ProfileView L173) | Dialog anchored to the tile's menu button through `anchoredPresentation` (one state serves all tiles). Alerts unchanged. | Same. | As today. |
| Invite friends: card, share, reward (`Social/InviteRewards.swift` L479-627, L512-514, L666-717, L720-747) | Card full width of its column. Share through `sharePresenter` on the invite button. Reward: form sheet. | Card in the 340 pt leading column. | As today. |
| System prompts (camera, microphone, notifications, photos) | System alerts; nothing to lay out. | Same. | As today. |

**Account settings: one array of items, two renderings.** `ProfileView` gets one function that returns the items as data (`AccountSettingsItem`: id, title, system image, role, action) in today's menu order. Compact renders that array in today's gear `Menu` (label "Account settings", same sections, same order, nothing added). Regular width renders the same array as rows in a list (`account-settings-list`, heading "Account settings"), each row 44 pt or taller with `hoverHighlight()`, in the same order except that Sign out and Delete account move to the end and Store is inserted after Notifications. Both come from one array, so an item cannot exist in one and be missing from the other.

| Item, in array order (row identifier) | Shown | Does |
|---|---|---|
| Appearance (`account-appearance`) | always | popover 360 x 460 on the row; compact: today's sheet |
| Usage Analytics (`account-analytics`) | always | form sheet |
| Notifications (`account-notifications`) | always | form sheet |
| Store (`account-store`) | regular width only; compact reaches the Store as it does today | `AppCommandRouter.shared.send(.openStore)` |
| Blocked users (`account-blocked`) | signed in | form sheet |
| Sign out (`account-sign-out`) | signed in | as today; in the list it is second from last |
| Delete account... (`account-delete`) | signed in | destructive, red; as today with the same confirmation; in the list it is last |
| Moderation (`profile-moderation`, today's identifier) | moderators | page sheet |
| Community Guidelines, Terms of Use | always | open the links, as today |
| Write an App Store review, Get help | always | as today |

There is no "Edit profile" row: that button is already in the profile header (L273) in every width. The alert at L125-129 ("Get help in Account settings") stays true in both renderings because the list keeps that heading. Existing UI tests tap `app.buttons["Account settings"]` (`HandStrudelUITests.swift` L2253, L3366; `PushNotificationUITests.swift` L83, L109; `ModerationUITests.swift` L102, L123). The shared helpers are in `UITestSupport.swift`: `XCUIApplication.waitForAccountSettings(timeout:)` (the gear or the list `account-settings-list` is there) and `openAccountSetting(_ title:timeout:)`, which taps the gear when the list is not there and then the item, and otherwise scrolls the list to the row and taps it. The foundation switched the two call sites in `HandStrudelUITests.swift`. The four in `PushNotificationUITests.swift` and `ModerationUITests.swift` are in social's own files and social switches them when it writes the list (`ModerationUITests.openAccountMenu` reopens the menu in a loop, which the list does not need). The tests were wrong for the new layout, not the app; the same item is opened and every assertion after it stays.

### 3.2 Stage, Learn, recording, drafts

| Screen (file) | Regular, portrait | Regular, landscape | Compact |
|---|---|---|---|
| Stage (`performanceView`, ContentView L1127-1493) | Bars chrome. The canvas is the whole container when the window is tall enough for its width (every full-screen portrait iPad); otherwise it sits between the two bar bands (2.1 rule 5). Bars centred, max width `min(720, width - 32)`. | Rails chrome. Canvas between two 96 pt rails. Under 600 pt of height the leading rail uses its More button. | As today on every iPhone at standard zoom. Short iPad windows put the canvas between the bar bands; under 375 pt wide the condensed top bar is used (2.5, 1.12 item 8). |
| Camera preview backdrop (`Views/CameraView.swift`, `performanceBackdrop`) | Fills the canvas, upright and mirrored in every orientation (2.2). | Same. | As today. |
| Hand skeleton (`Views/HandOverlayView.swift`) | Framed to the canvas; sizes x `layout.scale` (1.6 on a full 11-inch screen). | Same. | As today (scale 1.0). |
| Scale wheel and Split wheel | Diameter = canvas width (834 on an 11-inch screen), centred. | Diameter = canvas height (834), centred. | As today, plus item 1 of 1.12. |
| Radial wheel | 0.92 x half the shorter canvas side, centred. | Same. | As today. |
| Chord and melody halves (`Views/ChordMelodyOverlayView.swift`) | Halves split at the canvas mid-line; lanes between 15% and 80% of the height. | Lanes between 10% and 84%. | As today. |
| Note grid and quick bar | Lanes between 15% and 80%. Quick bar above the bottom bar, buttons 44 pt, max width 520. | Lanes between 10% and 84%. Quick bar at the bottom centre of the canvas. | As today (26 pt buttons). |
| Drum zones and XY pad | Zones as the grid. XY pad 96 pt tall, max width 520, above the bottom bar. | XY pad at the bottom centre of the canvas. | As today (80 pt). |
| Instrument surface (grid, keys, strips, pads, arc, orbs, radial) | Play rectangle: today's insets (top `safeArea.top + 96`, sides 14, bottom `safeArea.bottom + 140`) when the bars are over the canvas, 16 pt on every side otherwise; then shrunk so its aspect stays within 0.60-1.50. | Play rectangle: canvas inset 16 pt on every side, aspect kept within 0.60-1.50. | As today. |
| Melodic stage (Weave, note name, code pill) | Weave fills the canvas; note badge font x scale; code pill in the status stack. | Code pill in the top-leading status stack; note badge bottom-leading. | As today. |
| Learn overlay (`Views/LearnOverlayView.swift`) | Lanes between 15% and 80%; score and countdown centred on the canvas; song-complete card max width 420. | Lanes between 10% and 84%; same card. | As today. |
| Learn song picker (`Views/LearnSongPicker.swift`, 2-column grid L19-22) | Form sheet with a navigation bar and a Done button. Grid `adaptive(minimum: 160, maximum: 220)` (3 columns at 540). | Same. | As today: 2 columns, no navigation bar. |
| Stage HUD | Table 2.5, bars column. | Table 2.5, rails column. | As today. |
| Music settings: Sound, Play, Mix, Capture (`App/ControlSheetView.swift`) | Inline trailing panel 380 pt, engine live. On an 11-inch screen the canvas becomes 454 x 1080 at (0, 57). Tab switcher (`music-settings-sound\|play\|mix\|capture`) has hover highlights. | Inline trailing panel 380 pt. On an 11-inch screen the canvas becomes 622 x 834 at (96, 0). | As today: sheet, engine paused. |
| Presets and Loop shelf on stage | Popovers 400 x 560 on `studio-presets-button` and `stage-loop-shelf`, driven by `stageUI.showPresets` and `stageUI.showLoops` (4.2). | Same, opening from the rails. | As today: sheets. |
| Audio export share (ControlSheetView L93; LoopShelfView L1520) | `sharePresenter` on the export button. | Same. | As today. |
| Recording: countdown, recording state, watermark | Take region is the whole canvas. Countdown number at the canvas centre. Record button in the bottom bar. Watermark at 30% of the region height, scaled by `region.width / 390` (2.14 on a full 11-inch portrait canvas), with a right margin of 16 pt times the same scale. | Take region is the centred square (wheel modes) or the canvas (other modes); outside it is dimmed 45% with corner brackets. Record button in the trailing rail. | As today. |
| Review take (`RecordingDraftEditor`, `Views/RecordingDraftsView.swift` L361; player height 330 at L422; 7-frame filmstrip L730) | Page sheet. While the take is being reframed the player shows "Finishing take" with its progress, and Post, Share, Challenge and trim are disabled (2.7). If the sheet content is at least 700 pt wide: two columns, 24 pt apart. Left: player, width `min(360, contentHeight * 0.46)`, aspect from the clip, then the filmstrip with `min(14, max(7, Int(width / 48)))` frames. Right (max 420): name, trim controls, share, post, delete. Narrower: one column, player height `min(480, contentHeight * 0.5)`. | Same rule (the page sheet is wide enough for two columns). | As today: one column, 330 pt player, 7 frames. |
| Private drafts list (`RecordingDraftsView` L299) | Page sheet; list pushes the editor. Rows get a context menu (Rename, Delete). | Page sheet; list 320 pt on the left, editor on the right; first draft selected on open. With no drafts, the empty state is centred across the whole sheet; there is no empty second pane. | As today. |
| Draft name editor (`PrivateDraftNameEditor` L856) | Popover 360 x 200 on `rename-private-draft`; Return saves. | Same. | As today. |
| Share video, share audio, challenge a friend from a draft (L495-501) | `sharePresenter` attached to each button directly (button and state are in the same view). | Same. | As today. |
| Delete draft confirmation (L523, on the scroll view today) | Dialog on the Delete button. | Same. | Same action sheet as today. |
| New post composer (`Social/PostComposerView.swift`, preview L80-83) | Form sheet. Preview `aspectRatio(clipAspect, .fit)`, max height 360. Cmd-Return posts. | Same. | As today, plus item 3 of 1.12. |
| Alerts and draft-post banner | Alerts unchanged; banner as the draft notice toast in 3.1. | Same. | As today. |
| Camera recovery banner and touch-only status (`CameraRecoveryBanner`, `cameraInputStatus`) | In the status stack under the top bar, max width 420. | In the top-leading status stack, max width 200; text wraps to three lines. | As today. |

### 3.3 Feed and social

Feed geometry in regular width, from one pure function (`FeedLayout`, 5.3). All sizes are measured with the software keyboard ignored.

- Content rectangle: the window minus the 88 pt nav rail (the whole window in theater mode).
- Inspector: a column 380 pt wide on the trailing edge. It can be a column ("inline") when `content.width >= 700`; in narrower content the same screens are form sheets.
- Video stage: the largest 9:19.5 rectangle that fits in `available = (content.width - inspectorWidth) x content.height`, centred in that area. If `available.width / available.height >= 9 / 19.5`: height = `content.height` and width = `floor(height * 9 / 19.5)`. Otherwise: width = `available.width` and height = `floor(width * 19.5 / 9)`. Origins are rounded half up.
- Action rail: outside the stage, 16 pt to its right, when the free space on each side of the stage is at least 84 pt; otherwise inside the stage as on iPhone.
- Fit or fill. With `r = clipAspect / viewportAspect`: fill (crop) when `0.80 <= r <= 1.25`, otherwise fit over a blurred copy of the clip's thumbnail (blur radius 30, 35% black; plain black when there is no thumbnail). This rule replaces only today's "fill" decision. A caller that asks for fit today (`aspectFit: true`: the detail player at FeedView L1726 and theater mode at L2154) keeps today's plain fit on black. `clipAspect` comes from `Video.width / height` (`Social/SocialModels.swift` L50-51) or, when those are missing, from the player item's presentation size; when unknown, fill.

| Window | Mode | Content | Stage, inspector closed (x, y, w, h) | Rail | Stage, inspector open | Rail |
|---|---|---|---|---|---|---|
| 11-inch landscape, 1194 x 834 | wide | 1106 x 834 | 361, 0, 384, 834 | outside | 171, 0, 384, 834 | outside |
| 11-inch portrait, 820 x 1180 | regular | 732 x 1180 | 94, 0, 544, 1180 | outside | 0, 209, 352, 762 | inside |
| 11-inch portrait, 834 x 1194 | regular | 746 x 1194 | 98, 0, 551, 1194 | outside | 0, 201, 366, 793 | inside |
| mini portrait, 744 x 1133 | regular | 656 x 1133 | 67, 0, 522, 1133 | inside | not inline: form sheets | - |
| mini landscape, 1133 x 744 | wide | 1045 x 744 | 351, 0, 343, 744 | outside | 161, 0, 343, 744 | outside |
| 13-inch landscape, 1366 x 1024 | wide | 1278 x 1024 | 403, 0, 472, 1024 | outside | 213, 0, 472, 1024 | outside |
| 13-inch portrait, 1024 x 1366 | wide | 936 x 1366 | 153, 0, 630, 1366 | outside | 0, 81, 556, 1204 | inside |
| Stage Manager, 788 x 900 | regular | 700 x 900 | 143, 0, 415, 900 | outside | 0, 104, 320, 693 | inside |
| Stage Manager, 700 x 600 | regular | 612 x 600 | 168, 0, 276, 600 | outside | not inline: form sheets | - |
| smallest regular, 640 x 480 | regular | 552 x 480 | 166, 0, 221, 480 | outside | not inline: form sheets | - |

**The inspector contract** (`Social/FeedInspector.swift`; the state is held by `FeedView`).

```swift
enum FeedInspectorKind: Equatable { case comments, creator, sound, instrument }
struct FeedInspectorState: Equatable {
    var kind: FeedInspectorKind
    var clipID: Video.ID             // the clip the content belongs to
    var presentedInline: Bool        // decided when it opens; never changes while it is open
    /// What the state becomes when the feed pages to another clip. nil means closed.
    func afterPageChange(to clip: Video.ID, composerHasText: Bool, wideDefault: Bool) -> FeedInspectorState?
}
struct FeedCoveredKey: PreferenceKey { static var defaultValue = false }   // reduce: OR
```

1. What goes in it: comments, a creator's profile, a sound page, an instrument's detail. Nothing else. Source detail (`sourceVideo`), search, saved, activity, challenge takes, remixes, sign in, the post composer and sharing are sheets or popovers in every width.
2. Inline or sheet is decided once, when it opens: inline if `FeedLayout.make(...).inspectorInline`, otherwise a form sheet using today's sheet code. A sheet stays a sheet if the window grows. An inline inspector closes if the window stops being wide enough (content under 700 pt, or compact); it does not turn into a sheet.
3. Playback. The feed keeps playing beside an inline inspector. The feed pauses whenever it is covered: any sheet (including the inspector's own sheet form), a full-screen cover, a share popover, a dialog. `allowsFeedPlayback` (L84-89) and `engagementTarget` are computed from "covered", not from "some sheet item is non-nil", so an inline inspector does not pause the clip or stop watch-time counting. Screens shown inside the inspector that open something of their own over the feed (`PublicCreatorView`'s clip cover at L1229, the sound page's take sheet at `SoundPageView.swift` L233, the comment action dialog) set `FeedCoveredKey` to true while it is up, and that counts as covered.
4. Paging to another clip while the inspector is inline (`afterPageChange`). Comments re-target to the new clip: `clipID` changes and the list reloads. The exception is a composer holding unsent text: then the inspector stays on the old clip, its header says "Comments on the previous clip" and offers a "Show current" button. Creator, sound and instrument content belongs to the clip it was opened from: on a page change the inspector returns to comments for the new clip when the `wide` default (item 6) is on, and closes otherwise.
5. Closing. One function, `closeInspector()`, is the only way it closes: its close button, Escape, a second press of the control that opened it, the window becoming too narrow, leaving the Feed tab. It runs what the sheets' `onDismiss` runs today: `resumePerformance` and `refreshVideoControls`. The hosted views (`CommentsView`, `CreatorProfileSheet`, `SoundPageView`, the instrument detail) each gain `onClose: (() -> Void)? = nil` and call it instead of `dismiss()` when it is set, the same pattern as `ControlSheet` (2.6). `CommentsView`'s close button and `SoundPageView`'s Done (L218) are the existing `dismiss()` calls.
6. Default in `wide`. The inspector is open on comments for the current clip whenever the Feed tab is showing. It has a 56 pt header that names the clip (creator, sound title) and a collapse button (`feed-inspector-toggle`). Collapsing is remembered in `@AppStorage("feedInspectorCollapsed")`; the same button, the C key, or the comments button on the action rail opens it again. In `regular` it is closed until the user opens something.
7. Layout inside. 380 pt is phone width, so each hosted view uses its phone layout, without detents. The comments composer is pinned to the bottom of the column and is the only part of the feed that moves above the software keyboard. The video stage does not resize when the keyboard appears.
8. Theater mode hides the inspector without changing its state; leaving theater mode shows it again.

| Screen (file) | Regular, portrait | Regular, landscape | Compact |
|---|---|---|---|
| Feed root (`Social/FeedView.swift` `feedCanvas` L100-316, `PagedFeed` L2525, `FeedCell` L2128) | Paging stays vertical, one clip per page, page height = window height. Each cell centres the video stage; the rest of the cell is black. No bottom bar. | Same, with the inspector column (open by default, see the contract). | As today: video fills the window, bottom bar drawn through `navigation:`. |
| Feed header and options menu (`overlaidHeader` L395-441, `feed-options`, `search-posts`, `saved-performances`, `activity-inbox`, mute, `feed-fullscreen`) | Spans the content width with 24 pt side padding, top = safe area + 16. Menu at the leading edge, actions at the trailing edge. It may overlap the top of the stage, as on iPhone. | Same; with a 384 pt stage it sits clear of the video. | As today. |
| Action rail with Share and More menus (`FeedActionRail` L2243, width 52) | Outside the stage when 84 pt is free, bottom edge 96 pt above the stage bottom; otherwise inside (trailing padding 15). Share and More are `Menu`s, so the share popover and the dialogs they lead to are anchored to the menu labels with `popoverAnchorSource` (4.4). | Outside. | As today. |
| Playback controls and scrubber (`FeedStationaryPlaybackControls` L2103, `FeedProgressStrip` 44 pt) | Width = stage width, at the stage bottom. | Same. | As today. |
| Full screen (theater) mode (`aspectFit: isFullscreen`, L2152-2155) | Nav rail, header and captions hidden; clip fitted to the whole window on black; exit with the button, F or Escape. | Same. | As today. |
| Empty, loading, error, toast (`emptyState`, max width 360) | Centred in the content area; toast at the top centre, max width 420. | Same. | As today. |
| Feed dialogs: delete, allow audio download, report (L295, L300, L307, on the canvas today) | Delete and report: anchored to the rail's More button. Allow audio download: anchored to the rail's Share button. All three through `popoverAnchorSource` and `anchoredPresentation`, because the triggers are menu items. | Same. | Same action sheets as today. |
| Share video, Challenge a friend, downloaded-audio share (`VideoShareSheet` L1841; call sites L223-226, L1686-1687, L1885-1888) | `sharePresenter`, anchored to the triggering button (through `anchoredPresentation` for the rail's Share menu); the completion still records the share (L1846). | Same. | As today. |
| Search (`PostSearchView` L1300) | Form sheet; field focused on open; results list. Cmd-F opens it. | Same. | As today. |
| Saved, Challenge takes, Remixes (`PerformanceLibraryView` L1895) | Form sheet. Rows get a context menu (Remove) beside the swipe action (L1978). | Same. | As today. |
| Activity inbox and notification target (`ActivityInboxView` L999, `NotificationPerformanceView` L1083) | Form sheet; target pushes inside it. | Same. | As today. |
| Creator profile, others (`CreatorProfileSheet` L1139, `PublicCreatorView` L1161) | Inspector 380 pt when the content is at least 700 pt wide (11-inch portrait: yes; mini portrait: form sheet). Clip grid 3 columns. Its clip cover (L1229) counts as covering the feed. | Inspector 380 pt; clip grid 3 columns. | As today. |
| Performance detail (`PerformanceDetail` L1582; player `min(430, width * 1.19)`, cap 560 at L1630 / L1651; sheets L1686-1712) | Container under 700 pt: one column, player height `min(560, containerHeight * 0.55)`; the player keeps today's plain fit (`aspectFit: true`, L1726). Container 700 pt or more: two columns, player column 360 pt, details beside it (max 420). | Same rule by container width. | As today. |
| Comments (`Social/CommentsView.swift`; detents L65, dialog L75-111, composer L339) | Inspector 380 pt when the content is at least 700 pt wide, otherwise form sheet. The one action dialog (state `action`, L75-111) is anchored to the comment's menu button through `anchoredPresentation`. Cmd-Return sends. "Comments are off" keeps its message in the column. | Inspector 380 pt, open by default, no detents, composer pinned to the bottom of the column, video keeps playing. | As today. |
| Sound page (`Social/SoundPageView.swift`; cap 560 L209, 3-column grid L197-199, 9:16 tiles L422, `ShareLink` L220, take sheet L233) | Inspector 380 pt when the content is at least 700 pt wide, otherwise form sheet. 3 columns. `ShareLink` unchanged. | Inspector 380 pt; 3 columns. | As today. |
| Instrument detail and source detail (FeedView L252-294) | Instrument detail: inspector or form sheet by the same rule. Source detail: always a form sheet; the feed pauses. | Same. | As today. |
| Post instrument sheet, My instruments, Instrument editor | See 3.1. | See 3.1. | As today. |
| Account tab, Edit profile, Blocked users, Notification settings, Appearance, Usage analytics, Sign in | See 3.1. | See 3.1. | As today. |
| Moderation queue, detail, audit log (`Social/ModerationView.swift`; caps 650 at L60 / L257 / L509, player 9:16 max 460 L301-302, dialog L268) | Page sheet. Caps and player stay. Dialog on its button. Moderator-only, so no further work. | Same. | As today. |
| Post composer | See 3.2. | See 3.2. | As today. |
| In-feed reply and challenge overlays (`Social/TakeReplies.swift`: `ChallengeCard` L81-107, `ReplyStrip` L111-169 with 72 x 108 tiles, `ReplyingToPill` L172-195; share at L59) | Inside the video stage at its bottom, max width = stage width - 32. Share through `sharePresenter`. `ReplyingToPill` sits in the stage status stack. | Same. | As today. |
| Daily sound card | See 3.1. | See 3.1. | As today. |
| Deep-linked performance, challenge, comments | Form sheets (3.1). | Same. | As today. |
| Profile clip player (`CreatorVideoView` L1535, `fullScreenCover` at ProfileView L160) | Black cover; video stage rule; close button top-leading, 52 pt below the top; Escape closes. | Same. | As today. |

## 4. Foundation

The foundation is built by one agent on `ipad/native`, in the order below, before the three workstreams start. The only compiler is the "iOS CI" workflow, so each step is one or a few small commits and the next step starts only when CI is green for the previous one.

### 4.1 Order of work

| Step | What | Done when |
|---|---|---|
| F0 | Make `ipad/native` compile and pass today's CI job as it is (`release/1.0.3` had never been compiled when this run started). Compile fixes only. | "Build & Test" is green. |
| F1 | Screenshot suite, committed fixtures and the "Screenshots" job on iPhone and iPad (4.7, 4.8). Take the iPhone baseline. No layout code yet. | The branch `ci-screens/iphone-baseline` exists. |
| F2 | Mechanical file moves and stub files (4.2), preceded by moving `ContentView`'s scattered stored properties into the struct body; the split of the Loops and Presets flags; the project check script; deletion of the two dead files. No behaviour change. | CI green; every gating iPhone screenshot equals the baseline. |
| F3 | Project, `Info.plist` and `project.yml` changes (1.1). The iPad smoke tests in CI. | The iPad steps run (the iPad UI is still the stretched phone layout). |
| F4 | Shared layout code (4.3-4.5) and the pure geometry types (`StageLayout`, `StageProjection`, the pure parts of `TakeFramer` with `PendingReframe`, `CameraOrientation`, `FeedLayout`) with their unit tests (6.1). Nothing uses them yet. | Unit tests green on iPhone and iPad simulators. |
| F5 | Root wiring (4.5): `layoutRoot()`; nav rail overlay in regular width; the feed's `navigation:` view empty in regular width; `StageUIModel.layout` filled in and passed to `engine.updateStageLayout` (stored only); the onboarding overlay framed to the canvas; `StageInstrumentChip(iconOnly:)`; the system-overlays preference moved from the app into `ContentView`; `.commands` attached with every item wired to the router; the 320 x 480 minimum window size; the two window hooks. | iPhone screenshots still equal the baseline; iPad shows the rail; `testModeChangesKeepState` passes. |
| F6 | Hand-over: create `ipad/native-stage`, `ipad/native-social`, `ipad/native-home` from the same commit. | Three branches exist. |

Gate A (6.3) needs a person with an iPad, so it cannot block F6 or any workstream. It is run on the stage workstream's first push that contains camera rotation (2.2) and the capture readout (4.6). It blocks the release (1.13).

As built: F0 to F5 are done and are the head of `ipad/native`; the F1 "done when" is the branch `ci-screens/iphone-baseline` (4.7). The steps were pushed in fewer, larger pushes than the table suggests, because one CI run of the "Screenshots" job takes close to an hour. F6 is left to the workstream agents: each creates its branch from the head of `ipad/native` with its first push.

### 4.2 File moves, new files and the project file

`project.pbxproj` is maintained by hand (object version 77, no synchronised groups). To keep three parallel branches from colliding in it:

- The foundation registers **every** new file any workstream will need, including empty stubs.
- After F2 the project file is frozen. Workstreams do not add, remove or rename files. If a workstream needs one more file it uses its spare stub (`Views/StageExtras.swift`, `Views/HomeExtras.swift`, `Social/SocialExtras.swift`) or asks the integrator.
- Each new Swift file needs four entries with new unique 24-character upper-case hex ids: a `PBXFileReference`, a `PBXBuildFile`, a child entry in its `PBXGroup`, and an entry in the right target's `PBXSourcesBuildPhase`. Generate ids with `python3 -c "import uuid; print(uuid.uuid4().hex[:24].upper())"`.
- New script `ios/HandStrudel/Tools/check_pbxproj.py` (plain Python 3, runs on Linux). It fails with a list when: an object id is defined twice; a build file, group child or build phase entry points to an id that does not exist; a file reference points to a file that is not on disk; a `.swift` file under `HandStrudel/`, `HandStrudelTests/` or `HandStrudelUITests/` is not in exactly one Sources phase of the matching target. It also fails when a file matching `App/ContentView+*.swift` declares a property wrapper (`@State`, `@StateObject`, `@ObservedObject`, `@EnvironmentObject`, `@Environment`, `@AppStorage`, `@SceneStorage`, `@Binding`, `@FocusState`, `@GestureState`, `@Namespace`) or a non-static stored `let` or `var` (one with `=` and no `{` on its line) directly inside an `extension ContentView` block. Swift does not allow stored properties in extensions, and the only compiler is CI, so this is caught before a 10-minute round trip. CI runs the script first. Agents run it before every push.

**Split of `App/ContentView.swift` (2872 lines).** Two commits.

First commit, inside the one file. `ContentView` declares stored properties far below the top of the struct, and an extension cannot hold them. Move these, unchanged, up into the stored-property block (after L152): the `@State` properties at L991, L1869-1870, L1992 and L2171-2172, the stored `private let drumLanes` (L2002-2009) and its nested type `DrumLane` (L1994-2000). Then search the rest of the struct for any other property wrapper or non-static stored `let` / `var` below L152 and move those too. CI must be green before the second commit.

Second commit. The moves are verbatim cut and paste into `extension ContentView { ... }` blocks in new files. To make that compile, remove the `private` modifier from every stored property, nested type and member of `struct ContentView` (L39 to L2621) and from the six private file-level types listed below. Nothing else is edited in this step.

| New file | Receives (line numbers in today's `ContentView.swift`) | Owner afterwards |
|---|---|---|
| `App/AppShell.swift` | `destinations` L501-541, `destinationTabs(overVideo:)` L543-598 and its helpers to L608; the draft notice overlay from `rootContent` L194-207 as `var draftNoticeOverlay: some View`; later the new `NavRail` | home |
| `App/ContentView+Session.swift` | Session and unlock helpers in L610-864: `startSession`, `offerUnlock`, `trySharedSound`, `prepareBacking`, `openInstrument`, `openInstrumentFile` | home |
| `App/ContentView+SocialLinks.swift` | Link helpers in L610-864: `openSocialLink`, `openPerformance` and the push-link and user-activity handlers; function `socialPresentations` (below) | social |
| `App/ContentView+HomePresentations.swift` | Function `homePresentations` (below); `LockedSoundOffer` L2864-2872 | home |
| `App/ContentView+StagePresentations.swift` | Function `stagePresentations` (below) | stage |
| `App/ContentView+SplitTouch.swift` | Split-touch handlers L985-1106 | stage |
| `App/ContentView+Stage.swift` | `randomizeSettings` L1110-1125, `performanceView` L1127-1493, `performanceBackdrop` L1495-1513, `cameraInputStatus` L1515-1530 and helpers to L1553, `noteGridOverlay` L1872-1988, `drumZoneOverlay` L2011-2114 | stage |
| `App/ContentView+StageHUD.swift` | `topBar` L1554-1624 and helpers to L1652, `codePill` / `noteBadge` / `beatRing` L1653-1718, `drumXYPad` L1722-1783, `gridQuickBar` L1787-1865, `bottomControls` L2118-2169, `loopRecordButton` L2174-2234, `backingControls` L2236-2286, `recordButton` L2288-2322 | stage |
| `App/ContentView+Recording.swift` | L2326-2600: `toggleAudioLoop`, `finishAudioLoop`, `startRecordingCountdown`, `startRecording`, `stopRecording`, `finishRecordingUI` and helpers | stage |
| `App/StageSupportTypes.swift` | File-level types L2622-2863: `BackingTrackVolume`, `RecordingCountIn`, `BackingTrack`, `PerformanceAudio`, `RecorderEvents`, `JamInvitation`, `CameraRecoveryBanner`, `JamButton`, `JamStatus`. Drop `private` from `BackingTrack`, `RecorderEvents`, `JamInvitation`, `CameraRecoveryBanner`, `JamButton`, `JamStatus`. | stage |
| `App/ContentView+DebugHooks.swift` | DEBUG code: `startDemoIfRequested` L886-927, `openSampleDraft(at:)` L2603-2620, and the new hooks in 4.6 | integrator |
| `App/StageUIModel.swift`, `App/HomeUIModel.swift` | New (4.5) | stage, home |

`rootPresentations` (L248-342) and the two sheets attached in `body` (L463, L483-487) are regrouped into three functions, one per owner, and `rootPresentations` becomes `socialPresentations(homePresentations(stagePresentations(content)))`:

```swift
extension ContentView {
    /// drafts sheet L250, review sheet L312-326, "Recording" alert L327, SharePlay invitation L332, "SharePlay" alert L335,
    /// and the on-stage Loops and Presets (stageUI.showLoops / stageUI.showPresets, see below)
    func stagePresentations<V: View>(_ content: V) -> some View
    /// Music home's Loops L255-259 and Presets L260-277 (showLoops / showSetups), "HandStrudel" alert L307,
    /// My instruments (body L463), locked-sound paywall (body L483-487)
    func homePresentations<V: View>(_ content: V) -> some View
    /// onOpenURL L278, push links L279, invite rewards L281, user activity L284, linkedChallenge L287, linkedPerformance L293, linkedComments L302
    func socialPresentations<V: View>(_ content: V) -> some View
}
```

Loops and Presets have two owners today through one pair of flags: Music home sets `showLoops` / `showSetups` at L520-521, the stage sets the same flags at L2123 and L1597, and the presets sheet (L260-277) branches on `engine.isRunning`. They are separated in F2 so that no presentation has two owners:

- `StageUIModel` gets `showLoops` and `showPresets` (4.5). The stage's two buttons, and Cmd-Shift-L and Cmd-Shift-P, set those. `stagePresentations` presents them. In compact: the same two sheets as today, with the `engine.isRunning == true` branch of L260-277 moved verbatim (pause on appear, resume on disappear). In regular width: the popovers of 1.6, anchored to the two buttons through `anchoredPresentation`, engine running.
- `showLoops` and `showSetups` stay on `ContentView` and are set only by Music home. `homePresentations` presents them with the `engine.isRunning == false` branch.
- Neither function tests `engine.isRunning` any more. When a session ends, the stage sets its two flags to false.
- In F2 this is done with sheets only (the popovers come from the stage workstream), so every iPhone screenshot still equals the baseline.

What stays in `App/ContentView.swift`: imports and L1-38, the struct declaration and all stored properties (L39-152 plus the ones moved up in the first commit), `rootContent` L153-246, the three-line `rootPresentations`, `rootLifecycle` L344-429, `body` L431-499. After F5 this file is frozen (5.1).

**Split of `Social/FeedView.swift` (3589 lines).** Not done by the foundation. The seven new files below are in the Xcode project as empty files with an owner line, so social can move the types at any time without touching the frozen project file; until then everything is still in `FeedView.swift`. All eight files belong to social, so no two workstreams edit this file. The plan for the move stays as written: whole types move; no type is edited. The table lists every file-level type in the file (47, counted by script at `487962a`).

| New file | Receives (today's lines) |
|---|---|
| `Social/FeedView.swift` (kept) | L1-712: `PerformanceStart`, `SoundLockedKey` and the `EnvironmentValues` extension that uses it, `ProSoundBadge`, `FeedView` (which contains `fixedActionRail`, L339-363), `FeedRefresh`, `FeedMode`, `FeedNavigation`, `FeedOverlayHeights`, `DiscoveryFeedRanking`, `ChallengeRefresh` |
| `Social/FeedModel.swift` | L713-998: `FeedModel` |
| `Social/FeedSheets.swift` | L999-1534: `ActivityInboxView`, `NotificationPerformanceView`, `CreatorProfileSheet`, `PublicCreatorView`, `PostSearchView`, `PerformanceListRow`, `ClipPresetCard`, `PlaylistDirection` |
| `Social/PerformanceDetail.swift` | L1535-1894: `CreatorVideoView`, `PerformanceDetail`, `ClipIsOnScreen`, `VideoShareSheet`, `PerformanceAudioDownload` |
| `Social/PerformanceLibraryView.swift` | L1895-2067: `PerformanceLibraryView` |
| `Social/FeedCell.swift` | L2068-2522: `FeedClipPlayback`, `FeedPlaybackStore`, `FeedStationaryPlaybackControls`, `FeedCell`, `FeedActionRail`, `FeedVideoIcon`, `VideoViewLabel`, `ClipPlaybackSurface`, `ClipPlaybackControls` |
| `Social/PagedFeed.swift` | L2523-2827: `PagedFeed`, `FeedPagingCollectionView` |
| `Social/FeedPlayback.swift` | L2828-3589: `FeedPlaybackGate`, `FeedOpeningFrame`, `FeedVideoPreloader`, `FeedPlaybackPosition`, `QualifiedClipWatch`, `ClipViewReceipt`, `FeedPlaybackController`, `FeedProgressStrip`, `FeedSeekSlider`, `FeedClipFailureMonitor`, `FeedPlayer` |

These 18 private file-level types are used across the new file boundaries and lose `private`: `FeedOverlayHeights`, `ActivityInboxView`, `PublicCreatorView`, `PostSearchView`, `PerformanceListRow`, `ClipPresetCard`, `PlaylistDirection`, `PerformanceDetail`, `VideoShareSheet`, `PerformanceAudioDownload`, `PerformanceLibraryView`, `FeedStationaryPlaybackControls`, `FeedCell`, `FeedActionRail`, `FeedVideoIcon`, `ClipPlaybackSurface`, `ClipPlaybackControls`, `FeedProgressStrip`. These 6 stay private because every use is in their own new file: `SoundLockedKey`, `FeedRefresh`, `ChallengeRefresh`, `NotificationPerformanceView`, `ClipIsOnScreen`, `ClipViewReceipt`. The other 23 are not private today. Before removing `private`, grep the module for another type of the same name. All eight files belong to social.

**Split of `App/ControlSheetView.swift` (1757 lines)**, because it holds a stage screen and two home screens:

| File | Receives | Owner |
|---|---|---|
| `App/ControlSheetView.swift` (kept) | L1-1471: `ControlSheet` and its helpers | stage |
| `Views/LoopShelfView.swift` | L1472-1612: `LoopShelfView` | home |
| `Views/SoundSetupsView.swift` | L1613-1757: `SoundSetupsView`, `SoundPresetFile` (stays private) | home |

**Other new files registered in F2** (empty or minimal until their step):

| Group | Files |
|---|---|
| `Layout/` (new group and folder) | `LayoutContext.swift`, `LayoutMetrics.swift`, `LayoutRoot.swift`, `WindowReader.swift`, `AdaptivePresentation.swift`, `SharePresenter.swift`, `PointerAndKeys.swift`, `AppCommands.swift` |
| `Engine/` | `StageLayout.swift`, `StageProjection.swift`, `TakeFramer.swift`, `CameraOrientation.swift`, `TakeFixture.swift` (DEBUG only) |
| `Views/` | `StageRails.swift` (stage), `HomeColumns.swift` (home), `StageExtras.swift`, `HomeExtras.swift` |
| `Social/` | `FeedLayout.swift`, `FeedInspector.swift`, `AccountColumns.swift`, `SocialExtras.swift` |
| `HandStrudelTests/` | `LayoutContextTests.swift`, `StageLayoutTests.swift`, `StageProjectionTests.swift`, `TakeFramerTests.swift`, `CameraOrientationTests.swift`, `FeedLayoutTests.swift`, `StageMathsTests.swift`, `HomeLayoutTests.swift` |
| `HandStrudelUITests/` | `UITestSupport.swift`, `ScreenshotSuite.swift`, `ScreenshotSuite+Stage.swift`, `ScreenshotSuite+Social.swift`, `ScreenshotSuite+Home.swift`, `IPadSmokeTests.swift`, `IPadSmokeTests+Stage.swift`, `IPadSmokeTests+Social.swift`, `IPadSmokeTests+Home.swift` |

Plain files that are not in the Xcode project: `ios/HandStrudel/Tools/check_pbxproj.py`, `screenshot_pass.sh`, `screenshot_publish.py`, `screenshot_nongating.txt`, and the folder `ios/HandStrudel/Tools/fixtures/` (4.6). There is no `screenshot_diff.py`: the comparison is part of `screenshot_publish.py`.

Deleted in F2 (with their four project entries): `Engine/LoopSharingManager.swift`, `Engine/iMessageManager.swift`. Grep first; they have no references today.

### 4.3 Layout context and metrics

```swift
// Layout/LayoutContext.swift
enum LayoutMode: Equatable, Sendable { case compact, regular, wide }

struct LayoutContext: Equatable {
    var mode: LayoutMode
    var size: CGSize                 // the window's content size, safe areas included, software keyboard ignored
    var safeArea: EdgeInsets         // without the keyboard
    var isCompact: Bool { mode == .compact }
    var isRegular: Bool { mode != .compact }     // regular or wide
    var isWide: Bool { mode == .wide }
    var gutter: CGFloat { get }                  // 16, 24, 32
    static func mode(width: CGFloat, horizontalSizeClass: UserInterfaceSizeClass?) -> LayoutMode
    static let phone = LayoutContext(mode: .compact, size: CGSize(width: 390, height: 844), safeArea: .init())
}

extension EnvironmentValues { var layoutContext: LayoutContext { get set } }   // default: .phone

// Layout/LayoutRoot.swift
extension View {
    /// Applied once, to ContentView in HandStrudelApp. Measures the window inside .ignoresSafeArea(.keyboard), reads the
    /// size class, publishes \.layoutContext, sets the 320 x 480 minimum window size, and honours the two DEBUG
    /// window hooks (--uitest-window, --uitest-window-cycle).
    func layoutRoot() -> some View
}

// Layout/LayoutMetrics.swift
enum LayoutMetrics {
    static let navRailWidth: CGFloat = 88
    static let windowControlsClearance: CGFloat = 52
    static let readableWidth: CGFloat = 640
    static let sidePanelWidth: CGFloat = 380
    static let homeTrailingColumn: CGFloat = 400
    static let accountLeadingColumn: CGFloat = 340
    static let stageRailWidth: CGFloat = 96
    static let minHitTarget: CGFloat = 44
    static let pickerPopover = CGSize(width: 400, height: 560)
    static let smallPopover = CGSize(width: 360, height: 460)
    static let editorPopover = CGSize(width: 420, height: 600)
    static let renamePopover = CGSize(width: 360, height: 200)
}
```

The default environment value is `.phone`, so any view that is not under `layoutRoot()` (previews, unit-hosted views) behaves like an iPhone. Sheets and popovers inherit the window's context.

Because `size` and `safeArea` ignore the software keyboard, nothing that is laid out from the layout context moves when the keyboard appears. The few views that must stay above it use SwiftUI's normal keyboard avoidance and are listed in 2.8.

### 4.4 Reusable containers and modifiers

```swift
// Layout/WindowReader.swift
struct WindowReader: UIViewRepresentable {            // zero-size, reports the UIWindow it is in
    init(_ onChange: @escaping (UIWindow?) -> Void)
}
extension UIApplication {
    var activeKeyWindow: UIWindow? { get }            // key window of the foreground-active window scene
}

// Layout/AdaptivePresentation.swift
enum AdaptiveSheetSize { case form, page }
extension View {
    /// iOS 18+: presentationSizing(.form) or (.page). Earlier: no-op. Apply inside sheet content.
    func adaptiveSheetSizing(_ size: AdaptiveSheetSize) -> some View

    /// Compact: .sheet with the content exactly as given (callers keep their own detents inside it).
    /// Regular: .popover anchored to the view this is attached to, content framed to
    /// (size.width, min(size.height, window height - 80)). The content must scroll.
    func adaptivePopover<Content: View>(isPresented: Binding<Bool>, size: CGSize, arrowEdge: Edge = .top,
                                        @ViewBuilder content: @escaping () -> Content) -> some View
    func adaptivePopover<Item: Identifiable, Content: View>(item: Binding<Item?>, size: CGSize, arrowEdge: Edge = .top,
                                        @ViewBuilder content: @escaping (Item) -> Content) -> some View

    /// Regular: centred, max width; compact: unchanged.
    func readableWidth(_ max: CGFloat = LayoutMetrics.readableWidth) -> some View

    /// Marks a control as something a presentation can point at. Put it on the control the user taps:
    /// a button, a row's button, or the label of a Menu. It publishes the control's bounds upward as an
    /// anchor preference under `id`. Nothing visible changes in any width.
    func popoverAnchorSource<ID: Hashable>(_ id: ID) -> some View

    /// Put it on the view that owns the presentation state, above every source it may point at.
    /// It lays one clear, non-hit-testing view exactly over the source whose id is `id` (when `id` is nil
    /// or not found: a 1 x 1 pt view at the centre) and applies `attach` to that view. Whatever `attach`
    /// adds (confirmationDialog, sharePresenter, adaptivePopover) is therefore anchored to the control.
    /// The clear view is always in the tree and only its frame changes, so a presentation is never torn down.
    func anchoredPresentation<ID: Hashable, V: View>(to id: ID?,
                                                     @ViewBuilder attach: @escaping (Color) -> V) -> some View
}

/// Main content with an optional fixed-width column on the trailing edge. Used by the feed inspector.
/// The main view keeps its identity whether the panel is open or closed.
struct TrailingPanelLayout<Main: View, Panel: View>: View {
    init(isOpen: Bool, width: CGFloat = LayoutMetrics.sidePanelWidth,
         @ViewBuilder main: () -> Main, @ViewBuilder panel: () -> Panel)
}

// Layout/SharePresenter.swift
struct ShareRequest: Identifiable {
    let id = UUID()
    var items: [Any]
    var onCompleted: (() -> Void)? = nil      // called only when the share completed, as ShareSheet does today
}
extension View {
    /// Attach to the control the user taps, or to the clear view from anchoredPresentation.
    /// Compact: .sheet(item:) { ShareSheet(activityItems:onCompleted:) }, exactly today's presentation.
    /// Regular: UIActivityViewController presented from the view's window, with the view as
    /// popoverPresentationController.sourceView and its bounds as sourceRect. onCompleted is called from
    /// completionWithItemsHandler when `completed` is true.
    func sharePresenter(_ request: Binding<ShareRequest?>) -> some View
}

// Layout/PointerAndKeys.swift
extension View {
    /// .contentShape(.hoverEffect, shape) + .hoverEffect(.highlight). It sets only the hover shape.
    /// It must not add a plain .contentShape, which would change hit testing.
    func hoverHighlight<S: Shape>(_ shape: S = RoundedRectangle(cornerRadius: 10)) -> some View
    func hoverLift() -> some View                      // .hoverEffect(.lift)
    /// Adds the context menu only when layoutContext.isRegular.
    func regularContextMenu<M: View>(@ViewBuilder _ menu: @escaping () -> M) -> some View
    /// A hidden button with an unmodified-key shortcut that follows the plain-key rule of 1.8: it is disabled
    /// when `enabled` is false, when a text field has focus, or when the focus system has a focused item.
    func plainKey(_ key: KeyEquivalent, enabled: Bool, perform: @escaping () -> Void) -> some View
}
/// Feeds plainKey. textInputActive follows the begin / end editing notifications of UITextField and UITextView;
/// focusSystemActive follows UIFocusSystem.didUpdateNotification (focusedItem != nil in the key window).
@MainActor final class KeyboardFocusMonitor: ObservableObject {
    static let shared = KeyboardFocusMonitor()
    @Published private(set) var textInputActive = false
    @Published private(set) var focusSystemActive = false
}
enum DeviceCopy {
    static var name: String { get }   // "Mac" when ProcessInfo.processInfo.isiOSAppOnMac, "iPad" on the pad idiom, else "iPhone"
}
```

`App/UIKitBridges.swift` keeps `ShareSheet` for the compact path.

Two ways to anchor a share, dialog or popover, and when to use which:

- **Direct.** The control is an ordinary button and its state is in the same view: attach `confirmationDialog`, `sharePresenter` or `adaptivePopover` to the control itself.
- **Through an anchor.** Use it when the control is a `Menu` item (a menu item has no frame once the menu has closed, so the anchor is the menu's label), when one piece of state serves many rows or tiles, or when the control is in a child view of the state's owner. Put `popoverAnchorSource(id)` on the control, set the id in the same action that sets the state, and attach the presentation inside `anchoredPresentation(to:)` on the owner.

In compact both ways show exactly today's sheet or action sheet.

Call sites each owner converts (complete for `487962a`):

| Kind | Call site | How | Owner |
|---|---|---|---|
| Share | `App/ControlSheetView.swift` L93 (audio export) | direct, on the export button | stage |
| Share | `Views/RecordingDraftsView.swift` L495-501 (video, audio, challenge a friend) | direct, one per button | stage |
| Share | `LoopShelfView` (today `App/ControlSheetView.swift` L1520-1521) | anchor: the row's share button | home |
| Share | `Social/FeedView.swift` L223-226 (share, challenge a friend) | anchor: the Share menu's label in `FeedActionRail` | social |
| Share | `Social/FeedView.swift` L1686-1687 (detail) | direct, in `PerformanceDetail` | social |
| Share | `Social/FeedView.swift` L1885-1888 (downloaded audio) | anchor: the control that started the download | social |
| Share | `Social/InviteRewards.swift` L512-515 | direct, on the invite button | social |
| Share | `Social/InstrumentViews.swift` L266 | anchor: the row's share button | social |
| Share | `Social/TakeReplies.swift` L59 | direct | social |
| Share | `ShareLink` at `Social/ProfileView.swift` L345 and `Social/SoundPageView.swift` L220 | no change | social |
| Dialog | `Views/RecordingDraftsView.swift` L523 | direct, on the Delete button | stage |
| Dialog | `LoopShelfView` L1531 | anchor: the row | home |
| Dialog | `SoundSetupsView` L1714 | direct, on the Import button | home |
| Dialog | `Social/FeedView.swift` L295 (delete), L307 (report) | anchor: the More menu's label | social |
| Dialog | `Social/FeedView.swift` L300 (allow audio download) | anchor: the Share menu's label | social |
| Dialog | `Social/ProfileView.swift` L173 (delete post) | anchor: the tile's menu button | social |
| Dialog | `Social/ProfileView.swift` L931 (remove photo) | direct, on the photo button | social |
| Dialog | `Social/CommentsView.swift` L75-111 | anchor: the comment's menu button | social |
| Dialog | `Social/ModerationView.swift` L268 | direct | social |
| Dialog | `Social/InstrumentViews.swift` L267 | anchor: the row | social |
| Popover | on-stage Presets and Loops (`stagePresentations`) | anchor: `studio-presets-button`, `stage-loop-shelf` (buttons in the HUD files, state in `StageUIModel`) | stage |
| One-scene assumptions | `Social/InstrumentViews.swift` L461-475 (`dismissAllSheets`), `Social/AuthManager.swift` L268-278 (Apple sign-in anchor): use `UIApplication.shared.activeKeyWindow` | - | social |
| Device wording | `Social/PushNotifications.swift` L224, L233 | `DeviceCopy.name` | social |
| Device wording | `App/AppAnalytics.swift` L195 | `DeviceCopy.name` | home |

### 4.5 Root container, commands and shared state

```swift
// App/HandStrudelApp.swift (changed once, in F5, then frozen)
WindowGroup {
    ContentView(theme: theme)
        .layoutRoot()
        // existing modifiers unchanged, except .persistentSystemOverlays(.hidden) (L27), which moves into ContentView
}
.commands { AppCommands(router: .shared) }

// Layout/AppCommands.swift
enum AppCommand: String, CaseIterable {
    case showFeed, showMusic, showAccount, openSettings, openStore, openInstrumentFile
    case startSession, recordTake, recordLoop, toggleHalfSpeed, showLoops, showPresets, makeInstrument
    case nextFilter, previousFilter, randomizeSound, endSession
    case feedNext, feedPrevious, feedPlayPause, feedSearch, feedRefresh, feedShare, feedTheater
    case escape
}
@MainActor final class AppCommandRouter: ObservableObject {
    enum Owner { case shell, home, stage, feed }
    static let shared = AppCommandRouter()
    let events = PassthroughSubject<AppCommand, Never>()
    @Published private(set) var enabled: Set<AppCommand> = []
    func send(_ command: AppCommand)                                  // dropped when not enabled
    func setEnabled(_ commands: Set<AppCommand>, for owner: Owner)    // replaces that owner's set
}
struct AppCommands: Commands { init(router: AppCommandRouter) }       // the menus in 1.9
extension View {
    func onAppCommand(_ command: AppCommand, perform: @escaping () -> Void) -> some View
}

// App/StageUIModel.swift (stage adds properties here, never to ContentView)
@MainActor final class StageUIModel: ObservableObject {
    @Published var layout: StageLayout = .phone
    @Published var panelOpen = false
    @Published var showLoops = false          // on-stage Loops (4.2)
    @Published var showPresets = false        // on-stage Presets (4.2)
    @Published var sizeAtTakeStart: CGSize?
    weak var window: UIWindow?
}

// App/HomeUIModel.swift (home adds properties here)
@MainActor final class HomeUIModel: ObservableObject {
    @Published var showInstrumentImporter = false
}
```

`ContentView` gets two new stored properties in F5: `@StateObject var stageUI = StageUIModel()` and `@StateObject var homeUI = HomeUIModel()`. Plain keys are not router commands; they are `plainKey` buttons owned by each screen (4.4).

Root layout in `rootContent` after F5. **One view tree for every mode.** No `if layout.isCompact { A } else { B }` may wrap a view that holds state. A change of mode only alters padding, frames, opacity, and which `AnyLayout` arranges the same children. That is what lets a window be resized across 640 and 1000 pt without `FeedView`, `StartOverlayView`, `ProfileView`, the stage or any presented sheet being rebuilt (1.5).

- The existing `ZStack` stays. The destinations container, with the always-mounted `FeedView` (L157-165), gets `.padding(.leading, layout.isRegular ? 88 : 0)`.
- `NavRail` is an overlay on the leading edge of the same `ZStack`, added with a plain `if` in regular width when no session is running and the feed is not in theater mode. `destinationTabs` is drawn as today in compact. Both are stateless, so adding and removing them rebuilds nothing else.
- The `FeedView(... navigation:)` call passes `{ overVideo in Group { if layout.isCompact { destinationTabs(overVideo: overVideo) } } }`, so the feed draws the bottom bar only in compact. `FeedView` itself is the same view in every mode.
- The stage (`performanceView`) still covers the whole window, rail included.
- Columns inside a screen (Music home, Account, Review take, drafts) are switched with `AnyLayout` (`HStackLayout` / `VStackLayout`, iOS 16) or with frames and padding on the same children, for the same reason. Music home and Account are rearranged at 1000 pt and may lose their scroll offset there; nothing else may be lost.
- The onboarding overlay on `performanceView` is framed to the canvas by `ContentView.framedToStageCanvas(_:)`: `.frame(width: canvas.width, height: canvas.height)` and an `.offset` from the centre of the safe area to the centre of the canvas, with `canvas = stageUI.layout.canvas`. When the canvas is the whole stage container, which is every iPhone, it applies `frame(nil)` and a zero offset, so nothing moves in compact. (`.position`, as first planned, would have moved the coach on iPhone: the overlay is laid out in the safe area.)
- System overlays. `.persistentSystemOverlays(...)` is applied in `ContentView.body` instead of in the app: on the phone idiom always `.hidden` (today's behaviour); otherwise `.hidden` only while a session is running or the feed is in theater mode, and `.automatic` the rest of the time, so the home indicator and the iPadOS window controls behave normally on Music home, Feed and Account. This is the second allowed idiom check (1.2).
- `NavRail` as written by the foundation (`App/AppShell.swift`): a `VStack(spacing: 8)` of the three `Destination` buttons (64 x 64, icon 22 pt over an 11 pt label), top padding 52 inside the safe area, width 88, full height, background `palette.background` with a 1 pt trailing border in `palette.border` (a material over the feed's video made the labels hard to read), identifiers `tab-feed`, `tab-music`, `tab-account`, container label "Main navigation", container identifier `nav-rail`, `hoverHighlight()` on each button. It is drawn in `rootContent` as `NavRail(selection: $destination, disabled: startingSession)` when `showsNavRail` is true (regular width, no session, feed not in theater mode); the content gets `navRailInset` (88 or 0) of leading padding.
- `StageInstrumentChip` (`Social/InstrumentViews.swift` L439-457) gains `iconOnly: Bool = false` in F5. The default keeps today's chip, and the stage workstream does not have to wait for social.

### 4.6 Test hooks and fixtures (DEBUG only)

Existing hooks stay. New ones, all in `App/ContentView+DebugHooks.swift`, `Layout/LayoutRoot.swift` or `Engine/TakeFixture.swift`:

| Hook | Effect |
|---|---|
| `--uitest-open=<route>` | Opens a screen after launch. Routes before a session: `drafts`, `review` (the sample draft from `HANDSTRUDEL_TEST_CLIP`), `loops`, `presets`, `instruments`, `store`, `sounds`, `appearance`, `learn-picker`, `account`, `feed`, `search`, `saved`, `activity`. Routes that first start a session: `settings-sound`, `settings-play`, `settings-mix`, `settings-capture`, `stage-presets`, `stage-loops`, `make-instrument`. Dispatch goes through three functions, one per owner (`stageUITestRoute(_:)`, `homeUITestRoute(_:)`, `socialUITestRoute(_:)`), each in that owner's file. |
| `HANDSTRUDEL_TEST_OPEN_URL=<url>` | One second after launch the URL is given to the same handler as `onOpenURL` (`handstrudel://watch\|comments\|sound\|play\|reply/<uuid>`). Note that `sound/<uuid>` starts a session with that sound; it does not open the sound page. |
| `--uitest-reset-state` | Before anything else at launch: removes the app's `UserDefaults` persistent domain (loops and presets live there, `Engine/PersistenceManager.swift`), deletes the drafts and My-instruments directories, and signs out locally. Launch arguments such as `-hasSeenOnboarding YES` are not affected. Every screenshot and smoke test passes it, so no test depends on the order they run in. |
| `--uitest-no-auto-review` | Stops the DEBUG code at ContentView L232-243 from opening the review sheet by itself when `HANDSTRUDEL_TEST_CLIP` is set. Passed by every screenshot and smoke test; the review sheet is opened with `--uitest-open=review`. |
| `--uitest-window=<w>x<h>` | `layoutRoot()` draws the app in a centred `w x h` frame on black and computes the layout context from that size (size class compact when `w < 640`). Stands in for Split View, Slide Over and Stage Manager, which UI tests cannot drive. Sheets and popovers still use the real window, so only screens without a presentation are tested this way. |
| `--uitest-window-cycle=<w>x<h>,<w>x<h>,...` | Like `--uitest-window` with the first size. An invisible button `uitest-resize` moves to the next size in the list, wrapping, without relaunching. This is the only way a UI test can cross the 640 pt boundary at run time. |
| `--uitest-fake-recorder` | The record button runs the normal countdown and recording UI. On stop, instead of ReplayKit output, `TakeFixture.write(to:pixelSize:duration:)` writes a clip of the size ReplayKit would give for the current window (window points times display scale; moving colour bars and a 440 Hz tone) to the draft file. Everything after capture (pending reframe, review sheet, reframe task) then runs as normal. ReplayKit does not work in the simulator. |
| `--uitest-reframe=hold\|fail` | `hold`: the reframe task waits until the invisible button `uitest-release-reframe` is tapped. `fail`: `TakeFramer.reframe` throws. |
| `stage-layout-probe` | Invisible accessibility element on the stage. Value: `chrome=<bars\|rails>;over=<0\|1>;canvas=<x>,<y>,<w>,<h>;panel=<0\|1>;video=<aspect, 3 decimals>;take=<x>,<y>,<w>,<h>;wm=<x>,<y>,<w>,<h>`. `over` is `barsOverCanvas`; `wm` is the watermark frame while recording and zeros otherwise; everything is in window points. |
| `feed-layout-probe` | Invisible accessibility element on the feed. Value: `stage=<x>,<y>,<w>,<h>;rail=<inside\|outside>;inspector=<none\|inline\|sheet>;kind=<comments\|creator\|sound\|instrument\|->;clip=<id>;inspectorClip=<id\|->;playing=<0\|1>`. |
| `layout-mode-probe` | Invisible accessibility element at the root. Value: `<compact\|regular\|wide>;<w>x<h>`. |
| `recording-watermark` | Accessibility identifier on the watermark view (2.7). |
| `take-capture-readout` | One line of text under the player in the review sheet, shown in DEBUG builds only, for drafts that have a `captureNote` (2.7): `capture=<w>x<h>px;window=<w>x<h>pt;screen=<w>x<h>pt;scale=<s>;match=<window\|screen\|unknown>;fallback=<0\|1>;final=<w>x<h>`. iPhone drafts never have a note, so iPhone screenshots do not change. Read by a person in Gate A (6.3) and by `testFakeRecordingMakesPortraitDraft`. |

What exists after the foundation, and who adds the rest:

| Hook | State |
|---|---|
| `--uitest-open=<route>` | Exists for `drafts`, `review` (in `stageUITestRoute`), `loops`, `presets`, `instruments` (`homeUITestRoute`), `feed`, `account` (`socialUITestRoute`). An unknown route prints a line and does nothing. Each owner adds its other routes to its own function. |
| `HANDSTRUDEL_TEST_OPEN_URL` | Exists. |
| `--uitest-reset-state` | Exists (`UITestState.resetIfRequested()`, called first in `HandStrudelApp.init`). It does not sign out: the session is kept by the Supabase client. The 25 screenshot tests of the foundation do not pass it; `IPadSmokeTests.launch` passes it unless `reset: false`. |
| `--uitest-no-auto-review` | Exists. Passed by `IPadSmokeTests.launch`. `ScreenshotSuite.test70_ReviewTake` still relies on the automatic review sheet. |
| `--uitest-window`, `--uitest-window-cycle`, `uitest-resize`, `layout-mode-probe` | Exist (`Layout/LayoutRoot.swift`). The probe is only in the tree with `--uitesting`. |
| `--uitest-fake-recorder`, `--uitest-reframe`, `uitest-release-reframe`, `stage-layout-probe`, `recording-watermark`, `take-capture-readout` | stage |
| `feed-layout-probe` | social |

```swift
// Engine/TakeFixture.swift (DEBUG only). The signature is fixed. The body is a stub that throws
// TakeFixture.WriteError.notImplemented: stage writes it together with the fake recorder.
enum TakeFixture {
    /// AVAssetWriter: H.264 video of `pixelSize` at 30 fps with one AAC audio track, `duration` seconds long.
    static func write(to url: URL, pixelSize: CGSize, duration: TimeInterval) async throws
}
```

Committed fixtures, made once with `ffmpeg` and committed; CI never generates them. All are in `ios/HandStrudel/Tools/fixtures/`:

| File | What | Used as |
|---|---|---|
| `phone-clip.mp4` | portrait clip, 2 s, 30 fps, H.264 with an AAC tone, 36 KB | `HANDSTRUDEL_TEST_CLIP` (review), `FIXTURE_CLIP` (feed) |
| `phone-thumb.jpg` | its poster frame | `FIXTURE_THUMBNAIL` (feed and account tiles) |
| `wide-clip.mp4` | landscape clip, 2 s, same encoding | not used yet: for the fit-over-blur shot (social) |

Still to be added by the workstream that needs them (through the integrator, because `fixtures/` and the fixture server are frozen): `loop.wav` for the Loops shots (home; with `HANDSTRUDEL_TEST_LOOP_CLIP`, `HANDSTRUDEL_TEST_LOOP_ID=00000000-0000-0000-0000-0000000000A1` and `--uitesting`, which `Engine/EngineController.swift` needs all three of), and `surface.handstrudel-instrument` for `HANDSTRUDEL_TEST_OPEN_FILE` (social).

`tests/web/fixture.mp4` (96 x 160, video only) belongs to the web tests; it is neither changed nor used here. Remote-config shots pass their rows inline in `HANDSTRUDEL_REMOTE_CONFIG_FIXTURE`, as `RemoteConfigUITests` does. CI passes every fixture path as `$GITHUB_WORKSPACE/...`, because the simulator app reads host paths.

`scripts/notification-ui-fixture.mjs` (owner: integrator) is unchanged. `Tools/screenshot_pass.sh` starts it for every pass with `FIXTURE_CLIP`, `FIXTURE_THUMBNAIL`, `FIXTURE_ENGAGEMENT=1`, `FIXTURE_REPLIES=1`, `FIXTURE_SOUND_PAGES=1` and `FIXTURE_ACCOUNT_CLIPS=1` on port 8765. Serving a second clip with its own size (for the wide-clip shot) is a change social asks the integrator for. `scripts/daily-sound-ui-fixture.mjs` is a separate server; it is not changed and not started by CI today.

Signed-in screens use the existing fixture sign-in (`profile@example.test`, code `123456`): `ScreenshotSuite.signInToFixtureProfile()`.

### 4.7 CI (`.github/workflows/ios.yml`)

As built. The plan had four jobs, workflow artifacts and refs under `refs/ci/`; one job that publishes to ordinary branches does the same work with nothing an agent cannot read.

Triggers: push to `main`, `release/**` and `ipad/**`, pull requests, and manual runs (`workflow_dispatch`), with the path filter `ios/**`, `scripts/notification-ui-fixture.mjs`, `.github/workflows/ios.yml`. A push that touches none of these starts no run. The concurrency group cancels the run in progress when a newer commit is pushed to the same branch, so a push made before the "Screenshots" job has published loses that run's images.

Two jobs, both on `macos-15` with Xcode 26.3 and the iOS 26.2 simulator runtime:

1. **Build & Test** (iPhone 16, about 15 min, every push and pull request). Unchanged from before: `xcodebuild test` with `-only-testing:HandStrudelTests` and the seven Studio smoke tests of `HandStrudelUITests`. Every unit test of 6.1 runs here.
2. **Screenshots** (about 55 min, timeout 90; every push except to `main`, and manual runs). Steps, each after the build with `if: ${{ !cancelled() }}`, so one failing step never hides the others:
   1. "Check the project file": `python3 Tools/check_pbxproj.py`.
   2. "Build once for every simulator": `xcodebuild build-for-testing` into one derived-data folder.
   3. "iPad smoke tests": `Tools/screenshot_pass.sh ipad11 portrait "$IPAD_TYPE" IPadSmokeTests` (4.8). No pictures.
   4. "Screenshots, iPhone, portrait", "Screenshots, iPad 11-inch, portrait", "Screenshots, iPad 11-inch, landscape": three runs of `Tools/screenshot_pass.sh <device key> <orientation> <device type>`. Each creates a fresh simulator (the iPad type is found at run time by name: the newest "iPad Pro 11-inch", else "iPad Air 11-inch", so no identifier is guessed), turns the hardware keyboard off, sets the status bar to 9:41, starts the fixture server (4.6) on port 8765, and runs `xcodebuild test-without-building -only-testing:HandStrudelUITests/ScreenshotSuite` with `TEST_RUNNER_HANDSTRUDEL_SHOT_ORIENTATION`, `TEST_RUNNER_HANDSTRUDEL_SCREENSHOT_DIR`, `TEST_RUNNER_HANDSTRUDEL_FIXTURE_URL`, `TEST_RUNNER_HANDSTRUDEL_FIXTURE_DIR` and `TEST_RUNNER_HANDSTRUDEL_DISABLE_REVENUECAT=1`. Afterwards `screenshot_publish.py collect` exports the attachments named `SHOT-<screen>` from the result bundle (or, failing that, takes the PNG the suite wrote itself) and writes each as `<screen>__<device>__<orientation>.jpg`, half the simulator's pixel size, JPEG quality 70. A failing test fails the step, and the job; the pictures that were taken are collected either way.
   5. "Write the index and compare the iPhone images with the baseline" (`continue-on-error`): fetches the branch `ci-screens/iphone-baseline` and runs `screenshot_publish.py index`. It first rewrites the landscape images so that their pixels are upright (the simulator stores a landscape screenshot turned, with an EXIF tag that not every tool reads), then writes `index.md`: the source branch, the source commit, the time, the run's address, and one row per screen saying which images exist and how the iPhone image compares with the baseline image of the same name: `same`, `CHANGED (n% of pixels)`, `size changed`, or `new (not in the baseline)`. A pixel counts as changed when a channel differs by more than 24 levels, an image when more than 0.2% of its pixels changed. Screens listed in `Tools/screenshot_nongating.txt` (video, a live stage, an animation) are marked "(moving)" and left out of the last line, "iPhone screens that changed against the baseline". The comparison is a report: it never fails the job. The agent that pushed reads it.
   6. "Publish the screenshots" (`continue-on-error`, so a failed publish does not fail the job): commits the folder as one parentless commit and pushes it to the branch `ci-screens/<source branch with every "/" replaced by "-">` (`ipad/native` gives `ci-screens/ipad-native`, `ipad/native-stage` gives `ci-screens/ipad-native-stage`). The old branch is deleted and created again; nothing is force-pushed and the branch never grows. These branches match none of the workflow's triggers.
   7. "Upload the screenshots": the same folder as a workflow artifact, for people.

The baseline is the branch `ci-screens/iphone-baseline`: the published commit of the first screenshot run, taken at commit `dad908b`, before any layout code. To replace it after an intended change in compact width (1.12), the integrator pushes a published commit there: `git fetch origin ci-screens/ipad-native`, then `git push origin FETCH_HEAD:refs/heads/ci-screens/iphone-baseline` after deleting the old branch with `git push origin --delete ci-screens/iphone-baseline` (two parentless commits are not a fast-forward, and nothing is force-pushed).

How an agent reads the results is in section 7.

### 4.8 The screenshot suite and the iPad smoke tests

`HandStrudelUITests/ScreenshotSuite.swift`, class `ScreenshotSuite: XCTestCase`, as built. Section 7 says how to add a screen.

- `setUp`: `continueAfterFailure = true`; the device is turned to portrait or, when `HANDSTRUDEL_SHOT_ORIENTATION` is `landscape`, to landscape left. The class `tearDown` turns it back to portrait.
- `launch(_ arguments:environment:fixture:seenOnboarding:)`: always `--uitesting` and `HANDSTRUDEL_DISABLE_REVENUECAT=1`; `-hasSeenOnboarding YES` unless `seenOnboarding: false`; with `fixture: true` the app's `SUPABASE_URL` and `MEDIA_BASE_URL` are the fixture server and the key is `notification-fixture-key`, otherwise an unreachable address.
- `shot(_ name:settle:)`: waits (0.8 s unless told otherwise), takes `XCUIScreen.main.screenshot()`, adds it as an attachment named `SHOT-<name>` with `lifetime = .keepAlways`, and also writes `<HANDSTRUDEL_SCREENSHOT_DIR>/<name>.png`.
- Other helpers: `element(_:)`, `expect(_:_:timeout:)`, `tap(_:_:timeout:)`, `startSession()`, `startSession(mode:)`, `openStageSettings(_:)`, `selectStageSettings(_:)`, `closeStageSettings()`, `revealInStageSettings(_:)`, `signInToFixtureProfile()`, `requireFixture()`.
- One test method per launch; a method may take several shots along one path. Methods run in name order on one simulator per pass, so the numbers in their names are the order: `test10` to `test15` Music home, `test20` to `test26` the stage and the store, `test40` to `test42` the feed, `test50` the guest account, `test70` the review sheet (it leaves a draft), `test80` the signed-in account (it leaves an account signed in).
- The 25 screens of the foundation: `Music-Home`, `Change-Sound`, `Scale-Picker`, `Appearance`, `Drafts-Empty`, `Presets`, `Loops`, `Stage-Scale`, `Stage-Settings-Sound`, `Stage-Settings-Play`, `Stage-Grid`, `Stage-Drums`, `Stage-Hands`, `Stage-Onboarding`, `Stage-Camera-Denied`, `Store`, `Feed`, `Feed-Comments`, `Feed-Search`, `Feed-Offline`, `Account-Guest`, `Sign-In`, `Review-Take`, `Account-Signed-In`, `Edit-Profile`.
- There are no shot sets: every pass takes every screen. After hand-over each workstream adds or adjusts shots for its own screens only in its `ScreenshotSuite+<Area>.swift` extension; `ScreenshotSuite.swift` is frozen.

`HandStrudelUITests/UITestSupport.swift` (frozen) holds what every UI test class shares: `XCUIApplication.waitForAccountSettings(timeout:)` and `openAccountSetting(_:timeout:)` (3.1).

`HandStrudelUITests/IPadSmokeTests.swift` and its three extensions run on an iPad simulator only (`XCTSkip` when the test runner's idiom is not pad). `setUp` and `tearDown` put the device in portrait. The core file is the integrator's; each extension belongs to its workstream and is filled in by it. Helpers in the core file, for the extensions to use: `element(_:)`, `launch(_ arguments:environment:fixture:reset:seenOnboarding:)` (always `--uitesting --uitest-no-auto-review`, and `--uitest-reset-state` unless `reset: false`), `requireFixture()`, `tap(_:timeout:)`, `probe(_:timeout:)` (the value of a probe element), `probeField(_:of:)` (one `key=value` field of it), `layoutMode`, `layoutSize`, `waitForLayoutMode(_:timeout:)`, `rotate(_:)` (turns the device and waits until the window has that shape), `assertNavRail(_:)`, `assertNavBar(_:)`.

Core, written by the foundation:

1. `testRotateOnEveryTab`: Music, Feed, Account each rotated portrait, landscape, portrait; `layout-mode-probe` reads `regular`, `wide`, `regular`; `nav-rail` exists, `nav-bar` does not, the three `tab-*` buttons exist and the tab stays selected every time.
2. `testCompactWindowMatchesPhoneLayout`: launch with `--uitest-window=375x812`; `layout-mode-probe` is `compact;375x812`; `nav-bar` exists with its three buttons in one row; there is no `nav-rail`; the same on Account.
3. `testModeChangesKeepState`. (a) Launch with `--uitest-window-cycle=834x1194,600x1194,834x1194`, go to Account, tap `uitest-resize` twice: the mode goes `regular`, `compact`, `regular`, the rail and the bar swap, and Account stays selected. (b) Start a session and tap `uitest-resize` three more times: `close-button` exists and `start-button` does not after each, so the session was not restarted. (c) Full window: start a session in landscape, rotate to portrait and back: the same two assertions; then end the session: Music home and the rail are back. The assertions the plan put here on the feed's clip and search text (`feed-layout-probe`) and on `stage-layout-probe` are added by social and stage, in tests of their own in `IPadSmokeTests+Social.swift` and `IPadSmokeTests+Stage.swift`, because those probes are theirs and this file is frozen. Note for them: the search sheet covers `uitest-resize`, and a tap beside a sheet closes it on iPad, so the resize part needs a screen without a presentation.

Stage (`IPadSmokeTests+Stage.swift`):

4. `testStageRotates`: start a session; `stage-layout-probe` says `chrome=bars` in portrait and `chrome=rails` in landscape with a canvas narrower than the container; `close-button` and `record-button` are hittable in both.
5. `testInlineSettingsKeepsStageLive`: landscape; tap `settings-button`; the probe says `panel=1`; `music-settings-done` closes it (`panel=0`); `record-button` is present throughout. Then open the panel again, choose Learn on the Play tab and pick a song: the panel closes (`panel=0`) and the Learn overlay is on the stage. This covers the second `close()` path (2.6).
6. `testStagePresetsAndLoopsBelongToStage`: landscape, session running; `studio-presets-button` opens Presets while `stage-layout-probe` still exists; close it; the same for `stage-loop-shelf`. End the session; on Music home the Presets shortcut opens Presets as a sheet.
7. `testFakeRecordingMakesPortraitDraft`: landscape, `--uitest-fake-recorder`. While recording, the `wm=` rectangle lies inside `take=` and its width is `140 * take.width / 390` within 1 pt. Stop: the review sheet opens. When "Finishing take" has gone, `take-capture-readout` contains `match=window` and `final=720x1560`.
8. `testFinishingTakeNeverBlocks`: with `--uitest-fake-recorder --uitest-reframe=hold`, the review sheet opens at once with "Finishing take", Post is disabled and Rename works; after `uitest-release-reframe` the label goes and Post is enabled. With `--uitest-reframe=fail`, closing and reopening the draft once leaves it usable: Post is enabled and the readout contains `fallback=1`.
9. `testKeyboardDoesNotMoveStage`: landscape, `--force-ai-instruments`; open Make an instrument and tap `ai-prompt-field`. A software keyboard exists, the probe's `canvas=` is unchanged, and `ai-prompt-field` and `ai-make-button` are hittable.
10. `testStageSharesAndDialogs`: review sheet from `--uitest-open=review`. Share video opens the activity view and it can be dismissed; Delete opens the dialog and Cancel closes it. The app is still in the foreground after each.

Social (`IPadSmokeTests+Social.swift`), all with the fixture:

11. `testInspectorContract`: landscape. `feed-layout-probe` says `inspector=inline;kind=comments` and `playing=1`. Swipe to the next clip: `inspectorClip` equals `clip`. Tap the creator's name: `kind=creator`, `playing=1`. Swipe again: `kind=comments`. Open Search: `playing=0`; close it: `playing=1`. Tap `feed-inspector-toggle`: `inspector=none`; relaunch without `--uitest-reset-state`: still `none`.
12. `testInspectorKeyboard`: landscape; tap the comment field. A software keyboard exists, `stage=` is unchanged and the field is hittable. Type "jkl m": `clip=` is unchanged, so the plain keys are off while typing.
13. `testAccountSettingsReachable`: signed in, in portrait and in landscape: `account-settings-list` exists; `account-sign-out` and `account-delete` exist and are hittable after scrolling; tapping `account-delete` shows today's confirmation and Cancel closes it. Signed out: neither exists and `account-appearance` does.
14. `testSocialSharesAndDialogs`: feed Share menu, Share (activity view opens and closes); Share menu, download audio (the allow dialog opens; Cancel); More menu, Report (dialog; Cancel); a comment's menu (dialog; Cancel); Account, own clip tile menu, Delete (dialog; Cancel); Edit profile, remove photo (dialog; Cancel); the invite card's share; My instruments, a row's share and its delete dialog. The app is still in the foreground after each.

Home (`IPadSmokeTests+Home.swift`):

15. `testHomeSharesAndDialogs`: Loops with the loop fixture: a row's share opens and closes, a row's delete dialog opens and Cancel closes it. Presets: the Import dialog opens and closes.
16. `testHomeColumns`: landscape: `sounds-instrument` exists on Music home without opening anything, and there is no "Change sound" button. Portrait: `sounds-instrument` does not exist until "Change sound" opens its sheet.

Share and dialog call sites that the simulator cannot reach are on the device checklist (6.3) instead: audio export from settings (ControlSheetView L93), the downloaded-audio share (FeedView L1885-1888), the reply strip's share (TakeReplies L59) and moderation (ModerationView L268).

## 5. Ownership

After F6 three workstreams run in parallel:

- **stage**: camera, hand tracking, play surfaces, Learn, instrument surfaces, the control panel, recording, review and drafts.
- **social**: every file in `Social/`, plus the social link handling extracted from `ContentView`.
- **home**: Music home, store and paywall, onboarding, presets and loops, instrument making and pickers, keyboard shortcuts, menu bar, pointer polish in shared components, file opening and drag and drop, and the account and settings screens that live outside `Social/` (appearance, usage analytics).

The directory rule wins where the two lists overlap: the Account tab, sign in, edit profile, notification settings, invite, My instruments, the instrument editor and the post composer are files in `Social/`, so social owns them. Home owns the screens those open that live elsewhere (`StudioThemePicker`, `UsageAnalyticsSettings`, `StoreView`).

### 5.1 Frozen files

Only the integrator edits these after F6. A workstream that needs a change sends the integrator the exact change; it lands on `ipad/native` and the workstreams merge it down.

| File | Why frozen |
|---|---|
| `HandStrudel.xcodeproj/project.pbxproj` | Hand-maintained; three branches adding entries would conflict. All files are pre-registered. |
| `App/ContentView.swift` | What is left after the split: every stored property, `rootContent`, `rootPresentations`, `rootLifecycle`, `body`. New state goes into `StageUIModel` or `HomeUIModel`, new presentations into the owner's `...Presentations` function, new HUD into the stage files. |
| `App/HandStrudelApp.swift` | Changed once in F5. |
| `App/ContentView+DebugHooks.swift` | Test hooks shared by all suites; the hooks file only dispatches to the three owner route functions. (`Engine/TakeFixture.swift` is stage's until its body is written, then frozen.) |
| `Layout/LayoutContext.swift`, `LayoutMetrics.swift`, `LayoutRoot.swift`, `WindowReader.swift`, `AdaptivePresentation.swift`, `SharePresenter.swift` | Shared seams; a signature change affects everyone. |
| `Info.plist`, `HandStrudel.entitlements`, `project.yml` | Build identity. |
| `.github/workflows/ios.yml`; `ios/HandStrudel/Tools/check_pbxproj.py`, `screenshot_pass.sh`, `screenshot_publish.py`, `screenshot_nongating.txt`, `fixtures/*`; `scripts/notification-ui-fixture.mjs` | CI and its fixtures. A workstream that adds a moving screen sends the integrator its name for `screenshot_nongating.txt`. |
| `HandStrudelUITests/UITestSupport.swift`, `ScreenshotSuite.swift`, `IPadSmokeTests.swift` | Shared by all three workstreams. Each extends the suites in its own `ScreenshotSuite+<Area>.swift` and `IPadSmokeTests+<Area>.swift`. |

`HandStrudelUITests/HandStrudelUITests.swift` (3422 lines) is shared but not frozen: a workstream may change only test methods for its own screens, and only when the test itself is wrong for the new layout. No test is deleted, skipped or weakened. Its two call sites that tapped "Account settings" (3.1) already use the helpers of `UITestSupport.swift`, which today can only find the gear, so nothing changes until the list exists.

### 5.2 File by file

"No change expected" means the owner is named in case a change turns out to be needed.

**App/**

| File | Owner | Work |
|---|---|---|
| `ContentView.swift` | integrator | frozen (5.1) |
| `HandStrudelApp.swift` | integrator | frozen |
| `ContentView+DebugHooks.swift` | integrator | frozen |
| `AppShell.swift` | home | `NavRail`, bottom bar, draft notice overlay |
| `ContentView+Session.swift` | home | session start, instrument file opening |
| `ContentView+HomePresentations.swift` | home | Music home's loops and presets, My instruments, paywall presentations; file importer for Cmd-O; drop target |
| `HomeUIModel.swift` | home | home state |
| `AppAnalytics.swift` | home | device wording (L195); form-sheet sizing of `UsageAnalyticsSettings` |
| `UIKitBridges.swift` | home | keeps `ShareSheet`; no change expected |
| `CrashDiagnostics.swift`, `Funnel.swift` | home | no change expected |
| `ContentView+Stage.swift` | stage | canvas framing, surfaces, status stack |
| `ContentView+StageHUD.swift` | stage | bars and rails |
| `ContentView+Recording.swift` | stage | take region, watermark, reframe, lock |
| `ContentView+SplitTouch.swift` | stage | no change expected |
| `ContentView+StagePresentations.swift` | stage | drafts, review, SharePlay invitation, on-stage Loops and Presets |
| `StageSupportTypes.swift` | stage | `CameraRecoveryBanner` wording and width |
| `StageUIModel.swift` | stage | stage state, including `showLoops` and `showPresets` |
| `ControlSheetView.swift` (`ControlSheet` only) | stage | `onClose` and `close()`, inline panel, pickers and the Presets entry as popovers, pause rule for sheets opened from the panel, share anchor |
| `ContentView+SocialLinks.swift` | social | deep links, push links, linked sheets |

**Layout/** (new)

| File | Owner | Work |
|---|---|---|
| `LayoutContext.swift`, `LayoutMetrics.swift`, `LayoutRoot.swift`, `WindowReader.swift`, `AdaptivePresentation.swift`, `SharePresenter.swift` | integrator | frozen |
| `AppCommands.swift` | home | menus, enablement, shortcut list (written by the foundation in F5, then home's) |
| `PointerAndKeys.swift` | home | hover styles, `plainKey`, `KeyboardFocusMonitor`, `DeviceCopy`, context-menu helper (written by the foundation in F4; its signatures are fixed by 4.4 because social and stage call them) |

**Engine/**

| File | Owner | Work |
|---|---|---|
| `StageLayout.swift`, `StageProjection.swift`, `TakeFramer.swift`, `CameraOrientation.swift` | stage | written by the foundation; stage maintains them and implements `TakeFramer.reframe` |
| `TakeFixture.swift` | stage, then integrator | DEBUG clip writer for the fake recorder and `TakeFramerTests`. The signature is fixed and the body is a stub that throws; stage writes the body, after which the file is frozen. |
| `HandTrackingManager.swift` | stage | rotation on iOS 17+ and the iOS 16 triggers, Center Stage, interruption reason, `makeHandData(landmarks:videoAspect:)` with rotation, the Mac path, `DemoDirector` |
| `EngineController.swift` | stage | `stageLayout`, `stageProjection`, `updateStageLayout`, `configureWheelManager` |
| `ChordMelodyModeManager.swift`, `ChordMelodyModeController.swift` | stage | projection, radius fraction, lane padding |
| `GridModeManager.swift`, `GridModeController.swift`, `DrumModeManager.swift`, `DrumModeController.swift` | stage | projection, lane padding |
| `LearnModeManager.swift`, `LearnModeController.swift` | stage | projection, lane padding |
| `InstrumentSurfacePlayer.swift` | stage | layout and projection instead of `UIScreen` |
| `WatermarkManager.swift` | stage | take region, `scale` parameter, identifier |
| `MelodicModeController.swift`, `SoundFontModeController.swift`, `ModeController.swift`, `HandMapper.swift`, `ParamSmoother.swift`, `PinchDetector.swift`, `SaveGestureDetector.swift`, `MotionManager.swift`, `HapticManager.swift`, `SpatialAudioManager.swift`, `SoundFontEngine.swift`, `StrudelBridge.swift`, `MIDIProbe.swift`, `JamSession.swift`, `LoopRecorder.swift`, `AudioLooper.swift`, `AudioExporter.swift`, `LiveActivityManager.swift`, `SiriShortcuts.swift`, `WatchSessionManager.swift` | stage | no change expected |
| `PersistenceManager.swift` | home | no change expected |
| `LoopSharingManager.swift`, `iMessageManager.swift` | foundation | deleted in F2 |

**Models/**

| File | Owner | Work |
|---|---|---|
| `InstrumentSurfaceGeometry.swift` | stage | `playRect(canvas:safeArea:barsOverCanvas:)` |
| `InstrumentSpec.swift`, `InstrumentLayout.swift`, `CameraFilter.swift`, `HandTheme.swift`, `LearnSong.swift`, `NoteTrack.swift`, `MappingConfig.swift`, `MusicTheory.swift`, `ChordProgression.swift`, `ParamDefs.swift`, `MusicConfig.generated.swift`, `Snippet.swift`, `Loop.swift` | stage | no change expected |
| `StoreManager.swift`, `RemoteConfig.swift`, `InstrumentCatalog.swift`, `InstrumentDocument.swift`, `SoundFontInstrument.swift`, `AIInstrument.swift` | home | no change expected |

**Views/**

| File | Owner | Work |
|---|---|---|
| `CameraView.swift`, `HandOverlayView.swift`, `ChordMelodyOverlayView.swift`, `RadialChordMelodyOverlayView.swift`, `SplitChordMelodyOverlayView.swift`, `SplitTouchOverlay.swift`, `GridTouchView.swift`, `InstrumentSurfaceView.swift`, `WeaveView.swift`, `LearnOverlayView.swift` | stage | canvas framing, scale, projection |
| `LearnSongPicker.swift` | stage | adaptive grid, Done button |
| `RecordingDraftsView.swift` | stage | `RecordingDraft.pendingReframe`, `reframeFallback` and `captureNote`; the reframe task and `reframeProgress` in `RecordingDrafts`; the "Finishing take" state; review columns, drafts split and empty state, rename popover, share and dialog anchors |
| `StageRails.swift`, `StageExtras.swift` | stage | new: rail views; spare |
| `StartOverlayView.swift` | home | home columns, carousel, pickers, scale editor grid |
| `HomeColumns.swift`, `HomeExtras.swift` | home | new: wide layout pieces; spare |
| `LoopShelfView.swift`, `SoundSetupsView.swift` | home | context menus, share and dialog anchors, drag out |
| `StoreView.swift`, `PaywallOverlay.swift` | home | plan cards two across, sheet sizing |
| `StudioTheme.swift` | home | appearance popover content |
| `OnboardingView.swift` | home | must lay out in whatever frame it is given; the root gives it the canvas frame (F5) |
| `MakeInstrumentPanel.swift` | home | 44 pt close button, Return key; stage supplies the slot and its max width |
| `RemoteUpdateGate.swift` | home | banner and blocker widths |

**Social/** (all social)

| File | Work |
|---|---|
| `FeedView.swift` | stage rule, header, overlay heights (navigation 0 in regular), inspector state and contract, playback from "covered", `plainKey` buttons, `anchoredPresentation` for the rail's menus, `feed-layout-probe` |
| `FeedLayout.swift`, `FeedInspector.swift`, `AccountColumns.swift`, `SocialExtras.swift` | new: pure layout (written by the foundation), inspector column and its state, account columns and settings list; spare |
| `FeedModel.swift`, `FeedSheets.swift`, `PerformanceDetail.swift`, `PerformanceLibraryView.swift`, `FeedCell.swift`, `PagedFeed.swift`, `FeedPlayback.swift` | In the project, empty, until social moves the types of 4.2 out of `FeedView.swift` into them. The rows below that name one of these files describe the work on the types that will live there; until the move, that work is in `FeedView.swift`. |
| `FeedCell.swift` | centred stage, rail inside or outside, `popoverAnchorSource` on the Share and More menu labels |
| `FeedPlayback.swift` | fit-or-fill rule with blurred thumbnail in `FeedPlayer` / `PlayerView.setAspectFit(_:)` (L3513); callers that pass `aspectFit: true` keep plain fit |
| `PagedFeed.swift` | idle snap for wheel and key scrolling: when `scrollViewDidScroll` fires while the view is not tracking, dragging or decelerating, wait 0.12 s; if the offset is then not on a page boundary, animate to the nearest page |
| `PerformanceDetail.swift` | player sizing, two columns from 700 pt, share anchors (old L1686-1687, L1885-1888) |
| `FeedSheets.swift`, `PerformanceLibraryView.swift` | form-sheet sizing, context menu Remove, readable width |
| `FeedModel.swift` | no change expected |
| `CommentsView.swift` | `onClose`, inspector variant without detents, dialog anchor, Cmd-Return, composer above the keyboard, `FeedCoveredKey` for its dialog |
| `SoundPageView.swift` | `onClose`, inspector variant, `FeedCoveredKey` for its take sheet (L233) |
| `ProfileView.swift` | account columns; `AccountSettingsItem` array feeding both the gear menu and the settings list; guest, loading and error column; adaptive grid; dialog anchors |
| `SignInView.swift` | max width 420, Return submits |
| `PushNotifications.swift` | device wording (L224, L233) |
| `InviteRewards.swift` | share anchor (L512-515), sheet sizing |
| `InstrumentViews.swift` | share and dialog anchors (L266, L267), editor Cancel in regular width, `dismissAllSheets` (L461-475). `StageInstrumentChip(iconOnly:)` is added by the foundation in F5. |
| `AuthManager.swift` | Apple sign-in anchor uses `activeKeyWindow` (L268-278) |
| `TakeReplies.swift` | overlay max widths, share anchor (L59) |
| `DailySoundCard.swift` | adaptive thumbnail count |
| `PostComposerView.swift` | preview aspect, Cmd-Return |
| `ModerationView.swift` | dialog anchor (L268), page sheet |
| `VideoUploader.swift`, `FeedService.swift`, `ModerationService.swift`, `MyInstruments.swift`, `PostInstruments.swift`, `ProfileImageStore.swift`, `SocialConfig.swift`, `SocialModels.swift`, `DailySound.swift` | no change expected |

**Tests and other files**

| File | Owner |
|---|---|
| `HandStrudelTests/LayoutContextTests.swift` | integrator |
| `HandStrudelTests/StageLayoutTests.swift`, `StageProjectionTests.swift`, `TakeFramerTests.swift`, `CameraOrientationTests.swift`, `StageMathsTests.swift`; existing `ChordMelodyModeManagerTests`, `DrumModeManagerTests`, `GridModeManagerTests`, `LearnModeManagerTests`, `HandStrudelTests`, `InstrumentLayoutTests`, `InstrumentSpecTests`, `CameraFilterTests`, `MappingConfigTests`, `MusicTheoryTests`, `NoteTrackTests`, `ParamDefsTests`, `ChordProgressionTests`, `LearnSongTests` | stage |
| `HandStrudelTests/FeedLayoutTests.swift`; existing `SocialTests`, `SoundPageTests`, `PostInstrumentTests`, `PushNotificationTests`, `InviteRewardsTests`, `DailySoundTests` | social |
| `HandStrudelTests/HomeLayoutTests.swift`; existing `AIInstrumentTests`, `InstrumentCatalogTests`, `RemoteConfigTests`, `StoreManagerTests`, `SoundFontInstrumentTests`, `DiagnosticsFunnelTests` | home |
| `HandStrudelUITests/UITestSupport.swift`, `ScreenshotSuite.swift`, `IPadSmokeTests.swift` | integrator (frozen) |
| `HandStrudelUITests/ScreenshotSuite+Stage.swift`, `IPadSmokeTests+Stage.swift` | stage |
| `HandStrudelUITests/ScreenshotSuite+Social.swift`, `IPadSmokeTests+Social.swift`, `ModerationUITests.swift`, `PostInstrumentUITests.swift`, `PushNotificationUITests.swift` | social |
| `HandStrudelUITests/ScreenshotSuite+Home.swift`, `IPadSmokeTests+Home.swift`, `AIInstrumentUITests.swift`, `RemoteConfigUITests.swift` | home |
| `HandStrudelUITests/HandStrudelUITests.swift` | shared, rule in 5.1 |
| `.github/workflows/ios.yml`, `ios/HandStrudel/Tools/*` (scripts and `fixtures/`), `scripts/notification-ui-fixture.mjs` | integrator (frozen) |
| `scripts/daily-sound-ui-fixture.mjs`, `tests/web/fixture.mp4` | nobody: not changed |
| `promo/lib/choreo.mjs` (`GEOM`) | stage |

### 5.3 Seams each workstream uses

All signatures below are defined in sections 2 and 4 unless written out here. The foundation delivers them compiled and tested before hand-over.

**Stage** needs:

- `@Environment(\.layoutContext) var layout: LayoutContext`
- `StageLayout.make(container:safeArea:mode:panelOpen:) -> StageLayout`, `StageLayout.phone`, and every field listed in 2.1
- `StageProjection` (all four functions)
- `TakeFramer.takeRegion(canvas:surface:)`, `.plan(region:window:)`, `.watermarkScale(plan:region:)`, `.capture(_:videoSize:)`, `.fallbackPlan(videoSize:)`, `.shouldEndTake(sizeAtStart:sizeNow:)`, and `PendingReframe`. Stage implements `TakeFramer.reframe` and the reframe task in `RecordingDrafts`.
- `TakeFixture.write(to:pixelSize:duration:)` (DEBUG): the signature exists and the body throws. Stage writes the body.
- `CameraOrientation.videoOrientation(for:)`
- `StageUIModel` on `ContentView` as `stageUI`, with `showLoops` and `showPresets`
- In `EngineController` (added in F5, storage only):
  ```swift
  private(set) var stageLayout: StageLayout = .phone
  func updateStageLayout(_ layout: StageLayout)      // stores it and calls updateLearnViewport(layout.canvas.size)
  ```
- `WindowReader`, `adaptivePopover`, `adaptiveSheetSizing`, `sharePresenter`, `popoverAnchorSource`, `anchoredPresentation`, `hoverHighlight`
- `func stagePresentations<V: View>(_ content: V) -> some View`, `func stageUITestRoute(_ route: String) -> Bool`
- Router commands to handle with `onAppCommand`: `.recordTake`, `.recordLoop`, `.toggleHalfSpeed`, `.showLoops`, `.showPresets`, `.makeInstrument`, `.nextFilter`, `.previousFilter`, `.randomizeSound`, `.endSession`, `.openSettings` (while a session runs), `.escape`. Stage calls `AppCommandRouter.shared.setEnabled(_:for: .stage)` whenever `engine.isRunning`, `isRecording`, `recordCountdown` or `activeAudioLoop` changes.
- From the foundation (F5): `StageInstrumentChip(iconOnly:)` and the onboarding overlay framed to the canvas. `ReplyingToPill` is used as it is.

**Social** needs:

- `layoutContext`, `LayoutMetrics`, `TrailingPanelLayout`, `adaptiveSheetSizing`, `readableWidth`, `sharePresenter`, `popoverAnchorSource`, `anchoredPresentation`, `regularContextMenu`, `hoverHighlight`, `hoverLift`, `plainKey`, `DeviceCopy.name`, `UIApplication.activeKeyWindow`
- Written by the foundation in `Social/FeedLayout.swift`:
  ```swift
  enum FeedLayout {
      static let stageAspect: CGFloat = 9.0 / 19.5
      static let inspectorMinContentWidth: CGFloat = 700
      static let railOutsideMinSide: CGFloat = 84
      struct Result: Equatable {
          var stage: CGRect            // in content coordinates
          var railOutside: Bool
          var inspectorInline: Bool    // whether an inspector would be a column at this size
          var inspector: CGRect        // .zero unless open and inline
      }
      static func make(content: CGSize, mode: LayoutMode, inspectorOpen: Bool) -> Result
      enum Gravity { case fill, fit, fitOverBlur }
      /// requestedFit: the caller passes aspectFit: true today (detail player, theater mode). Then always .fit.
      /// Otherwise .fill when clipAspect is nil or within 0.80...1.25 of the viewport's, else .fitOverBlur.
      static func gravity(clipAspect: CGFloat?, viewportAspect: CGFloat, requestedFit: Bool) -> Gravity
  }
  ```
  In compact mode `make` returns the whole content as the stage, `railOutside == false`, `inspectorInline == false`.
- `FeedInspectorKind`, `FeedInspectorState` and `FeedCoveredKey` (3.3) are social's own, in `Social/FeedInspector.swift`.
- `FeedView`'s `navigation:` closure: the foundation changes the call in `rootContent` so it returns the bottom bar in compact and nothing in regular width. Social makes `FeedOverlayHeights`' navigation default 0 in regular width (66 stays for compact).
- `func socialPresentations<V: View>(_ content: V) -> some View`, `func socialUITestRoute(_ route: String) -> Bool`
- Router commands to handle: `.feedNext`, `.feedPrevious`, `.feedPlayPause`, `.feedSearch`, `.feedRefresh`, `.feedShare`, `.feedTheater`, `.escape`. `setEnabled(_:for: .feed)` follows `isActive` and whether the feed is covered.
- To open screens home owns from the Account settings list: `StudioThemePicker()` and `UsageAnalyticsSettings()` with the initialisers `ProfileView` already uses (L156-157); the Store through `AppCommandRouter.shared.send(.openStore)`.
- `openAccountSetting(_:)` and `waitForAccountSettings()` in `UITestSupport.swift` already know both the gear and the list (they look for `account-settings-list`), so social does not edit that file. Social switches the four call sites in its own two test files (3.1).

**Home** needs:

- `layoutContext`, `LayoutMetrics`, `adaptivePopover`, `adaptiveSheetSizing`, `readableWidth`, `sharePresenter`, `popoverAnchorSource`, `anchoredPresentation`, `regularContextMenu`, `plainKey`, `HomeUIModel` as `homeUI`
- Ownership of `App/AppShell.swift` (with the `NavRail` the foundation wrote), `Layout/AppCommands.swift`, `Layout/PointerAndKeys.swift`. The signatures in 4.4 and 4.5 are fixed; home changes what is behind them.
- `func homePresentations<V: View>(_ content: V) -> some View`, `func homeUITestRoute(_ route: String) -> Bool`
- Router commands to handle: `.showFeed`, `.showMusic`, `.showAccount`, `.openSettings` (when no session runs: go to Account), `.openStore`, `.openInstrumentFile`, `.startSession`. `setEnabled(_:for: .home)` and `(_:for: .shell)` follow `destination` and `engine.isRunning`.
- Read-only: `stageUI.layout.canvas` (max width for `MakeInstrumentPanel`). Home does not write to `StageUIModel`. `OnboardingView` needs nothing from the stage: the root gives it its frame.
- File opening and drag and drop: Cmd-O shows a `fileImporter` for the content type `com.handstrudel.instrument` and passes the URL to the existing `openInstrumentFile` (L798-809), which opens My instruments. An `.onDrop` for the same type on the shell root does the same; it is ignored while a take or countdown is in progress. Loop shelf rows offer their audio file with `onDrag`. `LSSupportsOpeningDocumentsInPlace` stays `false`.

### 5.4 Working rules

- Each agent works on a local branch made with `git fetch origin` then `git checkout -B wf/<role> origin/ipad/native-<key>` (the first time, when the workstream branch does not exist yet: from `origin/ipad/native`), and pushes with `git push origin HEAD:ipad/native-<key>`. No force push, no pull requests.
- The integrator merges a workstream branch into `ipad/native` whenever its CI is green, in the order stage, social, home, and each workstream then merges `origin/ipad/native` back (a merge commit, never a rebase). The screenshots of every device run on `ipad/native` after each merge.
- Before every push: `python3 ios/HandStrudel/Tools/check_pbxproj.py`. After every push: read the job and step results, then the published `index.md`, then the image of every screen the push changed, on every device (section 7). Do not push again before the "Screenshots" job has published, unless its pictures are not needed: the newer push cancels the run.
- A change that alters an iPhone screenshot that is not marked "moving" is allowed only for an item in 1.12. The integrator then replaces the baseline (4.7) and names the item in the commit message.
- If a file is not in 5.2, it is not to be edited. Ask the integrator.
- No workstream waits for another. Where one needs something from another's file, the seam is in 5.3 and the foundation has already delivered it.

## 6. Verification

### 6.1 Unit tests for layout logic

All run in `HandStrudelTests` on both the iPhone and the iPad simulator. Existing tests keep passing unchanged, except assertions that pin the 0.92 radius for Split or Scale layouts (1.12 item 1); those are updated and the commit says so.

| File | Cases |
|---|---|
| `LayoutContextTests` | `mode(width:horizontalSizeClass:)`: (393, compact) -> compact; (590, compact) -> compact; (320, compact) -> compact; (834, nil) -> compact; (639, regular) -> compact; (640, regular) -> regular; (678, regular) -> regular; (834, regular) -> regular; (999.5, regular) -> regular; (1000, regular) -> wide; (1024, regular) -> wide; (1194, regular) -> wide. `gutter` is 16 / 24 / 32. The default environment value is `.phone`. |
| `StageLayoutTests` | Every row of the table in 2.1, comparing chrome, `barsOverCanvas`, canvas, panel presentation, lanes and scale (scale to 0.01). Plus: rails are 96 pt wide and touch the canvas; with an open inline panel in rails chrome the panel is at `x = container.width - 380` and the trailing rail ends where the panel starts; when `barsOverCanvas` is false in bars chrome, `topBar.maxY <= canvas.minY` and `bottomBar.minY >= canvas.maxY`; the canvas never leaves the container; over a sweep of widths 320-1400 and heights 480-1400 in steps of 20, all three modes, panel open and closed, the canvas aspect is within 0.42 ... 4/3 and both sides are at least 200 pt. For every iPhone screen with its real safe area (top / bottom): 320x568 (20/0), 375x667 (20/0), 414x736 (20/0), 375x812 (50/34), 390x844 (59/34), 393x852 (59/34), 402x874 (62/34), 414x896 (48/34), 428x926 (47/34), 430x932 (59/34), 440x956 (62/34), 320x693 (59/34): the canvas equals the container, `barsOverCanvas` is true, lanes are 0.15 / 0.20 and scale is 1.0. `condensedTopBar` is true at 320 and 374 wide and false at 375. `railOverflow` is true for 1000x480 and 640x480 and false for 700x600. |
| `StageProjectionTests` | Video 0.75 on stage 390/844: x 0.1919 -> 0, x 0.8081 -> 1, y unchanged. Video 0.75 on stage 834/1194: visible width 0.9313. Video 4/3 on stage 1002/834: x 0.0495 -> 0. Video 4/3 on stage 622/834: visible width 0.5594. Video 0.75 on stage 1.0: y 0.125 -> 0, y 0.875 -> 1, x unchanged. Equal aspects: identity. Centre maps to centre for every pair. `camera(fromStage:)` inverts `stage(fromCamera:)` to 1e-9 for a grid of points on every pair. `point(fromCamera:in:)` equals the normalised result times the size. |
| `TakeFramerTests` | `takeRegion`: canvas (0,0,390,844) -> same; canvas (96,0,1002,834) wheel -> (180,0,834,834); same canvas, full -> canvas; canvas (0,0,834,1194) wheel -> canvas; canvas (0,170,320,761) -> canvas; canvas (0,64,700,546) wheel -> (77,64,546,546); canvas (0,64,320,306) wheel -> (7,64,306,306). `plan`: region = window 390x844 -> none; region = window 375x667 -> none; 834x1194 -> letterbox inset (0,265,720,1030); 834x834 -> letterbox inset (0,420,720,720); 1002x834 -> letterbox inset (0,480,720,600); 320x761 in a 320x1100 window -> crop 720x1712; region = window 590x834 -> letterbox inset (0,271,720,1018); region (0,88,590,616) in a 590x834 window -> letterbox inset (0,404,720,752). Output heights are always even. `watermarkScale`: plan none -> 1; region widths 834, 1002, 320 with a plan -> 2.138, 2.569, 0.821. `capture`: pending {region (180,0,834,834), window 1194x834 at (0,0), screen 1194x834, scale 2} with video 2388x1668 -> window, crop (360,0,1668,1668). Pending {region (77,64,546,546), window 700x720 at (247,57), screen 1194x834, scale 2}: video 1400x1440 -> window, crop (154,128,1092,1092); video 2388x1668 -> screen, crop (648,242,1092,1092); video 1000x1000 -> unknown. Pending {region = window 597x417 at (100,100), screen 1194x834, scale 2}: video 1194x834 -> window; video 2388x1668 -> screen. `fallbackPlan`: 2388x1668 -> letterbox inset (0,529,720,502); 720x1560 -> none. `shouldEndTake`: equal sizes -> false; 0.5 pt difference -> false; (1194,834) -> (834,1194) -> true. Decoding: a `RecordingDraft` JSON written at `487962a` (none of the new fields) decodes with `pendingReframe == nil`. Render test, added by stage together with `reframe` and using `TakeFixture`: a 1 s 2388x1668 clip with audio, reframed with crop (360,0,1668,1668) and the letterbox plan, gives a 720x1560 file whose duration is within 0.05 s of the source and which has one audio track. |
| `CameraOrientationTests` | The four interface orientations map name for name; `.unknown` maps to `.portrait`. |
| `StageMathsTests` (stage) | For each pair (video, stage) in [(0.75, 0.4621), (0.75, 0.6985), (4/3, 1.2014), (4/3, 0.7458), (0.75, 1.0), (4/3, 4/3)] and each wheel layout: take the stage-space centre of every wedge at 70% of the wheel radius, convert with `camera(fromStage:)`, feed it to the manager, and expect that wedge index; a point at 99% of the drawn outer radius is inside and at 101% is outside (with `geometry.radius` for split and scale, 0.92 for radial); the canvas centre is the rest zone. Grid, drums, Learn, chord-melody lanes: the stage-space centre of every lane, converted to camera space, returns that lane for every pair, with lane padding (0.15, 0.20) and (0.10, 0.16). `makeHandData`: a synthetic hand in a 0.75 buffer and the same hand in a 4/3 buffer (coordinates rescaled by the pixel sizes) give spread, pinch, fist and curl values equal to 0.01 and a rotation equal to 0.01 rad, for a hand tilted 0, 30 and 90 degrees; with the default aspect the results equal today's values for the existing fixtures. `InstrumentSurfaceGeometry.playRect`: with `barsOverCanvas` true it returns today's insets; with false, 16 pt insets; in both the aspect is within 0.60 ... 1.50 for regular-width canvases. |
| `FeedLayoutTests` (social) | `make`: every row of the first table in 3.3, inspector closed and open, comparing the stage rectangle, `railOutside` and `inspectorInline`. Compact 390x844 -> stage = content, rail inside, not inline. Regular content 699 wide -> not inline; 700 -> inline. `gravity` with `requestedFit` false: (nil, any) -> fill; (0.4615, 0.4621) -> fill; (0.5625, 0.4615) -> fill; (0.4615, 0.5622) -> fill; (0.45, 0.4615) -> fill; (0.4615, 0.4604) -> fill; (0.6985, 0.4615) -> fitOverBlur; (1.333, 0.4615) -> fitOverBlur; (0.4615, 0.7074) -> fitOverBlur; (1.778, 0.4621) -> fitOverBlur. With `requestedFit` true: always fit. `FeedInspectorState.afterPageChange`: comments with an empty composer -> comments on the new clip; comments with text -> unchanged; creator with the wide default -> comments on the new clip; creator without it -> nil; sound and instrument behave like creator. |
| `HomeLayoutTests` (home) | The home column widths as a pure function of content width: 1106 -> leading 618, trailing 400; 936 -> leading 448, trailing 400; 912 -> leading 424; content narrower than 912 in regular mode -> one column of `min(640, width - 48)`. Daily card thumbnail count: card width 358 -> 4; 400 -> 5; 640 -> 6. Router: `send` is dropped when the command is not enabled; `setEnabled` for one owner does not clear another owner's set. |

### 6.2 Screenshots that must exist

Published by CI as `<screen>__<device>__<orientation>.jpg` on the branch `ci-screens/<source branch, "/" as "-">` (4.7, 7), with `<device>` `iphone` or `ipad11`. Every screen is taken on **iPhone 16 portrait**, **iPad 11-inch portrait** and **iPad 11-inch landscape**. There is no iPad 13-inch pass and there are no shot sets or "key" shots today; the Set and Key columns below record who owns a row and which rows matter most.

The table is the target. The foundation wrote 25 of the rows, under these published names (4.8): `Music-Home` (S01), `Change-Sound` (S02), `Scale-Picker` (S04), `Appearance` (S06), `Store` (S07), `Loops` (S09, without the loop fixture: the empty shelf), `Presets` (S10), `Stage-Scale` (S12), `Stage-Grid`, `Stage-Drums`, `Stage-Hands`, `Stage-Onboarding`, `Stage-Camera-Denied`, `Stage-Settings-Sound`, `Stage-Settings-Play`, `Drafts-Empty`, `Review-Take`, `Feed` (S33), `Feed-Comments`, `Feed-Search`, `Feed-Offline`, `Account-Guest`, `Sign-In`, `Account-Signed-In` (S46), `Edit-Profile`. Each workstream adds the other rows of its set in its `ScreenshotSuite+<Area>.swift`, named like the row without the `Snn-` number (`S03-Instrument-Picker` is published as `Instrument-Picker`), and reaches a screen by tapping where the "Reached by" column names a `--uitest-open` route that does not exist yet (4.6).

| Name | Set | Reached by | Key |
|---|---|---|---|
| `S01-Music-Home` | home | `--uitesting` | key |
| `S02-Change-Sound` | home | `--uitest-open=sounds` (in `wide` the panel is inline: Music home scrolled to it) | |
| `S03-Instrument-Picker` | home | S02, tap `sounds-instrument` | |
| `S04-Scale-Picker` | home | S02, tap `scale-picker` | |
| `S05-Progression-Picker` | home | S02, tap the progression row | |
| `S06-Appearance` | home | `--uitest-open=appearance` | |
| `S07-Store` | home | `--uitest-open=store --uitest-store-state=none` | |
| `S08-Paywall` | home | `--force-locked`, tap a locked sound | |
| `S09-Loops` | home | `--uitest-open=loops` with the loop fixture (4.6) | |
| `S10-Presets` | home | `--uitest-open=presets` | |
| `S11-My-Instruments` | social | `HANDSTRUDEL_TEST_OPEN_FILE` = the instrument fixture (opens My instruments with one row) | |
| `S12-Stage-Scale` | stage | tap `start-button` | key |
| `S13-Stage-Split` | stage | session, mode `splitChordMelody` | |
| `S14-Stage-Radial` | stage | session, mode `radialChordMelody` | |
| `S15-Stage-Chord-Melody` | stage | session, mode `chordMelody` | |
| `S16-Stage-Grid` | stage | session, mode `grid` | key |
| `S17-Stage-Drums` | stage | session, mode `drums` | |
| `S18-Stage-Learn` | stage | session, mode `learn` | |
| `S19-Stage-Instrument-Surface` | stage | S11, tap Play on the imported row | |
| `S20-Settings-Sound` | stage | `--uitest-open=settings-sound` | key |
| `S21-Settings-Play`, `S22-Settings-Mix`, `S23-Settings-Capture` | stage | `--uitest-open=settings-play\|mix\|capture` | |
| `S24-Stage-Presets` | stage | `--uitest-open=stage-presets` | |
| `S25-Stage-Loops` | stage | `--uitest-open=stage-loops` | |
| `S26-Make-Instrument` | home | `--force-ai-instruments --uitest-open=make-instrument` | |
| `S27-Onboarding` | home | `--reset-onboarding` and no `-hasSeenOnboarding`, start | |
| `S28-Camera-Denied` | stage | `--uitest-camera-denied`, start | |
| `S29-Recording` | stage | `--uitest-fake-recorder`, start, tap `record-button`, wait for the countdown to end | |
| `S30-Review-Take` | stage | `--uitest-open=review` with `HANDSTRUDEL_TEST_CLIP` | key |
| `S31-Drafts` | stage | `--uitest-open=drafts` with `HANDSTRUDEL_TEST_CLIP` | |
| `S32-Learn-Picker` | stage | `--uitest-open=learn-picker` | |
| `S33-Feed` | social | fixture, `--uitest-open=feed` | key |
| `S34-Feed-Theater` | social | S33, tap `feed-fullscreen` | |
| `S35-Feed-Comments` | social | S33, tap `video-comments-button` (in `wide` the inspector is already open and the tap focuses it) | key |
| `S36-Sound-Page` | social | S33, tap the clip's sound row | |
| `S37-Creator-Profile` | social | S33, tap the creator name | |
| `S38-Search` | social | fixture, `--uitest-open=search` | |
| `S39-Saved` | social | fixture, signed in, `--uitest-open=saved` | |
| `S40-Activity` | social | fixture, signed in, `--uitest-open=activity` | |
| `S41-Performance-Detail` | social | fixture, `HANDSTRUDEL_TEST_OPEN_URL=handstrudel://watch/30000000-0000-0000-0000-000000000001` | |
| `S42-Feed-Share` | social | S33, Share menu, Share | |
| `S43-Feed-Report-Dialog` | social | S33, More menu, Report | |
| `S44-Feed-Offline` | social | no fixture (`SUPABASE_URL=http://127.0.0.1:1`), Feed tab | |
| `S45-Account-Guest` | social | `--uitest-open=account` | |
| `S46-Account-Signed-In` | social | fixture, sign in as `profile@example.test` / `123456` | key |
| `S47-Edit-Profile` | social | S46, Edit profile | |
| `S48-Notification-Settings` | social | S46, `openAccountSetting("Notifications")` | |
| `S49-Sign-In` | social | S45, tap sign in | |
| `S50-Invite-Card` | social | `--uitest-invite-setup`, Account | |
| `S51-Invite-Reward` | social | `--uitest-invite-reward=inviter` | |
| `S52-Post-Composer` | social | fixture, signed in, `--uitest-open=review`, tap Post | |
| `S53-Update-Banner`, `S54-Update-Required` | home | `HANDSTRUDEL_REMOTE_CONFIG_FIXTURE` with the rows for a banner, and for a required update | |
| `S55-Music-Home-XL-Text` | home | S01 with `-UIPreferredContentSizeCategoryName UICTContentSizeCategoryAccessibilityXL` | |
| `S56-Custom-Scale-Editor` | home | `--uitest-pro-scales`, S04, tap New scale | |
| `S57-Daily-Sound-Card` | home | `scripts/daily-sound-ui-fixture.mjs` running, Music home | |
| `S58-Usage-Analytics` | home | `--uitest-open=account`, `openAccountSetting("Usage Analytics")` | |
| `S59-Finishing-Take` | stage | iPad only: `--uitest-fake-recorder --uitest-reframe=hold`, record 2 s, stop | |
| `S60-Draft-Rename` | stage | S31, tap `rename-private-draft` | |
| `S61-Account-Settings` | social | S46. iPhone: the gear menu open. iPad: the list scrolled until `account-delete` is visible. | |
| `S62-Blocked-Users` | social | S46, `openAccountSetting("Blocked users")` | |
| `S63-Deep-Link-Comments` | social | fixture, `HANDSTRUDEL_TEST_OPEN_URL=handstrudel://comments/30000000-0000-0000-0000-000000000001` | |
| `S64-Source-Detail` | social | S33, tap `feed-reply-count` | |
| `S65-Profile-Clip-Player` | social | S46, tap the first clip tile | |
| `S66-Post-Instrument` | social | S33 (the fixture runs with `FIXTURE_INSTRUMENTS=1`), tap the clip's instrument row | |
| `S67-Instrument-Editor` | social | S11, tap Edit on the row | |
| `S68-Feed-Wide-Clip` | social | S33, swipe to the second clip (`wide-clip.mp4`): fitted over blur | |

That is 68 names: 18 home, 21 stage, 29 social. The eight key shots are S01, S12, S16, S20, S30, S33, S35, S46.

Extra shots on iPad Pro 11-inch with the window hook. Only screens without a sheet or popover, because presentations ignore the hook (4.6). Each belongs to the set of its screen.

| Name | Launch | Orientation pass | Screens |
|---|---|---|---|
| `W375-<name>` | `--uitest-window=375x812` | portrait | S01, S12, S16, S33, S46 |
| `W320-<name>` | `--uitest-window=320x480` | portrait | S01, S12, S33 |
| `W700-<name>` | `--uitest-window=700x600` | portrait | S12, S33 |
| `W720-S12-Stage-Scale` | `--uitest-window=700x720` (bars beside the canvas) | portrait | S12 |
| `W1000-S12-Stage-Scale` | `--uitest-window=1000x480` (rail overflow) | landscape | S12 |

Extra shots on iPhone 16 with the device turned to landscape, to prove the portrait lock: `L-S01-Music-Home`, `L-S12-Stage-Scale`, `L-S33-Feed`.

Images in one full run on `ipad/native`: iPhone 67 + 3 = 70; iPad 11-inch portrait 68 + 11 = 79; iPad 11-inch landscape 68 + 1 = 69; iPad 13-inch 8 x 2 = 16. Total 234.

Marked "moving" on iPhone (video, a live stage or an animation; listed in `screenshot_nongating.txt`) today: `Stage-Scale`, `Stage-Grid`, `Stage-Drums`, `Stage-Hands`, `Stage-Onboarding`, `Stage-Camera-Denied`, `Feed`, `Feed-Comments`, `Feed-Offline`, `Review-Take`. Of the rows still to be written the same holds for S12 to S19, S26 to S29, S33 to S37, S41 to S43, S57, S63 to S65, S68, `L-S12`, `L-S33`; the workstream that adds one sends its name to the integrator for the list. Every other iPhone image must be reported as `same` in `index.md`.

Screens with no screenshot, checked on a device instead (6.3): the record countdown number, the song-complete card, Moderation, the SharePlay invitation, system permission prompts, the camera-interrupted banner, and sheets and popovers inside real narrow windows.

A workstream is not done until every image for its screens exists, the agent has opened and looked at each one, and every gating iPhone image equals the baseline or is covered by 1.12.

### 6.3 What only a person with an iPad can check

Use one iPad on iPadOS 26 and, if available, one on iPadOS 16 or 17; one model with the camera on the long edge and one with it on the short edge; a DEBUG build, so the capture readout shows. Items 1 to 4 are **Gate A**. Run them first, as soon as the stage branch has camera rotation and the capture readout, and stop and report at the first failure: the rest of the stage work rests on them. Stop and report at the first failure in items 5 to 8 as well.

Gate A:

1. Start a session. In all four orientations the camera picture is upright and mirrored (raise your right hand: it appears on the right).
2. In all four orientations the skeleton dots sit on your fingertips, at the centre and near all four edges of the canvas. A fingertip on a wedge boundary triggers the wedge drawn under it.
3. Record a 5 s take full screen in portrait and in landscape. Write down `take-capture-readout` from the review sheet both times. Expected: `match=window`, `fallback=0`, `final=720x1560`.
4. Record a 5 s take in Split View (half) and, on iPadOS 26 or with Stage Manager, in a free window. Write down the readout. `match=window` or `match=screen` with a correctly framed video passes. `match=unknown` fails Gate A: report the three sizes so `TakeFramer.capture` can be extended.

Then:

5. Launch in portrait and in landscape. The app fills the screen; the nav rail shows; each tab rotates through all four orientations without losing its place.
6. iPadOS 26, windowed: the window controls at the top-left do not cover the nav rail items, the stage close button or the feed header.
7. Drag the window from full size down to the minimum. Layout switches at 640 and 1000 pt wide without losing the tab, an open sheet or the playing clip. The window cannot go below 320 x 480.
8. Split View at each ratio, Slide Over, and Stage Manager (with an external display if available): every tab is usable; narrow windows look like the iPhone app; in a short window the stage's bars or rails never sit on the wheel.
9. On iPadOS 16: during a session turn the iPad end over end (180 degrees). The picture is upright again within a second.
10. On the short-edge-camera iPad in landscape: the wheel is usable while you sit off-centre. Note how awkward it is.
11. Center Stage is off during a session and stays off when you leave and re-enter one.
12. Pinch, fist, spread and hand rotation respond the same in portrait and landscape.
13. Every mode in both orientations: Scale, Split, Radial, chord and melody halves, grid, drums, Learn, an instrument surface. Highlights follow the hand; nothing sits under a bar or rail.
14. Play by finger and by trackpad or mouse click on wheels, lanes and surface zones.
15. Open the inline settings panel in landscape and portrait. Change instrument, scale, progression and mode while playing: the sound changes at once, no glitch, no crash. Escape and Cmd-. close the panel and never end the session.
16. Software keyboard on the stage (no hardware keyboard attached): open Make an instrument in landscape and type. The canvas does not move and the field stays visible. The preset-name field in the inline panel scrolls above the keyboard.
17. With a session running, bring a second app on screen. Either the camera keeps running or the banner explains and touch still plays. Remove the second app: the camera comes back. Record which iPad models keep the camera.
18. Record a take in portrait; in landscape in a wheel mode; in landscape in grid mode. In review each is a portrait video: whole wheel visible, no rails, clean blurred bands, sound in sync, and the watermark the same size relative to the picture as on an iPhone take.
19. "Finishing take": the review sheet opens at once and can be renamed or closed meanwhile. Time it for a 60 s take on the oldest iPad available: 30 s or less. Force-quit the app while it is finishing, reopen the draft: it finishes.
20. Rotate the iPad during the countdown and during a take. Either nothing rotates, or the countdown cancels, or the take stops with the notice and is saved as a draft.
21. Post an iPad take and open it on an iPhone: it fills the screen and nothing important is cut. Open an iPhone take on the iPad: it fills the feed stage.
22. Feed paging by finger, by two-finger trackpad scroll and by mouse wheel: one clip per gesture, always resting on a clip.
23. Feed inspector in landscape: the video keeps playing beside the comments; paging moves the comments to the new clip; with unsent text the inspector stays on its clip and says so; typing a comment does not trigger J, K, L, M, C, F or Space; the composer stays above the software keyboard and the video does not resize.
24. Every share action (list in 4.4): the popover points at the control that was tapped; finishing a share updates the share count; tapping outside dismisses it. Include the four that CI cannot reach: audio export from settings, the downloaded-audio share, the reply strip's share, and anything in Moderation.
25. Every confirmation dialog (list in 4.4): it appears as a popover from the tapped control, including the ones opened from the feed's Share and More menus.
26. Account: Sign out and Delete account are in the settings list in both orientations; deleting a test account works to the end.
27. Hardware keyboard: every shortcut in 1.8. Cmd-. closes sheets and panels and never ends a session. On iPadOS 26 the menu bar shows the menus in 1.9 and items grey out when they do not apply. On older versions holding Cmd shows the list.
28. Full Keyboard Access switched on: Tab, Space and the arrows move and activate the system focus on Feed and Music home; they do not also page the feed, pause the clip or turn the carousel.
29. Pointer: highlights on rail items, buttons and rows; lift on cards; context menus on secondary click. Taps and clicks land exactly where they did before on iPhone-sized controls.
30. System overlays, on iPadOS 16, 17 or 18 and on 26: the home indicator and window controls are visible on Music home, Feed and Account, and hidden during a session and in theater mode.
31. Drag a `.handstrudel-instrument` file from Files onto the app: it opens. Drag a loop from the loop shelf into Files: an audio file arrives.
32. In Files, choose "Open in HandStrudel" for an instrument file; then Cmd-O in the app.
33. Store and paywall: a sandbox purchase and a restore complete in the form sheet.
34. Sign in with Apple: the system sheet appears over the app window. Edit profile: the photo picker opens and returns.
35. A SharePlay invitation arrives and opens the invitation sheet. The record countdown number is centred on the canvas. The song-complete card is centred and at most 420 pt wide.
36. Oldest supported iPad available: a session holds a steady frame rate in landscape with the settings panel open.
37. Largest text size and VoiceOver: the nav rail, both stage rails, the settings panel, the feed inspector and the Account settings list are reachable and read in a sensible order.
38. Mac pass (Apple silicon Mac, the iPad version): launch; resize the window across 640 and 1000 pt; start a session: the picture is upright and mirrored and the rotate-camera control still works; gestures respond; record a take and note the readout; the menu bar has the menus of 1.9. If this cannot be run or fails, untick Mac availability for this version (1.13).
39. iPhone pass: Music, session, record, review, post, feed, account on an iPhone at standard zoom. Everything looks as before. On the Scale wheel a hand in the air now triggers the ring it is drawn over. Then switch the iPhone to Display Zoom (or use a 320 pt wide iPhone): the stage's top bar is the condensed one and nothing is cut off.

## 7. Screenshots: how to add one and how to read them

The only way to see the app is the pictures CI publishes. This section is complete for an agent that has never seen the setup.

### 7.1 Adding a screen

1. Open your workstream's file: `ios/HandStrudel/HandStrudelUITests/ScreenshotSuite+Stage.swift`, `ScreenshotSuite+Social.swift` or `ScreenshotSuite+Home.swift`. Never edit `ScreenshotSuite.swift`.
2. Add one method per launch to the `extension ScreenshotSuite` in it. The method launches the app, walks to the screen and calls `shot`:

   ```swift
   extension ScreenshotSuite {
       func test31_StageLoops() {
           launch()                                   // launch(["--uitest-open=loops"]), launch(fixture: true), ...
           guard startSession() else { return }       // helpers record a failure and return false
           guard tap(element("stage-loop-shelf"), "stage-loop-shelf") else { return }
           shot("Stage-Loops")                        // letters, digits and single hyphens only
       }
   }
   ```

3. Name it `test<two digits>_<Name>`. Methods run in name order on one simulator per pass, and state survives from one method to the next. Use `test27` to `test39` for stage, `test43` to `test49` and `test51` to `test69` for social, `test16` to `test19` and `test90` to `test99` for home. From `test70` on a draft exists, and from `test80` on the fixture account is signed in; a method that needs a clean app passes `--uitest-reset-state` in its launch arguments (it removes defaults, drafts and My instruments, but does not sign out).
4. The name given to `shot` becomes the file name. CI publishes `<Name>__iphone__portrait.jpg`, `<Name>__ipad11__portrait.jpg` and `<Name>__ipad11__landscape.jpg`. The suite turns the device before each launch; a method does nothing about orientation.
5. A screen that needs the feed or an account launches with `launch(fixture: true)` and starts with `try requireFixture()` (the method is then `throws`). A signed-in screen calls `signInToFixtureProfile()`.
6. If the screen shows video, a live stage or an animation, send its name to the integrator for `ios/HandStrudel/Tools/screenshot_nongating.txt`, so `index.md` marks it "moving".
7. No project-file change is needed: the three extension files are already in the Xcode project.

### 7.2 Where CI publishes

Every push to a branch `ipad/**` or `release/**` that touches `ios/**` starts the workflow "iOS CI". Its job "Screenshots" publishes to the branch

```
ci-screens/<source branch with every "/" replaced by "-">
```

so `ipad/native` publishes to `ci-screens/ipad-native`, `ipad/native-stage` to `ci-screens/ipad-native-stage`, `ipad/native-social` to `ci-screens/ipad-native-social`, `ipad/native-home` to `ci-screens/ipad-native-home`. The branch holds exactly one commit, the newest run: the images and `index.md`, all at the top level. `index.md` names the source commit; check it is the commit you pushed. The job takes about 55 minutes; a newer push to the same source branch cancels it.

### 7.3 Reading the results

```bash
# 1. Job and step results of your commit (no artifacts are needed, and none can be downloaded).
gh api repos/khalildh/handstrudel/commits/<sha>/check-runs --jq '.check_runs[] | "\(.id) \(.name) \(.status) \(.conclusion)"'
gh api repos/khalildh/handstrudel/actions/jobs/<id of the Screenshots check run> --jq '.steps[] | "\(.name): \(.status) \(.conclusion)"'
gh api repos/khalildh/handstrudel/actions/jobs/<id>/logs > <scratchpad>/job.log     # when a step failed

# 2. The published pictures, for the source branch ipad/native-stage.
git fetch origin ci-screens/ipad-native-stage
git show FETCH_HEAD:index.md                                  # source commit, one row per screen, iPhone vs baseline
git ls-tree --name-only FETCH_HEAD                            # every file
git show FETCH_HEAD:Stage-Scale__ipad11__landscape.jpg > <scratchpad>/Stage-Scale__ipad11__landscape.jpg
```

Then open the file with the Read tool (give it the absolute path); it shows the image. Every image is upright and half the simulator's pixel size: 589 x 1278 for the iPhone, 834 x 1210 and 1210 x 834 for the iPad. Look at every screen your push changed on all three devices. `git show` of a missing name fails: `index.md` says `MISSING` for an image a pass did not take, usually because the test failed before `shot` (the job log has the assertion).

### 7.4 The iPhone baseline

The branch `ci-screens/iphone-baseline` holds the images of commit `dad908b`, before any layout code: the app exactly as `release/1.0.3` draws it. Read it the same way:

```bash
git fetch origin ci-screens/iphone-baseline
git show FETCH_HEAD:Music-Home__iphone__portrait.jpg > <scratchpad>/baseline-Music-Home.jpg
```

`index.md` of every run compares each `<screen>__iphone__portrait.jpg` with the baseline image of the same name. An iPhone image that is not marked "moving" must be `same`, unless the change is one of the eight items of 1.12. A screen added after the baseline is reported as `new (not in the baseline)` until the integrator replaces the baseline (4.7). The baseline also holds the iPad images of that commit, which is what "before" looked like: the phone layout stretched to the iPad's screen in portrait, and a portrait-shaped window in the middle of the screen in landscape. (Its landscape files are stored turned, with an EXIF orientation tag: the Read tool shows them upright, other tools may not.)

## Appendix A. Audit items and where they are handled

| Items | Handled in | Owner |
|---|---|---|
| BUILD-01, BUILD-02, BUILD-03 (scene manifest, indirect input, minimum size; launch colour left as it is), BUILD-04, stage-08 | 1.1, 1.3, step F3 | foundation |
| BUILD-05 | 4.7 | foundation |
| SHELL-01, FEED-07 | 1.5, 4.5, step F5 | foundation, then home / social |
| SHELL-02, SHELL-03, FEED-08, stage-22 | 1.8, 1.9, 4.5 | home (menus), each owner (handlers) |
| SHELL-04, FEED-09 | 1.7 | home (shared styles), each owner (call sites) |
| SHELL-05, stage-10 | 2.7 step 4 | stage |
| SHELL-06, stage-27 | 3.1, 2.4, 2.5 | home, stage |
| SHELL-07, FEED-13, stage-31 | `windowControlsClearance` 52 pt; the window-controls item of the device checklist | foundation |
| SHELL-08 | Cmd-K and the randomize rail button (2.5) | stage |
| SHELL-09, FEED-17 | 4.4 (`activeKeyWindow`); single scene | social |
| HOME-01, HOME-02, HOME-03 | 3.1 Music home | home |
| HOME-04 | 3.1 Daily sound card | social |
| PICK-01, PICK-02, PICK-03 | 1.6, 3.1 | home |
| SET-01, SET-02, SET-03, SET-04, stage-12 | 2.6, 3.2 | stage |
| SHARE-01, FEED-04, stage-17 | 4.4 `sharePresenter` | each owner |
| SHARE-02, stage-29 | deleted in F2 | foundation |
| DIALOG-01, FEED-05, stage-18, stage-19 | 4.4 | each owner |
| LOOP-01 | context menu (3.1); Delete key not in this release | home |
| STORE-01, STORE-02 | 3.1 | home (entry row: social) |
| STAGE-01, STAGE-05, stage-13, stage-14 | 2.1, 2.4, 2.5 | stage |
| STAGE-02, stage-24 | 3.1 Make an instrument | home (inside), stage (slot) |
| STAGE-03, stage-28 | 2.4 first-note coach | home (inside), stage (frame) |
| STAGE-04 | 2.5 filter button, Cmd-] / Cmd-[ | stage |
| STAGE-06, stage-33 | 3.2 Learn song picker | stage |
| STAGE-07, stage-32 | 2.2 step 6 | stage |
| ACCT-01, ACCT-03, FEED-10 | 3.1 Account root; rule R3 | social |
| ACCT-02, FEED-15 | `DeviceCopy` | social, home |
| ACCT-04, FEED-16 | 3.1 instrument editor Cancel | social |
| UPD-01 | 3.1 update banner | home |
| CROSS-01, CROSS-02, CROSS-03 | rules R1-R7 in section 3; the integrator checks each against the audit text at hand-over | all |
| stage-01, stage-07 | 2.2 | stage |
| stage-02, stage-03, stage-04, stage-05, stage-23 | 2.3 | stage |
| stage-06 | 1.12 item 1, 2.3, 2.9 | stage |
| stage-09, stage-11 | 2.7 | stage |
| stage-15, stage-16, stage-25, stage-26 | 2.4 (touch voices and skeleton refresh rate unchanged) | stage |
| stage-20 | 3.2 Review take | stage |
| stage-21, FEED-11 | 1.12 item 3 | social |
| stage-30 | not in this release (2.4) | - |
| FEED-01, FEED-02, FEED-21 | 3.3 | social |
| FEED-03 | 3.3 Performance detail | social |
| FEED-06 | 3.3 inspector | social |
| FEED-12 | 2.7 (takes arrive portrait; uploader unchanged) and the fit-or-fill rule | stage, social |
| FEED-14 | tiles keep their portrait shapes; iPad takes are portrait | social |
| FEED-18 | context menu Remove | social |
| FEED-19 | idle snap in `PagedFeed` (5.2); the feed-paging item of the device checklist | social |
| FEED-20 | theater mode (3.3) | social |

## Appendix B. Follow-ups, deliberately not in this release

- Multitasking-camera entitlement.
- Playing notes from the hardware keyboard.
- Delete key and row selection in lists.
- Touch layers for the radial, half-screen and melodic modes; more touch voices in grid mode.
- Faster skeleton refresh.
- Launch screen background colour.
- Dropping `UIDesignRequiresCompatibility`.
- Moving to the system tab bar and `.inspector` when the minimum becomes iOS 18.
- A hint for iPads with the camera on the short edge.
- Composing takes inside the app instead of with ReplayKit, if Gate A shows captures that cannot be mapped to the window.
- Source detail in the inspector; a wider inspector on 13-inch screens.
- A layout made for the Mac.

## Decisions reviewed

The review of the draft raised 30 issues. One line each: the verdict, then what changed or why the draft was kept.

- **R-01 (blocker)** Right. The iPad settings list lacked Sign out, Delete account, Blocked users, the legal links, the review link and Get help. One array now feeds the gear menu and the list (3.1), with a smoke test and two shots. Kept from the draft: no "Edit profile" row, because that button is already in the header (ProfileView L273).
- **R-02** Right. Stage and Music home shared one pair of Loops / Presets flags. The stage has its own flags and its own presentations (4.2, 4.5).
- **R-03** Right. The inspector had no contract. 3.3 now fixes what it shows, when it is inline, playback from "covered", paging, one close path, and tests.
- **R-04** Partly right. The stated cause is wrong: the action rail is one fixed overlay (FeedView L145-150, L339-363), not collection-view cells. The conclusion still holds for another reason (menu items and state shared by many rows), so 4.4 gained `popoverAnchorSource` and `anchoredPresentation`. No rectangle was added to `ShareRequest`; its completion now matches `ShareSheet`.
- **R-05** Right. One view tree in every mode (4.5), a narrower promise (1.5), a run-time resize hook and `testModeChangesKeepState`.
- **R-06** Right. The reframe no longer runs in the stop path: stored `PendingReframe`, a background task in the drafts store, review opens at once, retry, never a locked draft (2.7).
- **R-07** Right, with one change. `TakeFramer.capture` handles window-sized and screen-sized video and falls back to the whole frame. Gate A is first on the device checklist but does not block F6 as proposed, because no person is in the CI loop; it blocks the release (1.13, 4.1).
- **R-08** Right. The watermark is scaled by `region.width / 390` when a take is reframed and is exactly today's on iPhone (2.7).
- **R-09** Right about all three problems; two of the proposed fixes were replaced. Short landscape windows keep rails with a More button instead of falling back to bars (bars would leave a 408 x 306 canvas where rails leave 640 x 480). Bars are kept off the wheel by insetting the one canvas (2.1 rule 5), not by adding a second surface rectangle. The top bar under 375 pt is as proposed, and is now 1.12 item 8 because iPhones in Display Zoom are 320 pt wide.
- **R-10** Right. Layout sizes ignore the keyboard (4.3); three views move above it (2.8); two smoke tests; CI disconnects the hardware keyboard.
- **R-11** Right. Cmd-. now does what Escape does; End Session is Cmd-Shift-E (1.8, 1.9).
- **R-12** Right. The Mac's behaviour is stated (1.13, 2.2 item 7), a Mac pass is on the checklist, and the fallback is to untick Mac availability.
- **R-13** Right about the cost; the shared build job was not adopted. Each job builds once and tests in steps; a workstream push runs 2 macOS jobs and `ipad/native` runs 4 (4.7). A separate build job would add a serial stage and an upload and download of the build products for two consumers and save no wall-clock time.
- **R-14** Right about growth and noise; "publish full-size images only when they changed" was not adopted. As built (4.7): each run replaces the one parentless commit on the branch `ci-screens/<branch>`, so nothing grows; there are no contact sheets. Agents must open every image of their screens.
- **R-15** Right. The fixture runs in every pass of the "Screenshots" job; fixtures are committed; the share and dialog test is split per owner with named call sites, and the unreachable ones are on the device checklist.
- **R-16** Right. `--uitest-reset-state` and `--uitest-no-auto-review`; S35 and S36 are reached by tapping (the `sound` link starts a session); window-hook shots only for screens without a presentation; missing screens got shots or are listed as checklist-only.
- **R-17** Right. Fit-over-blur replaces only the fill decision; callers that ask for fit keep plain fit; the fixture sends sizes; a real wide clip is committed.
- **R-18** Right. iOS 16 rotation has three triggers, the device-orientation notification among them as a trigger only (2.2).
- **R-19** Right. Center Stage is set once and never restored (2.2).
- **R-20** Right. The inspector threshold is 700 pt, so an 11-inch iPad gets it in portrait; it is open by default in `wide`; its width stays 380.
- **R-21** Right, and it went further than reported: a stored `let drumLanes` and its type also sit below L152. They move first, and the check script rejects stored properties in the extension files (4.2).
- **R-22** Right. Both `dismiss()` sites use `close()`; the Learn path is in the smoke test.
- **R-23** Right. F5 frames the onboarding overlay and adds `StageInstrumentChip(iconOnly:)`, so no workstream waits for another.
- **R-24** Right. Rotation uses the same aspect factors as distances (2.3).
- **R-25** Right. `hoverHighlight` sets only the hover shape (4.4).
- **R-26** Right. The overlays preference moved into `ContentView`; the phone idiom is unchanged (4.5).
- **R-27** Right. The rule is now about pickers; the allowed second sheets are listed; popover height is capped (1.6).
- **R-28** Right. Return is only the start button's default action; every menu key has Cmd; plain keys switch off when anything has keyboard focus (1.8).
- **R-29** Right. Guest, loading and error Account states, empty drafts, a missing daily card and the hidden "Change sound" button are specified; test suites reset to portrait.
- **R-30** Right. The release rule is 1.13.
