import Foundation

struct FanqieCatalog {
    static let name = "番茄小说"
    private static let website = URL(string: "https://fanqienovel.com")!
    private static let searchEndpoint = URL(string: "https://novel.snssdk.com/api/novel/channel/homepage/search/search/v1/")!
    // This revision matches the public web font's outlines to Source Han Sans SC 2.002R.
    private static let fontRevision = "dc027189e0ba4cd"
    private static let bundledGlyphs: [String: String] = {
        guard let url = Bundle.main.url(forResource: "fanqie-\(fontRevision)", withExtension: "json"),
              let data = try? Data(contentsOf: url) else { return [:] }
        return (try? JSONDecoder().decode([String: String].self, from: data)) ?? [:]
    }()

    var session = ReaderNetwork.session
    var glyphs = FanqieCatalog.bundledGlyphs

    enum Failure: LocalizedError {
        case httpStatus(Int), invalidResponse, searchUnavailable, locked, emptyChapter, unsupportedFont

        var opensWebsite: Bool {
            switch self {
            case .locked, .unsupportedFont: return true
            default: return false
            }
        }

        var errorDescription: String? {
            switch self {
            case .httpStatus(let status): return "番茄小说官网返回 HTTP \(status)。"
            case .invalidResponse: return "未能读取番茄小说官网的数据。"
            case .searchUnavailable: return "暂时无法搜索，请稍后重试。"
            case .locked: return "本章未开放正文，可前往番茄小说官网查看。"
            case .emptyChapter: return "番茄小说官网未返回本章正文。"
            case .unsupportedFont: return "本站正文使用了暂不支持的字体，可前往番茄小说官网阅读。"
            }
        }
    }

    static func bookURL(for book: Book) -> URL? {
        guard book.sourceName == name, let url = book.sourceURL, identifier(in: url, route: "page") != nil else { return nil }
        return url
    }

    func search(keyword: String) async throws -> [RemoteBook] {
        let keyword = keyword.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !keyword.isEmpty else { return [] }
        if let pastedURL = URL(string: keyword), let id = Self.identifier(in: pastedURL, route: "page") {
            let url = Self.link("page", id: id)
            return [try await bookPage(url).remoteBook(url: url)]
        }

        // The mobile catalog returns plain-text metadata for relevance searches.
        var components = URLComponents(url: Self.searchEndpoint, resolvingAgainstBaseURL: false)!
        components.queryItems = [
            URLQueryItem(name: "aid", value: "1967"),
            URLQueryItem(name: "device_platform", value: "ios"),
            URLQueryItem(name: "offset", value: "0"),
            URLQueryItem(name: "q", value: keyword)
        ]
        // The server parses a literal '+' as a space in query values.
        components.percentEncodedQuery = components.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        guard let url = components.url else { throw URLError(.badURL) }
        let payload = try await data(at: url)
        guard let response = try? JSONDecoder().decode(SearchResponse.self, from: payload),
              response.code == 0, let results = response.data else { throw Failure.searchUnavailable }

        var seen = Set<String>()
        return (results.retData ?? []).compactMap { book in
            guard book.isWrittenWork, let rawID = book.bookID?.value, let id = UInt64(rawID), id > 0,
                  let title = book.title?.trimmingCharacters(in: .whitespacesAndNewlines), !title.isEmpty,
                  seen.insert(String(id)).inserted else { return nil }
            return RemoteBook(title: title, author: book.author ?? "", url: Self.link("page", id: String(id)),
                              sourceName: Self.name, coverURL: Self.coverURL(book.thumbURL), intro: book.abstract ?? "")
        }
    }

