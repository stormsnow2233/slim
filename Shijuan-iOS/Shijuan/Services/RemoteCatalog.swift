import Foundation

struct RemoteBook: Identifiable, Hashable, Codable {
    let id: UUID
    let title: String
    let author: String
    let url: URL
    let sourceName: String
    let coverURL: URL?
    let intro: String

    init(title: String, author: String, url: URL, sourceName: String, coverURL: URL? = nil, intro: String = "") {
        self.id = UUID()
        self.title = title
        self.author = author
        self.url = url
        self.sourceName = sourceName
        self.coverURL = coverURL
        self.intro = intro
    }

    private enum CodingKeys: String, CodingKey { case id, title, name, author, authorName, writer, authors, url, link, sourceName, source, coverURL, cover, intro, description }

    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        id = (try? values.decode(UUID.self, forKey: .id)) ?? UUID()
        title = (try? values.decode(String.self, forKey: .title)) ?? (try? values.decode(String.self, forKey: .name)) ?? "未命名"
        author = values.author(for: [.author, .authorName, .writer, .authors]) ?? "未知作者"
        let rawURL = ((try? values.decode(String.self, forKey: .url)) ?? (try? values.decode(String.self, forKey: .link)) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        // Rule-based sources commonly return relative paths such as /book/123.
        // Keep them here; search() resolves them against the source base URL.
        guard !rawURL.isEmpty, let parsedURL = URL(string: rawURL) else { throw URLError(.badURL) }
        url = parsedURL
        sourceName = (try? values.decode(String.self, forKey: .sourceName)) ?? (try? values.decode(String.self, forKey: .source)) ?? "在线书源"
        let cover = (try? values.decode(String.self, forKey: .coverURL)) ?? (try? values.decode(String.self, forKey: .cover))
        coverURL = cover.flatMap(URL.init(string:))
        intro = (try? values.decode(String.self, forKey: .intro)) ?? (try? values.decode(String.self, forKey: .description)) ?? ""
    }

    func encode(to encoder: Encoder) throws {
        var values = encoder.container(keyedBy: CodingKeys.self)
        try values.encode(id, forKey: .id)
        try values.encode(title, forKey: .title)
        try values.encode(author, forKey: .author)
        try values.encode(url.absoluteString, forKey: .url)
        try values.encode(sourceName, forKey: .sourceName)
        try values.encodeIfPresent(coverURL?.absoluteString, forKey: .coverURL)
        try values.encode(intro, forKey: .intro)
    }
}

struct RemoteCatalog {
    let proxyBaseURL: URL

    func detail(for remote: RemoteBook) async throws -> RemoteDetail {
        var request = URLRequest(url: proxyBaseURL.appendingPathComponent("detail"))
        request.httpMethod = "POST"
        request.timeoutInterval = 15
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(["url": remote.url.absoluteString])
        let (data, response) = try await ReaderNetwork.session.data(for: request)
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else { throw URLError(.badServerResponse) }
        return try JSONDecoder().decode(RemoteDetail.self, from: data)
    }

    func content(for chapter: ChapterSummary) async throws -> String {
        // Rule-based sources commonly return relative chapter links. Resolve
        // those against the configured proxy instead of issuing an invalid URL request.
        let chapterURL = chapter.url.scheme == nil
            ? URL(string: chapter.url.relativeString, relativeTo: proxyBaseURL)?.absoluteURL ?? chapter.url
            : chapter.url
        let (data, response) = try await ReaderNetwork.session.data(from: chapterURL)
        let http = response as? HTTPURLResponse
        guard let http = http else { throw URLError(.badServerResponse) }
        guard (200..<300).contains(http.statusCode) else {
            if http.statusCode == 403 || http.statusCode == 503 {
                throw URLError(.httpTooManyRedirects) // caller maps to Cloudflare solve
            }
            throw URLError(.badServerResponse)
        }
        // Accept either an HTML/text response or a small JSON envelope used by
        // common reading proxies ({"content": "..."}, {"text": "..."}, {"body": "..."}).
        return try Self.decodeContent(data)
    }

