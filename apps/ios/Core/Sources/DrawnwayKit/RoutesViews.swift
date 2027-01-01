import DrawnwayCore
import SwiftUI
import UniformTypeIdentifiers

/// Every route kept here, to open, name, share, compare, put in folders and delete.
struct RoutesSheet: View {
    let model: DriveModel
    @Environment(\.dismiss) private var dismiss
    @State private var search = ""
    @State private var open: Set<String> = []
    @State private var asked: Asked?
    @State private var name = ""
    @State private var renaming: Renaming?
    @State private var deleting: KeptRoute?
    @State private var picksFolder = false
    @State private var picked: PickedFolder?

    /// What opens over the list.
    private enum Asked: Identifiable {
        case folder(KeptRoute)
        case other(KeptRoute)
        case link(SharedLink)

        var id: String {
            switch self {
            case .folder(let kept): "folder \(kept.id)"
            case .other(let kept): "other \(kept.id)"
            case .link(let shared): "link \(shared.id)"
            }
        }
    }

    private enum Renaming {
        case route(KeptRoute)
        case folder(String)
    }

    private var rows: [ListRow] {
        // While searching, the routes found alone.
        search.isEmpty
            ? model.routes.rows(open: open)
            : model.routes.filter { $0.name.localizedStandardContains(search) }.map(ListRow.route)
    }

    var body: some View {
        NavigationStack {
            list
                .overlay { if rows.isEmpty, !search.isEmpty { Text(L("search_none")).foregroundStyle(.secondary) } }
                .searchable(text: $search, prompt: L("search_routes"))
                .navigationTitle(L("your_routes"))
                .toolbar { Button(L("close")) { dismiss() } }
        }
        .sheet(item: $asked) { asked in
            switch asked {
            case .folder(let kept): FolderSheet(model: model, kept: kept) { open.insert($0) }
            case .other(let kept):
                OtherSheet(model: model, kept: kept) { other in
                    dismiss()
                    Task { await model.compare(kept, with: other) }
                }
            case .link(let shared): LinkSheet(shared: shared)
            }
        }
        .fileImporter(isPresented: $picksFolder, allowedContentTypes: [.folder]) { found in
            guard case .success(let place) = found else { return }
            Task {
                let folder = await DriveModel.folder(at: place)
                if folder?.files.isEmpty == false { picked = folder } else { noFiles(folder) }
            }
        }
        .alert(
            renamesFolder ? L("folder_rename") : L("rename_route"), isPresented: .present($renaming),
            presenting: renaming
        ) { one in
            TextField(renamesFolder ? L("folder_rename") : L("rename_route"), text: $name)
            Button(L("save")) { rename(one, to: name) }
            Button(L("cancel"), role: .cancel) {}
        }
        .alert(L("delete_route"), isPresented: .present($deleting), presenting: deleting) { kept in
            Button(L("delete"), role: .destructive) { Task { await model.delete(kept) } }
            Button(L("cancel"), role: .cancel) {}
        } message: {
            Text(L("delete_route_body", $0.name))
        }
        .confirmationDialog(
            L("bring_folder"), isPresented: .present($picked), titleVisibility: .visible, presenting: picked
        ) { folder in
            Button(L("bring_into_folder", folder.name)) {
                open.insert(model.routes.folderNamed(folder.name) ?? folder.name)
                Task { await model.bring(folder, into: folder.name) }
            }
            Button(L("bring_into_list")) { Task { await model.bring(folder, into: nil) } }
            Button(L("cancel"), role: .cancel) {}
        }
        .problems(model, covered: asked != nil)
        .bringsIn(model, covered: asked != nil)
    }

    private var list: some View {
        List {
            ForEach(rows) { row in
                switch row {
                case .folder(let name, let routes, let isOpen):
                    FolderLine(model: model, name: name, routes: routes, open: isOpen) {
                        if isOpen { open.remove(name) } else { open.insert(name) }
                    } rename: {
                        self.name = name
                        renaming = .folder(name)
                    }
                case .route(let kept): line(kept)
                }
            }
            if search.isEmpty {
                Button(L("bring_folder"), systemImage: "folder.badge.plus") { picksFolder = true }
                    .disabled(model.busy)
            }
        }
    }

    private func line(_ kept: KeptRoute) -> some View {
        Button {
            dismiss()
            Task { await model.open(kept) }
        } label: {
            RouteLine(kept: kept, units: model.settings.units)
                .padding(.leading, kept.folder != nil && search.isEmpty ? 24 : 0)
        }
        .buttonStyle(.plain)
        .swipeActions {
            Button(L("delete"), role: .destructive) { deleting = kept }
            Button(L("rename")) { startRenaming(kept) }
        }
        .contextMenu { menu(kept) }
    }

