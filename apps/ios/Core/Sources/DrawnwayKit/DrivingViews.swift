import DrawnwayCore
import SwiftUI

/// The next turn, read in one glance. A touch says it again.
struct TurnCard: View {
    let drive: DriveState?
    let signalLost: Bool
    let freely: Freely
    let units: Units
    let sayAgain: () -> Void
    let sayWhatFollows: () -> Void

    /// Off the route with nothing to follow back to it: the route is pointed at.
    private var off: Bool { drive.map { $0.offRoute && !$0.wayBack } == true && !signalLost }

    var body: some View {
        content
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 18)
            .padding(.vertical, 14)
            .foregroundStyle(off ? Palette.navy : .white)
            .background(off ? Palette.amber : Palette.navy, in: .rect(cornerRadius: 22))
            .shadow(color: .black.opacity(0.25), radius: 8, y: 3)
            .contentShape(.rect)
            .accessibilityElement(children: .combine)
            .modifier(Said(on: !freely.on, again: sayAgain, whatFollows: sayWhatFollows))
    }

    /// The card says its instruction again. With no route there is none.
    private struct Said: ViewModifier {
        let on: Bool
        let again: () -> Void
        let whatFollows: () -> Void

        func body(content: Content) -> some View {
            if on {
                content
                    .onTapGesture(perform: again)
                    .onLongPressGesture(perform: whatFollows)
                    .accessibilityAddTraits(.isButton)
                    .accessibilityHint(L("repeat_instruction"))
                    .accessibilityAction(.default, again)
                    .accessibilityAction(named: L("what_follows"), whatFollows)
            } else {
                content
            }
        }
    }

    @ViewBuilder private var content: some View {
        if signalLost {
            notice("location.slash", L("signal_lost_title"))
        } else if let drive, off {
            backToRoute(drive)
        } else if let next = drive?.next {
            turn(next)
        } else if freely.on, drive != nil {
            notice(freely.symbol, freely.text)
        } else {
            notice("location", L("waiting_for_gps"))
        }
    }

    private func notice(_ symbol: String, _ text: String) -> some View {
        HStack(spacing: 14) {
            Image(systemName: symbol).font(.title)
            Text(text).font(.title3.bold())
        }
        .frame(minHeight: 52)
    }

    private func backToRoute(_ drive: DriveState) -> some View {
        HStack(spacing: 16) {
            Image(systemName: "location.north.fill")
                .font(.system(size: 38, weight: .bold))
                .rotationEffect(.degrees(drive.turnTowardDeg ?? 0))
                .accessibilityHidden(true)
            Text(drive.offRouteByM.map { L("off_route_by", Shown.distance($0, units)) } ?? L("off_route"))
                .font(.title3.bold())
        }
        .frame(minHeight: 52)
    }

    private func turn(_ next: NextTurn) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 16) {
                Image(systemName: next.sign.symbol)
                    .font(.system(size: 42, weight: .heavy))
                    .frame(width: 56)
                    .accessibilityLabel(next.sign.text)
                VStack(alignment: .leading, spacing: 2) {
                    Text(Shown.distance(next.distanceM, units))
                        .font(.system(.largeTitle, design: .rounded, weight: .bold))
                        .monospacedDigit()
                    if let destination = next.leadsTo(wayBack: drive?.wayBack == true) {
                        Text(destination).font(.title3.weight(.semibold)).lineLimit(2)
                    }
                }
            }
            if let then = next.then {
                Label("\(L("then_label")) \(then.text)", systemImage: then.symbol)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Palette.quiet)
            }
        }
    }
}

/// What the driver is warned of now: one thing, the nearest, as the core orders them.
struct WarningPill: View {
    let drive: DriveState
    let units: Units

