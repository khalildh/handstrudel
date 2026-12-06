import SwiftUI
import UniformTypeIdentifiers

// Owner: home. Split out of App/ControlSheetView.swift; docs/ipad-native.md, section 4.2.

struct SoundSetupsView: View {
    @Environment(\.studioPalette) private var palette
    @ObservedObject var engine: EngineController
    @ObservedObject var store: StoreManager
    let onUse: (SoundSetup) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var setups = PersistenceManager.shared.loadSetups()
    @State private var name = ""
    @State private var choosingImport = false
    @State private var showingImportReview = false
    @State private var pendingImport: SoundPresetPack?
    @State private var showingExport = false
    @State private var exportDocument: SoundPresetFile?
    @State private var message: String?

    private var cleanName: String { String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(40)) }

    var body: some View {
        NavigationStack {
            List {
                if let sound = engine.soundSetupForSaving, sound.isValid {
                    Section("Current sound") {
                        TextField("Preset name", text: $name)
                            .accessibilityIdentifier("preset-name")
                        Button("Save current preset") {
                            if PersistenceManager.shared.addPreset(sound, named: cleanName) {
                                setups = PersistenceManager.shared.loadSetups()
                                name = ""
                            }
                        }
                        .disabled(cleanName.isEmpty || setups.contains { $0.name == cleanName && $0.sound == sound })
                    }
                }
                Section("Saved on this device") {
                    if setups.isEmpty {
                        Text("Save a sound from the studio or from a performance in the feed.")
                            .foregroundStyle(.secondary)
                    }
                    ForEach(setups) { setup in
                        let locked = !setup.sound.requiredPacks.allSatisfy { store.isUnlocked($0) }
                        Button { onUse(setup.sound) } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(setup.name)
                                    Text([setup.sound.instrumentName, setup.sound.presetDetails]
                                        .compactMap { $0 }.joined(separator: " / "))
                                        .font(.caption).foregroundStyle(.secondary)
                                }
                                Spacer()
                                if locked { Image(systemName: "lock").accessibilityLabel("Requires a sound pack") }
                            }
                        }
                        .disabled(locked || !setup.sound.isValid)
                        .contextMenu {
                            Button("Export this preset", systemImage: "square.and.arrow.up") { export([setup]) }
                                .disabled(!setup.sound.isValid)
                        }
                    }
                    .onDelete { indices in
                        setups.remove(atOffsets: indices)
                        PersistenceManager.shared.saveSetups(setups)
                    }
                }
            }
            .navigationTitle("Presets")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() }.closesWithEscape() }
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        Button("Import preset file", systemImage: "square.and.arrow.down") { choosingImport = true }
                            .accessibilityIdentifier("preset-import")
                        Button("Export all presets", systemImage: "square.and.arrow.up") { export(setups) }
                            .accessibilityIdentifier("preset-export")
                            .disabled(setups.isEmpty)
                    } label: {
                        Label("Move or back up presets", systemImage: "arrow.up.arrow.down")
                    }
                    .accessibilityIdentifier("preset-transfer")
                    .accessibilityHint("Preset files carry settings, not recordings or purchased sound packs.")
                    // In regular width the dialog is a popover pointing at the menu that started the import.
                    .confirmationDialog("Import HandStrudel presets?", isPresented: $showingImportReview,
                                        titleVisibility: .visible) {
                        Button("Import presets") { importPending() }
                        Button("Cancel", role: .cancel) { pendingImport = nil }
                    } message: {
                        if let pendingImport {
                            Text("This file contains \(pendingImport.presets.count) presets. Existing presets won't be replaced.")
                        }
                    }
                }
            }
        }
        .tint(palette.accent)
        .fileImporter(isPresented: $choosingImport, allowedContentTypes: [.json]) { result in
            switch result {
            case .success(let url):
                Task {
                    do {
                        pendingImport = try await Task.detached(priority: .userInitiated) { try SoundPresetPack.read(from: url) }.value
                        showingImportReview = true
                    } catch { message = error.localizedDescription }
                }
            case .failure(let error): message = error.localizedDescription
            }
        }
        .fileExporter(isPresented: $showingExport, document: exportDocument,
                      contentType: .json, defaultFilename: "HandStrudel Presets") { result in
            if case .failure(let error) = result { message = error.localizedDescription }
            exportDocument = nil
        }
        .alert("Presets", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(message ?? "") }
    }

    private func importPending() {
        guard let pendingImport else { return }
        self.pendingImport = nil
        do {
            let count = try PersistenceManager.shared.importPresetPack(pendingImport)
            setups = PersistenceManager.shared.loadSetups()
            message = count == 0 ? "These presets are already saved on this device." : "Imported \(count) of \(pendingImport.presets.count) presets."
        } catch { message = error.localizedDescription }
    }

    private func export(_ setups: [NamedSoundSetup]) {
        do {
            exportDocument = SoundPresetFile(data: try SoundPresetPack(setups).encoded())
            showingExport = true
        } catch { message = error.localizedDescription }
    }
}

private struct SoundPresetFile: FileDocument {
    static let readableContentTypes: [UTType] = [.json]
    let data: Data

    init(data: Data) { self.data = data }

    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        self.data = data
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}
