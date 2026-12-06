import CoreGraphics
import Foundation

/// Two-hand chord+melody mode.
///
/// One hand picks one of 7 diatonic chord zones by horizontal position; pinch
/// crossings strike the chord. The other hand picks a melody note from the
/// current chord's tones by vertical position; pinch crossings articulate the
/// note. This is the chord-and-melody pattern every piano/guitar player knows,
/// adapted to hand tracking.
///
/// `swapHands == false` → left=chords, right=melody.
/// `swapHands == true`  → right=chords, left=melody (for left-handed users).
final class ChordMelodyModeManager {

    enum Action {
        // The chord hand drives a sustained pad. `padOn` fires once when the
        // hand becomes visible in frame; `padSlide` fires when it moves to a
        // different zone (smooth crossfade); `padOff` fires when it leaves.
        case padOn(midiNotes: [Int], degree: Int)
        case padSlide(midiNotes: [Int], degree: Int)
        case padOff

        // Pinch is a separate, additive accent on top of the pad.
        case chordAccent(midiNotes: [Int], degree: Int, velocity: Double)

        // Melody hand: one sustained voice that articulates on pinch.
        case melodyOn(hand: String, midi: Int, name: String, velocity: Double)
        case melodyOff(hand: String)
        case melodySlide(hand: String, midi: Int, name: String)
    }

    // MARK: - Config

    /// How the hands select chords/notes:
    /// - `.grid`: linear half-screen strips — chord by X, octave/melody by Y.
    /// - `.radial`: a centered wheel — chord/note by *angle*, with a center
    ///   rest zone. The hand can sit in the middle and dart out toward any
    ///   wedge in any direction, instead of sweeping a strip from end to end.
    /// - `.split`: one centered wheel cut in half — the chord hand owns one
    ///   semicircle (left by default, right when swapped), the melody hand
    ///   owns the other. Same center rest zone as radial; each hand fans
    ///   only across its 180° arc. Hands that stray into the other half are
    ///   treated as resting (no new selection) so they can't accidentally
    ///   poach the other voice.
    /// `scale` is a richer cousin of `split`: same wheel geometry and chord
    /// half, but the melody hand picks from the **full diatonic scale** (7
    /// wedges = one octave), and the chord pad is voiced as a 7th chord
    /// (root / 3rd / 5th / 7th) instead of a plain triad. The outer melody
    /// band shifts the melody octave by ±1, mirroring the chord side.
    enum Layout { case grid, radial, split, scale }
    var layout: Layout = .grid

    /// Which half of the wheel a hand owns in `.split` layout.
    enum Side { case left, right }
    private var chordSide: Side { swapHands ? .right : .left }
    private var melodySide: Side { swapHands ? .left : .right }

    /// Radial geometry, as fractions of the wheel radius.
    /// Inside `radialDeadzone` the hand is "resting": it sustains the held
    /// chord/note but makes no new selection, so you can recenter and then
    /// reach cleanly to any other wedge. `radialRadiusFraction` is the wheel
    /// radius as a fraction of the screen's shorter half-dimension.
    ///
    /// Both hands share one wheel centered on the screen: the chord hand's
    /// angle picks a chord on the outer ring, the melody hand's angle picks a
    /// note on the inner ring. Distance from the center only distinguishes
    /// resting from selecting — each hand is bound to its own ring regardless
    /// of how far out it reaches.
    static let radialDeadzone: Double = 0.24
    static let radialRadiusFraction: Double = 0.92

    /// Split layout uses a larger rest hole than radial — the two halves are
    /// closer to the hand and the screen-divider line passes right through
    /// the center, so a wider rest zone keeps hands from accidentally
    /// crossing into the other voice when they recenter.
    static let splitDeadzone: Double = WheelGeometry.standard.restRadius
    /// Below this radius (within a wedge), the chord plays at the base octave.
    /// Above it, the wedge is sub-split angularly into a `+1` and `−1` octave
    /// pair so the player can reach further out to shift octaves. The outer
    /// band is kept narrow on purpose — most of the wedge's depth belongs to
    /// the chord proper; the octave-shift ring lives in just the outer rim.
    static let splitOctaveBandThreshold: Double = WheelGeometry.standard.octaveBandRadius

