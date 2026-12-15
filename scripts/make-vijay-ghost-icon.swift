// Run on macOS 14+: swift scripts/make-vijay-ghost-icon.swift <source.png> <repo-root>
// Native, local foreground extraction preserves the supplied illustration.
import Foundation
import Vision
import CoreImage
import CoreGraphics
import ImageIO
import UniformTypeIdentifiers

func save(_ image: CGImage, _ url: URL) throws {
    try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
    guard let destination = CGImageDestinationCreateWithURL(url as CFURL, UTType.png.identifier as CFString, 1, nil) else {
        throw NSError(domain: "Icon", code: 1)
    }
    CGImageDestinationAddImage(destination, image, nil)
    guard CGImageDestinationFinalize(destination) else { throw NSError(domain: "Icon", code: 2) }
}

let sourceURL = URL(fileURLWithPath: CommandLine.arguments[1])
let root = URL(fileURLWithPath: CommandLine.arguments[2])
let source = CGImageSourceCreateWithURL(sourceURL as CFURL, nil)!
let original = CGImageSourceCreateImageAtIndex(source, 0, nil)!
let handler = VNImageRequestHandler(cgImage: original)
let request = VNGenerateForegroundInstanceMaskRequest()
try handler.perform([request])
guard let observation = request.results?.first, !observation.allInstances.isEmpty else {
    throw NSError(domain: "No foreground identified", code: 3)
}
let pixels = try observation.generateMaskedImage(ofInstances: observation.allInstances, from: handler, croppedToInstancesExtent: false)
let ci = CIImage(cvPixelBuffer: pixels)
let subject = CIContext().createCGImage(ci, from: ci.extent)!
try save(subject, root.appendingPathComponent("assets/branding/vijay-ghost-vision.png"))
print("Initial local foreground mask saved. Run make-vijay-ghost-icon.py to refine and export launchers.")
