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

    static func searchTitleKey(_ title: String) -> String {
        title.lowercased().filter { !$0.isWhitespace && !"《》·".contains($0) }
    }

    static func searchTitleRank(_ key: String, keyword: String) -> Int {
        if key == keyword { return 0 }
        if key.hasPrefix(keyword) { return 1 }
        if key.contains(keyword) { return 2 }
        return 3
    }

    static func knownAuthor(_ raw: String) -> String? {
        let name = raw.replacingOccurrences(of: #"^\s*(?:小说作者|小說作者|作\s*者)\s*[:：]\s*"#, with: "", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return ["", "未知作者", "未知", "暂无", "null"].contains(name.lowercased()) ? nil : name
    }

    mutating func mergeMetadata(title: String, author: String, intro: String, cover: URL?) {
        let name = title.trimmingCharacters(in: .whitespacesAndNewlines)
        if !name.isEmpty && name != "未命名" { self.title = name }
        if let writer = Self.knownAuthor(author) { self.author = writer }
        if !intro.isEmpty { self.intro = NovelText.plain(intro) }
        if let cover { self.coverURL = cover }
    }

    mutating func fillSearchMetadata(from item: RemoteBook) {
        if title == "未命名" && !item.title.isEmpty { title = item.title }
        if Self.knownAuthor(author) == nil, let name = Self.knownAuthor(item.author) { author = name }
        if intro.isEmpty { intro = NovelText.plain(item.intro) }
        if coverURL == nil { coverURL = item.coverURL }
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
