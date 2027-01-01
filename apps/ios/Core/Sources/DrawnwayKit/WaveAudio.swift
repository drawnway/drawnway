import Foundation

/// Sound as plain 16 bit samples of one channel.
enum WaveAudio {
    static let rate = 44_100
    /// Below this a sample is the noise of the room.
    private static let silence = 600
    /// Kept around what is loud, so that a soft first or last sound is not cut off.
    private static let marginS = 0.12

    /// The recording without the silence before and after. Empty when nothing was heard.
    static func trimmed(_ samples: [Int16]) -> [Int16] {
        let loud: (Int16) -> Bool = { $0.magnitude > silence }
        guard let first = samples.firstIndex(where: loud), let last = samples.lastIndex(where: loud) else { return [] }
        let margin = Int(Double(rate) * marginS)
        return Array(samples[max(first - margin, 0)..<min(last + margin + 1, samples.count)])
    }

    /// A WAV file.
    static func file(_ samples: [Int16]) -> Data {
        var bytes = Data(capacity: 44 + samples.count * 2)
        func add<Number: FixedWidthInteger>(_ number: Number) {
            withUnsafeBytes(of: number.littleEndian) { bytes.append(contentsOf: $0) }
        }
        bytes.append(contentsOf: "RIFF".utf8)
        add(UInt32(36 + samples.count * 2))
        bytes.append(contentsOf: "WAVEfmt ".utf8)
        add(UInt32(16))
        add(UInt16(1))
        add(UInt16(1))
        add(UInt32(rate))
        add(UInt32(rate * 2))
        add(UInt16(2))
        add(UInt16(16))
        bytes.append(contentsOf: "data".utf8)
        add(UInt32(samples.count * 2))
        for sample in samples { add(sample) }
        return bytes
    }

    /// Two short tones, for a speed over the limit.
    static let beep: Data = {
        let (tone, pause) = (rate * 12 / 100, rate * 7 / 100)
        let one = (0..<tone).map { at in
            // Begun and ended softly, or it would click.
            let edge = min(Double(min(at, tone - at)) / (Double(rate) * 0.005), 1)
            return Int16(sin(2 * .pi * 1_000 * Double(at) / Double(rate)) * edge * 16_000)
        }
        return file(one + [Int16](repeating: 0, count: pause) + one)
    }()
}
