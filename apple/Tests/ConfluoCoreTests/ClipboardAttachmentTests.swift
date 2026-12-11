import XCTest
@testable import ConfluoCore

final class ClipboardAttachmentTests: XCTestCase {
    func testInferMediaInfoClassifiesImagesVideosAudioAndFiles() {
        let img = ClipboardAttachment.inferMediaInfo(filename: "photo.JPG")
        XCTAssertEqual(img.mimeType, "image/jpeg")
        XCTAssertEqual(img.kind, .image)

        let vid = ClipboardAttachment.inferMediaInfo(filename: "clip.mov")
        XCTAssertEqual(vid.mimeType, "video/quicktime")
        XCTAssertEqual(vid.kind, .video)

        let aud = ClipboardAttachment.inferMediaInfo(filename: "note.m4a")
        XCTAssertEqual(aud.mimeType, "audio/mp4")
        XCTAssertEqual(aud.kind, .audio)

        let doc = ClipboardAttachment.inferMediaInfo(filename: "report.pdf")
        XCTAssertEqual(doc.mimeType, "application/pdf")
        XCTAssertEqual(doc.kind, .file)
    }

    func testGeneratedImageFilenameUsesPngExtension() {
        let name = ClipboardAttachment.generatedImageFilename(date: Date(timeIntervalSince1970: 0))
        XCTAssertTrue(name.hasPrefix("immagine-"))
        XCTAssertTrue(name.hasSuffix(".png"))
    }
}
