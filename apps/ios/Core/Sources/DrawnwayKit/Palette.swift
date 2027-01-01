import SwiftUI

/// The colors of the brand, the same as in the Android app.
public enum Palette {
    public static let navy = Color(rgb: 0x0F1B2D)
    static let green = Color(rgb: 0x22C55E)
    /// Green dark enough for white text and for text on white.
    static let deepGreen = Color(rgb: 0x147739)
    /// For what can be tapped, on white and on black.
    static func tint(_ scheme: ColorScheme) -> Color { scheme == .dark ? green : deepGreen }
    static let quiet = Color(rgb: 0xA3B4C6)
    static let amber = Color(rgb: 0xFBBF24)
    public static let red = Color(rgb: 0xB91C1C)

    /// The line of the route and what it lies in. Nothing on the map is violet, so it never blends.
    public static func route(night: Bool) -> (line: Color, casing: Color) {
        night ? (Color(rgb: 0xC4B5FD), Color(rgb: 0x2E1065)) : (Color(rgb: 0x5B21B6), .white)
    }

    /// The way back to the route, dashed over white.
    public static let wayBack = Color(rgb: 0xCC79A7)

    /// Water where a road should be.
    public static let flood = Color(rgb: 0x0277BD)

    public static let driven = Color(rgb: 0x8B95A5)
}

/// Words that say what is wrong, read on white and on black.
struct Wrong: ShapeStyle {
    func resolve(in environment: EnvironmentValues) -> Color {
        environment.colorScheme == .dark ? Color(rgb: 0xFCA5A5) : Palette.red
    }
}

extension ShapeStyle where Self == Wrong {
    static var wrong: Wrong { Wrong() }
}

extension Color {
    init(rgb: UInt32) {
        self.init(
            red: Double(rgb >> 16 & 0xFF) / 255, green: Double(rgb >> 8 & 0xFF) / 255, blue: Double(rgb & 0xFF) / 255)
    }
}

/// The one button a screen is about.
struct MainButton: ButtonStyle {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.isEnabled) private var enabled

    func makeBody(configuration: Configuration) -> some View {
        let dark = scheme == .dark
        configuration.label
            .font(.headline)
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity, minHeight: 52)
            .padding(.horizontal, 12)
            .foregroundStyle(dark ? Palette.navy : .white)
            .background(dark ? Palette.green : Palette.deepGreen, in: .rect(cornerRadius: 16))
            .opacity(enabled ? (configuration.isPressed ? 0.8 : 1) : 0.4)
    }
}

struct SideButton: ButtonStyle {
    @Environment(\.isEnabled) private var enabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity, minHeight: 52)
            .padding(.horizontal, 12)
            .background(.primary.opacity(configuration.isPressed ? 0.16 : 0.08), in: .rect(cornerRadius: 16))
            .opacity(enabled ? 1 : 0.4)
    }
}

/// A round button with a picture, large enough to be found without looking for long.
struct RoundButton: View {
    let text: String
    let symbol: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.title3.weight(.semibold))
                .frame(width: 52, height: 52)
                .contentShape(.circle)
        }
        .buttonStyle(.plain)
        .background(.primary.opacity(0.08), in: .circle)
        .accessibilityLabel(text)
    }
}
