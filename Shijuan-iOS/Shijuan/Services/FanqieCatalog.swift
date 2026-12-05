import Foundation

struct FanqieCatalog {
    static let name = "番茄小说"
    private static let website = URL(string: "https://fanqienovel.com")!
    let baseURL: URL
    var session = URLSession.shared

    enum Failure: LocalizedError {
        case notConfigured, httpStatus(Int), invalidResponse, locked, emptyChapter, undecodedChapter

        var errorDescription: String? {
            switch self {
            case .notConfigured: return "请先在「书源管理 → 番茄小说」填写接口地址。"
            case .httpStatus(let status): return "番茄小说接口返回 HTTP \(status)。"
            case .invalidResponse: return "服务未返回说明中约定的番茄小说 JSON。"
            case .locked: return "本章未开放正文，可前往番茄小说官网查看。"
            case .emptyChapter: return "番茄小说接口未返回本章正文。"
            case .undecodedChapter: return "服务返回的正文尚未解码，请检查服务端的字体映射。"
            }
        }
    }

    static func serverURL(_ input: String) -> URL? {
        guard let parts = URLComponents(string: input.trimmingCharacters(in: .whitespacesAndNewlines)),
              ["http", "https"].contains(parts.scheme?.lowercased()), parts.host?.isEmpty == false,
              parts.user == nil, parts.password == nil, parts.query == nil, parts.fragment == nil else { return nil }
        return parts.url
    }

    static func bookURL(for book: Book) -> URL? {
        guard book.sourceName == name, let url = book.sourceURL, identifier(in: url, route: "page") != nil else { return nil }
        return url
    }

    func checkHealth() async throws {
        let health: Health = try await get("health")
        if health.ok == false { throw Failure.invalidResponse }
    }

    func search(keyword: String) async throws -> [RemoteBook] {
        let response: SearchResponse = try await get("search", query: [URLQueryItem(name: "q", value: keyword), URLQueryItem(name: "pages", value: "1")])
        return response.books.compactMap { book in
            let title = book.bookName.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !title.isEmpty else { return nil }
            return RemoteBook(title: title, author: book.author ?? "", url: Self.link("page", id: book.bookID.value),
                              sourceName: Self.name, intro: book.abstract ?? "")
        }
    }

    func detail(bookURL: URL) async throws -> RemoteDetail {
        guard let id = Self.identifier(in: bookURL, route: "page") else { throw URLError(.badURL) }
        let response: DirectoryResponse = try await get("toc", query: [URLQueryItem(name: "id", value: id)])
        guard response.bookID?.value == nil || response.bookID?.value == id else { throw Failure.invalidResponse }
        var seen = Set<String>()
        let chapters = response.chapters.enumerated().compactMap { index, chapter -> ChapterSummary? in
            guard seen.insert(chapter.itemID.value).inserted else { return nil }
            let title = chapter.title.trimmingCharacters(in: .whitespacesAndNewlines)
            return ChapterSummary(id: index, title: title.isEmpty ? "第\(index + 1)章" : title,
                                  url: Self.link("reader", id: chapter.itemID.value), isLocked: chapter.locked?.value)
        }
        return RemoteDetail(title: "", author: "", chapters: chapters)
    }

    func content(chapterURL: URL) async throws -> String {
        guard let id = Self.identifier(in: chapterURL, route: "reader") else { throw URLError(.badURL) }
        let response: ChapterResponse = try await get("chapter", query: [URLQueryItem(name: "id", value: id)])
        guard response.itemID?.value == nil || response.itemID?.value == id else { throw Failure.invalidResponse }
        if response.locked.value { throw Failure.locked }
        // /chapter returns plain text. Preserve paragraphs and reject the documented font placeholders.
        guard let content = response.content?.trimmingCharacters(in: .whitespacesAndNewlines), !content.isEmpty else { throw Failure.emptyChapter }
        guard !content.unicodeScalars.contains(where: { (0xE3E8...0xE55B).contains($0.value) }) else { throw Failure.undecodedChapter }
        return content
    }

    private func get<Response: Decodable>(_ path: String, query: [URLQueryItem] = []) async throws -> Response {
        var parts = URLComponents(url: baseURL.appendingPathComponent(path), resolvingAgainstBaseURL: false)
        if !query.isEmpty {
            parts?.queryItems = query
            if let encoded = parts?.percentEncodedQuery { parts?.percentEncodedQuery = encoded.replacingOccurrences(of: "+", with: "%2B") }
        }
        guard let url = parts?.url else { throw URLError(.badURL) }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 25)
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw Failure.invalidResponse }
        guard (200..<300).contains(http.statusCode) else { throw Failure.httpStatus(http.statusCode) }
        do { return try JSONDecoder().decode(Response.self, from: data) }
        catch { throw Failure.invalidResponse }
    }

    private static func link(_ route: String, id: String) -> URL {
        website.appendingPathComponent(route).appendingPathComponent(id)
    }

    private static func identifier(in url: URL, route: String) -> String? {
        let parts = url.path.split(separator: "/")
        guard url.scheme == website.scheme, url.host == website.host, parts.count == 2,
              parts[0] == route, UInt64(parts[1]) != nil else { return nil }
        return String(parts[1])
    }

    private struct Identifier: Decodable {
        let value: String

        init(from decoder: Decoder) throws {
            let field = try decoder.singleValueContainer()
            if let raw = try? field.decode(String.self), let id = UInt64(raw) { value = String(id) }
            else { value = String(try field.decode(UInt64.self)) }
        }
    }

    private struct LockedFlag: Decodable {
        let value: Bool

        init(from decoder: Decoder) throws {
            let field = try decoder.singleValueContainer()
            if let flag = try? field.decode(Bool.self) { value = flag }
            else {
                let flag = try field.decode(Int.self)
                guard flag == 0 || flag == 1 else { throw Failure.invalidResponse }
                value = flag == 1
            }
        }
    }

    private struct Health: Decodable { let ok: Bool? }
    private struct SearchResponse: Decodable {
        let books: [Entry]

        struct Entry: Decodable {
            let bookID: Identifier
            let bookName: String
            let author: String?
            let abstract: String?

            enum CodingKeys: String, CodingKey { case bookID = "book_id", bookName = "book_name", author, abstract }
        }
    }

    private struct DirectoryResponse: Decodable {
        let bookID: Identifier?
        let chapters: [Entry]

        enum CodingKeys: String, CodingKey { case bookID = "book_id", chapters }

        struct Entry: Decodable {
            let itemID: Identifier
            let title: String
            let locked: LockedFlag?

            enum CodingKeys: String, CodingKey { case itemID = "item_id", title, locked }
        }
    }

    private struct ChapterResponse: Decodable {
        let itemID: Identifier?
        let content: String?
        let locked: LockedFlag

        enum CodingKeys: String, CodingKey { case itemID = "item_id", content, locked }
    }
}