    @ViewBuilder private func menu(_ kept: KeptRoute) -> some View {
        Button(L("rename"), systemImage: "pencil") { startRenaming(kept) }
        Button(L("plan_change"), systemImage: "scribble") {
            dismiss()
            Task { await model.change(kept) }
        }
        Button(L("folder_put"), systemImage: "folder") { asked = .folder(kept) }
        if kept.folder?.stage != nil {
            Button(L("stage_earlier"), systemImage: "arrow.up") { move(kept, by: -1) }
            Button(L("stage_later"), systemImage: "arrow.down") { move(kept, by: 1) }
        }
        if model.routes.count > 1 {
            Button(L("tool_compare"), systemImage: "arrow.triangle.branch") { asked = .other(kept) }
        }
        ShareLink(item: SharedRoute(model: model, kept: kept), preview: SharePreview(kept.name)) {
            Label(L("share_gpx"), systemImage: "square.and.arrow.up")
        }
        Button(L("share_link"), systemImage: "link") { share(kept, asCode: false) }
        Button(L("share_qr"), systemImage: "qrcode") { share(kept, asCode: true) }
        Button(L("delete"), systemImage: "trash", role: .destructive) { deleting = kept }
    }

    private func share(_ kept: KeptRoute, asCode: Bool) {
        Task { if let shared = await model.link(to: kept, asCode: asCode) { asked = .link(shared) } }
    }

    private func move(_ kept: KeptRoute, by places: Int) {
        Task { await model.arrange { $0.stageMoved(kept.id, by: places) } }
    }

    private func noFiles(_ folder: PickedFolder?) {
        model.problem = folder == nil ? L("bring_folder_unread") : L("bring_folder_empty")
    }

    private var renamesFolder: Bool { if case .folder = renaming { true } else { false } }

    private func startRenaming(_ kept: KeptRoute) {
        name = kept.name
        renaming = .route(kept)
    }

    private func rename(_ one: Renaming, to name: String) {
        Task {
            switch one {
            case .route(let kept): _ = await model.rename(kept, to: name)
            case .folder(let folder):
                await model.arrange { $0.renamed(folder, to: name) }
                // It stays as open as it was.
                if open.remove(folder) != nil, let now = model.routes.folderNamed(name) { open.insert(now) }
            }
        }
    }
}

/// A folder of the list. A tap shows or hides its routes.
private struct FolderLine: View {
    let model: DriveModel
    let name: String
    let routes: [KeptRoute]
    let open: Bool
    let toggle: () -> Void
    let rename: () -> Void

    private var inStages: Bool { routes.contains { $0.folder?.stage != nil } }

    var body: some View {
        HStack {
            Button(action: toggle) {
                HStack(spacing: 12) {
                    Image(systemName: open ? "folder" : "folder.fill").font(.title3).frame(width: 32)
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(name).font(.body.weight(.semibold)).lineLimit(2)
                        Text(inStages ? counted("folder_stages", routes.count) : counted("folder_routes", routes.count))
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                    Image(systemName: open ? "chevron.down" : "chevron.right").foregroundStyle(.secondary)
                        .accessibilityHidden(true)
                }
                .frame(minHeight: 48)
                .contentShape(.rect)
            }
            .accessibilityValue(open ? L("folder_open") : L("folder_closed"))
            Menu {
                if inStages {
                    Button(L("stages_off")) { change { $0.withoutStages(name) } }
                } else {
                    let ids = routes.map(\.id)
                    Button(L("stages_on")) { change { $0.inStages(name, ids) } }
                }
                Button(L("folder_rename"), action: rename)
                Button(L("folder_undo")) { change { $0.withoutFolder(name) } }
            } label: {
                Image(systemName: "ellipsis.circle").frame(width: 44, height: 44).contentShape(.rect)
            }
            .accessibilityLabel(L("folder_options", name))
        }
        .buttonStyle(.plain)
    }

    private func change(_ how: @escaping @Sendable ([KeptRoute]) -> [KeptRoute]) {
        Task { await model.arrange(how) }
    }
}

/// Where a route is kept: a folder there is, a new one, or none.
private struct FolderSheet: View {
    let model: DriveModel
    let kept: KeptRoute
    let put: (String) -> Void
    @State private var name = ""
    @Environment(\.dismiss) private var dismiss

