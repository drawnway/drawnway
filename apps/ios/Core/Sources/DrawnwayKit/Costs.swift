import DrawnwayCore
import Foundation

/// What money is counted with: typed prices, sums that lose no cent, and how they are written.
enum Costs {
    /// A price of a kilometer that can be kept, in millionths: more than nothing and no more than a thousand.
    static let perKmMicros: ClosedRange<Int64> = 1...1_000_000_000
    private static let million = Decimal(1_000_000)
    private static let kmInAMile = Decimal(string: "1.609344") ?? 1.609344
    private static let mostTyped = 12

    /// A number as it is typed anywhere, or nothing for what is none.
    static func typed(_ text: String) -> Decimal? {
        let plain = text.trimmingCharacters(in: .whitespaces).withPlainDigits
            .replacing(",", with: ".").replacing("\u{66B}", with: ".")
        guard plain.count <= mostTyped, plain.wholeMatch(of: /[0-9]*\.?[0-9]*/) != nil,
            plain.contains(where: \.isNumber)
        else { return nil }
        return Decimal(string: plain, locale: Locale(identifier: "en_US_POSIX"))
    }

    /// A price typed per kilometer, or per mile, as it is kept.
    static func perKm(_ text: String, _ units: Units) -> Int64? {
        guard let value = typed(text) else { return nil }
        return kept(units == .imperial ? value / kmInAMile : value)
    }

    /// What the `text` means. As long as it says what was `worked` out, that is kept whole and not as rounded to show.
    static func perKm(_ text: String, _ units: Units, worked: Int64?) -> Int64? {
        if let worked, text == self.text(perKm: worked, units) { return worked }
        return perKm(text, units)
    }

    fileprivate static func kept(_ perKm: Decimal) -> Int64? {
        // One too large for the number kept would wrap around.
        guard perKm <= 1000 else { return nil }
        let micros = NSDecimalNumber(decimal: rounded(perKm * million, 0)).int64Value
        return perKmMicros.contains(micros) ? micros : nil
    }

    /// The price kept, as the driver reads it.
    static func text(perKm micros: Int64, _ units: Units) -> String {
        plain(unit(micros, units))
    }

    static func shown(perKm micros: Int64, _ units: Units) -> String { shown(unit(micros, units)) }

    private static func unit(_ micros: Int64, _ units: Units) -> Decimal {
        let perKm = Decimal(micros) / million
        return units == .imperial ? perKm * kmInAMile : perKm
    }

    /// With two digits after the point, for a field that is typed in.
    static func plain(_ amount: Decimal) -> String {
        rounded(amount, 2).formatted(
            .number.grouping(.never).precision(.fractionLength(2)).locale(Locale(identifier: "en_US_POSIX")))
    }

    /// As the driver reads it: in the money of the country the phone is set to.
    static func shown(_ amount: Decimal) -> String { shown(amount, in: currency) }

    static func shown(_ amount: Decimal, in currency: String?) -> String {
        guard let currency else { return rounded(amount, 2).formatted(.number.precision(.fractionLength(2))) }
        return amount.formatted(.currency(code: currency))
    }

    static func rounded(_ amount: Decimal, _ digits: Int) -> Decimal {
        var (from, to) = (amount, Decimal())
        NSDecimalRound(&to, &from, digits, .plain)
        return to
    }

    /// What a distance cost by the price of its day.
    static func of(meters: Double, perKm micros: Int64) -> Decimal {
        rounded(Decimal(micros) / million * Decimal(meters) / 1000, 2)
    }

    /// The whole in parts that add up to it to the last cent: the first ones pay the cents left over.
    static func shares(of whole: Decimal, people: Int) -> [Decimal] {
        precondition(people > 0, "nobody to pay")
        let cents = NSDecimalNumber(decimal: rounded(whole * 100, 0)).intValue
        return (0..<people).map { Decimal(cents / people + ($0 < cents % people ? 1 : 0)) / 100 }
    }

    /// The money of the country the phone is set to.
    static var currency: String? { Locale.current.currency?.identifier }

    static func written(_ sum: TollSum) -> String { sum.amount.formatted(.currency(code: sum.currency)) }

    /// The month of a price, kept as `2026-03`, as people write it.
    static func month(_ asOf: String?) -> String? {
        guard let asOf, let found = asOf.wholeMatch(of: /(\d{4})-(\d{2})(-\d{2})?/),
            let year = Int(found.1), let month = Int(found.2), (1...12).contains(month),
            let day = Calendar(identifier: .gregorian).date(from: DateComponents(year: year, month: month, day: 1))
        else { return nil }
        return day.formatted(.dateTime.year().month(.abbreviated))
    }
}

/// The ways the use of fuel or energy is told around the world.
enum FuelUse: CaseIterable {
    case litersPer100Km, kmPerLiter, mpgUs, mpgUk, kwhPer100Km

    private static let farOnALiter: Set<String> = ["BR", "CL", "CO", "CR", "IN", "JP", "MX"]

