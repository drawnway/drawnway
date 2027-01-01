import Testing

@testable import DrawnwayKit

struct HowToTests {
    @Test func everySubjectIsInOneGroup() {
        #expect(HowToGroup.allCases.flatMap(\.subjects).count == HowTo.allCases.count)
        #expect(Set(HowToGroup.allCases.flatMap(\.subjects)) == Set(HowTo.allCases))
    }

    @Test(arguments: HowTo.allCases)
    func theStepsNameTheButtonsAsTheyAre(_ subject: HowTo) {
        #expect(subject.steps.count > 1)
        #expect(subject.steps.allSatisfy { !$0.isEmpty && !$0.contains("%") })
    }

    @Test func aSubjectIsFoundByItsWordsInAnyOrder() {
        let words = HowTo.lights.title.split(separator: " ").reversed().joined(separator: "  ").uppercased()
        #expect(HowTo.allCases.filter { $0.isAbout("  \(words) ") }.contains(.lights))
        #expect(HowTo.lights.isAbout(words.folding(options: .diacriticInsensitive, locale: nil)))
        #expect(HowTo.allCases.filter { $0.isAbout("") } == HowTo.allCases)
        #expect(!HowTo.allCases.contains { $0.isAbout("\(words) submarine") })
    }

    /// With no route the iPhone does not look up the limits of the roads.
    @Test func theLimitWithNoRouteIsNotPromised() {
        #expect(!HowTo.speed.steps.contains { $0.contains(L("just_drive")) })
    }
}
