import CryptoKit
import DrawnwayCore
import Foundation
import Testing

@testable import DrawnwayKit

@MainActor
struct BackupTests {
    private let here = Corner()
    private let there = Corner()
    /// The key of the sealed file, whose bytes count from 0 to 31.
    static let code = "000G 40R4 0M30 E209 185G R38E 1W81 24GK 2GAH C5RR 34D1 P70X 3RFG CC6W"
    private static let crossing = Point(lat: 48.88, lng: 2.31)

    /// What the Android app made and encrypted.
    private func android() throws -> Data {
        let file = try #require(
            Bundle.module.url(forResource: "android-backup", withExtension: "sealed", subdirectory: "Files"))
        return try Data(contentsOf: file)
    }

    private func place(_ name: String, _ lat: Double) -> FoundPlace {
        FoundPlace(
            name: name, detail: "", point: Point(lat: lat, lng: 2.3), awayM: nil, isStreet: false, approximate: false)
    }

    private func parts(_ changes: [String: String?] = [:]) throws -> Data {
        var parts = ["settings.tsv": "settings_version\t1\nmuted\ttrue"]
        for (name, text) in changes { parts[name] = text }
        return try writeBackup(
            parts: parts.sorted { $0.key < $1.key }.map { BackupPart(name: $0.key, bytes: Data($0.value.utf8)) })
    }

    @Test func aBackupOfTheOtherAppComesBackWhole() async throws {
        let model = try here.model()
        await model.start()
        model.settings.lookups = false
        let plain = try BackupSeal.open(android(), code: Self.code)
        #expect(try await model.restore(plain).whole)

        let settings = model.settings
        #expect(settings.imperial && settings.look == .dark && settings.spoken == .alerts && settings.northUp)
        #expect(settings.speedAlert == 90 && settings.speedMargin == .share(20) && settings.leftRoute == .ask)
        #expect(settings.avoidFerries && !settings.isOn(.cameras) && settings.isOn(.bumps))
        #expect(settings.costPerKmMicros == 850_000 && settings.lightDetour == .long)
        let toll = OwnToll(
            at: Point(lat: 48.9, lng: 2.3), price: TollSum(amount: 4.5, currency: "EUR"), asOf: "2026-11")
        #expect(settings.paidTolls.all == [toll])
        let car = settings.electricCar
        #expect(car.on && car.measures == [.capacity: 60, .consumption: 16.5, .power: 120])
        #expect(car.reservePercent == 15 && car.outsideC == -5 && car.leastKw == 50 && car.learned == [1.1, 1.2])
        #expect(car.plugs == [.ccs2, .gbAc])
        // What is sent out was agreed to on the other phone, and not here.
        #expect(settings.lookups == false && !settings.weatherAhead)

        #expect(model.saved[.home]?.name == "Tower" && model.saved.others.map(\.name) == ["Gate"])
        #expect(model.trips.trips.map(\.distanceM) == [12_500, 800])
        #expect(model.trips.trips.map(\.name) == ["North", nil])
        #expect(model.trips.trips.first?.costPerKmMicros == 850_000)
        // The newest is on top, as it was.
        #expect(model.routes.map(\.name) == ["South", "North"])
        #expect(model.routes.map(\.folder) == [InFolder(name: "Coast", stage: 2), nil])
        let south = try #require(model.routes.first)
        let goals = model.planned.all.map(\.goal)
        #expect(goals.count == 2 && goals.contains(.route(south.id)))
        #expect(goals.contains(.place(lat: 48.8738, lng: 2.295)))
        #expect(model.planned.all.first { $0.arrives }?.driveS == 1800)
    }

    @Test func whatOnePhoneHoldsComesBackOnAnother() async throws {
        let old = try here.model()
        await old.start()
        await old.open(file: try here.file("drive", name: "Ring"))
        let route = try #require(old.routes.first)
        try old.saved.keep(place("Mill\tand\nbarn", 48.9), as: .work)
        try old.avoided.add(.spot(point: Self.crossing), name: "Crossing")
        let entry = try #require(old.avoided.entries.first)
        old.settings.speedAlert = nil
        old.settings.set(.floods, on: false)
        let problem = RouteProblem(
            kind: .refusedSpot, fromM: 10, toM: 50, at: Self.crossing, road: nil, stretch: [], refused: entry.id)
        #expect(await old.shelf.keep(beside: Beside(asDrawn: [Told(problem)]), of: route.id, reversed: true))
        let made = try await old.backup()
        #expect(made.whole)

        let new = try there.model()
        await new.start()
        new.settings.speedAlert = 100
        // Another place is on the list here, and takes the number the one of the backup had.
        try new.avoided.add(.spot(point: Point(lat: 10, lng: 10)), name: nil)
        #expect(try await new.restore(made.bytes) == RestoredBackup(whole: true, replaceable: true))
        #expect(new.saved[.work]?.name == "Mill and barn")
        #expect(new.settings.speedAlert == nil && !new.settings.isOn(.floods))
        #expect(new.avoided.entries.map(\.name) == [nil, "Crossing"])
        let number = try #require(new.avoided.entries.last?.id)
        #expect(number != entry.id)
        let back = try #require(new.routes.first)
        #expect(back.name == route.name)
        #expect(try await new.shelf.file(of: back.id) == old.shelf.file(of: route.id))
        #expect(await new.shelf.beside(back.id, reversed: true).asDrawn.map(\.refused) == [number])
        #expect(await new.shelf.beside(back.id, reversed: false) == Beside())
    }

    @Test func aBackupBroughtTwiceAddsNothing() async throws {
        let model = try here.model()
        await model.start()
        let plain = try BackupSeal.open(android(), code: Self.code)
        _ = try await model.restore(plain)
        let (places, trips, routes) = (model.saved.all, model.trips.trips, model.routes)
        #expect(try await model.restore(plain).whole)
        #expect(model.saved.all == places && model.trips.trips == trips && model.routes == routes)
        #expect(model.planned.all.count == 2)
    }

    @Test func whatIsHereKeepsItsMark() async throws {
        let model = try here.model()
        await model.start()
        try model.saved.keep(place("Flat", 48.7), as: .home)
        _ = try await model.restore(BackupSeal.open(android(), code: Self.code))
        #expect(model.saved[.home]?.name == "Flat")
        #expect(model.saved.others.map(\.name) == ["Tower", "Gate"])
    }

    private func told(_ kind: ProblemKind) -> Beside {
        Beside(asDrawn: [
            Told(
                RouteProblem(kind: kind, fromM: 10, toM: 50, at: Self.crossing, road: nil, stretch: [], refused: nil))
        ])
    }

    @Test func whatIsHereKeepsItsAnswers() async throws {
        let (old, new) = try (here.model(), there.model())
        for (model, kind) in [(old, ProblemKind.closedNow), (new, .wrongWay)] {
            await model.start()
            await model.open(file: try here.file("drive", name: "Ring"))
            let route = try #require(model.routes.first)
            #expect(await model.shelf.keep(beside: told(kind), of: route.id, reversed: false))
        }
        #expect(try await new.restore(old.backup().bytes).whole)
        #expect(new.routes.count == 1)
        let route = try #require(new.routes.first)
        #expect(await new.shelf.beside(route.id, reversed: false) == told(.wrongWay))
    }

    /// What stands beside the routes may be more than one part can hold. The routes go all the same.
    @Test func manyCorrectedRoutesStillMakeABackup() async throws {
        let old = try here.model()
        await old.start()
        for number in 0..<3 {
            await old.open(file: try here.file("drive", name: "Ring", meters: 1000 + number * 100))
        }
        #expect(old.routes.count == 3)
        for route in old.routes {
            // In a letter for each six bits: 9 MB take 12 MB.
            let corrected = Beside.Corrected(gpx: Data(repeating: 7, count: 9 << 20))
            #expect(await old.shelf.keep(beside: Beside(corrected: corrected), of: route.id, reversed: false))
        }
        let made = try await old.backup()
        #expect(try await made.bytes == old.backup().bytes)
        let beside = try #require(try readBackup(archive: made.bytes).first { $0.name == "beside.json" })
        #expect(beside.bytes.count <= RouteShelf.mostBytes)
        let new = try there.model()
        await new.start()
        #expect(try await new.restore(made.bytes).whole && new.routes.count == 3)
    }

    /// Only the Android app reads those, and they would be gone if this phone wrote over that backup by itself.
    @Test func aBackupWithMoreThanIsReadHereIsNotReplaceable() async throws {
        let model = try here.model()
        await model.start()
        let restored = try await model.restore(parts(["answers.tsv": "0\ttrue\tAA=="]))
        #expect(restored == RestoredBackup(whole: true, replaceable: false))
    }

    @Test(arguments: [
        ["settings.tsv": "settings_version\t2\nmuted\tfalse"],
        ["settings.tsv": "muted\tfalse"],
    ])
    func aBackupOfANewerVersionChangesNothing(_ changes: [String: String]) async throws {
        let model = try here.model()
        await model.start()
        var changes = changes.mapValues(Optional.some)
        changes["places.tsv"] = "a\t48.8\t2.3\tTower"
        await #expect(throws: BackupTrouble.unusable) { try await model.restore(parts(changes)) }
        #expect(model.settings.muted && model.saved.all.isEmpty)
    }

    @Test func whatIsDamagedIsLeftOutAndSaid() async throws {
        let model = try here.model()
        await model.start()
        let odd = try parts([
            "places.tsv": "a\t48.8\t2.3\tTower\r\nb\t95\t2.3\tNowhere\nc\t48.8",
            "trips.tsv": "x\t1\t1\ttrue\t\n1798000000000\tnan\t1\ttrue\t\n",
            "routes/0": "not a route", "routes/900": "x", "later.tsv": "of a later version",
        ])
        #expect(try await !model.restore(odd).whole)
        #expect(model.saved.all.map(\.name) == ["Tower"] && model.trips.trips.isEmpty && model.routes.isEmpty)
        await #expect(throws: BackupTrouble.unusable) { try await model.restore(Data("no backup".utf8)) }
        // Nothing in it could be put back.
        await #expect(throws: BackupTrouble.unusable) {
            try await model.restore(writeBackup(parts: [BackupPart(name: "routes/0", bytes: Data("x".utf8))]))
        }
    }

    @Test func aSealedBackupOpensOnlyWithItsCodeAndWhole() async throws {
        let sealed = try android()
        let model = try here.model()
        await #expect(throws: BackupTrouble.sealed) { try await model.restore(sealed) }
        let typed = Self.code.lowercased().replacing("0", with: "o").replacing(" ", with: "-")
        #expect(try BackupSeal.open(sealed, code: typed) == BackupSeal.open(sealed, code: Self.code))
        for wrong in ["", String(Self.code.dropLast()), Self.code.replacing("E", with: "F"), Self.code + "0"] {
            #expect(throws: BackupSeal.Trouble.mistyped) { try BackupSeal.open(sealed, code: wrong) }
        }
        // The key of 32 zeros.
        let other = String(repeating: "0", count: 52) + "CSM7"
        if RecoveryCode.key(of: other) != nil {
            #expect(throws: BackupSeal.Trouble.otherCode) { try BackupSeal.open(sealed, code: other) }
        } else {
            Issue.record("The code of the other key is wrong")
        }
        #expect(throws: BackupSeal.Trouble.damaged) { try BackupSeal.open(sealed.dropLast(), code: Self.code) }
        var changed = sealed
        changed[changed.count / 2] ^= 1
        #expect(throws: BackupSeal.Trouble.damaged) { try BackupSeal.open(changed, code: Self.code) }
    }

    /// Larger than a piece, so that the order and the number of the pieces count.
    @Test func aLargeSealedBackupIsReadPieceByPiece() throws {
        let key = Data(0..<32)
        let plain = Data((0..<150_000).map { UInt8($0 % 251) })
        let check = SHA256.hash(data: Data("drawnway key check".utf8) + key).prefix(4)
        let header = Data("DWSEAL".utf8) + [1] + check + Data(repeating: 9, count: 12)
        let pieces = try [0..<65_536, 65_536..<131_072, 131_072..<150_000].enumerated().map { number, range in
            let nonce = try AES.GCM.Nonce(data: Data(repeating: 9, count: 11) + [9 ^ UInt8(number)])
            let box = try AES.GCM.seal(
                plain[range], using: SymmetricKey(data: key), nonce: nonce,
                authenticating: header + [number == 2 ? 1 : 0])
            return box.ciphertext + box.tag
        }
        let sealed = header + pieces.joined()
        #expect(try BackupSeal.open(sealed, code: Self.code) == plain)
        for bad in [header + pieces[0] + pieces[1], header + pieces[1] + pieces[0] + pieces[2]] {
            #expect(throws: BackupSeal.Trouble.damaged) { try BackupSeal.open(bad, code: Self.code) }
        }
    }
}
