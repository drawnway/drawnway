import CryptoKit
import Foundation

/// An encrypted backup, as the Android app makes its copies in a folder. This phone only opens them.
enum BackupSeal {
    enum Trouble: Error, Equatable {
        /// The code has a wrong or missing character.
        case mistyped
        /// The code is the one of other copies.
        case otherCode
        case damaged
    }

    /// "DWSEAL" and the version of the layout.
    private static let magic = Data("DWSEAL".utf8) + [1]
    private static let checkBytes = 4
    private static let nonceBytes = 12
    private static let tagBytes = 16
    private static let headerBytes = magic.count + checkBytes + nonceBytes
    private static let pieceBytes = 64 * 1024 + tagBytes

    static func isSealed(_ file: Data) -> Bool { file.starts(with: magic) }

    /// What is inside, or why the code does not open it.
    static func open(_ file: Data, code: String) throws(Trouble) -> Data {
        guard let key = RecoveryCode.key(of: code) else { throw .mistyped }
        let file = Data(file)
        guard isSealed(file), file.count > headerBytes else { throw .damaged }
        let header = file.prefix(headerBytes)
        let check = SHA256.hash(data: Data("drawnway key check".utf8) + key).prefix(checkBytes)
        guard header.dropFirst(magic.count).prefix(checkBytes).elementsEqual(check) else { throw .otherCode }

        var plain = Data(capacity: file.count)
        var at = headerBytes
        var number: UInt32 = 0
        while at < file.count {
            let end = min(at + pieceBytes, file.count)
            // The header and whether it is the last are checked with its tag, so a file cut short is refused.
            let proof = header + [end == file.count ? 1 : 0]
            guard end - at >= tagBytes,
                let nonce = try? AES.GCM.Nonce(data: nonce(of: header, number)),
                let box = try? AES.GCM.SealedBox(
                    nonce: nonce, ciphertext: file[at..<end - tagBytes], tag: file[end - tagBytes..<end]),
                let piece = try? AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: proof)
            else { throw .damaged }
            plain += piece
            at = end
            number += 1
        }
        return plain
    }

    /// Each piece has its own: the one of the file, with the number of the piece over its end.
    private static func nonce(of header: Data, _ number: UInt32) -> [UInt8] {
        var nonce = Array(header.suffix(nonceBytes))
        for byte in 0..<4 { nonce[nonceBytes - 1 - byte] ^= UInt8(truncatingIfNeeded: number >> (byte * 8)) }
        return nonce
    }
}

/// The key of the encrypted copies, as the driver wrote it down: 14 groups of 4 characters.
enum RecoveryCode {
    /// Crockford base32: no I, L, O or U, so none is mistaken for a digit or another letter.
    private static let alphabet = Array("0123456789ABCDEFGHJKMNPQRSTVWXYZ".utf8)
    private static let keyBytes = 32
    /// They hold the 256 bits of a key, with 4 to spare.
    private static let keyLetters = 52
    /// One group more, which tells a code typed wrong.
    private static let checkLetters = 4

    /// Nothing when a character is wrong or missing.
    static func key(of typed: String) -> Data? {
        let code = typed.uppercased(with: Locale(identifier: "en_US_POSIX"))
            .filter { !$0.isWhitespace && $0 != "-" }
            .map { letter -> Character in
                switch letter {
                case "O": "0"
                case "I", "L": "1"
                default: letter
                }
            }
        let values = String(code).utf8.compactMap(alphabet.firstIndex(of:))
        guard code.count == keyLetters + checkLetters, values.count == code.count else { return nil }
        var key = [UInt8](repeating: 0, count: keyBytes)
        for bit in 0..<keyBytes * 8 where values[bit / 5] >> (4 - bit % 5) & 1 == 1 {
            key[bit / 8] |= 1 << (7 - bit % 8)
        }
        // Written back and compared, so the spare bits are checked too.
        let check = letters(Array(SHA256.hash(data: key)), checkLetters)
        return letters(key, keyLetters) + check == values ? Data(key) : nil
    }

    /// The first characters of some bytes, zeros filling the last, as their places in the alphabet.
    private static func letters(_ bytes: [UInt8], _ count: Int) -> [Int] {
        (0..<count).map { letter in
            (letter * 5..<letter * 5 + 5).reduce(0) { value, bit in
                let byte = bit / 8 < bytes.count ? bytes[bit / 8] : 0
                return value << 1 | Int(byte >> (7 - bit % 8) & 1)
            }
        }
    }
}
