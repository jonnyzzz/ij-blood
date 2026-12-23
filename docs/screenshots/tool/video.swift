// Makes a GIF and an MP4 of the pictures frame00000.png and so on: video.swift <folder> <out.gif> <out.mp4>
import AVFoundation
import CoreGraphics
import ImageIO
import UniformTypeIdentifiers

let perSecond = 8
let folder = URL(fileURLWithPath: CommandLine.arguments[1])
let files = try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)
    .filter { $0.lastPathComponent.hasPrefix("frame") }.sorted { $0.lastPathComponent < $1.lastPathComponent }

// What doesn't change is one frame that stays longer
var shots: [(file: URL, count: Int)] = []
var last = Data()
for file in files {
    let data = try Data(contentsOf: file)
    if data == last { shots[shots.count - 1].count += 1 } else { shots.append((file, 1)) }
    last = data
}

func image(_ file: URL) -> CGImage {
    CGImageSourceCreateImageAtIndex(CGImageSourceCreateWithURL(file as CFURL, nil)!, 0, nil)!
}

func scaled(_ image: CGImage, _ width: Int) -> CGImage {
    let height = image.height * width / image.width
    let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    context.interpolationQuality = .high
    context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
    return context.makeImage()!
}

let gif = CGImageDestinationCreateWithURL(URL(fileURLWithPath: CommandLine.arguments[2]) as CFURL, UTType.gif.identifier as CFString, shots.count, nil)!
CGImageDestinationSetProperties(gif, [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFLoopCount: 0]] as CFDictionary)
for shot in shots {
    let delay = Double(shot.count) / Double(perSecond)
    CGImageDestinationAddImage(gif, scaled(image(shot.file), 1000), [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFDelayTime: delay, kCGImagePropertyGIFUnclampedDelayTime: delay]] as CFDictionary)
}
guard CGImageDestinationFinalize(gif) else { fatalError("No GIF") }

let out = URL(fileURLWithPath: CommandLine.arguments[3])
try? FileManager.default.removeItem(at: out)
let first = image(shots[0].file)
let (width, height) = (first.width / 2 * 2, first.height / 2 * 2)
let writer = try AVAssetWriter(outputURL: out, fileType: .mp4)
let input = AVAssetWriterInput(mediaType: .video, outputSettings: [AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: width, AVVideoHeightKey: height])
let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32ARGB, kCVPixelBufferWidthKey as String: width, kCVPixelBufferHeightKey as String: height])
writer.add(input)
writer.startWriting()
writer.startSession(atSourceTime: .zero)
var number = 0
for shot in shots {
    let picture = image(shot.file)
    for _ in 0..<shot.count {
        while !input.isReadyForMoreMediaData { usleep(5000) }
        var buffer: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(nil, adaptor.pixelBufferPool!, &buffer)
        CVPixelBufferLockBaseAddress(buffer!, [])
        let context = CGContext(data: CVPixelBufferGetBaseAddress(buffer!), width: width, height: height, bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(buffer!), space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipFirst.rawValue)!
        context.draw(picture, in: CGRect(x: 0, y: 0, width: width, height: height))
        CVPixelBufferUnlockBaseAddress(buffer!, [])
        adaptor.append(buffer!, withPresentationTime: CMTime(value: CMTimeValue(number), timescale: CMTimeScale(perSecond)))
        number += 1
    }
}
input.markAsFinished()
let finished = DispatchSemaphore(value: 0)
writer.finishWriting { finished.signal() }
finished.wait()
guard writer.status == .completed else { fatalError("No video: \(String(describing: writer.error))") }
print("\(files.count) frames, \(shots.count) different ones")
