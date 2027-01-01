import DrawnwayCore
import SwiftUI

/// The rest of what is known of the open route, a tap away so that the start is seen with no scroll.
struct RouteDetails: View {
    let model: DriveModel
    /// The toll whose price is being set right.
    @State private var correcting: Toll?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                if let route = model.route {
                    Section {
                        ForEach(model.costLines, id: \.self) { Text($0) }
                        KilometerCost(settings: model.settings)
                        if let whole = model.wholeCost { SplitCostRow(whole: whole, route: route.name) }
                    }
                    TollSection(model: model, correcting: $correcting)
                    if model.settings.electricCar.on { ChargeSection(model: model, electric: model.electric) }
                }
            }
            .navigationTitle(L("route_details"))
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button(L("close")) { dismiss() } }
            }
            // On the page and not on a section, which would hang it on every row of its own.
            .sheet(item: $correcting) { toll in
                TollPrice(toll: toll, currency: toll.price?.currency ?? Costs.currency ?? "") {
                    model.paid($0, at: toll.at)
                }
            }
        }
    }
}

/// What the open route costs and whether the battery lasts, where that is known.
struct RouteSums: View {
    let model: DriveModel

    var body: some View {
        let lines = model.costLines + model.electric.lines(model.settings.units)
        if !lines.isEmpty {
            VStack(alignment: .leading, spacing: 4) { ForEach(lines, id: \.self) { Text($0) } }
                .font(.subheadline)
        }
    }
}

/// The toll points of the open route, with what is known of their prices.
private struct TollSection: View {
    let model: DriveModel
    @Binding var correcting: Toll?

    private var units: Units { model.settings.units }

    var body: some View {
        Section {
            if let tolls = model.tolls { summary(tolls) }
            switch model.rules.asked {
            case .asking: ProgressView(L("tolls_asking"))
            case .failed: Text(L("nearby_failed"))
            case .no: EmptyView()
            }
            if model.rules.asked != .asking, !model.rules.knowsPasses(of: model.route?.info.load) {
                Button(model.tolls == nil ? L("tolls_ask") : L("tolls_ask_passes")) { model.askTolls() }
            }
            ForEach(model.tolls?.plazas ?? [], id: \.alongM) { toll in row(toll) }
        } footer: {
            if model.tolls != nil { Text(L("tolls_source")) }
        }
    }

    @ViewBuilder private func summary(_ tolls: Tolls) -> some View {
        let (points, priced) = (Int(tolls.points), Int(tolls.priced))
        VStack(alignment: .leading, spacing: 4) {
            Text(points == 0 ? L("tolls_none") : counted("tolls_points", points))
            if priced > 0 {
                Text(L("tolls_sum", tolls.sums.map(Costs.written).joined(separator: " + "))).font(.headline)
                if let month = Costs.month(tolls.asOf) { Text(L("tolls_as_of", month)).font(.footnote) }
            }
            if priced < points { Text(counted("tolls_unpriced", points - priced)) }
            if !tolls.passes.isEmpty {
                Text(
                    L(
                        "tolls_passes",
                        tolls.passes.map { Locale.current.localizedString(forRegionCode: $0) ?? $0 }
                            .joined(separator: ", ")))
            }
        }
    }

    private func row(_ toll: Toll) -> some View {
        let words = TollWords(price: toll.price, asOf: toll.asOf, own: toll.own)
        return VStack(alignment: .leading, spacing: 4) {
            Text(
                [Shown.distance(toll.alongM, units), toll.price.map(Costs.written)].compactMap(\.self)
                    .joined(separator: " · ")
            )
            .font(.subheadline.weight(.semibold))
            Text(words.source).font(.footnote).foregroundStyle(.secondary)
            if toll.price != nil || Costs.currency != nil {
                Button(L("toll_correct")) { correcting = toll }.buttonStyle(.borderless).frame(minHeight: 44)
            }
        }
    }
}

extension Toll: Identifiable {
    public var id: Double { alongM }
}

/// A sheet of one short form, with a way out and one to keep what was typed.
struct ShortForm<Fields: View>: View {
    let title: String
    let canSave: Bool
    let save: () -> Void
    @ViewBuilder let fields: Fields
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form { fields }
                .navigationTitle(title)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button(L("planned_save")) {
                            save()
                            dismiss()
                        }
                        .disabled(!canSave)
                    }
                }
        }
        .presentationDetents([.medium, .large])
    }
}

/// A field for a number, with its name beside what is typed.
struct NumberRow: View {
    let text: String
    @Binding var typed: String

    var body: some View {
        FieldRow(text: text) {
            // The row says its name already: an empty field would say it again.
            TextField(text, text: $typed, prompt: Text(verbatim: "")).decimalKeys()
        }
    }
}

/// The whole name beside a short field. A touch anywhere on the row types in it.
struct FieldRow<Field: View>: View {
    let text: String
    @ViewBuilder let field: Field
    @FocusState private var typing: Bool

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Text(text).fixedSize(horizontal: false, vertical: true).accessibilityHidden(true)
            Spacer(minLength: 0)
            field
                .labelsHidden()
                // Hidden, the name of the field is not said either.
                .accessibilityLabel(text)
                .multilineTextAlignment(.trailing)
                .focused($typing)
                .padding(.vertical, 6)
                .padding(.horizontal, 10)
                .frame(width: 104)
                // Empty, there would be nothing to see of it.
                .background(.quaternary.opacity(0.6), in: .rect(cornerRadius: 8))
        }
        .frame(minHeight: 32)
        .contentShape(.rect)
        .onTapGesture { typing = true }
    }
}

