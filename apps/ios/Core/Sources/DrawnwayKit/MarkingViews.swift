import DrawnwayCore
import SwiftUI

/// Marks a stretch or an area to avoid, with a finger on the map above.
struct MarkingPanel: View {
    let model: DriveModel
    let marker: Marker

    private var isStretch: Bool { marker.marking.kind == .stretch }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top) {
                Text(L(isStretch ? "refused_list_add_stretch" : "refused_list_add_area")).font(.title3.bold())
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 8)
                RoundButton(text: L("close"), symbol: "xmark") { model.stopMarking() }
            }
            HStack(spacing: 8) {
                if marker.busy {
                    ProgressView().accessibilityHidden(true)
                } else if marker.trouble != nil {
                    Image(systemName: "exclamationmark.triangle.fill").accessibilityHidden(true)
                }
                Text(marker.news).frame(maxWidth: .infinity, alignment: .leading)
            }
            .font(.subheadline)
            .onChange(of: marker.marking) { tell() }
            .onChange(of: marker.news) { tell() }
            if isStretch { directions } else { shapes }
            buttons
        }
    }

    /// Nobody who cannot see the map knows otherwise that a touch did something.
    private func tell() {
        let marked: String? =
            switch marker.marking.kind {
            case .stretch: nil
            case .corners: "\(L("refused_list_corners")): \(marker.marking.points.count)"
            case .circle: marker.marking.center == nil ? nil : radius(marker.marking.radiusM)
            }
        let text = [marked, marker.news].compactMap(\.self).joined(separator: ". ")
        AccessibilityNotification.Announcement(text).post()
    }

    private var directions: some View {
        Toggle(
            L("refused_list_one_way"),
            isOn: Binding {
                marker.marking.oneWay
            } set: { on in
                marker.change { $0.oneWay = on }
            })
    }

    @ViewBuilder private var shapes: some View {
        Picker(
            L("refused_list_add_area"),
            selection: Binding {
                marker.marking.kind
            } set: { kind in
                marker.change { $0.kind = kind }
            }
        ) {
            Text(L("refused_list_circle")).tag(Marking.Kind.circle)
            Text(L("refused_list_corners")).tag(Marking.Kind.corners)
        }
        .pickerStyle(.segmented)
        if marker.marking.kind == .circle {
            HStack {
                Text(radius(marker.marking.radiusM))
                Spacer()
                Picker(
                    radius(marker.marking.radiusM),
                    selection: Binding {
                        marker.marking.radiusM
                    } set: { radius in
                        marker.change { $0.radiusM = radius }
                    }
                ) {
                    ForEach(Marking.radii, id: \.self) {
                        Text(Shown.distance(Double($0), model.settings.units)).tag($0)
                    }
                }
                .labelsHidden()
            }
            .frame(minHeight: 44)
        }
    }

    private func radius(_ meters: Int) -> String {
        L("refused_list_radius", Shown.distance(Double(meters), model.settings.units))
    }

    private var buttons: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 10) { actions }
            VStack(spacing: 10) { actions }
        }
        .controlSize(.large)
    }

    @ViewBuilder private var actions: some View {
        Button(L("refused_list_add_middle")) { model.touchMiddle() }
            .buttonStyle(.bordered)
            .disabled(marker.marking.full)
        if marker.marking.kind == .corners {
            Button(L("draw_undo")) { marker.change { $0.undo() } }
                .buttonStyle(.bordered)
                .disabled(marker.marking.points.isEmpty)
        }
        if marker.trouble == .unreachable {
            Button(L("refused_list_try_again")) { marker.look() }.buttonStyle(.bordered)
        }
        Button(L("save")) { Task { await model.keepMarked() } }
            .buttonStyle(.borderedProminent)
            .disabled(marker.marked == nil || model.busy)
    }
}
