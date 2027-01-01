import DrawnwayCore
import SwiftUI

/// The planned drives, and the way to plan one.
struct PlannedPage: View {
    let model: DriveModel
    let open: (PlannedDrive) -> Void
    @State private var planning = false
    @State private var event: CalendarEvent?

    var body: some View {
        List {
            if model.planned.all.isEmpty { Text(L("planned_none")).foregroundStyle(.secondary) }
            ForEach(model.planned.all) { plan in
                Button {
                    open(plan)
                } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(plan.title).font(.body.weight(.semibold))
                        Text(L("planned_leave_at", plan.leaveAt.formatted(date: .abbreviated, time: .shortened)))
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                    .contentShape(.rect)
                }
                .buttonStyle(.plain)
                .accessibilityHint(L("planned_open"))
                .swipeActions {
                    Button(L("planned_delete"), role: .destructive) { model.deletePlan(plan.id) }
                }
                .contextMenu {
                    Button(L("planned_delete"), systemImage: "trash", role: .destructive) { model.deletePlan(plan.id) }
                }
            }
            Button(L("planned_new"), systemImage: "calendar.badge.plus") { planning = true }
            CalendarRows(model: model, settings: model.settings) { event = $0 }
        }
        .navigationTitle(L("planned_drives"))
        .sheet(isPresented: $planning) { PlanSheet(model: model) }
        .sheet(item: $event) { EventSheet(model: model, event: $0) }
    }
}

/// Where to, and then when.
private struct PlanSheet: View {
    let model: DriveModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                if model.planTargets.isEmpty { Text(L("planned_no_targets")).foregroundStyle(.secondary) }
                ForEach(model.planTargets) { target in
                    NavigationLink(target.title) { PlanForm(model: model, target: target) { dismiss() } }
                }
            }
            .navigationTitle(L("planned_new"))
            .toolbarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { dismiss() } } }
        }
    }
}

struct PlanForm: View {
    let model: DriveModel
    let target: PlanTarget
    let done: () -> Void
    @State private var arrives = true
    @State private var time: Date
    @State private var minutes: Int?
    @State private var trouble: PlanTrouble?
    /// It is kept, and the phone will not tell of it: notices are off.
    @State private var silent = false
    @State private var saving = false
    @Environment(\.openURL) private var openURL

    /// `at` is when to be there, where that is known.
    init(model: DriveModel, target: PlanTarget, at: Date? = nil, done: @escaping () -> Void) {
        (self.model, self.target, self.done) = (model, target, done)
        _time = State(initialValue: at ?? Date(timeIntervalSinceNow: 3600))
    }

    /// Nothing when it is still to be typed. Only a time to arrive needs it.
    private var driveS: TimeInterval? {
        guard arrives else { return 0 }
        return minutes.map { TimeInterval($0) * 60 }.flatMap { (1...PlannedDrive.longestDrive).contains($0) ? $0 : nil }
    }

    var body: some View {
        Form {
            Section {
                Picker(L("planned_arrive"), selection: $arrives) {
                    Text(L("planned_arrive")).tag(true)
                    Text(L("planned_leave")).tag(false)
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                DatePicker(
                    arrives ? L("planned_arrive") : L("planned_leave"), selection: $time, in: Date()...,
                    displayedComponents: [.date, .hourAndMinute])
                if arrives {
                    LabeledContent(L("planned_minutes")) {
                        TextField(L("planned_minutes"), value: $minutes, format: .number)
                            .labelsHidden()
                            .multilineTextAlignment(.trailing)
                            #if os(iOS)
                                .keyboardType(.numberPad)
                            #endif
                    }
                }
            } footer: {
                switch trouble {
                case .passed: Text(L("planned_passed")).foregroundStyle(.primary)
                case .notKept: Text(L("planned_not_kept", PlannedDrives.most)).foregroundStyle(.primary)
                case nil: EmptyView()
                }
            }
        }
        .formStyle(.grouped)
        .navigationTitle(target.title)
        .toolbarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button(L("planned_save"), action: save).disabled(driveS == nil || saving)
            }
        }
        .onChange(of: time) { trouble = nil }
        .onChange(of: arrives) { trouble = nil }
        .task {
            let found = await model.driveTime(to: target)
            // What was typed meanwhile stays.
            if let found, minutes == nil { minutes = max(Int(found / 60), 1) }
        }
        .alert(L("planned_no_notice"), isPresented: $silent) {
            #if os(iOS)
                Button(L("open_app_settings")) {
                    if let settings = URL(string: UIApplication.openSettingsURLString) { openURL(settings) }
                    done()
                }
            #endif
            Button(L("close"), role: .cancel, action: done)
        }
    }

    private func save() {
        guard let driveS, !saving else { return }
        saving = true
        Task {
            defer { saving = false }
            // First: a notice set before the yes is dropped.
            let allowed = await model.planned.reminders.ask()
            do throws(PlanTrouble) {
                try model.planned.add(
                    PlannedDrive(
                        id: UUID(), title: target.title, goal: target.goal, time: time, arrives: arrives,
                        driveS: driveS), told: allowed)
            } catch {
                trouble = error
                return
            }
            if allowed { done() } else { silent = true }
        }
    }
}