    /// Split/Scale wheel radii, from the playing instrument file. The statics
    /// above are the built-in wheels' values.
    var geometry: WheelGeometry = .standard
    /// Scale layout: whether the notes' outer rim shifts the note by ±1 octave.
    var melodyOctaveBand = true

    var swapHands: Bool = false

    /// The scale degrees that each chord zone resolves to. With "Free" this
    /// is [0,1,2,3,4,5,6] (all 7 diatonic chords). With a progression like
    /// Pop it's [0,4,5,3] (I, V, vi, IV) — only 4 zones, easier to play.
    var zoneDegrees: [Int] = [0, 1, 2, 3, 4, 5, 6]

    /// Number of chord zones currently in use.
    var zoneCount: Int { max(1, zoneDegrees.count) }

    // MARK: - State (mutated each tick)

    // Wider hysteresis than melody (0.8/0.5) because the chord hand tends to
    // be held still while the melody hand is actively moving. A still hand's
    // fingers naturally drift apart over a second or two — if `off` sits at
    // 0.5 the pad falsely releases mid-chord. `off: 0.25` covers finger drift
    // of up to ~15% of the frame while `on: 0.7` still requires an
    // intentional pinch to start the chord.
    private var chordPinch = PinchDetector(on: 0.7, off: 0.25)

    /// How many consecutive frames the chord hand has been reported absent.
    /// Vision routinely drops the hand for 1-2 frames during a stable held
    /// pose, and treating those blips as "released" makes the pad cut out
    /// mid-hold. We only fire padOff once this crosses a threshold — long
    /// enough to survive tracker glitches, short enough that a real release
    /// still feels immediate.
    private var chordHandAbsentFrames: Int = 0
    private static let chordAbsentGraceFrames = 12  // ~200ms at 60fps
    private var melodyPinch = PinchDetector(on: 0.8, off: 0.5)
    private var heldMelodyMidi: Int? = nil
    private var melodyHandMissingSince: TimeInterval?
    private static let melodyMissingGrace: TimeInterval = 0.075

    /// When quantized, a chord-hand pinch is latched here and the strum accent
    /// is struck on the next grid boundary instead of immediately.
    private var pendingChordAccent = false
    private var pendingChordAccentVel: Double = 0

    /// Whether the pad is currently sounding (chord hand visible in frame).
    private var padOn = false
    /// The chord degree the pad is currently voicing.
    private var padDegree: Int? = nil
    /// The octave shift the pad is currently voicing (from chord-hand Y).
    private var padOctaveShift: Int = 0
    /// Latest chord-hand Y read, published for UI.
    private(set) var currentOctaveShift: Int = 0
    /// Latest melody-hand octave shift (Scale mode only). 0 in other layouts.
    private(set) var currentMelodyOctaveShift: Int = 0
    /// Number of melody snap targets the last `tick` saw. Used by
    /// `currentZones` so the published highlight wedge count matches the
    /// audio wedge count when the melody arc isn't fixed-width (Scale mode,
    /// which fans the active scale — 5 wedges for pentatonic, 7 for major).
    private var lastMelodyTargetCount: Int = 9

    // MARK: - Aspect-fill correction (set from EngineController each tick)

    var videoAspect: CGFloat = 0.75
    var screenAspect: CGFloat = 0.46
    /// The share of the canvas above and below the note lanes (docs/ipad-native.md, section 2.3).
    /// The engine copies `StageLayout.laneTop` / `laneBottom` in; iPhone keeps 0.15 / 0.20.
    var lanePadding: (top: Double, bottom: Double) = (0.15, 0.20)

    // MARK: - Public read state (for UI)

    private(set) var currentChordDegree: Int? = nil
    private(set) var currentChordMidi: [Int] = []
    var isChordHandPinching: Bool { chordPinch.isPinching }
    var isMelodyHandPinching: Bool { melodyPinch.isPinching }

    // MARK: - Touch override (Split mode)
    //
    // ContentView sets these when a finger is held on a chord wedge so the
    // melody-snap math (both hand- and touch-driven) sees the touched chord
    // instead of stale hand state. Cleared when the chord touch lifts.
    var touchChordDegree: Int? = nil
    var touchChordOctave: Int = 0
    var touchChordMidi: [Int] = []

