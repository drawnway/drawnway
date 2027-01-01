import Foundation

/// The clock on the wall, in the form that services and files take.
enum LocalTime {
    static let day = format("yyyy-MM-dd")
    static let minute = format("yyyy-MM-dd'T'HH:mm")

    private static func format(_ pattern: String) -> DateFormatter {
        let format = DateFormatter()
        // Of the same form in every language and calendar.
        format.locale = Locale(identifier: "en_US_POSIX")
        format.dateFormat = pattern
        return format
    }
}
