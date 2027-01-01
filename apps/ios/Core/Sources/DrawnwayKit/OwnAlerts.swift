import DrawnwayCore
import Foundation
import SwiftUI
import UniformTypeIdentifiers
import os

/// The holes, bumps and cameras the driver marked. They are kept on this phone and sent nowhere.
@MainActor @Observable
final class OwnAlerts {
    /// The most marks kept, the same as the core holds.
    nonisolated static let most = 2000
    /// The choice of a kind stays this long, then the mark is taken for a hole.
    private static let choiceS = 5
    /// How long a new mark can be taken back with one tap.
    private static let undoS = 10
    private static let log = Logger(subsystem: "app.drawnway", category: "own alerts")

    private(set) var all: [OwnAlert] = []
    /// The place is taken, and the driver says what is there.
    private(set) var choosing = false
    /// The mark just kept, while it can be taken back.
    private(set) var fresh: OwnAlert?
    @ObservationIgnored private var spot: DriveState?
    @ObservationIgnored private var waiting: Task<Void, Never>?
    @ObservationIgnored private let file: PrivateFile
    /// Told after each change, for the core to warn of them.
    @ObservationIgnored var changed: () -> Void = {}
    @ObservationIgnored var clock: () -> Date = { Date() }
    @ObservationIgnored var second = Duration.seconds(1)

    /// For the map: where there is what, by its symbol.
    var marks: [String: [Point]] {
        Dictionary(grouping: all, by: \.kind.symbol).mapValues { $0.map { Point(lat: $0.lat, lng: $0.lng) } }
    }

    init(folder: URL) { file = PrivateFile(folder: folder, name: "alerts.json") }

    private struct Kept: Codable {
        let kind: String
        let lat: Double
        let lng: Double
        let course: Double
        let street: String?
        let day: Int64?
    }

    /// False when what was kept cannot be read. It is put aside, and not written over.
    func load() -> Bool {
        switch file.read(as: { try JSONDecoder().decode([Kept].self, from: $0) }) {
        case .read(let kept):
            let marks = kept.compactMap {
                OwnAlert(
                    kind: $0.kind, lat: $0.lat, lng: $0.lng, course: $0.course, street: $0.street, day: $0.day)
            }
            // One marked before the file was read stays, after those of the file.
            all = Self.added(Self.added([], marks), all)
            changed()
        case .none: break
        case .damaged: return false
        }
        return true
    }

    /// The first tap: the place of the mark is where the vehicle is now.
    func begin(at drive: DriveState) {
        guard !choosing else { return }
        spot = drive
        choosing = true
        fresh = nil
        wait(Self.choiceS) { [weak self] in
            // Nobody chose a kind: it is kept as the most usual one, and can be taken back.
            self?.choose(.hole)
        }
    }

    func choose(_ kind: OwnAlertKind) {
        guard let spot else { return }
        cancel()
        guard
            let mark = OwnAlert(
                kind: kind.name, lat: spot.position.lat, lng: spot.position.lng, course: spot.bearingDeg, street: nil,
                day: Self.day(clock()))
        else { return }
        let before = Set(all.map(\.id))
        guard keep(Self.added(all, [mark])) else { return }
        // None is new when the same one was there already.
        guard let new = all.last, !before.contains(new.id) else { return }
        fresh = new
        wait(Self.undoS) { [weak self] in self?.fresh = nil }
    }

    func cancel() {
        waiting?.cancel()
        spot = nil
        choosing = false
    }

    /// Takes back the mark just kept.
    func undo() {
        waiting?.cancel()
        if let fresh { delete(fresh.id) }
        fresh = nil
    }

    /// The trip is over: a choice nobody made is one no more.
    func end() {
        cancel()
        fresh = nil
    }

    func delete(_ id: UInt64) { keep(all.filter { $0.id != id }) }
    func deleteAll() { keep([]) }

    /// Adds the marks of a file this or the other app wrote. False for any other.
    func add(from gpx: Data) -> Bool {
        guard let found = AlertFile.read(gpx) else { return false }
        return keep(Self.added(all, found))
    }