    /// Radial layout only: whether each hand is in the center rest zone (held,
    /// not selecting). Read by the radial overlay to dim the wheel.
    private(set) var chordResting: Bool = false
    private(set) var melodyResting: Bool = false

    // MARK: - Hand routing

    private var chordHandName: String { swapHands ? "right" : "left" }
    private var melodyHandName: String { swapHands ? "left" : "right" }
    private func chordHand(_ hands: HandsState) -> HandData? { swapHands ? hands.right : hands.left }
    private func melodyHand(_ hands: HandsState) -> HandData? { swapHands ? hands.left : hands.right }

    // MARK: - Position → degree / lane

    /// Map normalized X (0..1) to a zone index (0..<zoneCount).
    ///
    /// The chord hand owns half of the screen — the left half by default, or
    /// the right half when `swapHands` is on. We first correct for aspect-fill
    /// cropping, then map the chord hand's half-screen range to the zones so
    /// the highlighted zone always lines up with where the player pinched.
    func xToZoneIndex(_ x: Double) -> Int {
        let visible = visible(x, 0.5).x
        let halfRange: Double = swapHands
            ? (visible - 0.5) * 2.0
            : visible * 2.0
        let clamped = max(0, min(0.9999, halfRange))
        return min(zoneCount - 1, Int(clamped * Double(zoneCount)))
    }

    /// Map a zone index to the actual scale degree via the current progression.
    func degreeForZone(_ zoneIndex: Int) -> Int {
        guard !zoneDegrees.isEmpty else { return 0 }
        let safe = max(0, min(zoneDegrees.count - 1, zoneIndex))
        return zoneDegrees[safe]
    }

    /// Convenience: pinch X → scale degree, going through the progression.
    func xToDegree(_ x: Double) -> Int {
        degreeForZone(xToZoneIndex(x))
    }

    /// Remap a raw camera point into the canvas's visible range [0, 1] through the shared projection
    /// (cropped left and right on every iPhone, top and bottom in a landscape iPad canvas).
    private func visible(_ x: Double, _ y: Double) -> (x: Double, y: Double) {
        guard videoAspect > 0, screenAspect > 0 else { return (x, y) }
        let point = StageProjection(videoAspect: videoAspect, stageAspect: screenAspect)
            .stage(fromCamera: CGPoint(x: x, y: y))
        return (Double(point.x), Double(point.y))
    }

    /// Map normalized Y (0..1) to a melody-hand lane index 0..<count.
    /// Higher on screen → higher pitch (note count - 1 at the top).
    func yToMelodyLane(_ y: Double, noteCount: Int) -> Int {
        guard noteCount > 0 else { return 0 }
        let y = visible(0.5, y).y
        let topPad = lanePadding.top
        let bottomPad = lanePadding.bottom
        let usable = max(0.01, 1.0 - topPad - bottomPad)
        let normalized = 1 - max(0, min(1, (y - topPad) / usable))
        return max(0, min(noteCount - 1, Int(normalized * Double(noteCount))))
    }

    /// Map chord-hand Y to a discrete octave shift (-1, 0, +1).
    /// Top third of the screen = +1 octave, middle = 0, bottom third = -1.
    /// Discrete bands keep the pad steady — continuous mapping would jitter
    /// between voicings every frame.
    func yToOctaveShift(_ y: Double) -> Int {
        let clamped = max(0, min(0.9999, visible(0.5, y).y))
        if clamped < 0.33 { return 1 }   // hand high on screen
        if clamped < 0.66 { return 0 }
        return -1                         // hand low on screen
    }

    // MARK: - Radial layout mapping

