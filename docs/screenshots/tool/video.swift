// Makes a video of the pictures frame0000000.png and so on, whose numbers are milliseconds:
//     video.swift <folder> <out.gif or thumbnail.png> <out.mp4>
// With captions.txt in the folder, the video is in 4K for YouTube, with a title, captions and an end. Else there is a GIF too.
import AppKit
import AVFoundation
import ImageIO
import UniformTypeIdentifiers

let folder = URL(fileURLWithPath: CommandLine.arguments[1])
let still = URL(fileURLWithPath: CommandLine.arguments[2]), movie = URL(fileURLWithPath: CommandLine.arguments[3])
let sRGB = CGColorSpace(name: CGColorSpace.sRGB)!
let files = try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)
    .filter { $0.lastPathComponent.hasPrefix("frame") }.sorted { $0.lastPathComponent < $1.lastPathComponent }
func time(_ file: URL) -> Double { Double(file.deletingPathExtension().lastPathComponent.dropFirst(5))! / 1000 }

// What doesn't change is one picture that stays longer
var shots: [(file: URL, start: Double)] = []
var last = Data()
for file in files {
    let data = try Data(contentsOf: file)
    if data != last { shots.append((file, time(file))) }
    last = data
}
let begin = shots[0].start, end = time(files.last!) + 0.1

func image(_ file: URL) -> CGImage { CGImageSourceCreateImageAtIndex(CGImageSourceCreateWithURL(file as CFURL, nil)!, 0, nil)! }

func draw(_ width: Int, _ height: Int, _ content: (CGContext) -> Void) -> CGImage {
    let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: sRGB, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    context.interpolationQuality = .high
    content(context)
    return context.makeImage()!
}

/// Pictures with the second that each starts at.
func write(_ pictures: [(start: Double, picture: () -> CGImage)], until end: Double, perSecond: Int, width: Int, height: Int) throws {
    try? FileManager.default.removeItem(at: movie)
    let writer = try AVAssetWriter(outputURL: movie, fileType: .mp4)
    var settings: [String: Any] = [AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: width, AVVideoHeightKey: height]
    if width > 3000 { settings[AVVideoCompressionPropertiesKey] = [AVVideoAverageBitRateKey: 30_000_000] }
    let input = AVAssetWriterInput(mediaType: .video, outputSettings: settings)
    let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [
        kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32ARGB, kCVPixelBufferWidthKey as String: width, kCVPixelBufferHeightKey as String: height,
    ])
    writer.add(input)
    writer.startWriting()
    writer.startSession(atSourceTime: .zero)
    var number = 0
    for (index, shot) in pictures.enumerated() {
        let until = index + 1 < pictures.count ? pictures[index + 1].start : end
        if Double(number) / Double(perSecond) >= until { continue }
        var buffer: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(nil, adaptor.pixelBufferPool!, &buffer)
        CVPixelBufferLockBaseAddress(buffer!, [])
        autoreleasepool {
            CGContext(data: CVPixelBufferGetBaseAddress(buffer!), width: width, height: height, bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(buffer!), space: sRGB, bitmapInfo: CGImageAlphaInfo.noneSkipFirst.rawValue)!
                .draw(shot.picture(), in: CGRect(x: 0, y: 0, width: width, height: height))
        }
        CVPixelBufferUnlockBaseAddress(buffer!, [])
        while Double(number) / Double(perSecond) < until {
            while !input.isReadyForMoreMediaData { usleep(5000) }
            adaptor.append(buffer!, withPresentationTime: CMTime(value: CMTimeValue(number), timescale: CMTimeScale(perSecond)))
            number += 1
        }
    }
    input.markAsFinished()
    let finished = DispatchSemaphore(value: 0)
    writer.finishWriting { finished.signal() }
    finished.wait()
    guard writer.status == .completed else { fatalError("No video: \(String(describing: writer.error))") }
    print("\(files.count) frames, \(shots.count) different ones, \(Int(end)) s")
}

func save(_ picture: CGImage, _ file: URL) {
    let destination = CGImageDestinationCreateWithURL(file as CFURL, UTType.png.identifier as CFString, 1, nil)!
    CGImageDestinationAddImage(destination, picture, nil)
    guard CGImageDestinationFinalize(destination) else { fatalError("No picture") }
}

