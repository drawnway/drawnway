import SwiftUI

/// What a bug report is filled with. Only the build and the phone go in: nothing here takes a place, a position or a
/// route, so none can reach a public issue by way of the app.
struct BugReport: Equatable {
    let build: String
    let phone: String

    var text: String { "Drawnway version: \(build)\nDevice and iOS version: \(phone)" }

    /// The form of the public repository, with its two fields filled in.
    var form: URL? {
        var parts = URLComponents(string: "https://github.com/drawnway/drawnway/issues/new")
        parts?.queryItems = [
            URLQueryItem(name: "template", value: "bug_report.yml"), URLQueryItem(name: "version", value: build),
            URLQueryItem(name: "device", value: phone),
        ]
        // A plus in it would be read as a space.
        let query = parts?.percentEncodedQuery?.replacing("+", with: "%2B")
        parts?.percentEncodedQuery = query
        return parts?.url
    }

    static var ofThis: BugReport {
        let facts = Bundle.main.infoDictionary
        let version = facts?["CFBundleShortVersionString"] as? String ?? "0"
        let number = facts?["CFBundleVersion"] as? String ?? "0"
        let system = ProcessInfo.processInfo.operatingSystemVersion
        return BugReport(
            build: "\(version) (\(number))", phone: "iOS \(system.majorVersion).\(system.minorVersion), \(model)")
    }

    /// The model as Apple numbers it, as in "iPhone15,2".
    private static var model: String {
        var system = utsname()
        uname(&system)
        return withUnsafeBytes(of: &system.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    }
}

/// Shows what would be filled in, before the public form is opened or the text copied.
struct BugReportPage: View {
    var report = BugReport.ofThis
    @State private var copied = false
    @Environment(\.openURL) private var openURL

    var body: some View {
        Form {
            Section {
                Text(report.text).textSelection(.enabled)
            } header: {
                Text(L("bug_report_intro")).textCase(nil)
            }
            Section {
                if let form = report.form { Button(L("bug_report_open")) { openURL(form) } }
                Button(copied ? L("version_copied") : L("bug_report_copy"), action: copy)
            }
        }
        .formStyle(.grouped)
        .navigationTitle(L("bug_report"))
    }

    private func copy() {
        #if os(iOS)
            UIPasteboard.general.string = report.text
        #else
            NSPasteboard.general.clearContents()
            NSPasteboard.general.setString(report.text, forType: .string)
        #endif
        copied = true
        AccessibilityNotification.Announcement(L("version_copied")).post()
    }
}