    /// Hand position → polar coordinates around the screen center (the single
    /// shared wheel). Distances are taken in units of screen height so x and y
    /// share one pixel scale — the wheel is a true circle, not an
    /// aspect-stretched ellipse. `angle` is degrees clockwise from 12 o'clock;
    /// `radius` is 0 at the center and 1 at the wheel's rim. Values above 1
    /// are meaningful — they mean the hand is past the wheel's edge, which
    /// the chord-hand reader treats as "outside" so the pad can release
    /// instead of holding on the nearest rim wedge forever.
    private func radialVector(x: Double, y: Double) -> (angle: Double, radius: Double) {
        guard screenAspect > 0 else { return (0, 0) }
        let point = visible(x, y)
        let sx = point.x * screenAspect
        let centerSx = 0.5 * screenAspect
        let dx = sx - centerSx
        let dyUp = 0.5 - point.y
        // Fit inside the shorter half-dimension so the wheel stays on screen. The Split and Scale wheels
        // are drawn at `geometry.radius`, so air hands use the same rim (docs/ipad-native.md 1.12 item 1).
        let fraction = layout == .radial ? Self.radialRadiusFraction : geometry.radius
        let wheelRadius = min(0.5 * screenAspect, 0.5) * fraction
        guard wheelRadius > 0 else { return (0, 0) }
        let radius = (dx * dx + dyUp * dyUp).squareRoot() / wheelRadius
        var deg = 90 - atan2(dyUp, dx) * 180 / .pi   // clockwise from top
        deg = deg.truncatingRemainder(dividingBy: 360)
        if deg < 0 { deg += 360 }
        return (deg, radius)
    }

    /// Map an angle (clockwise from 12 o'clock) to a wedge index 0..<count,
    /// with wedge 0 centered on the top of the wheel.
    func radialWedgeIndex(angle: Double, count: Int) -> Int {
        guard count > 0 else { return 0 }
        let wedge = 360.0 / Double(count)
        var shifted = (angle + wedge / 2).truncatingRemainder(dividingBy: 360)
        if shifted < 0 { shifted += 360 }
        return max(0, min(count - 1, Int(shifted / wedge)))
    }

    /// Split layout: octave shift driven by the chord-hand's position within
    /// its wedge. While the hand stays in the wedge's inner band (radius below
    /// `splitOctaveBandThreshold`) it plays at the base octave. Reaching
    /// further out enters the "octave shift" outer band, which is further
    /// split angularly: the half closer to the **top of the arc** lifts the
    /// chord by an octave, the half closer to the **bottom** drops it by one.
    /// This way "reach up" → higher, "reach down" → lower, even though the
    /// chord wedges fan along a curved arc.
    func splitOctaveShift(side: Side, angle: Double, radius: Double, wedgeIndex: Int) -> Int {
        return splitOctaveShift(side: side, angle: angle, radius: radius,
                                wedgeIndex: wedgeIndex, count: zoneCount)
    }

    /// Variant that takes an explicit wedge count, used by Scale mode's melody
    /// side (where the wedge count is the scale length, not `zoneCount`).
    func splitOctaveShift(side: Side, angle: Double, radius: Double, wedgeIndex: Int, count: Int) -> Int {
        guard radius >= geometry.octaveBandRadius else { return 0 }
        guard count > 0 else { return 0 }
        var a = angle.truncatingRemainder(dividingBy: 360)
        if a < 0 { a += 360 }
        let offsetFromTop: Double
        switch side {
        case .left:
            guard a >= 180, a < 360 else { return 0 }
            offsetFromTop = 360.0 - a
        case .right:
            guard a >= 0, a < 180 else { return 0 }
            offsetFromTop = a
        }
        let wedgeLen = 180.0 / Double(count)
        let withinWedge = offsetFromTop - Double(wedgeIndex) * wedgeLen
        // Lower half of the wedge (closer to top of arc) → +1 octave; upper
        // half (closer to bottom of arc) → −1.
        return withinWedge < wedgeLen / 2 ? 1 : -1
    }