    var text: String {
        switch self {
        case .litersPer100Km: L("fuel_liters")
        case .kmPerLiter: L("fuel_km")
        case .mpgUs: L("fuel_mpg_us")
        case .mpgUk: L("fuel_mpg_uk")
        case .kwhPer100Km: L("fuel_kwh")
        }
    }

    /// What its price is for.
    var price: String {
        switch self {
        case .litersPer100Km, .kmPerLiter, .mpgUk: L("fuel_price_liter")
        case .mpgUs: L("fuel_price_gallon")
        case .kwhPer100Km: L("fuel_price_kwh")
        }
    }

    /// What a kilometer costs, in millionths. Nothing for numbers that make no price.
    func perKm(use: Decimal, price: Decimal) -> Int64? {
        guard use > 0, price > 0 else { return nil }
        let (kmInAMile, litersInAUkGallon) = (Decimal(1_609_344) / 1_000_000, Decimal(454_609) / 100_000)
        let perKm =
            switch self {
            case .litersPer100Km, .kwhPer100Km: use * price / 100
            case .kmPerLiter: price / use
            case .mpgUs: price / (use * kmInAMile)
            case .mpgUk: price * litersInAUkGallon / (use * kmInAMile)
            }
        return Costs.kept(perKm)
    }

    /// The way the driver most likely knows the use of their vehicle.
    static func usual(electric: Bool, country: String?) -> FuelUse {
        switch country {
        case _ where electric: .kwhPer100Km
        case "US": .mpgUs
        case "GB": .mpgUk
        case .some(let one) where farOnALiter.contains(one): .kmPerLiter
        default: .litersPer100Km
        }
    }
}

/// What the driver paid at tolls, kept on this phone only. It goes before the price on the map.
struct PaidTolls: Codable, Equatable {
    /// The oldest price goes when one more is kept.
    static let most = 300
    /// About 200 meters: a price typed at the same plaza again takes the place of the one before.
    private static let samePlazaDegrees = 0.002

    private struct Paid: Codable, Equatable {
        let lat: Double
        let lng: Double
        let amount: Double
        let currency: String
        let asOf: String
    }

    private var paid: [Paid] = []

    var all: [OwnToll] {
        paid.map {
            OwnToll(
                at: Point(lat: $0.lat, lng: $0.lng), price: TollSum(amount: $0.amount, currency: $0.currency),
                asOf: $0.asOf)
        }
    }

    /// With what was paid at a place, or with no price of the driver there for nothing.
    mutating func pay(_ sum: TollSum?, at place: Point, on date: Date = Date()) {
        paid.removeAll {
            abs($0.lat - place.lat) < Self.samePlazaDegrees && abs($0.lng - place.lng) < Self.samePlazaDegrees
        }
        guard let sum else { return }
        let day = Calendar(identifier: .gregorian).dateComponents([.year, .month], from: date)
        let month = String(format: "%04d-%02d", day.year ?? 0, day.month ?? 0)
        paid.append(
            Paid(lat: place.lat, lng: place.lng, amount: sum.amount, currency: sum.currency, asOf: month))
        paid = paid.suffix(Self.most)
    }
}

/// The prices in one line of a backup, as the Android app writes them.
extension PaidTolls {
    var text: String {
        paid.map { "\($0.lat),\($0.lng),\($0.amount),\($0.currency),\($0.asOf)" }.joined(separator: ";")
    }

    /// One that cannot be read is left out.
    init(text: String) {
        paid = text.split(separator: ";").compactMap { one -> Paid? in
            let fields = one.split(separator: ",", omittingEmptySubsequences: false).map(String.init)
            guard fields.count == 5, let lat = Double(fields[0]), let lng = Double(fields[1]),
                let amount = Double(fields[2]), (-90...90).contains(lat), (-180...180).contains(lng),
                amount.isFinite, amount > 0
            else { return nil }
            return Paid(lat: lat, lng: lng, amount: amount, currency: fields[3], asOf: fields[4])
        }
        .suffix(Self.most)
    }
}

/// What driving a way costs, without the tolls, whose price is not known before the way is chosen.
struct WayCost: Equatable {
    let running: Decimal
    let currency: String
    /// The way has a toll, so it costs more than that.
    let hasToll: Bool

    init(_ way: RoadChoice, perKm micros: Int64, currency: String) {
        running = Costs.of(meters: way.lengthM, perKm: micros)
        self.currency = currency
        hasToll = way.hasToll
    }

    var text: String {
        let sum = running.formatted(.currency(code: currency))
        return hasToll ? L("cost_and_toll", sum) : sum
    }

    /// The place of the one that is surely the cheapest. One with a toll never is, for its price is missing.
    static func cheapest(_ costs: [WayCost]) -> Int? {
        guard costs.count > 1, let least = costs.map(\.running).min() else { return nil }
        let cheap = costs.indices.filter { costs[$0].running == least }
        return cheap.count == 1 && !costs[cheap[0]].hasToll ? cheap[0] : nil
    }
}