    var body: some View {
        if let (symbol, text) = shown {
            Label(text, systemImage: symbol)
                .font(.headline)
                .padding(.horizontal, 16)
                .frame(minHeight: 44)
                .foregroundStyle(Palette.navy)
                .background(Palette.amber, in: .capsule)
                .shadow(color: .black.opacity(0.2), radius: 5, y: 2)
        }
    }

    private var shown: (String, String)? {
        switch firstAhead(camera: drive.camera, hazard: drive.hazard, own: drive.own) {
        case .camera: camera
        case .hazard: hazard
        case .own: own
        case nil: toll ?? zone ?? school ?? emission
        }
    }

    private var camera: (String, String)? {
        drive.camera.map { camera in
            let name =
                if camera.near { L("camera_near") } else if camera.kind == .redLight {
                    L("red_light_ahead")
                } else { L("camera_ahead") }
            let limit = camera.limitKph.map { "\(Shown.speed(Double($0), units)) \(Shown.speedUnit(units))" }
            let away = camera.distanceM.map { Shown.distance($0, units) }
            return ("camera.fill", [name, limit, away].compactMap { $0 }.joined(separator: " · "))
        }
    }

    private var hazard: (String, String)? {
        drive.hazard.map { hazard in
            let name =
                switch hazard.kind {
                case .speedBump: L("bump_ahead")
                case .levelCrossing: L("crossing_ahead")
                case .unpaved: L("unpaved_ahead")
                case .roughPaving: L("rough_paving_ahead")
                case .closedRoad: L("closed_ahead")
                case .flood: L("flood_ahead")
                }
            return ("exclamationmark.triangle.fill", "\(name) · \(Shown.distance(hazard.distanceM, units))")
        }
    }

    private var zone: (String, String)? {
        drive.zone.map { zone in
            let average = zone.averageKph.map {
                L("zone_average", "\(Shown.speed($0, units)) \(Shown.speedUnit(units))")
            }
            return ("gauge.with.needle", average ?? L("zone_title"))
        }
    }

    private var toll: (String, String)? {
        drive.toll.map { toll in
            let words = TollWords(price: toll.price, asOf: toll.asOf, own: toll.own)
            let parts = [L("toll_ahead"), toll.price.map(Costs.written), Shown.distance(toll.distanceM, units)]
            return (
                "road.lanes",
                parts.compactMap(\.self).joined(separator: " · ") + "\n" + words.source
            )
        }
    }

    private var own: (String, String)? {
        drive.own.map { ($0.kind.symbol, "\($0.kind.ahead) · \(Shown.distance($0.distanceM, units))") }
    }

    private var emission: (String, String)? {
        drive.lowEmission.map { zone in
            let inside = zone.distanceM <= 0
            let parts = [
                inside ? L("low_emission_inside") : L("low_emission_ahead"), zone.name,
                inside ? nil : Shown.distance(zone.distanceM, units),
            ]
            return ("leaf.fill", parts.compactMap(\.self).joined(separator: " · "))
        }
    }

    private var school: (String, String)? {
        drive.schoolM.map { _ in ("figure.and.child.holdinghands", L("school_zone")) }
    }
}

/// When the driver arrives, how fast they go, and what they can do. Nothing else.
struct DrivePanel: View {
    let model: DriveModel
    let showSettings: () -> Void
    @State private var ending = false