    var gpx: Data { AlertFile.written(all) }

    @discardableResult
    private func keep(_ marks: [OwnAlert]) -> Bool {
        do {
            try file.write(
                JSONEncoder().encode(
                    marks.map {
                        Kept(
                            kind: $0.kind.name, lat: $0.lat, lng: $0.lng, course: $0.courseDeg, street: $0.street,
                            day: $0.madeDay)
                    }))
        } catch {
            Self.log.error("The marked alerts could not be written")
            return false
        }
        all = marks
        changed()
        return true
    }

    private func wait(_ seconds: Int, then act: @escaping @MainActor () -> Void) {
        waiting?.cancel()
        let pause = second * seconds
        waiting = Task {
            do { try await Task.sleep(for: pause) } catch { return }
            act()
        }
    }

    /// For the tests.
    func waited() async { await waiting?.value }

    /// The day it is where the phone is, in days since 1970-01-01.
    private static func day(_ now: Date) -> Int64 {
        let here = now.timeIntervalSince1970 + Double(TimeZone.current.secondsFromGMT(for: now))
        return Int64((here / 86_400).rounded(.down))
    }

    /// `more` after `alerts`, each new one with an id of its own and none twice. The oldest go when full.
    nonisolated static func added(_ alerts: [OwnAlert], _ more: [OwnAlert]) -> [OwnAlert] {
        var known = Set(alerts.map(\.compared))
        var id = alerts.map(\.id).max() ?? 0
        let new = more.filter { known.insert($0.compared).inserted }.map { mark in
            id += 1
            var mark = mark
            mark.id = id
            return mark
        }
        return (alerts + new).suffix(most)
    }
}

extension OwnAlert {
    /// Days since 1970-01-01, to past the year 2200. A date is not made of any number.
    private static let days: ClosedRange<Int64> = 0...100_000
    private static let longestStreet = 60

    /// Nothing for one of no kind, at no place on Earth or with no course.
    init?(kind: String, lat: Double, lng: Double, course: Double, street: String?, day: Int64?) {
        guard let kind = OwnAlertKind.all.first(where: { $0.name == kind }), (-90...90).contains(lat),
            (-180...180).contains(lng), (0...360).contains(course)
        else { return nil }
        let clean = street.map { name in
            String(
                name.unicodeScalars.filter { ![.control, .format].contains($0.properties.generalCategory) }
                    .reduce(into: "") { $0.unicodeScalars.append($1) }
                    .trimmingCharacters(in: .whitespacesAndNewlines).prefix(Self.longestStreet))
        }
        self.init(
            id: 0, kind: kind, lat: lat, lng: lng, courseDeg: course, street: clean?.isEmpty == false ? clean : nil,
            madeDay: day.flatMap { Self.days.contains($0) ? $0 : nil })
    }

    /// What tells one mark from another: not its id, and not what the list says of it.
    fileprivate var compared: OwnAlert {
        OwnAlert(id: 0, kind: kind, lat: lat, lng: lng, courseDeg: courseDeg, street: nil, madeDay: nil)
    }

    /// What the list says of it: the street, and the day it was marked.
    var facts: String {
        let day = madeDay.map { day in
            var style = Date.FormatStyle(date: .abbreviated, time: .omitted)
            style.timeZone = .gmt
            return Date(timeIntervalSince1970: Double(day) * 86_400).formatted(style)
        }
        return [street ?? Point(lat: lat, lng: lng).text, day].compactMap(\.self).joined(separator: " · ")
    }
}

extension OwnAlertKind {
    static let all: [OwnAlertKind] = [.hole, .bump, .camera]

    /// The name a kind has in the files, which is the one of the Android app.
    var name: String {
        switch self {
        case .hole: "hole"
        case .bump: "bump"
        case .camera: "camera"
        }
    }

    var text: String {
        switch self {
        case .hole: L("own_alert_hole")
        case .bump: L("own_alert_bump")
        case .camera: L("own_alert_camera")
        }
    }

