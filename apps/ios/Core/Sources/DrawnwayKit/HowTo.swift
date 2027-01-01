import SwiftUI

/// The subjects of the guide are found by the moment they are of use.
enum HowToGroup: CaseIterable {
    case route, way, trip

    var title: String {
        switch self {
        case .route: L("howto_group_route")
        case .way: L("howto_group_way")
        case .trip: L("howto_group_trip")
        }
    }

    var subjects: [HowTo] {
        switch self {
        case .route: [.own, .draw, .check, .record]
        case .way: [.avoid, .lights]
        case .trip: [.speed, .nearby, .voice, .myVoice, .tracker]
        }
    }
}

/// What the app does that is worth being shown how.
enum HowTo: CaseIterable {
    case own, draw, check, record, avoid, lights, speed, nearby, voice, myVoice, tracker

    var title: String {
        switch self {
        case .own: L("howto_own")
        case .draw: L("howto_draw")
        case .check: L("howto_check")
        case .record: L("howto_record")
        case .avoid: L("howto_avoid")
        case .lights: L("howto_lights")
        case .speed: L("howto_speed")
        case .nearby: L("howto_nearby")
        case .voice: L("howto_voice")
        case .myVoice: L("howto_myvoice")
        case .tracker: L("howto_tracker")
        }
    }

    /// One line each. The buttons are called as they are where they stand, so the two never read differently.
    var steps: [String] {
        let all = text.components(separatedBy: "\n")
        return all.enumerated().filter { !notHere.contains($0.offset) }.map(\.element)
    }

    private var text: String {
        switch self {
        case .own: L("howto_own_text", L("open_route"), L("draw_route"), L("join_route"))
        case .draw:
            L(
                "howto_draw_text", L("draw_route"), L("draw_add"), L("draw_by_hand"), L("plan_lock"),
                L("draw_ways"))
        case .check: L("howto_check_text", L("recalculate"), L("keep_my_route"))
        case .record: L("howto_record_text", L("record_route"))
        case .avoid:
            L(
                "howto_avoid_text", L("settings_more"), L("refused_list_title"), L("avoided_lift"),
                L("refused_hours_always"))
        case .lights: L("howto_lights_text", L("settings_more"), L("light_crossings"))
        case .speed:
            L("howto_speed_text", L("settings_alerts"), L("speed_warning"), L("just_drive"), L("sign_warning"))
        case .nearby: L("howto_nearby_text", L("nearby_along"))
        case .voice: L("howto_voice_text", L("command_say"), L("command_examples"))
        case .myVoice: L("howto_myvoice_text", L("voice_choice"), L("voice_record"), L("voice_pack_import"))
        case .tracker: L("howto_tracker_text", L("tracker_title"), L("tracker_check"), L("tracker_locate"))
        }
    }

    /// The steps that speak of what only the Android app has: the signs on the map of the places found, and
    /// the limit of the road with no route.
    private var notHere: Set<Int> {
        switch self {
        case .nearby, .speed: [2]
        case .own, .draw, .check, .record, .avoid, .lights, .voice, .myVoice, .tracker: []
        }
    }

    /// The moving picture of the tour that shows it.
    var picture: TourPage? {
        switch self {
        case .own: .own
        case .avoid: .avoid
        case .draw, .check, .record, .lights, .speed, .nearby, .voice, .myVoice, .tracker: nil
        }
    }

    /// Whether all the words of `asked` are in it, in any order, in any case and with no accents needed.
    func isAbout(_ asked: String) -> Bool {
        let own = Self.plain(([title] + steps).joined(separator: " "))
        return Self.plain(asked).split(whereSeparator: \.isWhitespace).allSatisfy { own.contains($0) }
    }

    private static func plain(_ text: String) -> String {
        text.folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive], locale: nil)
    }
}

/// What the driver wants to do, found by its words or by its moment.
struct HowToPage: View {
    let demo: () -> Void
    @State private var asked = ""
    @State private var open: HowTo?

    var body: some View {
        let found = HowToGroup.allCases.map { ($0, $0.subjects.filter { $0.isAbout(asked) }) }.filter { !$0.1.isEmpty }
        Form {
            if asked.isEmpty { Section { Button(L("sample_trip"), action: demo) } }
            if found.isEmpty { Text(L("howto_none")).foregroundStyle(.secondary) }
            ForEach(found, id: \.0) { group, subjects in
                Section(group.title) {
                    ForEach(subjects, id: \.self) { subject in
                        HowToRow(subject: subject, open: $open)
                    }
                }
            }
        }
        .formStyle(.grouped)
        .searchable(text: $asked, prompt: L("howto_search"))
        .navigationTitle(L("howto_how"))
    }
}

/// One subject, opened in its place. Opening another closes it.
struct HowToRow: View {
    let subject: HowTo
    @Binding var open: HowTo?

    var body: some View {
        DisclosureGroup(
            isExpanded: Binding {
                open == subject
            } set: {
                open = $0 ? subject : nil
            }
        ) {
            VStack(alignment: .leading, spacing: 12) {
                if let page = subject.picture { TourPicture(page: page, active: open == subject) }
                // With room between them: one step is read at a time.
                ForEach(subject.steps, id: \.self) { Text($0) }
            }
            .padding(.vertical, 8)
            .frame(maxWidth: .infinity, alignment: .leading)
        } label: {
            Text(subject.title).font(.headline)
        }
    }
}