    /// Split layout: map an angle to a wedge index on one semicircle, or nil if
    /// the hand is on the other half.
    ///
    /// Wedges fan **counter-clockwise from the top** of the assigned half: index
    /// 0 sits at the top of the arc, index `count - 1` at the bottom. The
    /// chord caller reads this directly (zone index → progression degree); the
    /// melody caller inverts so the top of the arc is the highest pitch.
    ///
    /// Returns nil for angles on the wrong half so the controller can hold the
    /// current voice (rest behaviour) without picking a neighbour by mistake.
    func splitWedgeIndex(side: Side, angle: Double, count: Int) -> Int? {
        guard count > 0 else { return nil }
        var a = angle.truncatingRemainder(dividingBy: 360)
        if a < 0 { a += 360 }
        // Position along the arc, 0 at top → 1 at bottom.
        let t: Double
        switch side {
        case .left:
            // Left arc: top (≈360°) → t=0, bottom (180°) → t=1.
            guard a >= 180, a < 360 else { return nil }
            t = (360.0 - a) / 180.0
        case .right:
            // Right arc: top (0°) → t=0, bottom (≈180°) → t=1.
            guard a >= 0, a < 180 else { return nil }
            t = a / 180.0
        }
        return max(0, min(count - 1, Int(t * Double(count))))
    }

    /// Resolve the chord hand into a (degree, octave, resting) reading for the
    /// active layout. In radial layout a hand inside the deadzone is resting —
    /// it holds whatever the pad is already voicing instead of selecting anew.
    /// Radial keeps the pad at the base octave (the outer wheel ring is chords,
    /// not octaves); the melody hand covers range across its inner-ring notes.
    private func readChordHand(_ h: HandData) -> (degree: Int, octave: Int, resting: Bool) {
        switch layout {
        case .grid:
            return (xToDegree(h.pinchX), yToOctaveShift(h.pinchY), false)
        case .radial:
            let v = radialVector(x: h.pinchX, y: h.pinchY)
            if v.radius < Self.radialDeadzone {
                return (padDegree ?? currentChordDegree ?? 0, 0, true)
            }
            let zone = radialWedgeIndex(angle: v.angle, count: zoneCount)
            return (degreeForZone(zone), 0, false)
        case .split, .scale:
            let v = radialVector(x: h.pinchX, y: h.pinchY)
            let holdValue = (padDegree ?? currentChordDegree ?? 0, padOctaveShift, true)
            guard v.radius >= geometry.restRadius else { return holdValue }
            guard let zone = splitWedgeIndex(side: chordSide, angle: v.angle, count: zoneCount) else {
                return holdValue
            }
            let octave = splitOctaveShift(side: chordSide, angle: v.angle, radius: v.radius, wedgeIndex: zone)
            return (degreeForZone(zone), octave, false)
        }
    }

    /// Resolve the melody hand into a `(lane, octaveShift, resting)` reading
    /// for the active layout. Resting holds the last lane so a pinch from the
    /// center replays the most recent note. `octaveShift` is meaningful only
    /// for `.scale` (whose outer band shifts the melody by ±1 octave);
    /// other layouts always return 0 there because the octave is baked into
    /// the snap-target list.
    private func readMelodyHand(_ h: HandData, noteCount: Int) -> (lane: Int, octave: Int, resting: Bool) {
        guard noteCount > 0 else { return (0, 0, false) }
        let restValue: () -> (Int, Int, Bool) = {
            let fallback = self.lastMelodyLane ?? noteCount / 2
            return (max(0, min(noteCount - 1, fallback)), 0, true)
        }
        switch layout {
        case .grid:
            return (yToMelodyLane(h.pinchY, noteCount: noteCount), 0, false)
        case .radial:
            let v = radialVector(x: h.pinchX, y: h.pinchY)
            if v.radius < Self.radialDeadzone { return restValue() }
            return (radialWedgeIndex(angle: v.angle, count: noteCount), 0, false)
        case .split:
            let v = radialVector(x: h.pinchX, y: h.pinchY)
            guard v.radius >= geometry.restRadius else { return restValue() }
            guard let wedge = splitWedgeIndex(side: melodySide, angle: v.angle, count: noteCount) else {
                return restValue()
            }
            // Wedge 0 sits at the TOP of the arc; invert so top = highest pitch
            // (matches the grid layout's "up = higher" feel).
            return (noteCount - 1 - wedge, 0, false)
        case .scale:
            // Same wedge math as `.split`, but the outer band on the melody
            // side now drives a ±1 octave shift (same idea as the chord
            // side's octave band). The melodySnapTargets passed in are one
            // octave of the scale; the controller applies the shift.
            let v = radialVector(x: h.pinchX, y: h.pinchY)
            guard v.radius >= geometry.restRadius else { return restValue() }
            guard let wedge = splitWedgeIndex(side: melodySide, angle: v.angle, count: noteCount) else {
                return restValue()
            }
            let lane = noteCount - 1 - wedge
            let octave = melodyOctaveBand
                ? splitOctaveShift(side: melodySide, angle: v.angle, radius: v.radius,
                                   wedgeIndex: wedge, count: noteCount)
                : 0
            return (lane, octave, false)
        }
    }

