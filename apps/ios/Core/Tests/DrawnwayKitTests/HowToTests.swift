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
        #expect(HowTo.allCases.filter { $0.isAbout("  LIGHTS àvenues ") } == [.lights])
        #expect(HowTo.allCases.filter { $0.isAbout("") } == HowTo.allCases)
        #expect(!HowTo.allCases.contains { $0.isAbout("lights submarine") })
    }
}
