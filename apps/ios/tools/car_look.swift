// Reads a picture of the car's screen, and says where a text of it is on the screen of the Mac.
// Usage: car_look PICTURE TEXT [X Y WIDTH HEIGHT]: the window of the simulator that shows the car.
// Prints "x y", or only "yes" with no window. Ends with 1 when the text is not there.
import Foundation
import ImageIO
import Vision

let words = CommandLine.arguments
guard words.count == 3 || words.count == 7,
    let source = CGImageSourceCreateWithURL(URL(fileURLWithPath: words[1]) as CFURL, nil),
    let picture = CGImageSourceCreateImageAtIndex(source, 0, nil)
else {
    print("usage: car_look PICTURE TEXT [X Y WIDTH HEIGHT]")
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
let window = words.dropFirst(3).compactMap(Double.init)
guard window.count == 4 else {
    print("yes")
    exit(0)
}
// The picture fills the width of the window, under its title bar. Vision counts from the bottom.
let height = window[2] * Double(picture.height) / Double(picture.width)
let x = window[0] + box.midX * window[2]
let y = window[1] + window[3] - box.midY * height
print(Int(x), Int(y))