    // MARK: - Tick

    /// Process one frame of hand state and emit chord/melody actions.
    /// `chordTones(forDegree:)` returns the MIDI notes of the chord at that
    /// degree (root/third/fifth, three octaves' worth for the melody hand).
    ///
    /// When `quantize` is true, the audible changes — chord changes, the strum
    /// accent, and melody onsets/slides — only happen on a grid boundary
    /// (`gridBoundaryCrossed`) so everything locks to the beat. The pad coming
    /// up when the hand appears, and all note-offs, stay immediate.
    func tick(
        hands: HandsState,
        chordTones: (Int) -> [Int],
        melodyTones: (Int) -> [Int],
        quantize: Bool = false,
        gridBoundaryCrossed: Bool = false,
        now: TimeInterval = ProcessInfo.processInfo.systemUptime
    ) -> [Action] {
        var actions: [Action] = []

        // -------------------- Chord hand (pad + accent) --------------------
        // Pinch-gated, matching the melody hand: pinch to hold the chord, move
        // to change it, release to end it. Presence alone doesn't sound the
        // pad — that's what made the pad feel "stuck on" when the hand strayed
        // off the wedge. The chord-accent hit (below) is what strikes on the
        // pinch-began transition; the pad tracks the same held-pinch window.
        if let touchDegree = touchChordDegree {
            if padOn { actions.append(.padOff) }
            padOn = false
            padDegree = nil
            chordPinch.reset()
            pendingChordAccent = false
            currentChordDegree = touchDegree
            currentOctaveShift = touchChordOctave
            currentChordMidi = touchChordMidi.isEmpty ? chordTones(touchDegree).map { $0 + touchChordOctave * 12 } : touchChordMidi
            chordResting = false
        } else if let h = chordHand(hands) {
            chordHandAbsentFrames = 0
            let reading = readChordHand(h)
            let degree = reading.degree
            let octave = reading.octave
            currentOctaveShift = octave
            currentChordDegree = degree
            let baseTones = chordTones(degree)
            currentChordMidi = baseTones.map { $0 + octave * 12 }

            let pinchState = chordPinch.update(pinch: h.pinch)
            #if DEBUG
            print("[chord] hand=present pinch=\(String(format: "%.2f", h.pinch)) state=\(pinchState) padOn=\(padOn)")
            #endif

            switch pinchState {
            case .began:
                // Bring the pad up immediately on pinch onset.
                padOn = true
                padDegree = degree
                padOctaveShift = octave
                actions.append(.padOn(midiNotes: currentChordMidi, degree: degree))
                // Also fire the accent hit that used to live on chordPinch.began.
                if quantize {
                    pendingChordAccent = true
                    pendingChordAccentVel = min(1, h.pinch)
                } else {
                    actions.append(.chordAccent(
                        midiNotes: currentChordMidi,
                        degree: degree,
                        velocity: min(1, h.pinch)
                    ))
                }
            case .held:
                // While the pinch is held, glide the pad if the hand moved to
                // a new zone or octave. Resting (deadzone) holds the chord.
                if !padOn {
                    padOn = true
                    padDegree = degree
                    padOctaveShift = octave
                    actions.append(.padOn(midiNotes: currentChordMidi, degree: degree))
                } else if (degree != padDegree || octave != padOctaveShift) && !reading.resting && (!quantize || gridBoundaryCrossed) {
                    padDegree = degree
                    padOctaveShift = octave
                    actions.append(.padSlide(midiNotes: currentChordMidi, degree: degree))
                }
            case .ended:
                // Pinch released — release the pad immediately.
                if padOn {
                    padOn = false
                    padDegree = nil
                    actions.append(.padOff)
                }
                pendingChordAccent = false
            case .idle:
                // Hand present but not pinching — hold whatever we've already
                // released. Don't re-arm anything.
                break
            }

            if quantize && pendingChordAccent && gridBoundaryCrossed {
                pendingChordAccent = false
                // Strike the chord that is actually sounding (the pad), so the
                // accent matches the harmony even if the hand has already moved.
                let strikeDegree = padDegree ?? degree
                let strikeMidi = chordTones(strikeDegree).map { $0 + padOctaveShift * 12 }
                actions.append(.chordAccent(
                    midiNotes: strikeMidi,
                    degree: strikeDegree,
                    velocity: pendingChordAccentVel
                ))
            }
        } else {
            // Hand missing this frame. Vision routinely blips out for 1-2
            // frames during a steady held pose, so we ride out short gaps
            // instead of immediately dropping the pad. Only after the tracker
            // has been silent for the grace window do we treat it as a real
            // release.
            chordHandAbsentFrames += 1
            #if DEBUG
            print("[chord] hand=absent frames=\(chordHandAbsentFrames) padOn=\(padOn)")
            #endif
            if chordHandAbsentFrames >= Self.chordAbsentGraceFrames {
                if padOn {
                    padOn = false
                    padDegree = nil
                    actions.append(.padOff)
                }
                chordPinch.reset()
                pendingChordAccent = false
            }
        }

        // -------------------- Melody hand --------------------
        // Melody snaps to the *sounding* chord's tones (the pad degree), so when
        // quantized it stays consonant with the chord you actually hear rather
        // than the one the hand is mid-move toward. Falls back to the last known
        // chord, then degree 0, so the melody hand always makes sound.
        let snapDegree = padDegree ?? currentChordDegree ?? 0
        let melodySnapTargets = melodyTones(snapDegree)
        // Record for `currentZones` so the visual wedge count matches the
        // count actually used to pick a note (matters in Scale mode where
        // the arc fans the active scale: 5 wedges for pentatonic, 7 for
        // major, etc.).
        if !melodySnapTargets.isEmpty {
            lastMelodyTargetCount = melodySnapTargets.count
        }

        if let h = melodyHand(hands), !melodySnapTargets.isEmpty {
            if let missing = melodyHandMissingSince, now - missing >= Self.melodyMissingGrace,
               let release = releaseTrackedMelody() {
                actions.append(release)
            }
            melodyHandMissingSince = nil
            let reading = readMelodyHand(h, noteCount: melodySnapTargets.count)
            let laneIdx = min(melodySnapTargets.count - 1, max(0, reading.lane))
            // Scale mode passes a single octave of scale notes here and uses
            // `reading.octave` to shift the chosen note by ±12 — the other
            // layouts bake the octave into `melodySnapTargets` and always read
            // `reading.octave == 0`.
            let midi = melodySnapTargets[laneIdx] + reading.octave * 12
            let allowChange = !quantize || gridBoundaryCrossed

            switch melodyPinch.update(pinch: h.pinch) {
            case .began:
                if allowChange {
                    heldMelodyMidi = midi
                    actions.append(.melodyOn(
                        hand: melodyHandName,
                        midi: midi,
                        name: midiNoteName(midi),
                        velocity: min(1, h.pinch)
                    ))
                }
            case .held:
                if !allowChange { break }
                if heldMelodyMidi == nil {
                    heldMelodyMidi = midi
                    actions.append(.melodyOn(
                        hand: melodyHandName,
                        midi: midi,
                        name: midiNoteName(midi),
                        velocity: min(1, h.pinch)
                    ))
                } else if midi != heldMelodyMidi && !reading.resting {
                    heldMelodyMidi = midi
                    actions.append(.melodySlide(
                        hand: melodyHandName,
                        midi: midi,
                        name: midiNoteName(midi)
                    ))
                }
            case .ended:
                // Release always fires immediately, even in quantize.
                heldMelodyMidi = nil
                actions.append(.melodyOff(hand: melodyHandName))
            case .idle:
                break
            }
        } else if melodyPinch.isPinching {
            // Sustain an existing note across short Vision dropouts, but never
            // create (or keep a pending quantized attack for) an unseen hand.
            if heldMelodyMidi != nil, !melodySnapTargets.isEmpty {
                let missing = melodyHandMissingSince ?? now
                melodyHandMissingSince = missing
                if now - missing < Self.melodyMissingGrace { return actions }
            }
            if let release = releaseTrackedMelody() { actions.append(release) }
        }

        return actions
    }