    func detail(bookURL: URL) async throws -> RemoteDetail {
        guard let id = Self.identifier(in: bookURL, route: "page") else { throw URLError(.badURL) }
        let book = try await bookPage(bookURL)
        var directory = book.chapterListWithVolume ?? []
        let inPageCount = directory.reduce(0) { $0 + $1.count }
        if inPageCount == 0 || inPageCount < (book.chapterTotal?.intValue ?? 0) {
            var components = URLComponents(url: Self.website.appendingPathComponent("api/reader/directory/detail"), resolvingAgainstBaseURL: false)!
            components.queryItems = [URLQueryItem(name: "bookId", value: id)]
            let response = try JSONDecoder().decode(DirectoryResponse.self, from: await data(at: components.url!))
            guard response.code == 0, let entries = response.data?.chapterListWithVolume else { throw Failure.invalidResponse }
            directory = entries
        }
        var seen = Set<String>()
        let chapters = directory.joined().enumerated().compactMap { index, entry -> ChapterSummary? in
            let id = entry.itemId.value
            guard seen.insert(id).inserted else { return nil }
            let title = entry.title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return ChapterSummary(id: index, title: title.isEmpty ? "第\(index + 1)章" : title,
                                  url: Self.link("reader", id: id), isLocked: entry.access.isLocked)
        }
        let metadata = book.remoteBook(url: bookURL)
        return RemoteDetail(title: metadata.title, author: metadata.author, intro: metadata.intro, chapters: chapters, coverURL: metadata.coverURL)
    }

    func content(chapterURL: URL) async throws -> String {
        guard let id = Self.identifier(in: chapterURL, route: "reader") else { throw URLError(.badURL) }
        let page = try await html(at: chapterURL)
        let state = try Self.state(from: page)
        guard let chapter = state.reader?.chapterData, chapter.itemId.value == id else { throw Failure.invalidResponse }
        // The site can report needPay=0 on locked chapters and still return an XHTML shell.
        if chapter.access.isLocked == true { throw Failure.locked }
        guard chapter.access.isLocked == false, let markup = chapter.content else { throw Failure.emptyChapter }
        let fragment = markup.replacingOccurrences(of: #"(?is)^.*?<body\b[^>]*>"#, with: "", options: .regularExpression)
        let plain = NovelText.plain(fragment)
        guard !plain.isEmpty else { throw Failure.emptyChapter }
        guard Self.hasPrivateUse(plain) else { return plain }
        guard page.contains("\(Self.fontRevision).woff2") else { throw Failure.unsupportedFont }
        let decoded = plain.unicodeScalars.map { scalar in
            let key = String(scalar)
            return glyphs[key] ?? key
        }.joined()
        guard !Self.hasPrivateUse(decoded) else { throw Failure.unsupportedFont }
        return decoded
    }

    private static func hasPrivateUse(_ text: String) -> Bool {
        text.unicodeScalars.contains { (0xE000...0xF8FF).contains($0.value) }
    }

    private func bookPage(_ url: URL) async throws -> BookPage {
        let state: PageState = try await Self.state(from: html(at: url))
        guard let book = state.page, book.bookId?.value == Self.identifier(in: url, route: "page"),
              let title = book.bookName, !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw Failure.invalidResponse }
        return book
    }

    private func html(at url: URL) async throws -> String {
        guard let html = String(data: try await data(at: url), encoding: .utf8) else { throw Failure.invalidResponse }
        return html
    }