    static func decodeContent(_ data: Data) throws -> String {
        if let object = try? JSONSerialization.jsonObject(with: data, options: .fragmentsAllowed) {
            if let value = object as? String { return NovelText.plain(value) }
            if let envelope = object as? [String: Any] {
                for fields in [envelope, envelope["data"] as? [String: Any] ?? [:]] {
                    for key in ["content", "text", "body", "html", "data"] {
                        if let value = fields[key] as? String, !value.isEmpty { return NovelText.plain(value) }
                    }
                }
                throw URLError(.cannotDecodeContentData)
            }
        }
        let raw = String(decoding: data, as: UTF8.self)
        return NovelText.plain(raw)
    }

    func search(keyword: String, sourceName: String) async throws -> [RemoteBook] {
        guard !keyword.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return [] }
        var components = URLComponents(url: proxyBaseURL.appendingPathComponent("search"), resolvingAgainstBaseURL: false)
        components?.queryItems = [URLQueryItem(name: "q", value: keyword)]
        guard let url = components?.url else { throw URLError(.badURL) }
        var request = URLRequest(url: url)
        request.timeoutInterval = 15
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, response) = try await ReaderNetwork.session.data(for: request)
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
            throw URLError(.badServerResponse)
        }
        let decoded: [RemoteBook]
        if let wrapped = try? JSONDecoder().decode(RemoteSearchResponse.self, from: data) {
            decoded = wrapped.results
        } else {
            decoded = try JSONDecoder().decode([RemoteBook].self, from: data)
        }
        // Rule-based sources often return paths such as `/book/123` instead
        // of absolute URLs. Resolve them before the result reaches SwiftUI.
        return decoded.map { item in
            let resolvedURL = item.url.scheme == nil
                ? URL(string: item.url.relativeString, relativeTo: proxyBaseURL)?.absoluteURL ?? item.url
                : item.url
            let resolvedCover = item.coverURL.flatMap { cover in
                cover.scheme == nil
                    ? URL(string: cover.relativeString, relativeTo: proxyBaseURL)?.absoluteURL
                    : cover
            }
            return RemoteBook(title: item.title, author: item.author, url: resolvedURL,
                              sourceName: sourceName, coverURL: resolvedCover, intro: item.intro)
        }
    }
}

enum ZLibraryCatalog {
    static func request(base: URL, keyword: String, limit: Int = 20) -> URLRequest {
        var request = URLRequest(url: base.appendingPathComponent("eapi/book/search"))
        request.httpMethod = "POST"; request.timeoutInterval = 10
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.setValue("XMLHttpRequest", forHTTPHeaderField: "X-Requested-With")
        var form = URLComponents()
        form.queryItems = [.init(name: "message", value: keyword), .init(name: "page", value: "1"), .init(name: "limit", value: String(limit))]
        request.httpBody = form.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B").data(using: .utf8)
        return request
    }

    static func search(base: URL, keyword: String) async throws -> [RemoteBook] {
        let (data, response) = try await ReaderNetwork.session.data(for: request(base: base, keyword: keyword))
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode),
              let root = try JSONSerialization.jsonObject(with: data) as? [String: Any], let rows = root["books"] as? [[String: Any]] else { throw URLError(.badServerResponse) }
        return rows.compactMap { row in
            guard let title = row["title"] as? String, !title.isEmpty else { return nil }
            var path = row["href"] as? String ?? ""
            if path.isEmpty, let id = row["id"], let hash = row["hash"] as? String { path = "/book/\(id)/\(hash)" }
            guard !path.isEmpty, let url = URL(string: path, relativeTo: URL(string: "https://z-library.sk/"))?.absoluteURL,
                  ["http", "https"].contains(url.scheme) else { return nil }
            return RemoteBook(title: title, author: row["author"] as? String ?? "", url: url, sourceName: SiteProxy.zlib.name,
                              coverURL: (row["cover"] as? String).flatMap { URL(string: $0, relativeTo: base)?.absoluteURL },
                              intro: [row["publisher"], row["year"], row["extension"]].compactMap { $0 as? String }.joined(separator: " · "))
        }
    }
}

private struct RemoteSearchResponse: Decodable {
    let results: [RemoteBook]
    private enum CodingKeys: String, CodingKey { case results, books, data }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        if let value = try? c.decode([RemoteBook].self, forKey: .results) { results = value }
        else if let value = try? c.decode([RemoteBook].self, forKey: .books) { results = value }
        else { results = try c.decode([RemoteBook].self, forKey: .data) }
    }
}