let captionsFile = folder.appendingPathComponent("captions.txt")
if let lines = try? String(contentsOf: captionsFile, encoding: .utf8) {
    let captions = lines.split(separator: "\n").map { line -> (start: Double, text: String) in
        let parts = line.split(separator: "\t", maxSplits: 1)
        return (Double(parts[0])! / 1000, String(parts[1]))
    }
    let width = 3840, height = 2160, titleTime = 3.5, endTime = 5.0
    let background = NSColor(srgbRed: 0.10, green: 0.10, blue: 0.11, alpha: 1), red = NSColor(srgbRed: 0.77, green: 0.19, blue: 0.29, alpha: 1)

    func text(_ text: String, _ size: CGFloat, _ weight: NSFont.Weight, _ color: NSColor, center: CGPoint) {
        let string = NSAttributedString(string: text, attributes: [.font: NSFont.systemFont(ofSize: size, weight: weight), .foregroundColor: color])
        string.draw(at: CGPoint(x: center.x - string.size().width / 2, y: center.y - string.size().height / 2))
    }
    func canvas(_ content: @escaping (CGContext) -> Void) -> CGImage {
        draw(width, height) { context in
            context.setFillColor(background.cgColor)
            context.fill(CGRect(x: 0, y: 0, width: width, height: height))
            NSGraphicsContext.saveGraphicsState()
            NSGraphicsContext.current = NSGraphicsContext(cgContext: context, flipped: false)
            content(context)
            NSGraphicsContext.restoreGraphicsState()
        }
    }
    func card(_ title: String, _ lines: [String]) -> CGImage {
        canvas { _ in
            let middle = CGFloat(width) / 2
            red.setFill()
            NSBezierPath(roundedRect: CGRect(x: middle - 190, y: 1390, width: 380, height: 380), xRadius: 84, yRadius: 84).fill()
            text("B", 290, .bold, .white, center: CGPoint(x: middle, y: 1580))
            text(title, 220, .bold, .white, center: CGPoint(x: middle, y: 1090))
            for (index, line) in lines.enumerated() {
                text(line, index == 0 ? 104 : 72, .regular, NSColor(white: index == 0 ? 0.88 : 0.62, alpha: 1), center: CGPoint(x: middle, y: 800 - CGFloat(index) * 170))
            }
        }
    }
    let title = card("Blood Language", ["A plugin for IntelliJ IDEA, Android Studio and other IntelliJ-based IDEs", "Unofficial, free and open source"])
    save(draw(1280, 720) { $0.draw(title, in: CGRect(x: 0, y: 0, width: 1280, height: 720)) }, still)

    // A new picture for each change of the window or of the caption
    let changes = (shots.map(\.start) + captions.map(\.start).filter { $0 > begin && $0 < end }).sorted()
    var pictures: [(start: Double, picture: () -> CGImage)] = [(0, { title })]
    for change in changes {
        let shot = shots.last { $0.start <= change }!, caption = captions.last { $0.start <= change + 0.001 }?.text ?? ""
        pictures.append((titleTime + change - begin, {
            canvas { context in
                let window = image(shot.file), shown = CGFloat(window.height * width / window.width)
                context.draw(window, in: CGRect(x: 0, y: CGFloat(height) - shown, width: CGFloat(width), height: shown))
                text(caption, 84, .semibold, .white, center: CGPoint(x: CGFloat(width) / 2, y: (CGFloat(height) - shown) / 2))
            }
        }))
    }
    let finish = titleTime + end - begin
    pictures.append((finish, { card("Blood Language", ["github.com/jonnyzzz/ij-blood", "Not affiliated with or endorsed by Anomaly or JetBrains"]) }))
    try write(pictures, until: finish + endTime, perSecond: 30, width: width, height: height)
} else {
    let gif = CGImageDestinationCreateWithURL(still as CFURL, UTType.gif.identifier as CFString, shots.count, nil)!
    CGImageDestinationSetProperties(gif, [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFLoopCount: 0]] as CFDictionary)
    for (index, shot) in shots.enumerated() {
        let delay = (index + 1 < shots.count ? shots[index + 1].start : end) - shot.start, picture = image(shot.file)
        let small = draw(1000, picture.height * 1000 / picture.width) { $0.draw(picture, in: CGRect(x: 0, y: 0, width: 1000, height: picture.height * 1000 / picture.width)) }
        CGImageDestinationAddImage(gif, small, [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFDelayTime: delay, kCGImagePropertyGIFUnclampedDelayTime: delay]] as CFDictionary)
    }
    guard CGImageDestinationFinalize(gif) else { fatalError("No GIF") }
    let first = image(shots[0].file)
    try write(shots.map { shot in (shot.start - begin, { image(shot.file) }) }, until: end - begin, perSecond: 10, width: first.width / 2 * 2, height: first.height / 2 * 2)
}
