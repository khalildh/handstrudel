import Foundation

/// Which takes can become AI songs (docs/ai-songs.md 2.4). Checked on the device, in this order,
/// when the draft button is tapped. Rows 2 to 6 are privacy and rights safeguards the server
/// cannot see; rows 1, 7 and 8 are checked again on the uploaded file.
enum AISongEligibility {
    enum Result: Equatable {
        case allowed
        case blocked(String)
    }

    /// The take's length as it will be exported with its saved trim. Half-speed takes play back
    /// at half the captured length.
    static func outputSeconds(trimStart: Double, trimEnd: Double, outputScale: Double) -> Double {
        max(0, trimEnd - trimStart) * outputScale
    }

    /// A jam became active while `take` exists (from `drafts.begin` until the recording UI is
    /// finished, including while ReplayKit is still waiting for the screen-recording permission,
    /// so before capture has started): the take is marked as recorded in a jam (row 6). Returns
    /// the take to store, or nil when nothing changes.
    static func markedForJam(_ take: RecordingDraft?) -> RecordingDraft? {
        guard var take, take.recordedInJam != true else { return nil }
        take.recordedInJam = true
        return take
    }

    static func check(draft: RecordingDraft, hasAudio: Bool, outputSeconds: Double,
                      limits: AISongSourceLimits?) -> Result {
        if !hasAudio { return .blocked(AISongText.noSound) }
        guard let includesMicrophone = draft.includesMicrophone else { return .blocked(AISongText.unknownMicrophone) }
        if draft.mode == "learn" { return .blocked(AISongText.learnMode) }
        if draft.backingCredit != nil { return .blocked(AISongText.playAlong) }
        if includesMicrophone { return .blocked(AISongText.microphoneOn) }
        if draft.recordedInJam == true { return .blocked(AISongText.jam) }
        let minimum = limits?.minSeconds ?? 6
        let maximum = limits?.maxSeconds ?? 60
        if outputSeconds < minimum { return .blocked(AISongText.tooShort(min: minimum)) }
        if outputSeconds > maximum + 1 { return .blocked(AISongText.tooLong(max: maximum)) }
        return .allowed
    }
}