    fileprivate var undo: String {
        switch self {
        case .hole: L("own_alert_undo")
        case .bump: L("own_alert_undo_bump")
        case .camera: L("own_alert_undo_camera")
        }
    }

    var ahead: String {
        switch self {
        case .hole: L("own_alert_hole_ahead")
        case .bump: L("bump_ahead")
        case .camera: L("camera_ahead")
        }
    }

    var symbol: String {
        switch self {
        case .hole: "exclamationmark.triangle.fill"
        case .bump: "road.lanes"
        case .camera: "camera.fill"
        }
    }
}

/// The marks as GPX waypoints, as the Android app writes and reads them: the name is the kind, and the course
/// is in an extension.
enum AlertFile {
    private static let namespace = "https://github.com/drawnway/drawnway/gpx"
    /// Far more than the most marks take. A larger file is not one of marks.
    private static let mostBytes = 1 << 20

    static func written(_ alerts: [OwnAlert]) -> Data {
        let marks = alerts.map { alert in
            let day = alert.madeDay.map { "<dw:day>\($0)</dw:day>" } ?? ""
            let street = alert.street.map { "<dw:street>\(escaped($0))</dw:street>" } ?? ""
            return "<wpt lat=\"\(alert.lat)\" lon=\"\(alert.lng)\"><name>\(alert.kind.name)</name><extensions>"
                + "<dw:course>\(alert.courseDeg)</dw:course>\(day)\(street)</extensions></wpt>\n"
        }
        return Data(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="Drawnway" xmlns="http://www.topografix.com/GPX/1/1" xmlns:dw="\(namespace)">
            \(marks.joined())</gpx>

            """.utf8)
    }

    private static func escaped(_ text: String) -> String {
        text.replacing("&", with: "&amp;").replacing("<", with: "&lt;").replacing(">", with: "&gt;")
    }

    /// Whether the file says so of itself, or says nothing.
    private static func isInUtf8(_ text: String) -> Bool {
        guard let first = text.prefix(200).firstMatch(of: /<\?xml[^>]*encoding\s*=\s*["']([^"']*)["']/) else {
            return true
        }
        return ["utf-8", "us-ascii"].contains(first.1.lowercased())
    }

    /// Nothing for a file that is not one of marks, or has anything in it that is none.
    static func read(_ file: Data) -> [OwnAlert]? {
        // A document type can name other files and grow without bound: none is read. Written in another encoding
        // it would be missed here, and found by the parser.
        guard file.count <= mostBytes, let text = String(data: file, encoding: .utf8), !text.contains("\0"),
            !text.localizedCaseInsensitiveContains("<!DOCTYPE"), isInUtf8(text)
        else { return nil }
        let reader = Reader()
        let parser = XMLParser(data: Data(text.utf8))
        parser.shouldProcessNamespaces = true
        parser.shouldResolveExternalEntities = false
        parser.delegate = reader
        return parser.parse() && !reader.found.isEmpty ? reader.found : nil
    }

    private final class Reader: NSObject, XMLParserDelegate {
        private static let longestText = 64

        private(set) var found: [OwnAlert] = []
        private var text = ""
        private var place: (lat: Double, lng: Double)?
        private var told: [String: String] = [:]

        func parser(
            _ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?,
            attributes: [String: String]
        ) {
            text = ""
            guard name == "wpt" else { return }
            told = [:]
            place = attributes["lat"].flatMap(Double.init).flatMap { lat in
                attributes["lon"].flatMap(Double.init).map { (lat, $0) }
            }
        }

        func parser(_ parser: XMLParser, foundCharacters more: String) {
            text += more.prefix(Self.longestText - text.count)
        }

        func parser(
            _ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?
        ) {
            if name == "name" || namespaceURI == AlertFile.namespace {
                told[name] = text.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            text = ""
            guard name == "wpt" else { return }
            guard let place, let course = told["course"].flatMap(Double.init), found.count < OwnAlerts.most,
                let mark = OwnAlert(
                    kind: told["name"] ?? "", lat: place.lat, lng: place.lng, course: course, street: told["street"],
                    day: told["day"].flatMap(Int64.init))
            else { return parser.abortParsing() }
            found.append(mark)
        }
    }
}

extension DriveModel {
    /// A simulation drives where nobody is: nothing of it may stay.
    var marksAlerts: Bool { driving && !simulated && settings.ownAlerts }

    func markAlert() {
        guard marksAlerts else { return }
        // The place of a while ago would mark another spot.
        guard let drive, drive.confident, !signalLost else {
            notice = L("own_alert_no_place")
            return
        }
        ownAlerts.begin(at: drive)
    }
}

/// One tap marks the place, and three large choices say what is there.
struct MarkAlert: View {
    let alerts: OwnAlerts

    var body: some View {
        if let fresh = alerts.fresh {
            Button(fresh.kind.undo, action: alerts.undo).buttonStyle(SideButton())
                .padding(8).background(.regularMaterial, in: .rect(cornerRadius: 20))
        } else if alerts.choosing {
            HStack(spacing: 8) {
                ForEach(OwnAlertKind.all, id: \.self) { kind in
                    Button(kind.text) { alerts.choose(kind) }.buttonStyle(SideButton())
                }
            }
            .padding(8)
            .background(.regularMaterial, in: .rect(cornerRadius: 20))
            .accessibilityAction(.escape, alerts.cancel)
        }
    }
}

/// The places marked, to go over, hand on and delete.
struct OwnAlertsPage: View {
    let alerts: OwnAlerts
    @State private var asksAll = false
    @State private var picks = false
    @State private var refused = false

    var body: some View {
        List {
            Section {
                ForEach(alerts.all.reversed(), id: \.id) { alert in
                    Label {
                        VStack(alignment: .leading) {
                            Text(alert.kind.text)
                            Text(alert.facts).font(.subheadline).foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: alert.kind.symbol)
                    }
                    .swipeActions {
                        Button(L("own_alerts_delete"), role: .destructive) { alerts.delete(alert.id) }
                    }
                    .contextMenu {
                        Button(L("own_alerts_delete"), role: .destructive) { alerts.delete(alert.id) }
                    }
                }
            } footer: {
                Text(L("own_alerts_note"))
            }
            Section {
                if !alerts.all.isEmpty {
                    ShareLink(item: AlertsGiven(gpx: alerts.gpx), preview: SharePreview(L("own_alerts_switch"))) {
                        Label(L("own_alerts_export"), systemImage: "square.and.arrow.up")
                    }
                }
                Button(L("own_alerts_import"), systemImage: "square.and.arrow.down") { picks = true }
                if !alerts.all.isEmpty {
                    Button(L("own_alerts_delete_all"), systemImage: "trash", role: .destructive) { asksAll = true }
                }
            }
        }
        .navigationTitle(L("own_alerts_list", alerts.all.count))
        .toolbarTitleDisplayMode(.inline)
        .fileImporter(
            isPresented: $picks, allowedContentTypes: [UTType(filenameExtension: "gpx") ?? .xml, .xml, .data]
        ) { picked in
            guard case .success(let file) = picked else { return }
            Task {
                let bytes = try? await DriveModel.read(file)
                refused = bytes.map { !alerts.add(from: $0) } ?? true
            }
        }
        .alert(L("own_alerts_refused"), isPresented: $refused) { Button(L("close"), role: .cancel) {} }
        .alert(L("own_alerts_delete_all_ask"), isPresented: $asksAll) {
            Button(L("own_alerts_delete"), role: .destructive, action: alerts.deleteAll)
            Button(L("own_alerts_keep"), role: .cancel) {}
        }
    }
}

private struct AlertsGiven: Transferable {
    let gpx: Data

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: UTType(filenameExtension: "gpx") ?? .xml) { $0.gpx }
            .suggestedFileName("drawnway-alerts.gpx")
    }
}