    private func releaseTrackedMelody() -> Action? {
        melodyHandMissingSince = nil
        melodyPinch.release()
        guard heldMelodyMidi != nil else { return nil }
        heldMelodyMidi = nil
        return .melodyOff(hand: melodyHandName)
    }

    // Last-known indices, used when the hand briefly leaves the camera frame
    // so the highlight stays parked on whichever side the player drifted off
    // rather than vanishing.
    private var lastChordZoneIndex: Int? = nil
    private var lastMelodyLane: Int? = nil

    /// For UI: current chord zone index (0..<zoneCount, NOT scale degree) and
    /// melody lane. Zone index is what the overlay highlights; the actual
    /// chord degree is resolved via the progression in `zoneDegrees`.
    /// When a hand is out of frame, falls back to the last known value so the
    /// highlight feels "sticky" instead of flickering off.
    func currentZones(hands: HandsState) -> (chordDegree: Int?, melodyLane: Int?) {
        if touchChordDegree == nil, let h = chordHand(hands) {
            switch layout {
            case .grid:
                lastChordZoneIndex = xToZoneIndex(h.pinchX)
                chordResting = false
            case .radial:
                let v = radialVector(x: h.pinchX, y: h.pinchY)
                chordResting = v.radius < Self.radialDeadzone
                if !chordResting {
                    lastChordZoneIndex = radialWedgeIndex(angle: v.angle, count: zoneCount)
                }
            case .split, .scale:
                let v = radialVector(x: h.pinchX, y: h.pinchY)
                if v.radius < geometry.restRadius {
                    chordResting = true
                } else if let zone = splitWedgeIndex(side: chordSide, angle: v.angle, count: zoneCount) {
                    lastChordZoneIndex = zone
                    chordResting = false
                } else {
                    // Strayed onto melody half — read as resting so the overlay
                    // doesn't flash a wrong-side highlight.
                    chordResting = true
                }
            }
        }
        if let h = melodyHand(hands) {
            switch layout {
            case .grid:
                lastMelodyLane = yToMelodyLane(h.pinchY, noteCount: max(1, lastMelodyTargetCount))
                melodyResting = false
            case .radial:
                let v = radialVector(x: h.pinchX, y: h.pinchY)
                melodyResting = v.radius < Self.radialDeadzone
                if !melodyResting {
                    lastMelodyLane = radialWedgeIndex(angle: v.angle, count: max(1, lastMelodyTargetCount))
                }
            case .split:
                let v = radialVector(x: h.pinchX, y: h.pinchY)
                if v.radius < geometry.restRadius {
                    melodyResting = true
                } else if let wedge = splitWedgeIndex(side: melodySide, angle: v.angle,
                                                       count: max(1, lastMelodyTargetCount)) {
                    // Same inversion as readMelodyHand: top of arc = highest pitch.
                    lastMelodyLane = max(1, lastMelodyTargetCount) - 1 - wedge
                    melodyResting = false
                } else {
                    melodyResting = true
                }
            case .scale:
                let v = radialVector(x: h.pinchX, y: h.pinchY)
                // Use the count `tick` actually fanned — that matches both
                // the audio wedge picker and the overlay's wedge rendering.
                let scaleCount = max(1, lastMelodyTargetCount)
                if v.radius < geometry.restRadius {
                    melodyResting = true
                    currentMelodyOctaveShift = 0
                } else if let wedge = splitWedgeIndex(side: melodySide, angle: v.angle, count: scaleCount) {
                    lastMelodyLane = scaleCount - 1 - wedge
                    melodyResting = false
                    currentMelodyOctaveShift = melodyOctaveBand
                        ? splitOctaveShift(side: melodySide, angle: v.angle, radius: v.radius,
                                           wedgeIndex: wedge, count: scaleCount)
                        : 0
                } else {
                    melodyResting = true
                    currentMelodyOctaveShift = 0
                }
            }
        }
        return (lastChordZoneIndex, lastMelodyLane)
    }
}