extension View {
    fileprivate func decimalKeys() -> some View {
        #if os(iOS)
            keyboardType(.decimalPad)
        #else
            self
        #endif
    }
}

/// What the driver paid at a toll. It stays on this phone and goes before the price of the map.
private struct TollPrice: View {
    let toll: Toll
    let currency: String
    let pay: (TollSum?) -> Void
    @State private var typed = ""

    private var isEmpty: Bool { typed.trimmingCharacters(in: .whitespaces).isEmpty }
    private var amount: Decimal? { Costs.typed(typed) }

    var body: some View {
        ShortForm(title: L("toll_correct"), canSave: isEmpty || amount != nil) {
            pay(amount.map { TollSum(amount: NSDecimalNumber(decimal: $0).doubleValue, currency: currency) })
        } fields: {
            Section {
                NumberRow(text: L("toll_paid", currency), typed: $typed)
            } footer: {
                Text(L("toll_paid_note"))
            }
        }
        .onAppear { typed = toll.price.map { Costs.plain(Decimal($0.amount)) } ?? "" }
    }
}

/// What a kilometer costs the driver, typed or worked out from the use of the vehicle.
struct KilometerCost: View {
    let settings: Settings
    @State private var typing = false

    private var text: String { settings.units == .imperial ? L("trip_cost_per_mile") : L("trip_cost_per_km") }
    private var value: String { settings.costPerKmMicros.map { Costs.shown(perKm: $0, settings.units) } ?? "" }

    var body: some View {
        Button {
            typing = true
        } label: {
            LabeledContent(text, value: value)
        }
        // With no value yet the system leaves the button with no name.
        .accessibilityLabel(text)
        .accessibilityValue(value)
        .sheet(isPresented: $typing) { KilometerCostForm(settings: settings, title: text) }
    }
}

private struct KilometerCostForm: View {
    let settings: Settings
    let title: String
    @State private var typed = ""
    /// What the typed text stands for when it was not typed.
    @State private var worked: Int64?
    @State private var by = FuelUse.litersPer100Km
    @State private var use = ""
    @State private var price = ""

    private var isEmpty: Bool { typed.trimmingCharacters(in: .whitespaces).isEmpty }
    private var micros: Int64? { Costs.perKm(typed, settings.units, worked: worked) }

    var body: some View {
        ShortForm(title: title, canSave: isEmpty || micros != nil) {
            // Emptied, the trips are kept with no cost again.
            settings.costPerKmMicros = micros
        } fields: {
            Section {
                NumberRow(text: title, typed: $typed)
                if !isEmpty, micros == nil { Text(L("trip_cost_wrong")).foregroundStyle(.wrong) }
            } footer: {
                Text(L("trip_cost_from_now"))
            }
            Section(L("fuel_work_out")) {
                Picker(L("fuel_work_out"), selection: $by) {
                    ForEach(FuelUse.allCases, id: \.self) { Text($0.text) }
                }
                .labelsHidden()
                NumberRow(text: by.text, typed: $use)
                NumberRow(text: by.price, typed: $price)
            }
        }
        .onAppear {
            worked = settings.costPerKmMicros
            typed = settings.costPerKmMicros.map { Costs.text(perKm: $0, settings.units) } ?? ""
            by = .usual(electric: settings.electricCar.on, country: Locale.current.region?.identifier)
        }
        .onChange(of: [use, price, by.text]) {
            guard let use = Costs.typed(use), let price = Costs.typed(price),
                let cost = by.perKm(use: use, price: price)
            else { return }
            worked = cost
            typed = Costs.text(perKm: cost, settings.units)
        }
    }
}

/// Splits what the trip costs between the people in the car, and hands the sum on as text.
private struct SplitCostRow: View {
    let whole: TollSum
    let route: String
    @State private var people = 2

    private var count: String { counted("split_people", people) }

    private var each: String {
        let shares = Costs.shares(of: Decimal(whole.amount), people: people)
        func money(_ part: Decimal) -> String { part.formatted(.currency(code: whole.currency)) }
        guard let (most, least) = shares.first.flatMap({ first in shares.last.map { (first, $0) } }), most != least
        else { return L("split_each", money(shares.first ?? 0)) }
        return [most, least].map { part in
            let many = shares.count { $0 == part }
            return counted("split_part", many, with: many, money(part))
        }
        .joined(separator: "\n")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Stepper(value: $people, in: 2...9) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(L("split_cost"))
                    Text(count).font(.footnote).foregroundStyle(.secondary)
                }
            }
            Text(each).font(.headline)
            ShareLink(item: [route, L("split_whole", Costs.written(whole), count), each].joined(separator: "\n")) {
                Label(L("split_share"), systemImage: "square.and.arrow.up")
            }
            .buttonStyle(.borderless)
            .frame(minHeight: 44)
        }
    }
}
