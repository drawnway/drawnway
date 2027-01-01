import DrawnwayCore
import Foundation

/// A text of the app in the language of the phone. The texts are those of the Android app: see
/// tools/share_resources.py, which also stops the build when a name here does not exist.
// swift-format-ignore: AlwaysUseLowerCamelCase
func L(_ name: String, _ values: any CVarArg...) -> String {
    let text = Bundle.module.localizedString(forKey: name, value: nil, table: nil)
    return values.isEmpty ? text : String(format: text, locale: .current, arguments: values)
}

/// A text that changes with a count, as "1 turn" and "2 turns".
func counted(_ name: String, _ count: Int) -> String {
    String(format: Bundle.module.localizedString(forKey: name, value: nil, table: nil), locale: .current, count)
}

/// The same for a text with more in it: the count chooses the words, and the values go where the words put them.
func counted(_ name: String, _ count: Int, with values: any CVarArg...) -> String {
    String(format: counted(name, count), locale: .current, arguments: values)
}

/// The language the texts are shown in, for the core to speak the same one.
public var shownLanguage: String { Bundle.module.preferredLocalizations.first ?? "en" }

public enum SharedFiles {
    public static func style(night: Bool) -> URL? {
        Bundle.module.url(
            forResource: night ? "driving-night" : "driving-day", withExtension: "json", subdirectory: "styles")
    }

    static func sample(_ name: String) -> URL? {
        Bundle.module.url(forResource: name, withExtension: "gpx", subdirectory: "samples")
    }

    static func license(_ name: String) -> String {
        guard let file = Bundle.module.url(forResource: name, withExtension: "txt", subdirectory: "licenses") else {
            return ""
        }
        return (try? String(contentsOf: file, encoding: .utf8)) ?? ""
    }
}

enum Shown {
    /// The distance as the core rounds it, written the way the phone writes numbers.
    static func distance(_ meters: Double, _ units: Units, locale: Locale = .current) -> String {
        let shown = shownDistance(meters: meters, units: units)
        let unit =
            switch shown.unit {
            case .meters: "m"
            case .kilometers: "km"
            case .feet: "ft"
            case .miles: "mi"
            }
        let number = shown.amount.formatted(.number.precision(.fractionLength(Int(shown.decimals))).locale(locale))
        return "\(number)\u{a0}\(unit)"
    }

    /// How much a road climbs. It is small beside a distance, and stays in the small unit.
    static func height(_ meters: Double, _ units: Units, locale: Locale = .current) -> String {
        let amount = units == .metric ? meters : meters * 3.28084
        return "\(Int(amount.rounded()).formatted(.number.locale(locale)))\u{a0}\(units == .metric ? "m" : "ft")"
    }

    static func speed(_ kph: Double, _ units: Units) -> Int {
        Int((units == .metric ? kph : kph / kilometersInMile).rounded())
    }

    static func speedUnit(_ units: Units) -> String { units == .metric ? "km/h" : "mph" }

    /// Never less than a minute: a trip that is not over has no time left to show as zero.
    static func duration(_ seconds: Double) -> String {
        let minutes = max(1, Int((seconds / 60).rounded(.up)))
        return minutes < 60
            ? L("duration_minutes", minutes) : L("duration_hours", minutes / 60, minutes % 60)
    }

    static func clock(_ date: Date) -> String { date.formatted(date: .omitted, time: .shortened) }

    private static let kilometersInMile = 1.609344
}

extension Sign {
    var text: String {
        switch self {
        case .depart: L("sign_depart")
        case .straight: L("sign_straight")
        case .uTurn: L("sign_u_turn")
        case .sharpLeft: L("sign_sharp_left")
        case .left: L("sign_left")
        case .slightLeft: L("sign_slight_left")
        case .slightRight: L("sign_slight_right")
        case .right: L("sign_right")
        case .sharpRight: L("sign_sharp_right")
        case .keepLeft: L("sign_keep_left")
        case .keepMiddle: L("sign_keep_middle")
        case .keepRight: L("sign_keep_right")
        case .merge: L("sign_merge")
        case .ramp: L("sign_ramp")
        case .exit: L("sign_exit")
        case .roundabout: L("sign_roundabout")
        case .arrive: L("sign_arrive")
        case .stop: L("sign_stop")
        }
    }

    /// The name of its picture in the symbols of the system.
    var symbol: String {
        switch self {
        case .depart, .straight, .keepMiddle: "arrow.up"
        case .uTurn: "arrow.uturn.down"
        case .sharpLeft: "arrow.turn.left.down"
        case .left: "arrow.turn.up.left"
        case .slightLeft, .keepLeft: "arrow.up.left"
        case .slightRight, .keepRight, .ramp, .exit: "arrow.up.right"
        case .right: "arrow.turn.up.right"
        case .sharpRight: "arrow.turn.right.down"
        case .merge: "arrow.triangle.merge"
        case .roundabout: "arrow.counterclockwise"
        case .arrive: "flag.checkered"
        case .stop: "mappin"
        }
    }
}

extension CoreError {
    var text: String {
        guard case .BadRouteFile(let problem, _) = self else { return L("error_generic") }
        return switch problem {
        case .tooLarge: L("error_file_too_large")
        case .notRouteFile, .unusable: L("error_bad_file")
        case .compressed: L("error_file_compressed")
        case .badPoint: L("error_file_bad_point")
        case .noLine: L("error_file_no_line")
        case .tooLong: L("error_file_too_long")
        }
    }
}

extension Bundle {
    /// The folder of the texts of a language.
    static func module(_ language: String) -> URL? {
        module.url(forResource: language, withExtension: "lproj")
            ?? module.url(forResource: language.lowercased(), withExtension: "lproj")
    }
}

extension NextTurn {
    /// The exit to take and the street it leads to, as far as they are known.
    func leadsTo(wayBack: Bool) -> String? {
        let exit =
            exitNumber.map { L("banner_exit", $0) }
            ?? roundaboutExit.map { L("banner_roundabout_exit", Int($0)) }
        let street =
            street ?? toward.map { L("banner_toward", $0) }
            ?? (wayBack ? L("back_to_route") : nil)
        let parts = [exit, street].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}
