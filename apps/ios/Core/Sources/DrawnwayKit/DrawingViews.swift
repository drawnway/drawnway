import SwiftUI

/// What can be done with the line being drawn. All of it also without pointing at the map.
struct DrawPanel: View {
    let model: DriveModel
    @Bindable var drawer: Drawer

    private var drawing: Drawing { drawer.drawing }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(drawer.name.isEmpty ? L("draw_route") : drawer.name).font(.title3.bold()).lineLimit(2)
                        .accessibilityAddTraits(.isHeader)
                    if !drawing.trace.spots.isEmpty { Text(soFar).foregroundStyle(.secondary) }
                }
                Spacer(minLength: 8)
                RoundButton(text: L("close"), symbol: "xmark") {
                    if drawer.losesWork { drawer.question = .discard } else { Task { await model.closeDrawing() } }
                }
            }
            if let news { tellNews(news) }
            Toggle(L("draw_by_hand"), isOn: $drawer.byHand)
            // A line drawn by hand is kept as it is drawn, roads or not.
            if !drawer.byHand {
                Toggle(
                    L("draw_follow"),
                    isOn: Binding {
                        drawing.followRoads
                    } set: { on in
                        drawer.edit { $0.followRoads = on }
                    })
            }
            if !drawing.trace.spots.isEmpty { points }
            buttons
        }
        .disabled(drawer.saving)
        // Together: of two said at once only the last is heard.
        .onChange(of: "\(soFar). \(picked)") { _, now in AccessibilityNotification.Announcement(now).post() }
    }

    private var soFar: String {
        let count = drawing.trace.spots.count
        let points = counted("draw_points", count)
        // The shortest distance written is ten meters, which a single point is not.
        return count > 1 ? "\(points) · \(Shown.distance(drawer.lengthM, model.settings.units))" : points
    }

    private var news: String? {
        if drawer.saveFailed { return L("plan_not_saved") }
        if drawing.waiting { return L("draw_finding") }
        if drawing.unanswered { return L("draw_unanswered") }
        if drawing.roadMissed { return L("draw_no_road") }
        return drawer.incomplete ? L("record_incomplete") : nil
    }

    private func tellNews(_ news: String) -> some View {
        HStack(spacing: 8) {
            if drawing.waiting { ProgressView().accessibilityHidden(true) }
            Text(news).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
            if drawing.unanswered, !drawing.waiting {
                Button(L("nearby_retry")) { drawer.edit { $0.askAgain() } }.frame(minHeight: 44)
            }
        }
        .onChange(of: news, initial: true) { AccessibilityNotification.Announcement(news).post() }
    }

    /// Picking a point without touching it on the map, and what can be done with the one picked.
    @ViewBuilder private var points: some View {
        HStack {
            RoundButton(text: L("draw_previous"), symbol: "chevron.left") { drawer.edit { $0.selectNext(by: -1) } }
            Text(picked).frame(maxWidth: .infinity)
            RoundButton(text: L("draw_next"), symbol: "chevron.right") { drawer.edit { $0.selectNext(by: 1) } }
        }
        if let index = drawing.selected {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 140), alignment: .leading)], alignment: .leading) {
                choice(L("draw_move"), "scope", drawing.isFree(index)) {
                    if let middle = model.middle { $0.move(index, to: middle) }
                }
                choice(L("draw_remove"), "trash", drawing.isFree(index)) { $0.remove(index) }
                // The two ends are stops whatever they are called.
                if index > 0, index < drawing.trace.spots.count - 1 {
                    let stops = drawing.trace.spots[index].stop
                    choice(
                        L(stops ? "plan_pass_only" : "plan_stop_here"), "mappin.and.ellipse",
                        stops || drawing.trace.takesStops
                    ) { $0.toggleStop(index) }
                }
                if index < drawing.trace.legs.count {
                    let leg = drawing.trace.legs[index]
                    choice(
                        L(leg.locked ? "plan_unlock" : "plan_lock"), leg.locked ? "lock.open" : "lock", !leg.isWaiting
                    ) { $0.toggleLock(index) }
                    if drawing.hasRoad(at: index), drawing.ways(at: index) == nil {
                        Button {
                            drawer.compareWays(at: index)
                        } label: {
                            Label(L("draw_ways"), systemImage: "arrow.triangle.branch").font(.subheadline)
                                .frame(minHeight: 44)
                        }
                    }
                }
            }
            if let ways = drawing.ways(at: index) {
                LegWayRows(offered: ways, units: model.settings.units) {
                    drawer.compareWays(at: index)
                } pick: { choice in
                    drawer.edit { $0.takeWay(choice, at: index) }
                }
            }
        }
    }

    private var picked: String {
        guard let index = drawing.selected else { return "" }
        let place = L("draw_point", index + 1, drawing.trace.spots.count)
        return [place, drawing.trace.spots[index].name].compactMap(\.self).joined(separator: " · ")
    }

    private func choice(
        _ text: String, _ symbol: String, _ enabled: Bool, _ change: @escaping (inout Drawing) -> Void
    ) -> some View {
        Button {
            drawer.edit(change)
        } label: {
            Label(text, systemImage: symbol).font(.subheadline).frame(minHeight: 44)
        }
        .disabled(!enabled)
    }

    @ViewBuilder private var buttons: some View {
        HStack(spacing: 10) {
            Button(L("draw_add")) { if let middle = model.middle { drawer.edit { $0.add(middle) } } }
                .buttonStyle(SideButton()).disabled(!drawing.canAdd)
            RoundButton(text: L("draw_undo"), symbol: "arrow.uturn.backward") { drawer.edit { $0.undo() } }
                .disabled(!drawing.canUndo).opacity(drawing.canUndo ? 1 : 0.4)
            RoundButton(text: L("plan_redo"), symbol: "arrow.uturn.forward") { drawer.edit { $0.redo() } }
                .disabled(!drawing.canRedo).opacity(drawing.canRedo ? 1 : 0.4)
        }
        if drawing.trace.spots.count > 1, !drawing.trace.closed, drawing.canAdd {
            Button {
                drawer.edit { $0.goBack() }
            } label: {
                Label(L("plan_return"), systemImage: "arrow.triangle.2.circlepath").frame(minHeight: 44)
            }
        }
        Button(L("save")) {
            drawer.typed = drawer.name
            drawer.question = .name
        }
        .buttonStyle(MainButton()).disabled(!drawing.whole)
    }
}

/// What is asked about the drawing. Apart from the panel, which is made anew when the keyboard takes its room.
struct DrawQuestions: ViewModifier {
    let model: DriveModel

    func body(content: Content) -> some View {
        content
            .alert(L("draw_name"), isPresented: asks(.name)) {
                TextField(
                    L("draw_unnamed"),
                    text: Binding {
                        model.drawer?.typed ?? ""
                    } set: {
                        model.drawer?.typed = $0
                    })
                Button(L("save")) { Task { await model.saveDrawing(as: model.drawer?.typed ?? "") } }
                Button(L("cancel"), role: .cancel) {}
            }
            .alert(L("draw_discard"), isPresented: asks(.discard)) {
                Button(L("draw_discard_confirm"), role: .destructive) { Task { await model.closeDrawing() } }
                Button(L("cancel"), role: .cancel) {}
            }
    }

    private func asks(_ question: Drawer.Question) -> Binding<Bool> {
        Binding {
            model.drawer?.question == question
        } set: { shown in
            if !shown, model.drawer?.question == question { model.drawer?.question = nil }
        }
    }
}