/// What the trips of a month add up to.
struct TripMonth: Equatable {
    static let shown = 3

    let month: Date
    let trips: Int
    let meters: Double
    let seconds: Double
    /// By the price of the day of each trip, one of each money. None when none of them had one.
    let costs: [Spent]

    /// The months with trips, the latest first.
    static func of(_ trips: [TripEntry], calendar: Calendar = .current) -> [TripMonth] {
        Dictionary(grouping: trips) { calendar.dateInterval(of: .month, for: $0.endedAt)?.start ?? $0.endedAt }
            .sorted { $0.key > $1.key }
            .prefix(shown)
            .map { month, driven in
                TripMonth(
                    month: month, trips: driven.count, meters: driven.reduce(0) { $0 + $1.distanceM },
                    seconds: driven.reduce(0) { $0 + $1.durationS }, costs: TripEntry.costs(of: driven))
            }
    }
}

/// What was spent, in one money.
struct Spent: Equatable {
    var amount: Decimal
    /// Nothing when the phone names no country.
    let currency: String?

    static func written(_ sums: [Spent]) -> String? {
        sums.isEmpty ? nil : sums.map { Costs.shown($0.amount, in: $0.currency) }.joined(separator: " + ")
    }
}

extension TripEntry {
    /// By the price of its day. Nothing when none was typed then.
    var cost: Decimal? { costPerKmMicros.map { Costs.of(meters: distanceM, perKm: $0) } }

    var spent: Spent? { cost.map { Spent(amount: $0, currency: currency ?? Costs.currency) } }

    /// Two moneys make no sum.
    static func costs(of trips: [TripEntry]) -> [Spent] {
        trips.compactMap(\.spent).reduce(into: []) { sums, one in
            if let at = sums.firstIndex(where: { $0.currency == one.currency }) {
                sums[at].amount += one.amount
            } else {
                sums.append(one)
            }
        }
    }
}

extension Settings {
    /// What a kilometer costs the driver, when they said it and the money of their country is known.
    var aKilometer: TollSum? {
        guard let costPerKmMicros, let currency = Costs.currency else { return nil }
        return TollSum(amount: Double(costPerKmMicros) / 1_000_000, currency: currency)
    }
}

extension DriveModel {
    /// What each of the ways offered costs, in their order. None before the driver said what a kilometer costs.
    var wayCosts: [WayCost] {
        guard let micros = settings.costPerKmMicros, let currency = Costs.currency else { return [] }
        return planner.ways.map { WayCost($0.choice, perKm: micros, currency: currency) }
    }

    /// What is known of the tolls of the open route.
    var tolls: Tolls? { route.flatMap { route in rules.tolls(of: route.info.load) } }

    var cost: TripCost? {
        guard let route else { return nil }
        return tripCost(lengthM: route.info.lengthM, aKilometer: settings.aKilometer, tolls: tolls)
    }

    /// The whole cost of the route in one money, or nothing while a part of it is not known.
    var wholeCost: TollSum? {
        guard let cost, settings.aKilometer != nil, tolls != nil, cost.unpriced == 0, cost.sums.count == 1,
            let sum = cost.sums.first,
            sum.amount > 0
        else { return nil }
        return sum
    }

    /// What is said of the money of the open route. Nothing when nothing of it is known.
    var costLines: [String] {
        guard let cost else { return [] }
        let sum = cost.sums.map(Costs.written).joined(separator: " + ")
        let running = settings.aKilometer != nil
        let priced = (tolls?.priced ?? 0) > 0
        let told: String? =
            switch (running, priced) {
            case (true, true): L("cost_both", sum)
            case (true, false): L("cost_running", sum)
            case (false, true): L("cost_tolls", sum)
            case (false, false): nil
            }
        return [
            told, cost.unpriced > 0 ? counted("cost_unpriced", Int(cost.unpriced)) : nil,
            running && tolls == nil ? L("cost_tolls_unknown") : nil,
        ].compactMap(\.self)
    }

    func askTolls() {
        guard let route else { return }
        rules.askTolls(route.info)
    }

    /// What the driver paid at a toll, or the price of the map again.
    func paid(_ sum: TollSum?, at place: Point) {
        settings.paidTolls.pay(sum, at: place)
        guard let route else { return }
        rules.price(route.info.load)
    }
}

/// The price of a toll and where it is from.
struct TollWords {
    let price: TollSum?
    let asOf: String?
    /// It is what the driver paid before.
    let own: Bool

    var source: String {
        guard price != nil else { return L("toll_no_price") }
        let month = Costs.month(asOf)
        if own { return L("toll_price_own", month ?? "") }
        return month.map { L("toll_price_dated", $0) } ?? L("toll_price_undated")
    }
}

extension String {
    /// The digits of any script as 0 to 9: a keyboard types those of its own language.
    var withPlainDigits: String {
        String(
            map { letter in
                guard letter.unicodeScalars.first?.properties.numericType == .decimal,
                    let digit = letter.wholeNumberValue
                else { return letter }
                return Character(String(digit))
            })
    }
}
