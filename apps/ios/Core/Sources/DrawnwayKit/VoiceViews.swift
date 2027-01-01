import AVFoundation
import CoreTransferable
import DrawnwayCore
import SwiftUI
import UniformTypeIdentifiers

/// The microphone of a search, and what becomes of it. `heard` is given what was said.
struct VoiceSearch: View {
    let listening: Listening
    let heard: (String) -> Void
    @State private var turn: Task<Void, Never>?

    var body: some View {
        VStack(spacing: 8) {
            ListeningLine(listening: listening)
            Button {
                if listening.on {
                    listening.end()
                } else {
                    turn = Task { if let text = await listening.listen() { heard(text) } }
                }
            } label: {
                Label(
                    listening.on ? L("voice_search_stop") : L("voice_search"),
                    systemImage: listening.on ? "stop.fill" : "mic.fill")
            }
            .buttonStyle(SideButton())
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(.bar)
        .onDisappear {
            turn?.cancel()
            listening.cancel()
        }
    }
}

/// What the microphone hears, or why it did not.
private struct ListeningLine: View {
    let listening: Listening

    var body: some View {
        switch listening.stage {
        case .idle: EmptyView()
        case .listening:
            Label(listening.said.isEmpty ? L("voice_search_listening") : listening.said, systemImage: "waveform")
                .symbolEffect(.variableColor.iterative, isActive: true)
                .frame(maxWidth: .infinity)
        case .failed(let why):
            VStack(spacing: 4) {
                Text(why.text).multilineTextAlignment(.center)
                if why == .refused { AppSettingsButton() }
            }
            .frame(maxWidth: .infinity)
        }
    }
}

private struct AppSettingsButton: View {
    @Environment(\.openURL) private var openURL

    var body: some View {
        #if os(iOS)
            if let settings = URL(string: UIApplication.openSettingsURLString) {
                Button(L("open_app_settings")) { openURL(settings) }.frame(minHeight: 44)
            }
        #else
            EmptyView()
        #endif
    }
}

/// Takes a command, and asks before it changes a trip.
struct CommandSheet: View {
    let commands: Commands

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                if let text = commands.text {
                    Text(text).font(.title2.bold()).multilineTextAlignment(.center).accessibilityAddTraits(.isHeader)
                }
                switch commands.answer {
                case .ask: Button(L("command_yes")) { commands.agree() }.buttonStyle(MainButton())
                case .which(let routes):
                    ForEach(routes, id: \.id) { route in
                        Button(route.name) { commands.pick(route) }.buttonStyle(SideButton())
                    }
                case nil, .refuse, .do, .drop:
                    Text(L("command_examples")).multilineTextAlignment(.center)
                }
                ListeningLine(listening: commands.listening)
                Button {
                    if commands.listening.on {
                        commands.listening.end()
                    } else {
                        Task { await commands.listen() }
                    }
                } label: {
                    Label(
                        commands.listening.on ? L("voice_search_stop") : L("command_say"),
                        systemImage: commands.listening.on ? "stop.fill" : "mic.fill")
                }
                .buttonStyle(SideButton())
                Button(L("cancel")) { commands.close() }.buttonStyle(SideButton())
            }
            .padding(20)
        }
        .presentationDetents([.medium, .large])
        .onChange(of: commands.text) { _, text in
            if let text { AccessibilityNotification.Announcement(text).post() }
        }
    }
}

/// Who says the directions: a voice of the phone, or one that was recorded.
struct VoicePage: View {
    let model: DriveModel
    @Bindable var settings: Settings
    /// Those of the phone in the language of the app. Asked for once: there can be many.
    @State private var phone: [AVSpeechSynthesisVoice] = []
    @State private var usual: String?
    @State private var asksTerms = false
    @State private var picking = false
    @State private var records = false
    @State private var trouble: PackProblem?

