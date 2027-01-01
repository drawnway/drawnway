/// Holds the answers of a service until the test lets them go.
actor Gate {
    private var closed = false
    private var waiting: [CheckedContinuation<Void, Never>] = []
    private var held = 0

    func close() { closed = true }

    func open() {
        closed = false
        for one in waiting { one.resume() }
        waiting = []
    }

    func pass() async {
        guard closed else { return }
        held += 1
        await withCheckedContinuation { waiting.append($0) }
    }

    /// Returns once this many answers were held.
    func waited(_ count: Int) async throws {
        while held < count { try await Task.sleep(for: .milliseconds(1)) }
    }
}