    private var others: [String] { model.routes.folders.filter { $0 != kept.folder?.name } }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach(others, id: \.self) { folder in
                        Button(folder, systemImage: "folder") { choose(folder) }
                    }
                    if kept.folder != nil { Button(L("folder_out")) { choose(nil) } }
                }
                Section { TextField(L("folder_new"), text: $name).onSubmit(keep) }
            }
            .formStyle(.grouped)
            .navigationTitle(L("folder_put"))
            .toolbarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(L("save"), action: keep).disabled([KeptRoute].cleanName(name) == nil)
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func keep() { if let clean = [KeptRoute].cleanName(name) { choose(clean) } }

    private func choose(_ folder: String?) {
        let id = kept.id
        dismiss()
        Task {
            await model.arrange { $0.put(id, in: folder) }
            // Shown where it went, or it would seem to be gone.
            if let now = model.routes.first(where: { $0.id == id })?.folder?.name { put(now) }
        }
    }
}

/// The other route of a comparison.
private struct OtherSheet: View {
    let model: DriveModel
    let kept: KeptRoute
    let choose: (KeptRoute) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(model.routes.filter { $0.id != kept.id }) { other in
                Button {
                    dismiss()
                    choose(other)
                } label: {
                    RouteLine(kept: other, units: model.settings.units)
                }
                .buttonStyle(.plain)
            }
            .navigationTitle(L("tool_pick_other"))
            .toolbarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { dismiss() } } }
        }
    }
}

/// A route as a link or a code. It says what is in it before it is handed on.
struct LinkSheet: View {
    let shared: SharedLink
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    Text(shared.name).font(.title3.bold()).multilineTextAlignment(.center)
                    if let code = shared.code {
                        QrImage(code: code).accessibilityLabel(L("share_qr"))
                        Text(L("share_qr_help"))
                    } else {
                        Text(L("link_note"))
                        ShareLink(item: shared.link) {
                            Label(L("share_link"), systemImage: "square.and.arrow.up")
                        }
                        .buttonStyle(MainButton())
                    }
                }
                .frame(maxWidth: 420)
                .frame(maxWidth: .infinity)
                .padding(24)
            }
            .toolbar { Button(L("close")) { dismiss() } }
        }
    }
}

/// Dark on white in both themes, with a quiet edge: a camera needs them.
private struct QrImage: View {
    let code: QrSquares

    var body: some View {
        Canvas { context, size in
            let side = Int(code.side)
            let square = size.width / Double(side)
            var dark = Path()
            for (at, isDark) in code.dark.enumerated() where isDark {
                // A hair wider, or thin white lines show between the squares.
                dark.addRect(
                    CGRect(
                        x: Double(at % side) * square, y: Double(at / side) * square, width: square + 0.5,
                        height: square + 0.5))
            }
            context.fill(dark, with: .color(.black))
        }
        .aspectRatio(1, contentMode: .fit)
        .padding(20)
        .background(.white, in: .rect(cornerRadius: 12))
        .accessibilityElement()
        .accessibilityAddTraits(.isImage)
    }
}

