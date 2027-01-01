import DrawnwayCore
import SwiftUI

/// What is wrong on the route, and the way around it. Nothing when there is nothing to tell.
struct CheckCard: View {
    let model: DriveModel
    /// What the driver wants gone around, by its key. Nothing is chosen for them.
    @State private var chosen: Set<String> = []

    private var question: [RouteProblem] { model.question }
    private var picked: [RouteProblem] { question.filter { model.mustGoAround($0) || chosen.contains($0.key) } }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            if model.fixed != nil || model.route?.corrected == true { versions }
            if !model.goneAround.isEmpty { goneAround }
            if let text = model.forbidden.text { warning(text) }
            switch model.correction {
            case .asking: ProgressView(L("route_fixing"))
            case .noneFound:
                if model.forbidden == .none { warning(L("error_no_road_around")) }
                known
            case .failed(let why):
                warning(why)
                Button(L("refused_list_try_again")) { model.askAgain() }.frame(minHeight: 44)
            case .none:
                if question.isEmpty { known } else { ask }
            }
        }
        .onChange(of: model.route?.info.load) { chosen = [] }
    }

    private var versions: some View {
        Picker(
            L("route_version_corrected"),
            selection: Binding {
                model.route?.corrected == true
            } set: { corrected in
                Task { await model.show(corrected: corrected) }
            }
        ) {
            Text(L("route_version_drawn")).tag(false)
            Text(L("route_version_corrected")).tag(true)
        }
        .pickerStyle(.segmented)
    }

    private var goneAround: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(L("route_version_avoids")).font(.subheadline.weight(.semibold))
            ForEach(model.goneAround.prefix(Self.most), id: \.key) { problem in
                Label(problem.text, systemImage: "checkmark.circle.fill").font(.subheadline)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    /// What the driver drives anyway stays in sight.
    @ViewBuilder private var known: some View {
        ForEach(model.problems.prefix(Self.most), id: \.key) { line($0) }
        if let found = model.checked?.found, !found.roadsChecked {
            Text(L("route_check_no_roads")).font(.footnote).foregroundStyle(.secondary)
        }
    }

    private static let most = 3

    private var ask: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach(question, id: \.key) { problem in
                if model.mustGoAround(problem) {
                    line(problem)
                } else {
                    Toggle(
                        isOn: Binding {
                            chosen.contains(problem.key)
                        } set: { on in
                            if on { chosen.insert(problem.key) } else { chosen.remove(problem.key) }
                        }
                    ) {
                        line(problem)
                    }
                    .accessibilityHint(L("recalculate_part"))
                }
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) { answers }
                VStack(spacing: 8) { answers }
            }
        }
    }

    @ViewBuilder private var answers: some View {
        let around = picked
        Button(around.count < question.count ? L("recalculate_chosen") : L("recalculate")) {
            Task { await model.goAround(around) }
        }
        .buttonStyle(SideButton())
        .disabled(around.isEmpty)
        if !question.contains(where: model.mustGoAround) {
            Button(L("keep_my_route")) { Task { await model.keepAsDrawn() } }.buttonStyle(SideButton())
        }
    }

    private func line(_ problem: RouteProblem) -> some View {
        Label(problem.text, systemImage: "exclamationmark.triangle.fill").font(.subheadline)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func warning(_ text: String) -> some View {
        Text(text).font(.subheadline.weight(.semibold)).fixedSize(horizontal: false, vertical: true)
    }
}
