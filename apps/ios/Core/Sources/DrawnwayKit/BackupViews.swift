import SwiftUI
import UniformTypeIdentifiers

/// Saves and restores a backup, in a file or on the driver's own server.
struct BackupPage: View {
    let backups: Backups
    @State private var made: BackupFile?
    @State private var picks = false
    @State private var asksToRestore: URL?

    var body: some View {
        Form {
            Section {
                Button(L("backup_save")) {
                    Task { made = await backups.make().map(BackupFile.init) }
                }
                Button(L("backup_restore")) { picks = true }
            } footer: {
                if !backups.ofServer { BackupNews(backups: backups) }
            }
            .disabled(backups.busy)
            Section {
                if backups.server == nil { ServerForm(backups: backups) } else { ServerRows(backups: backups) }
            } header: {
                Text(L("cloud_title"))
            } footer: {
                VStack(alignment: .leading, spacing: 8) {
                    if backups.server == nil { Text(L("cloud_help")) }
                    if backups.ofServer { BackupNews(backups: backups) }
                }
            }
        }
        .formStyle(.grouped)
        .navigationTitle(L("backup_group"))
        .fileExporter(
            isPresented: .present($made), document: made, contentTypes: [.zip], defaultFilename: "drawnway-backup"
        ) { [made] written in
            backups.wrote(made?.backup, written: (try? written.get()) != nil)
        } onCancellation: {
        }
        .fileImporter(isPresented: $picks, allowedContentTypes: [.zip, .data]) { picked in
            if case .success(let file) = picked { asksToRestore = file }
        }
        .alert(L("backup_restore"), isPresented: .present($asksToRestore), presenting: asksToRestore) { file in
            Button(L("backup_restore")) { Task { await backups.restore(file) } }
            Button(L("cancel"), role: .cancel) {}
        } message: { _ in
            Text(L("cloud_restore_ask"))
        }
        .sheet(
            isPresented: Binding {
                backups.sealed != nil
            } set: {
                if !$0 { backups.putAway() }
            }
        ) { CodeSheet(backups: backups) }
    }
}

/// How the last one went. It stands by the buttons, and is read out when it changes.
private struct BackupNews: View {
    let backups: Backups

    private var failed: Bool { if case .failed = backups.news { true } else { false } }

    var body: some View {
        if backups.busy {
            HStack(spacing: 10) {
                ProgressView()
                Text(L("cloud_busy"))
            }
        } else if let news = backups.news {
            Label(news.text, systemImage: failed ? "exclamationmark.triangle.fill" : "checkmark.circle.fill")
                .foregroundStyle(failed ? AnyShapeStyle(.wrong) : AnyShapeStyle(.secondary))
                .onAppear { AccessibilityNotification.Announcement(news.text).post() }
                .id(news.text)
        }
    }
}

/// The address, the user and the password of the folder.
private struct ServerForm: View {
    let backups: Backups
    @State private var address = ""
    @State private var user = ""
    @State private var password = ""

    var body: some View {
        TextField(L("cloud_address"), text: $address)
            .autocorrectionDisabled()
            #if os(iOS)
                .keyboardType(.URL).textInputAutocapitalization(.never)
            #endif
        TextField(L("cloud_user"), text: $user)
            .autocorrectionDisabled()
            #if os(iOS)
                .textInputAutocapitalization(.never)
            #endif
        SecureField(L("cloud_password"), text: $password)
        Button(L("cloud_connect")) { Task { await backups.connect(address, user, password) } }
            .disabled(backups.busy || address.trimmingCharacters(in: .whitespaces).isEmpty)
    }
}

/// What can be done with the backup on the server.
private struct ServerRows: View {
    private enum Question: Identifiable {
        case restore, delete

        var id: Self { self }
        var title: String { self == .restore ? L("cloud_restore") : L("cloud_delete") }
        var text: String { self == .restore ? L("cloud_restore_ask") : L("cloud_delete_ask") }
    }

    let backups: Backups
    @State private var question: Question?

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(backups.server ?? "")
            if let sentAt = backups.sentAt {
                Text(L("cloud_sent_at", sentAt.formatted(date: .abbreviated, time: .shortened)))
                    .font(.subheadline).foregroundStyle(.secondary)
            }
        }
        Group {
            Button(L("cloud_save")) { Task { await backups.send() } }
            Toggle(
                L("cloud_auto"),
                isOn: Binding {
                    backups.auto
                } set: { on in
                    Task { await backups.set(auto: on) }
                })
            Button(L("cloud_restore")) { question = .restore }
            Button(L("cloud_delete"), role: .destructive) { question = .delete }
            Button(L("cloud_forget"), role: .destructive) { backups.forget() }
        }
        .disabled(backups.busy)
        .alert(question?.title ?? "", isPresented: .present($question), presenting: question) { asked in
            Button(asked.title, role: asked == .delete ? .destructive : nil) {
                Task { if asked == .delete { await backups.delete() } else { await backups.bringBack() } }
            }
            Button(L("cancel"), role: .cancel) {}
        } message: {
            Text($0.text)
        }
    }
}

/// Asks for the recovery code of an encrypted backup.
private struct CodeSheet: View {
    let backups: Backups
    @State private var code = ""
    @State private var trouble: BackupSeal.Trouble?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField(L("recovery_code_title"), text: $code, axis: .vertical)
                        .font(.body.monospaced())
                        .autocorrectionDisabled()
                        #if os(iOS)
                            .textInputAutocapitalization(.characters)
                        #endif
                } header: {
                    Text(L("recovery_code_ask"))
                } footer: {
                    if let trouble { Text(trouble.text).foregroundStyle(.wrong) }
                }
            }
            .formStyle(.grouped)
            .navigationTitle(L("recovery_code_title"))
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { backups.putAway() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(L("recovery_code_open"), action: open).disabled(code.isEmpty)
                }
            }
        }
        .onChange(of: code) { trouble = nil }
    }

    private func open() {
        Task {
            do throws(BackupSeal.Trouble) {
                try await backups.open(code: code)
            } catch {
                trouble = error
                AccessibilityNotification.Announcement(error.text).post()
            }
        }
    }
}

extension BackupSeal.Trouble {
    fileprivate var text: String {
        switch self {
        case .mistyped: L("recovery_code_mistyped")
        case .otherCode: L("recovery_code_other")
        case .damaged: L("recovery_code_damaged")
        }
    }
}

/// The backup on its way to the file the driver picks.
private struct BackupFile: FileDocument {
    static let readableContentTypes: [UTType] = [.zip]
    let backup: MadeBackup

    init(_ backup: MadeBackup) { self.backup = backup }

    /// Files are only written this way, never opened.
    init(configuration: ReadConfiguration) throws { throw CocoaError(.featureUnsupported) }

    func fileWrapper(configuration: WriteConfiguration) -> FileWrapper {
        FileWrapper(regularFileWithContents: backup.bytes)
    }
}