    var body: some View {
        List {
            // First, or they would stand under the many of the phone.
            Section {
                ForEach(model.packs.all) { pack in
                    VoiceChoice(text: pack.text, chosen: settings.voice == pack.id) {
                        settings.voice = pack.id
                        model.sample(pack)
                    }
                    NavigationLink(L("place_more_of", pack.manifest.name)) { PackPage(model: model, pack: pack) }
                        .font(.subheadline)
                }
                Button(
                    model.packs.busy ? L("voice_pack_busy") : L("voice_pack_import"),
                    systemImage: "square.and.arrow.down"
                ) {
                    if settings.voiceTermsAccepted { picking = true } else { asksTerms = true }
                }
                .frame(minHeight: 44)
                .disabled(model.packs.busy)
                // The microphone would hear the directions.
                if !model.driving {
                    Button(L("voice_record"), systemImage: "mic") { records = true }.frame(minHeight: 44)
                }
            }
            Section(L("voice_choice")) {
                ForEach(phone, id: \.identifier) { voice in
                    let chosen = model.packs[settings.voice] == nil && voice.identifier == (settings.voice ?? usual)
                    VoiceChoice(text: name(voice), chosen: chosen) {
                        settings.voice = voice.identifier
                        model.sampleVoice()
                    }
                }
            }
        }
        .navigationTitle(L("voice"))
        .toolbarTitleDisplayMode(.inline)
        .task {
            usual = AVSpeechSynthesisVoice(language: model.language)?.identifier
            phone = AVSpeechSynthesisVoice.speechVoices()
                .filter {
                    primaryLanguage($0.language) == primaryLanguage(model.language)
                        && !$0.voiceTraits.contains(.isNoveltyVoice)
                }
                .sorted { (rank($0), $0.language, $0.name) < (rank($1), $1.language, $1.name) }
        }
        .onDisappear { model.voice.hush() }
        .alert(L("voice_terms_title"), isPresented: $asksTerms) {
            Button(L("voice_terms_accept")) {
                settings.voiceTermsAccepted = true
                picking = true
            }
            Button(L("cancel"), role: .cancel) {}
        } message: {
            Text("\(L("voice_terms"))\n\n\(L("file_virus_notice"))")
        }
        .fileImporter(isPresented: $picking, allowedContentTypes: [.zip]) { picked in
            guard case .success(let file) = picked else { return }
            Task {
                do { model.take(try await model.packs.bring(file)) } catch { trouble = PackProblem(error) }
            }
        }
        .alert(trouble?.text ?? "", isPresented: .present($trouble)) { Button(L("close"), role: .cancel) {} }
        .sheet(isPresented: $records) { StudioSheet(model: model) }
    }

    /// The usual one first, and then those of its country.
    private func rank(_ voice: AVSpeechSynthesisVoice) -> Int {
        if voice.identifier == usual { return 0 }
        return voice.language == AVSpeechSynthesisVoice(identifier: usual ?? "")?.language ? 1 : 2
    }

    private func name(_ voice: AVSpeechSynthesisVoice) -> String {
        L("voice_accent", voice.name, Locale.current.localizedString(forIdentifier: voice.language) ?? voice.language)
    }
}

extension RecordedVoice {
    fileprivate var text: String {
        let spoken = Locale.current.localizedString(forIdentifier: manifest.language) ?? manifest.language
        return primaryLanguage(manifest.language) == primaryLanguage(shownLanguage)
            ? L("voice_pack_named", manifest.name, spoken, manifest.author)
            : L("voice_pack_named_other", manifest.name, spoken, manifest.author)
    }
}

private struct VoiceChoice: View {
    let text: String
    let chosen: Bool
    let pick: () -> Void

    var body: some View {
        Button(action: pick) {
            HStack {
                Text(text)
                Spacer(minLength: 8)
                if chosen { Image(systemName: "checkmark").fontWeight(.semibold).foregroundStyle(.tint) }
            }
            .frame(minHeight: 44)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(chosen ? .isSelected : [])
    }
}

private struct PackPage: View {
    let model: DriveModel
    let pack: RecordedVoice
    @Environment(\.dismiss) private var dismiss
    @State private var deleting = false

    var body: some View {
        List {
            Section {
                Text(pack.text)
                Text("\(L("voice_record_license")): \(pack.manifest.license)")
                Button(L("voice_pack_play"), systemImage: "play") { model.sample(pack) }.frame(minHeight: 44)
            }
            Section {
                ShareLink(item: SharedVoice(pack: pack), preview: SharePreview(pack.manifest.name)) {
                    Label(L("voice_pack_export"), systemImage: "square.and.arrow.up")
                }
                .frame(minHeight: 44)
            } footer: {
                Text(L("voice_own_notice"))
            }
            Button(L("delete"), systemImage: "trash", role: .destructive) { deleting = true }.frame(minHeight: 44)
        }
        .navigationTitle(pack.manifest.name)
        .toolbarTitleDisplayMode(.inline)
        .alert(L("voice_pack_delete_title", pack.manifest.name), isPresented: $deleting) {
            Button(L("delete"), role: .destructive) {
                model.voice.hush()
                model.delete(pack)
                dismiss()
            }
            Button(L("cancel"), role: .cancel) {}
        }
    }
}

private struct SharedVoice: Transferable {
    let pack: RecordedVoice

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .zip) { try $0.pack.archive() }
            .suggestedFileName { "\($0.pack.manifest.name).zip" }
    }
}

/// Reads each phrase to be recorded, one after the other.
private struct StudioSheet: View {
    let model: DriveModel
    @Environment(\.dismiss) private var dismiss
    @State private var studio: VoiceStudio?
    @State private var allowed: Bool?
    @State private var saving = false
    /// What the voice is called, once the driver has said it.
    @State private var made: PackManifest?
    @State private var trouble: PackProblem?

