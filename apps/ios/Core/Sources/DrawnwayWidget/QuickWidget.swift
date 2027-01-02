import SwiftUI
import WidgetKit

/// Where to, home and work, a touch away. It shows nothing that changes and reads nothing the app keeps.
public struct QuickWidget: Widget {
    public init() {}

    public var body: some WidgetConfiguration {
        StaticConfiguration(kind: "quick", provider: Always()) { _ in
            QuickView().containerBackground(.background, for: .widget)
        }
        .configurationDisplayName("Drawnway")
        .description(L("widget_iphone"))
        .supportedFamilies(Self.families)
    }

    private static var families: [WidgetFamily] {
        #if os(iOS)
            [.systemSmall, .systemMedium, .accessoryCircular]
        #else
            [.systemSmall, .systemMedium]
        #endif
    }
}

private struct Always: TimelineProvider {
    struct Entry: TimelineEntry { let date: Date }

    func placeholder(in context: Context) -> Entry { Entry(date: .now) }
    func getSnapshot(in context: Context, completion: @escaping (Entry) -> Void) { completion(Entry(date: .now)) }
    func getTimeline(in context: Context, completion: @escaping (Timeline<Entry>) -> Void) {
        completion(Timeline(entries: [Entry(date: .now)], policy: .never))
    }
}

struct QuickView: View {
    @Environment(\.widgetFamily) private var family
    /// For the pictures of it, where there is no family.
    var wide: Bool?

    var body: some View {
        if wide ?? (family == .systemMedium) {
            VStack(spacing: 10) {
                Link(destination: QuickLink.search.url) { Tile(link: .search, lying: true) }
                HStack(spacing: 10) {
                    Link(destination: QuickLink.home.url) { Tile(link: .home, lying: true) }
                    Link(destination: QuickLink.work.url) { Tile(link: .work, lying: true) }
                }
            }
        } else if isOnTheLockScreen {
            Image(systemName: QuickLink.search.symbol).font(.title2.bold())
                .accessibilityLabel(QuickLink.search.text)
                .widgetURL(QuickLink.search.url)
        } else {
            // One this small has one place to touch.
            Tile(link: .search, lying: false).widgetURL(QuickLink.search.url)
        }
    }

    private var isOnTheLockScreen: Bool {
        #if os(iOS)
            family == .accessoryCircular
        #else
            false
        #endif
    }
}

private struct Tile: View {
    let link: QuickLink
    let lying: Bool

    var body: some View {
        let layout = lying ? AnyLayout(HStackLayout(spacing: 8)) : AnyLayout(VStackLayout(spacing: 10))
        layout {
            Image(systemName: link.symbol).font(lying ? .headline : .largeTitle).accessibilityHidden(true)
            Text(link.text).font(.headline).lineLimit(lying ? 1 : 3).minimumScaleFactor(0.7)
                .multilineTextAlignment(.center)
        }
        .padding(8)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(.primary.opacity(0.08), in: .rect(cornerRadius: 14))
        .contentShape(.rect)
    }
}