/// Two routes side by side in numbers, under both on the map.
struct ComparePanel: View {
    let model: DriveModel
    let two: Comparison

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 8) {
                    legend(two.first.kept.name, isFirst: true)
                    legend(two.second.kept.name, isFirst: false)
                }
                Spacer(minLength: 8)
                RoundButton(text: L("close"), symbol: "xmark") { Task { await model.endComparing() } }
            }
            ForEach(two.rows, id: \.measure) { row in
                VStack(alignment: .leading, spacing: 2) {
                    Text(row.measure.text).font(.subheadline).foregroundStyle(.secondary)
                    HStack(alignment: .top) {
                        value(row.measure, row.first, of: two.first, isBetter: row.better == .first)
                        value(row.measure, row.second, of: two.second, isBetter: row.better == .second)
                    }
                }
                .accessibilityElement(children: .combine)
            }
            lookUp
            ForEach([two.first.kept, two.second.kept]) { kept in
                Button(L("compare_open", kept.name)) { Task { await model.endComparing(opening: kept) } }
                    .buttonStyle(SideButton())
            }
        }
    }

    @ViewBuilder private var lookUp: some View {
        if model.settings.lookups != true {
            Text(L("compare_offline")).font(.subheadline).foregroundStyle(.secondary)
        } else if two.isMissing(crossings: model.settings.unlitCounts) {
            if two.asked == .failed {
                Text(L("error_road_service")).font(.subheadline).foregroundStyle(.wrong)
            }
            Button(two.asked == .asking ? L("compare_looking") : L("compare_look_up")) {
                Task { await model.lookUpCompared() }
            }
            .buttonStyle(SideButton())
            .disabled(two.asked == .asking)
        }
    }

    /// Says which line on the map is which route, in the colors it has there.
    private func legend(_ name: String, isFirst: Bool) -> some View {
        HStack(spacing: 8) {
            LegendLine(isFirst: isFirst)
            Text(name).font(.headline).lineLimit(2)
        }
        .accessibilityElement(children: .combine)
    }

    private func value(
        _ measure: Measure, _ value: Double?, of side: Comparison.Side, isBetter: Bool
    ) -> some View {
        let text = value.map { shown(measure, $0, of: side) } ?? L("compare_unknown")
        return VStack(alignment: .leading, spacing: 0) {
            // The place on the screen says whose it is only to those who see it.
            Text(text).fontWeight(isBetter ? .bold : nil).accessibilityLabel("\(side.kept.name): \(text)")
            // Said in words too: weight alone is not seen by everyone.
            if isBetter { Text(L("compare_better")).font(.footnote).foregroundStyle(.tint) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func shown(_ measure: Measure, _ value: Double, of side: Comparison.Side) -> String {
        switch measure {
        case .time: Shown.duration(value)
        case .length: Shown.distance(value, model.settings.units)
        case .crossings: Int(value).formatted()
        case .tolls: tolls(Int(value), side.looked.tolls)
        case .climb: Shown.height(value, model.settings.units)
        }
    }
}

/// A sum of only some of the toll points would read as the whole price.
private func tolls(_ points: Int, _ tolls: Tolls?) -> String {
    let whole = tolls.flatMap { $0.priced == $0.points ? $0.sums : nil } ?? []
    return ([points.formatted()] + whole.map(Costs.written)).joined(separator: " · ")
}

private struct LegendLine: View {
    let isFirst: Bool
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        Capsule()
            .fill(isFirst ? Palette.route(night: scheme == .dark).line : Palette.driven)
            .frame(width: 36, height: isFirst ? 8 : 5)
    }
}

extension View {
    /// Several routes on their way in, how that ended, and which line of a file to follow.
    /// Not by a screen that is under another: it could not show it.
    func bringsIn(_ model: DriveModel, covered: Bool) -> some View {
        modifier(BringsIn(model: model, covered: covered))
    }
}

private struct BringsIn: ViewModifier {
    @Bindable var model: DriveModel
    let covered: Bool

    func body(content: Content) -> some View {
        content
            .overlay {
                if let progress = model.bringing, !covered {
                    ZStack {
                        Color.black.opacity(0.3).ignoresSafeArea()
                        BringingCard(progress: progress, stop: model.stopBringing)
                    }
                }
            }
            .alert(model.brought?.text ?? "", isPresented: shown($model.brought)) {
                Button(L("close"), role: .cancel) {}
            }
            .sheet(item: covered ? .constant(nil) : $model.tracks) { TracksSheet(model: model, question: $0) }
    }

    private func shown(_ brought: Binding<RoutesBrought?>) -> Binding<Bool> {
        Binding {
            brought.wrappedValue != nil && !covered
        } set: {
            if !$0, !covered { brought.wrappedValue = nil }
        }
    }
}

private struct BringingCard: View {
    let progress: BringProgress
    let stop: () -> Void

    var body: some View {
        VStack(spacing: 14) {
            Text(L("bringing_title")).font(.headline)
            ProgressView(value: Double(progress.done), total: Double(max(progress.total, 1)))
            Text(L("bringing_count", progress.done, progress.total)).monospacedDigit()
            Button(progress.stopping ? L("bringing_stopping") : L("bringing_stop"), action: stop)
                .buttonStyle(SideButton())
                .disabled(progress.stopping)
        }
        .padding(20)
        .frame(maxWidth: 320)
        .background(.background, in: .rect(cornerRadius: 20))
        .padding(24)
        .accessibilityAddTraits(.isModal)
    }
}

/// Which line of a file to follow. None is lost: all of them can be joined, or kept apart.
struct TracksSheet: View {
    let model: DriveModel
    let question: TrackQuestion
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section(L("tracks_title")) {
                    ForEach(question.tracks.indices, id: \.self) { index in
                        Button {
                            Task { await model.open(track: index, of: question) }
                        } label: {
                            LabeledContent(
                                question.name(of: index),
                                value: Shown.distance(question.tracks[index].lengthM, model.settings.units)
                            )
                            .contentShape(.rect)
                        }
                        .buttonStyle(.plain)
                    }
                }
                Section {
                    Button(L("tracks_each")) { Task { await model.openEach(of: question) } }
                    Button(L("tracks_join")) { Task { await model.open(track: nil, of: question) } }
                }
            }
            .navigationTitle(question.name)
            .toolbarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }
}

/// A route handed to another app, as the GPX every navigation app reads.
private struct SharedRoute: Transferable {
    let model: DriveModel
    let kept: KeptRoute

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: UTType(filenameExtension: "gpx") ?? .xml) {
            try await $0.model.gpx(of: $0.kept)
        }
        .suggestedFileName { "\($0.kept.name).gpx" }
    }
}
