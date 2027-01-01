import DrawnwayCore
import Foundation
import Testing

@testable import DrawnwayKit

/// What goes to another app, and what comes from the calendar.
struct OutsideTests {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)

    @Test func theOtherMapOpensAtTheVerySpotInEveryLanguage() {
        let point = Point(lat: -23.5612349, lng: -46.6)
        #expect(
            OtherMaps.at(point)?.absoluteString
                == "https://www.google.com/maps/search/?api=1&query=-23.561235,-46.600000")
        #expect(
            OtherMaps.street(at: point)?.absoluteString
                == "https://www.google.com/maps/@?api=1&map_action=pano&viewpoint=-23.561235,-46.600000")
    }

    @Test func theTripGoesToTheOtherMapWithItsStops() {
        let (from, to) = (Point(lat: 1, lng: 2), Point(lat: 3, lng: 4))
        let ends =
            "https://www.google.com/maps/dir/?api=1&travelmode=driving&origin=1.000000,2.000000"
            + "&destination=3.000000,4.000000"
        #expect(OtherMaps.route(from: from, to: to, stops: [])?.absoluteString == ends)
        #expect(
            OtherMaps.route(from: from, to: to, stops: [to, from])?.absoluteString
                == ends + "&waypoints=3.000000,4.000000%7C1.000000,2.000000")
        #expect(OtherMaps.fitsThePage([to, to, to]) && !OtherMaps.fitsThePage([to, to, to, to]))
    }

    @Test func aReportCarriesTheBuildAndThePhoneAndNothingElse() {
        let report = BugReport(build: "2.0+a (7)", phone: "iOS 26.2, iPhone15,2")
        #expect(
            report.form?.absoluteString
                == "https://github.com/drawnway/drawnway/issues/new?template=bug_report.yml&version=2.0%2Ba%20(7)"
                + "&device=iOS%2026.2,%20iPhone15,2")
        #expect(report.text == "Drawnway version: 2.0+a (7)\nDevice and iOS version: iOS 26.2, iPhone15,2")
    }

    private func calendars(_ events: [CalendarEvent], allowed: Bool = true) -> Calendars {
        Calendars(allowed: { allowed }, ask: { allowed }, events: { _, _ in events })
    }

    private func event(_ id: String, _ place: String, in hours: Double, allDay: Bool = false) -> CalendarEvent {
        CalendarEvent(id: id, title: " \(id) ", place: place, begins: now + hours * 3600, allDay: allDay)
    }

    @Test func onlyEventsToDriveToAreOffered() async {
        let found = await calendars([
            event("later", " Museum\n", in: 5), event("next", "Station", in: 1),
            event("call", "https://meet.example", in: 2),
            event("nowhere", "  ", in: 2), event("holiday", "Beach", in: 3, allDay: true), event("past", "Gym", in: -1),
            event("begins", "Gym", in: 0),
        ])
        .drivable(now: now)
        #expect(found.map(\.id) == ["next", "later"])
        #expect(found.last?.title == "later" && found.last?.place == "Museum")
    }

    @Test func theCalendarIsNotReadWithoutTheYes() async {
        #expect(await calendars([event("next", "Station", in: 1)], allowed: false).drivable(now: now).isEmpty)
    }

    @Test func aFullCalendarIsCutShort() async {
        let many = (1...30).map { event("\($0)", String(repeating: "a", count: 500), in: Double($0)) }
        let found = await calendars(many).drivable(now: now)
        #expect(found.count == 20 && found.allSatisfy { $0.place.count == 120 })
    }
}