    var body: some View {
        VStack(spacing: 14) {
            if model.simulated || model.paused {
                Text(model.paused ? L("paused") : L("demo_drive"))
                    .font(.subheadline.bold())
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            // On a route the warning over the map tells where. Around a drive with none, only this does.
            if let floods = model.weatherWatch.shown, floods.around {
                FloodRow(shown: floods).frame(maxWidth: .infinity, alignment: .leading)
            }
            ChargeDriving(
                electric: model.electric, offRoute: model.drive?.offRoute == true, units: model.settings.units)
            HStack(spacing: 16) {
                if model.settings.speedometer { SpeedCircle(drive: model.drive, units: model.settings.units) }
                if let limit = model.drive?.roadLimit {
                    LimitSign(limit: limit, american: model.drive?.signStyle == .mutcd, units: model.settings.units)
                }
                progress
                Spacer(minLength: 0)
            }
            HStack(spacing: 12) {
                RoundButton(
                    text: model.settings.muted ? L("unmute") : L("mute"),
                    symbol: model.settings.muted ? "speaker.slash.fill" : "speaker.wave.2.fill"
                ) { model.settings.muted.toggle() }
                RoundButton(
                    text: model.paused ? L("resume_continue") : L("pause"),
                    symbol: model.paused ? "play.fill" : "pause.fill"
                ) { model.paused ? model.resume() : model.pause() }
                RoundButton(text: L("settings_more"), symbol: "gearshape.fill", action: showSettings)
                Button(L("stop")) { if model.simulated { model.stop() } else { ending = true } }
                    .buttonStyle(SideButton())
            }
        }
        .confirmationDialog(L("end_trip_title"), isPresented: $ending, titleVisibility: .visible) {
            Button(L("stop"), role: .destructive) { model.stop() }
            Button(L("keep_driving"), role: .cancel) {}
        }
    }

    @ViewBuilder private var progress: some View {
        if let drive = model.drive, !model.freely.on {
            let left = Shown.distance(drive.remainingM, model.settings.units)
            VStack(alignment: .leading, spacing: 2) {
                if let seconds = drive.timeLeftS {
                    Text(Shown.clock(Date(timeIntervalSinceNow: seconds)))
                        .font(.title.bold())
                        .monospacedDigit()
                        .accessibilityLabel(L("arrival_at", Shown.clock(Date(timeIntervalSinceNow: seconds))))
                    Text("\(Shown.duration(seconds)) · \(left)").foregroundStyle(.secondary)
                } else {
                    Text(L("remaining", left)).font(.title2.bold())
                }
            }
            .lineLimit(2)
        }
    }
}

private struct SpeedCircle: View {
    let drive: DriveState?
    let units: Units

    var body: some View {
        let over = drive?.speeding == true
        let speed = drive.map { String(Shown.speed($0.speedKph, units)) }
        VStack(spacing: -2) {
            Text(speed ?? "\u{2013}").font(.system(size: 26, weight: .bold, design: .rounded)).monospacedDigit()
            Text(Shown.speedUnit(units)).font(.system(size: 11, weight: .medium))
        }
        .frame(width: 66, height: 66)
        .foregroundStyle(over ? AnyShapeStyle(.white) : AnyShapeStyle(.primary))
        .background(over ? AnyShapeStyle(Palette.red) : AnyShapeStyle(.primary.opacity(0.08)), in: .circle)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(speed.map { "\($0) \(Shown.speedUnit(units))" } ?? L("speed_unknown"))
    }
}

struct ArrivalPanel: View {
    let electric: ElectricDrive
    let totals: TripTotals
    let units: Units
    /// The next stage of the journey, where there is one.
    let next: KeptRoute?
    let open: (KeptRoute) -> Void
    let close: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Label(L("arrived"), systemImage: "flag.checkered").font(.title2.bold())
            VStack(alignment: .leading, spacing: 4) {
                Text("\(Shown.distance(totals.distanceM, units)) · \(Shown.duration(totals.durationS))")
                Text(L("trip_speeds", speed(totals.averageKph), speed(totals.topKph)))
            }
            .foregroundStyle(.secondary)
            if let left = electric.arrivedPercent { ChargeArrived(electric: electric, estimate: left) }
            if let next {
                Button(L("stage_next", next.name)) { open(next) }.buttonStyle(MainButton())
                Button(L("close"), action: close).buttonStyle(SideButton())
            } else {
                Button(L("close"), action: close).buttonStyle(MainButton())
            }
        }
    }

    private func speed(_ kph: Double) -> String { "\(Shown.speed(kph, units)) \(Shown.speedUnit(units))" }
}
