import Foundation

struct Book: Identifiable, Hashable, Codable {
    let id: UUID
    var title: String
    var author: String
    var progress: Double
    var isDownloaded: Bool
    var chapters: [Chapter] = []
    var sourceURL: URL? = nil
    var sourceName: String = ""
    var coverURL: URL? = nil
    var intro: String = ""
    var isImported: Bool = false
    var currentChapterID: Int? = nil
    // Books saved before shelf membership was separate from reading history were all on the shelf.
    var isShelved: Bool?
    var lastReadAt: Date?
    var onShelf: Bool { isShelved ?? true }

    mutating func mergeMetadata(title: String, author: String, intro: String, cover: URL?) {
        let name = title.trimmingCharacters(in: .whitespacesAndNewlines)
        if !name.isEmpty && name != "未命名" { self.title = name }
        let writer = author.trimmingCharacters(in: .whitespacesAndNewlines)
        if !writer.isEmpty && writer != "未知作者" { self.author = writer }
        if !intro.isEmpty { self.intro = NovelText.plain(intro) }
        if let cover { self.coverURL = cover }
    }

    init(id: UUID = UUID(), title: String, author: String, progress: Double = 0, isDownloaded: Bool = false, chapters: [Chapter] = [], sourceURL: URL? = nil, sourceName: String = "", coverURL: URL? = nil, intro: String = "", isImported: Bool = false, currentChapterID: Int? = nil) {
        self.id = id
        self.title = title
        self.author = author
        self.progress = progress
        self.isDownloaded = isDownloaded
        self.chapters = chapters
        self.sourceURL = sourceURL
        self.sourceName = sourceName
        self.coverURL = coverURL
        self.intro = intro
        self.isImported = isImported
        self.currentChapterID = currentChapterID
    }
}
