import SwiftUI
import UniformTypeIdentifiers

// Owner: home. Split out of App/ControlSheetView.swift; docs/ipad-native.md, section 4.2.

struct LoopShelfView: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.dismiss) private var dismiss
    @Environment(\.layoutContext) private var layout
    @ObservedObject var engine: EngineController
    @State private var renameTarget: RecordedLoop?
    @State private var nextName = ""
    @State private var deleteTarget: RecordedLoop?
    /// The exported copy being shared; removed when the share closes.
    @State private var exportURL: URL?
    @State private var share: ShareRequest?
    /// The row whose actions button the share or the delete dialog points at (one state serves all rows).
    @State private var anchorRow: UUID?
    @State private var isExporting = false
    @State private var message: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 15) {
                    Label("PRIVATE AUDIO LIBRARY", systemImage: "waveform")
                        .font(.caption.monospaced().weight(.semibold)).foregroundStyle(palette.accent)
                    Text("Loop shelf").font(.system(.largeTitle, design: .serif)).accessibilityAddTraits(.isHeader)
                    Text(engine.isRunning ? "Layer loops with the live instrument." : "Preview captured audio without opening the wheel.")
                        .font(.subheadline).foregroundStyle(palette.muted)
                    Picker("New recording length", selection: Binding(get: { engine.loopRecordingBars }, set: engine.setLoopRecordingBars)) {
                        ForEach(LoopRecorder.barOptions, id: \.self) { bars in
                            Text(bars == 1 ? "1 bar" : "\(bars) bars").tag(bars)
                        }
                    }
                    .accessibilityIdentifier("loop-recording-length")
                    if engine.savedLoops.isEmpty {
                        Label("No loops yet", systemImage: "repeat").font(.headline)
                        Text("Tap the repeat button on the wheel to capture app audio.")
                            .font(.subheadline).foregroundStyle(palette.muted)
                    }
                    ForEach(engine.savedLoops) { loop in loopRow(loop) }
                    if isExporting { ProgressView("Preparing audio") }
                }
                .padding(20)
                .frame(maxWidth: 540)
                .frame(maxWidth: .infinity, alignment: .center)
                // The share and the delete dialog point at the actions button of the row they belong to.
                .anchoredPresentation(to: anchorRow) { anchor in
                    anchor
                        .sharePresenter($share)
                        .confirmationDialog("Delete this loop?", isPresented: Binding(get: { deleteTarget != nil }, set: { if !$0 { deleteTarget = nil } }),
                                            titleVisibility: .visible, presenting: deleteTarget) { loop in
                            Button("Delete loop", role: .destructive) { engine.deleteLoop(loop.id) }
                            Button("Cancel", role: .cancel) {}
                        } message: { _ in Text("Any WAV copies you've shared will stay where you saved them.") }
                }
            }
            .background(palette.background.ignoresSafeArea())
            .foregroundStyle(palette.ink)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() }.closesWithEscape() } }
        }
        .tint(palette.accent)
        .onDisappear {
            engine.persistLoops()
            if !engine.isRunning { engine.stopAllLoops() }
        }
        .onChange(of: share?.id) { id in
            // The share closed: the exported copy is no longer needed.
            guard id == nil, let exportURL else { return }
            try? FileManager.default.removeItem(at: exportURL)
            self.exportURL = nil
        }
        .alert("Rename loop", isPresented: Binding(get: { renameTarget != nil }, set: { if !$0 { renameTarget = nil } }),
               presenting: renameTarget) { loop in
            TextField("Loop name", text: $nextName)
            Button("Save") { _ = engine.renameLoop(loop.id, to: nextName) }
                .disabled(RecordedLoop.cleanName(nextName).isEmpty)
            Button("Cancel", role: .cancel) {}
        }
        .alert("Loops", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(message ?? "") }
    }

    private func loopRow(_ loop: RecordedLoop) -> some View {
        let playing = engine.playingLoopIds.contains(loop.id)
        let captured = loop.hasCapturedAudio == true
        return VStack(alignment: .leading, spacing: 7) {
            HStack(spacing: 8) {
                Button {
                    if !engine.toggleLoopPlayback(loop.id) { message = "This loop couldn't play. Its audio file may be unavailable." }
                } label: {
                    Image(systemName: playing ? "stop.fill" : "play.fill")
                        .foregroundStyle(palette.onAccent)
                        .frame(width: 44, height: 44)
                        .background(palette.accent, in: Circle())
                }
                .buttonStyle(.plain)
                .disabled(!captured && !engine.isRunning)
                .accessibilityLabel("\(playing ? "Stop" : "Play") \(loop.name)")
                VStack(alignment: .leading, spacing: 4) {
                    Text(loop.name).font(.headline)
                    Text(captured ? "WAV · \(loop.duration.formatted(.number.precision(.fractionLength(1)))) s" : "Older note-event loop")
                        .font(.caption.monospacedDigit()).foregroundStyle(palette.muted)
                }
                Spacer(minLength: 3)
                Menu {
                    loopActions(loop, captured: captured)
                } label: {
                    Image(systemName: "ellipsis.circle").frame(width: 44, height: 44)
                        .popoverAnchorSource(loop.id)
                }
                .hoverHighlight(Circle())
                .accessibilityLabel("Actions for \(loop.name)")
            }
            if captured {
                HStack(spacing: 10) {
                    Button {
                        engine.toggleLoopMute(loop.id)
                    } label: {
                        Image(systemName: loop.muted == true ? "speaker.slash.fill" : "speaker.wave.2")
                            .frame(width: 44, height: 44)
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(palette.accent)
                    .accessibilityLabel(loop.muted == true ? "Unmute \(loop.name)" : "Mute \(loop.name)")
                    Slider(value: Binding(get: { loop.playbackGain }, set: { engine.setLoopGain($0, for: loop.id) }),
                           in: 0...1, step: 0.05, onEditingChanged: { if !$0 { engine.persistLoops() } })
                        .accessibilityLabel("Volume for \(loop.name)")
                    Text(loop.playbackGain, format: .percent.precision(.fractionLength(0)))
                        .font(.caption.monospacedDigit()).foregroundStyle(palette.muted)
                        .accessibilityHidden(true)
                }
            } else if !engine.isRunning {
                Text("Open the wheel to play this older loop.").font(.caption).foregroundStyle(palette.muted)
            }
        }
        .padding(12)
        .background(palette.surface, in: RoundedRectangle(cornerRadius: 16))
        .overlay { RoundedRectangle(cornerRadius: 16).strokeBorder(palette.border).allowsHitTesting(false) }
        // Regular width: a secondary click offers the actions menu, and the recording can be dragged out as a
        // WAV file. Compact keeps today's long-press behaviour.
        .regularContextMenu { loopActions(loop, captured: captured) }
        .loopFileDrag(captured && layout.isRegular ? loop : nil)
    }

    /// Rename, export (share) and delete: the row's menu and its context menu.
    @ViewBuilder
    private func loopActions(_ loop: RecordedLoop, captured: Bool) -> some View {
        Button("Rename", systemImage: "pencil") { nextName = loop.name; renameTarget = loop }
        Button(captured ? "Export original WAV" : "Export approximate M4A", systemImage: "square.and.arrow.up") { export(loop) }
            .disabled(isExporting)
        Button("Delete", systemImage: "trash", role: .destructive) { anchorRow = loop.id; deleteTarget = loop }
    }

    private func export(_ loop: RecordedLoop) {
        guard !isExporting else { return }
        isExporting = true
        anchorRow = loop.id
        Task {
            defer { isExporting = false }
            do {
                let url: URL
                if loop.hasCapturedAudio == true { url = try AudioExporter.shareCaptured(loop) }
                else { url = try await AudioExporter.exportLoop(loop) }
                exportURL = url
                share = ShareRequest(items: [url])
            } catch { message = "Couldn't export this loop. The original is still saved." }
        }
    }
}

private extension View {
    /// Lets a loop's captured audio be dragged out of the shelf (to Files, for example) as a WAV file named
    /// after the loop. Nothing is added when `loop` is nil.
    @ViewBuilder
    func loopFileDrag(_ loop: RecordedLoop?) -> some View {
        if let loop {
            onDrag {
                let file = AudioExporter.capturedURL(loop.id)
                let provider = NSItemProvider()
                provider.suggestedName = loop.name
                provider.registerFileRepresentation(forTypeIdentifier: UTType.wav.identifier,
                                                    fileOptions: [], visibility: .all) { completion in
                    completion(file, false, nil)
                    return nil
                }
                return provider
            }
        } else {
            self
        }
    }
}
