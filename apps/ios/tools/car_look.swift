// Reads a picture of the car's screen, and says where a text of it is on the screen of the Mac.
// Usage: car_look PICTURE TEXT [WINDOW]: a file with the window that shows the car and its parts.
// Prints "x y", or only "yes" with no window. Ends with 1 when the text is not there.
import Foundation
import ImageIO
import Vision

let words = CommandLine.arguments
guard words.count == 3 || words.count == 4,
    let source = CGImageSourceCreateWithURL(URL(fileURLWithPath: words[1]) as CFURL, nil),
    let picture = CGImageSourceCreateImageAtIndex(source, 0, nil)
else {
    print("usage: car_look PICTURE TEXT [WINDOW]")
    exit(2)
}

let request = VNRecognizeTextRequest()
request.recognitionLevel = .accurate
request.usesLanguageCorrection = false
try VNImageRequestHandler(cgImage: picture).perform([request])
let read = (request.results ?? []).compactMap { seen in
    seen.topCandidates(1).first.map { ($0.string, seen.boundingBox) }
}
guard let (_, box) = read.first(where: { $0.0.localizedCaseInsensitiveContains(words[2]) }) else {
    print("not there, only: " + read.map(\.0).joined(separator: " | "))
    exit(1)
}
guard words.count == 4 else {
    print("yes")
    exit(0)
}
let parts = try String(contentsOfFile: words[3], encoding: .utf8).split(separator: "\n").compactMap { line -> CGRect? in
    let sides = line.split(separator: " ").compactMap { Double($0) }
    return sides.count == 4 ? CGRect(x: sides[0], y: sides[1], width: sides[2], height: sides[3]) : nil
}
guard let window = parts.first else {
    print("no window")
    exit(2)
}
// The screen is the largest part of the picture's shape. Else it fills the width, at the bottom.
let shape = Double(picture.width) / Double(picture.height)
let screens = parts.filter { $0.width > window.width / 2 && abs($0.width / $0.height / shape - 1) < 0.04 }
let height = window.width / shape
let screen =
    screens.max { $0.width < $1.width }
    ?? CGRect(x: window.minX, y: window.maxY - height, width: window.width, height: height)
// Vision counts from the bottom.
print(Int(screen.minX + box.midX * screen.width), Int(screen.maxY - box.midY * screen.height))