    var body: some View {
        NavigationStack {
            ScrollView {
                Group {
                    if allowed == false {
                        VStack(spacing: 14) {
                            Text(L("voice_record_refused")).font(.title2.bold())
                            AppSettingsButton()
                        }
                    } else if let studio {
                        StudioSteps(model: model, studio: studio) { saving = true }
                    }
                }
                .padding(20)
            }
            .navigationTitle(L("voice_record"))
            .toolbarTitleDisplayMode(.inline)
            .toolbar { Button(L("close")) { dismiss() } }
        }
        .task {
            model.voice.hush()
            studio = model.studio()
            allowed = await PhoneRecorder.allowed()
        }
        .onDisappear {
            studio?.abandon()
            model.voice.hush()
        }
        // Kept once that sheet is gone: nothing is shown over one that closes.
        .sheet(isPresented: $saving, onDismiss: keep) {
            SaveVoiceSheet { name, author, license in
                guard let studio else { return }
                made = PackManifest(
                    name: name, language: studio.language, author: author, license: license, url: nil)
            }
        }
        .alert(trouble?.text ?? "", isPresented: .present($trouble)) { Button(L("close"), role: .cancel) {} }
    }

    private func keep() {
        guard let made, let studio else { return }
        self.made = nil
        Task {
            do {
                model.take(try await model.packs.make(made, of: studio.files))
                dismiss()
            } catch {
                trouble = PackProblem(error)
            }
        }
    }
}

struct StudioSteps: View {
    let model: DriveModel
    let studio: VoiceStudio
    let save: () -> Void

    var body: some View {
        VStack(spacing: 14) {
            ProgressView(value: Double(studio.recorded.count), total: Double(max(studio.clips.count, 1))) {
                Text(L("voice_record_progress", studio.at + 1, studio.clips.count))
            }
            Text(studio.clip?.text ?? "").font(.title.bold()).multilineTextAlignment(.center).padding(.vertical, 8)
            // Said before the microphone is used, not after.
            Text(L("voice_own_notice")).font(.subheadline).foregroundStyle(.secondary)
            if studio.failed { Text(L("voice_record_nothing")).foregroundStyle(Palette.red) }
            Button {
                if studio.recording {
                    studio.stop()
                } else {
                    model.voice.hush()
                    Task { await studio.record() }
                }
            } label: {
                Label(
                    studio.recording
                        ? L("voice_record_stop") : studio.done ? L("voice_record_again") : L("voice_record_start"),
                    systemImage: studio.recording ? "stop.fill" : "mic.fill")
            }
            .buttonStyle(MainButton())
            if let file = studio.file, !studio.recording {
                Button(L("voice_pack_play")) {
                    model.voice.sample(
                        studio.clip?.text ?? "", language: studio.language, recorded: Recorded(files: [file]))
                }
                .buttonStyle(SideButton())
            }
            HStack(spacing: 12) {
                Button(L("voice_record_previous")) { studio.move(by: -1) }.disabled(studio.at == 0)
                Button(studio.done ? L("voice_record_next") : L("voice_record_skip")) { studio.move(by: 1) }
                    .disabled(studio.at + 1 >= studio.clips.count)
            }
            .buttonStyle(SideButton())
            if !studio.recorded.isEmpty, !studio.recording {
                Button(L("voice_record_save"), action: save).buttonStyle(SideButton())
            }
        }
    }
}

private struct SaveVoiceSheet: View {
    let save: (_ name: String, _ author: String, _ license: String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var author = ""
    @State private var license = L("voice_record_license_default")

    /// What the core takes.
    private static let most = 60

    private var complete: Bool {
        [name, author, license].allSatisfy { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    }

    var body: some View {
        NavigationStack {
            Form {
                field(L("voice_record_name"), $name)
                field(L("voice_record_author"), $author)
                field(L("voice_record_license"), $license)
            }
            .formStyle(.grouped)
            .navigationTitle(L("voice_record_save"))
            .toolbarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(L("save")) {
                        save(name, author, license)
                        dismiss()
                    }
                    .disabled(!complete)
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func field(_ label: String, _ text: Binding<String>) -> some View {
        LabeledContent(label) {
            TextField(label, text: text, prompt: Text(verbatim: ""))
                .labelsHidden()
                // Hidden, the name of the field is not said either.
                .accessibilityLabel(label)
                .multilineTextAlignment(.trailing)
                .padding(.vertical, 6)
                .padding(.horizontal, 10)
                .background(.quaternary.opacity(0.6), in: .rect(cornerRadius: 8))
                .onChange(of: text.wrappedValue) { _, typed in
                    // The core counts by code points.
                    if typed.unicodeScalars.count > Self.most {
                        text.wrappedValue = String(String.UnicodeScalarView(typed.unicodeScalars.prefix(Self.most)))
                    }
                }
        }
    }
}
