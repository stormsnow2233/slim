import Foundation
import WebKit

struct FanqieCatalog {
    static let name = "番茄小说"
    private static let website = URL(string: "https://fanqienovel.com")!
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
            case .searchUnavailable: return "官网未提供搜索结果。可前往官网搜索，或把官网书籍链接粘贴到搜索框。"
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

    static func searchURL(_ keyword: String) -> URL? {
        var allowed = CharacterSet.urlPathAllowed
        allowed.remove(charactersIn: "/;=")
        guard let term = keyword.addingPercentEncoding(withAllowedCharacters: allowed) else { return nil }
        return URL(string: website.absoluteString + "/search/" + term)
    }

    func search(keyword: String) async throws -> [RemoteBook] {
        if let pastedURL = URL(string: keyword), let id = Self.identifier(in: pastedURL, route: "page") {
            let url = Self.link("page", id: id)
            return [try await bookPage(url).remoteBook(url: url)]
        }
        guard let searchURL = Self.searchURL(keyword) else { throw URLError(.badURL) }
        let links: [URL]
        do { links = try await FanqieSearchPage().bookLinks(at: searchURL) }
        catch {
            try Task.checkCancellation()
            return try await searchHomepage(keyword: keyword)
        }
        let urls = Self.bookLinks(links)
        guard !urls.isEmpty else { return try await searchHomepage(keyword: keyword) }

        // Search cards use a per-page display font. Get plain metadata from the public book pages.
        return try await withThrowingTaskGroup(of: (Int, RemoteBook?).self) { group in
            for (index, url) in urls.enumerated() {
                group.addTask { (index, try? await bookPage(url).remoteBook(url: url)) }
            }
            var books: [(Int, RemoteBook)] = []
            for try await (index, book) in group {
                if let book { books.append((index, book)) }
            }
            try Task.checkCancellation()
            guard !books.isEmpty else { throw Failure.invalidResponse }
            return books.sorted { $0.0 < $1.0 }.map(\.1)
        }
    }

    static func bookLinks(_ links: [URL]) -> [URL] {
        var seen = Set<String>()
        return links.compactMap { url in
            guard let id = identifier(in: url, route: "page"), seen.insert(id).inserted else { return nil }
            return link("page", id: id)
        }
    }

    func searchHomepage(keyword: String) async throws -> [RemoteBook] {
        let home: PageState = try await Self.state(from: html(at: Self.website))
        guard let books = home.home?.books else { throw Failure.searchUnavailable }
        let key = Book.searchTitleKey(keyword)
        var seen = Set<String>()
        let matches = books.compactMap { book -> RemoteBook? in
            guard let rawID = book.bookId?.value, let id = UInt64(rawID), id > 0, let title = book.bookName,
                  Book.searchTitleKey(title).contains(key) || book.author?.localizedCaseInsensitiveContains(keyword) == true,
                  seen.insert(String(id)).inserted else { return nil }
            return book.remoteBook(url: Self.link("page", id: String(id)))
        }
        guard !matches.isEmpty else { throw Failure.searchUnavailable }
        return matches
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
        let home: HomePage?
        let reader: ReaderPage?
    }

    private struct HomePage: Decodable {
        let editorList: [BookPage]?
        let weekList: [BookPage]?
        let boyList: [BookPage]?
        let girlList: [BookPage]?
        let updateList: [BookPage]?

        var books: [BookPage] { [editorList, weekList, boyList, girlList, updateList].compactMap { $0 }.flatMap { $0 } }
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
            let cover = thumbUri.flatMap(URL.init(string:)).flatMap { $0.scheme == "https" ? $0 : nil }
            return RemoteBook(title: bookName ?? "", author: author ?? "", url: url, sourceName: FanqieCatalog.name, coverURL: cover, intro: abstract ?? "")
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

@MainActor
private final class FanqieSearchPage: NSObject, WKNavigationDelegate {
    private let webView: WKWebView
    private var ready = false
    private var error: Error?

    override init() {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        webView = WKWebView(frame: CGRect(x: 0, y: 0, width: 1024, height: 768), configuration: config)
        super.init()
        webView.navigationDelegate = self
    }

    func bookLinks(at url: URL) async throws -> [URL] {
        webView.load(URLRequest(url: url, timeoutInterval: 10))
        defer { webView.stopLoading() }
        let deadline = Date().addingTimeInterval(12)
        while Date() < deadline {
            try Task.checkCancellation()
            if let error { throw error }
            if ready, webView.url?.host == url.host,
               let paths = try await webView.evaluateJavaScript(Self.resultLinks) as? [String] {
                return paths.compactMap { URL(string: $0, relativeTo: url)?.absoluteURL }
            }
            try await Task.sleep(nanoseconds: 300_000_000)
        }
        throw FanqieCatalog.Failure.searchUnavailable
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) { ready = true }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { self.error = error }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { self.error = error }

    private static let resultLinks = """
    (() => {
        const titles = Array.from(document.querySelectorAll('.search-book-item .book-item-text .title'));
        if (!titles.length) return document.querySelector('.muye-search-empty') ? [] : null;
        const urls = [];
        // The displayed book titles open the public detail page via window.open.
        const open = window.open;
        window.open = url => { urls.push(String(url)); return null; };
        try {
            for (const title of titles.slice(0, 10)) {
                const link = title.closest('a[href]') || title.querySelector('a[href]');
                if (link) urls.push(link.href);
                else title.click();
            }
        } finally { window.open = open; }
        return urls;
    })()
    """
}