    private func data(at url: URL) async throws -> Data {
        let request = URLRequest(url: url, timeoutInterval: 12)
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw Failure.invalidResponse }
        guard (200..<300).contains(http.statusCode) else { throw Failure.httpStatus(http.statusCode) }
        return data
    }

    private static func state(from html: String) throws -> PageState {
        // The site emits a single JSON object inside a script, followed by a semicolon.
        let pattern = #"window\.__INITIAL_STATE__\s*=\s*(\{[^\r\n]*\})\s*;"#
        guard let range = html.range(of: pattern, options: .regularExpression),
              let start = html[range].firstIndex(of: "{"), let end = html[range].lastIndex(of: "}") else { throw Failure.invalidResponse }
        do { return try JSONDecoder().decode(PageState.self, from: Data(html[start...end].utf8)) }
        catch { throw Failure.invalidResponse }
    }

    private static func link(_ route: String, id: String) -> URL {
        website.appendingPathComponent(route).appendingPathComponent(id)
    }

    private static func coverURL(_ value: String?) -> URL? {
        guard let value, let url = URL(string: value), url.scheme == "https", url.host != nil else { return nil }
        return url
    }

    private static func identifier(in url: URL, route: String) -> String? {
        let parts = url.path.split(separator: "/")
        guard url.scheme == "https", let host = url.host?.lowercased(), ["fanqienovel.com", "www.fanqienovel.com"].contains(host),
              parts.count == 2, parts[0] == route, let id = UInt64(parts[1]), id > 0 else { return nil }
        return String(id)
    }

    private struct SiteNumber: Decodable {
        let value: String
        var intValue: Int? { Int(value) }

        init(from decoder: Decoder) throws {
            let field = try decoder.singleValueContainer()
            if let text = try? field.decode(String.self) { value = text }
            else { value = String(try field.decode(UInt64.self)) }
        }
    }

    private struct Access: Decodable {
        let isLocked: Bool?

        init(from decoder: Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            let locked = values.flag(.isChapterLock)
            let paid = values.flag(.needPay)
            isLocked = (locked == true || paid == true) ? true : locked
        }

        private enum CodingKeys: String, CodingKey { case isChapterLock, needPay }
    }

    private struct PageState: Decodable {
        let page: BookPage?
        let reader: ReaderPage?
    }

    private struct SearchResponse: Decodable {
        let code: Int
        let data: Results?

        struct Results: Decodable {
            let retData: [SearchBook]?
            private enum CodingKeys: String, CodingKey { case retData = "ret_data" }
        }
    }

    private struct SearchBook: Decodable {
        let bookID: SiteNumber?
        let title: String?
        let author: String?
        let abstract: String?
        let thumbURL: String?
        let genre: SiteNumber?

        // The mobile search also returns audio and other media with no web book page.
        var isWrittenWork: Bool { genre.map { ["0", "6", "8"].contains($0.value) } ?? true }

        private enum CodingKeys: String, CodingKey {
            case bookID = "book_id", thumbURL = "thumb_url"
            case title, author, abstract, genre
        }
    }

    private struct BookPage: Decodable {
        let bookId: SiteNumber?
        let bookName: String?
        let author: String?
        let abstract: String?
        let thumbUri: String?
        let chapterTotal: SiteNumber?
        let chapterListWithVolume: [[DirectoryEntry]]?

        func remoteBook(url: URL) -> RemoteBook {
            RemoteBook(title: bookName ?? "", author: author ?? "", url: url, sourceName: FanqieCatalog.name,
                       coverURL: FanqieCatalog.coverURL(thumbUri), intro: abstract ?? "")
        }
    }

    private struct DirectoryResponse: Decodable {
        let code: Int
        let data: Entries?
        struct Entries: Decodable { let chapterListWithVolume: [[DirectoryEntry]] }
    }

    private struct DirectoryEntry: Decodable {
        let itemId: SiteNumber
        let title: String?
        let access: Access

        init(from decoder: Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            itemId = try values.decode(SiteNumber.self, forKey: .itemId)
            title = try values.decodeIfPresent(String.self, forKey: .title)
            access = try Access(from: decoder)
        }

        private enum CodingKeys: String, CodingKey { case itemId, title }
    }

    private struct ReaderPage: Decodable {
        let chapterData: ChapterPage?

        init(from decoder: Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            chapterData = try? values.decode(ChapterPage.self, forKey: .chapterData)
        }

        private enum CodingKeys: String, CodingKey { case chapterData }
    }

    private struct ChapterPage: Decodable {
        let itemId: SiteNumber
        let content: String?
        let access: Access

        init(from decoder: Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            itemId = try values.decode(SiteNumber.self, forKey: .itemId)
            content = try values.decodeIfPresent(String.self, forKey: .content)
            access = try Access(from: decoder)
        }

        private enum CodingKeys: String, CodingKey { case itemId, content }
    }
}

private extension KeyedDecodingContainer {
    func flag(_ key: Key) -> Bool? {
        if let value = try? decode(Bool.self, forKey: key) { return value }
        if let value = try? decode(Int.self, forKey: key) { return value != 0 }
        switch (try? decode(String.self, forKey: key))?.lowercased() {
        case "true", "1": return true
        case "false", "0": return false
        default: return nil
        }
    }
}
