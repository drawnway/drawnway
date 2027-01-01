import DrawnwayCore
import Foundation

/// An electric vehicle, as the driver described it.
struct ElectricCar: Codable, Equatable {
    /// The three numbers the range is told from, as every maker gives them.
    enum Measure: String, CaseIterable, Codable, CodingKeyRepresentable {
        case capacity, consumption, power

        var text: String {
            switch self {
            case .capacity: L("electric_capacity")
            case .consumption: L("electric_consumption")
            case .power: L("electric_power")
            }
        }

        var range: ClosedRange<Double> {
            switch self {
            case .capacity: 1...300
            case .consumption: 1...200
            case .power: 1...500
            }
        }
    }

    static let reservePercents = 5...50
    static let outsideC = -30...45
    /// The least power that can be asked of a charger, in kilowatts.
    static let leastKws = 1.0...500.0
    /// How many trips are kept to learn from. The core reads the last of them.
    private static let tripsKept = 10

    var on = false
    var measures: [Measure: Double] = [:]
    /// The charge to arrive with.
    var reservePercent = 10
    /// How cold or hot it is outside, as the driver says it.
    var outsideC = 20
    /// The plugs the car takes, by name. None chosen offers every charger.
    private var plugNames: Set<String> = []
    /// The least power a charger must give. Nothing takes any.
    var leastKw: Double?
    /// Real use over estimated use on past trips, oldest first.
    private(set) var learned: [Double] = []

    var plugs: Set<Plug> {
        get { Set(Plug.all.filter { plugNames.contains($0.text) }) }
        set { plugNames = Set(newValue.map(\.text)) }
    }

    var missing: [Measure] { Measure.allCases.filter { measures[$0] == nil } }

    /// The battery with this much in it. Nothing when off, or with one of the three not given.
    func battery(_ percent: Double) -> Battery? {
        guard on, let kwh = measures[.capacity], let use = measures[.consumption], let power = measures[.power]
        else { return nil }
        return Battery(
            kwh: kwh, kwhPer100Km: use, maxKw: power, nowPercent: percent, reservePercent: Double(reservePercent),
            temperatureC: Double(outsideC), learned: learned)
    }

    /// What a charger must have for this car.
    var needs: ChargerNeeds { ChargerNeeds(plugs: Plug.all.filter(plugs.contains), leastKw: leastKw) }

    mutating func learn(_ ratio: Double) { learned = (learned + [ratio]).suffix(Self.tripsKept) }

    mutating func forget() { learned = [] }

    /// What was learned on the way makes no other car of it.
    func isSameCar(as other: ElectricCar) -> Bool {
        var (mine, its) = (self, other)
        mine.forget()
        its.forget()
        return mine == its
    }
}

extension Plug {
    static let all: [Plug] = [.type1, .type2, .ccs1, .ccs2, .chademo, .nacs, .gbAc, .gbDc]

    /// The name a plug goes by everywhere.
    var text: String {
        switch self {
        case .type1: "Type 1"
        case .type2: "Type 2"
        case .ccs1: "CCS 1"
        case .ccs2: "CCS 2"
        case .chademo: "CHAdeMO"
        case .nacs: "NACS (Tesla)"
        case .gbAc: "GB/T AC"
        case .gbDc: "GB/T DC"
        }
    }
}
