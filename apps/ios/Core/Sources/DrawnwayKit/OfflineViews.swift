import DrawnwayCore
import SwiftUI

/// How far a download got, and the way to stop it.
struct MapDownload: View {
    let maps: OfflineMaps
    let share: Double

    var body: some View {
        HStack(spacing: 12) {
            ProgressView(value: share) {
                Text(L("offline_downloading", Int(share * 100))).font(.subheadline).monospacedDigit()
            }
            Button(L("cancel")) { Task { await maps.cancel() } }
                .buttonStyle(.borderless)
                .frame(minHeight: 44)
        }
    }
}

/// The map along the open route: kept on the phone, or the way to keep it.
struct RouteMapRow: View {
    let model: DriveModel
    let route: OpenRoute

    /// Measured when the route or the kept maps change, and not each time the screen is drawn.
    private struct Seen: Equatable {
        let load: UInt64
        let parts: [Int]
    }
    @State private var kept: KeptMap?
    @State private var deleting = false

    var body: some View {
        if let maps = model.maps, let id = route.kept?.id {
            // One view, even while there is nothing to show: what it measures begins with it.
            VStack(alignment: .leading, spacing: 8) {
                if let share = maps.share, maps.route == id {
                    MapDownload(maps: maps, share: share)
                } else {
                    switch kept {
                    case nil: EmptyView()
                    case .some(.none): keep(L("offline_keep_route"))
                    case .whole:
                        HStack {
                            Label(L("offline_kept"), systemImage: "checkmark.circle.fill")
                            Spacer(minLength: 8)
                            delete
                        }
                    case .part(let meters):
                        let units = model.settings.units
                        HStack {
                            Text(
                                L(
                                    "offline_partly", Shown.distance(meters, units),
                                    Shown.distance(route.info.lengthM, units)))
                            Spacer(minLength: 8)
                            delete
                        }
                        keep(L("offline_keep_rest"))
                    }
                }
            }
            .task(id: Seen(load: route.info.load, parts: maps.kept.map(\.id))) { kept = model.keptMap(of: route) }
            .alert(L("offline_delete_map"), isPresented: $deleting) {
                Button(L("delete"), role: .destructive) { Task { await model.deleteMap(of: route) } }
                Button(L("cancel"), role: .cancel) {}
            }
        }
    }

    private func keep(_ text: String) -> some View {
        Button {
            Task { await model.keepMap(of: route) }
        } label: {
            Label(text, systemImage: "arrow.down.circle").frame(minHeight: 44)
        }
    }

    private var delete: some View {
        Button {
            deleting = true
        } label: {
            Image(systemName: "trash").frame(width: 44, height: 44).contentShape(.rect)
        }
        .accessibilityLabel(L("offline_delete_map"))
    }
}

/// Every part of the map kept on the phone.
struct OfflinePage: View {
    let model: DriveModel
    let maps: OfflineMaps
    @State private var deleting: Entry?

    /// The parts of one route are one thing to the driver.
    private struct Entry: Identifiable {
        let parts: [OfflineMaps.Kept]
        var id: Int { parts.first?.id ?? 0 }
        var name: String { parts.first?.part.name ?? "" }
        var bytes: Int64 { Int64(clamping: parts.reduce(0) { $0 + $1.part.bytes }) }
    }

    private var entries: [Entry] {
        var order: [UUID: Int] = [:]
        var groups: [[OfflineMaps.Kept]] = []
        for one in maps.kept {
            if let route = one.part.along?.route {
                if let at = order[route] {
                    groups[at].append(one)
                    continue
                }
                order[route] = groups.count
            }
            groups.append([one])
        }
        return groups.map(Entry.init)
    }

    var body: some View {
        let entries = entries
        List {
            Section {
                if let share = maps.share {
                    MapDownload(maps: maps, share: share)
                } else {
                    Button(L("offline_download_area"), systemImage: "arrow.down.circle") {
                        Task { await model.keepVisibleMap() }
                    }
                    .frame(minHeight: 44)
                }
            } footer: {
                switch maps.listing {
                case .unread: EmptyView()
                case .failed: Text(L("error_generic"))
                case .read: if entries.isEmpty { Text(L("offline_none")) }
                }
            }
            if !entries.isEmpty { Section(L("map_parts")) { ForEach(entries, content: row) } }
        }
        .navigationTitle(L("offline_maps"))
        .alert(
            deleting.map { L("offline_delete_ask", $0.name) } ?? "", isPresented: .present($deleting),
            presenting: deleting
        ) { entry in
            Button(L("delete"), role: .destructive) { Task { await model.deleteMap(entry.parts) } }
            Button(L("cancel"), role: .cancel) {}
        }
    }

    private func row(_ entry: Entry) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(entry.name).lineLimit(2)
                Text(entry.bytes, format: .byteCount(style: .file)).font(.subheadline).foregroundStyle(.secondary)
                if !entry.parts.allSatisfy(maps.isCurrent) {
                    Text(L("offline_outdated")).font(.subheadline).foregroundStyle(.secondary)
                    Button(L("offline_again")) { Task { await model.makeMapAgain(entry.parts) } }
                        .buttonStyle(.borderless)
                        .frame(minHeight: 44)
                        .disabled(maps.share != nil)
                }
            }
            Spacer(minLength: 8)
            Button {
                deleting = entry
            } label: {
                Image(systemName: "trash").frame(width: 44, height: 44).contentShape(.rect)
            }
            .buttonStyle(.borderless)
            // What is being made would come back after it.
            .disabled(maps.share != nil)
            .accessibilityLabel(L("offline_delete", entry.name))
        }
    }
}
