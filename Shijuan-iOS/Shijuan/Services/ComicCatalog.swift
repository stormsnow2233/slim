import Foundation
import JavaScriptCore

enum ComicSourceEntry: Hashable, Identifiable, Codable {
    case manhuagui, baozi, dm5, manhuaren, speed, jm
    case rule(RuleSource, URL)

    static let builtins: [Self] = [.manhuagui, .baozi, .dm5, .manhuaren, .speed]
    var id: String {
        if case let .rule(rule, _) = self { return "rule." + rule.id }
        return base.absoluteString
    }
    var name: String {
        switch self {
        case .manhuagui: return "漫画柜"
        case .baozi: return "包子漫画"
        case .dm5: return "动漫屋"
        case .manhuaren: return "漫画人"
        case .speed: return "极速漫画"
        case .jm: return "JM源"
        case let .rule(rule, _): return rule.name
        }
    }
    var base: URL {
        let host: String
        switch self {
        case .manhuagui: host = "m.manhuagui.com"
        case .baozi: host = "cn.webmota.com"
        case .dm5: host = "m.dm5.com"
        case .manhuaren: host = "www.manhuaren.com"
        case .speed: host = "m.1kkk.com"
        case .jm: host = "jm-proxy.us.ci"
        case let .rule(_, url): return url
        }
        return URL(string: "https://\(host)/")!
    }
}

struct ComicItem: Identifiable, Codable, Hashable {
    let title: String
    let url: URL
    var source: ComicSourceEntry
    var coverURL: URL?
    var author: String?
    var summary: String?
    var latest: String?
    var id: URL { url }
}

struct ComicDetail {
    let comic: ComicItem
    let chapters: [ComicEpisode]
}

struct ComicEpisode: Identifiable, Hashable {
    let title: String
    let url: URL
    var id: URL { url }
}

struct ComicPageList {
    let images: [URL]
    let referer: URL
}

struct ComicFailure: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

enum ComicCatalog {
    // Interleave each source's own ranking so one large catalog does not fill the entire feed.
    static func merge(_ lists: [[ComicItem]], keyword: String) -> [ComicItem] {
        var items: [ComicItem] = [], seen = Set<String>(), urls = Set<URL>()
        for i in 0..<(lists.map(\.count).max() ?? 0) {
            for list in lists where list.indices.contains(i) {
                let item = list[i]
                let title = item.title.lowercased().filter { !$0.isWhitespace && !$0.isPunctuation }
                let author = item.author?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
                let key = title + "|" + (author.isEmpty ? item.url.path.lowercased() : author)
                guard !seen.contains(key), urls.insert(item.url).inserted else { continue }
                seen.insert(key); items.append(item)
            }
        }
        guard !keyword.isEmpty else { return items }
        let exact = items.filter { $0.title.caseInsensitiveCompare(keyword) == .orderedSame }
        return exact + items.filter { $0.title.caseInsensitiveCompare(keyword) != .orderedSame }
    }

    static let userAgent = "Mozilla/5.0 (Linux; Android 13; Pixel 5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    static func url(_ path: String, base: URL, query: [URLQueryItem] = []) throws -> URL {
        guard let url = URL(string: path, relativeTo: base)?.absoluteURL,
              var parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { throw URLError(.badURL) }
        if !query.isEmpty { parts.queryItems = query }
        guard let result = parts.url else { throw URLError(.badURL) }
        return result
    }

    static func data(_ url: URL, referer: URL, headers: [String: String] = [:]) async throws -> Data {
        var req = URLRequest(url: url, timeoutInterval: 14)
        req.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8", forHTTPHeaderField: "Accept")
        req.setValue("zh-CN,zh;q=0.9,en;q=0.8", forHTTPHeaderField: "Accept-Language")
        req.setValue(referer.absoluteString, forHTTPHeaderField: "Referer")
        for (name, value) in headers { req.setValue(value, forHTTPHeaderField: name) }
        let (data, response) = try await ReaderNetwork.session.data(for: req)
        guard let response = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        guard (200..<300).contains(response.statusCode) else { throw ComicFailure("\(url.host ?? "源站") 返回 HTTP \(response.statusCode)") }
        return data
    }

    private static func html(_ url: URL, referer: URL) async throws -> String {
        let data = try await data(url, referer: referer)
        guard let text = String(data: data, encoding: .utf8) else { throw ComicFailure("源站页面编码无法识别") }
        if text.contains("<title>Just a moment") { throw ComicFailure("源站要求网页验证") }
        return text
    }

    private static func candidateBases(for source: ComicSourceEntry) -> [URL] {
        switch source {
        case .baozi:
            return ["cn.webmota.com", "cn.baozimh.com", "www.baozimh.com", "cn.dzmanga.com"]
                .compactMap { URL(string: "https://\($0)/") }
        case .manhuagui:
            return ["m.manhuagui.com", "www.manhuagui.com"]
                .compactMap { URL(string: "https://\($0)/") }
        default:
            return [source.base]
        }
    }

    private static func sameSite(_ a: URL, _ b: URL) -> Bool {
        guard let ha = a.host?.lowercased(), let hb = b.host?.lowercased() else { return false }
        if ha == hb { return true }
        let pa = ha.split(separator: ".").suffix(2).joined(separator: ".")
        let pb = hb.split(separator: ".").suffix(2).joined(separator: ".")
        return !pa.isEmpty && pa == pb
    }

    static func list(_ source: ComicSourceEntry, keyword: String) async throws -> [ComicItem] {
        if source == .jm { return try await JMService.list(keyword) }
        if case let .rule(rule, base) = source {
            guard !keyword.isEmpty else { return [] }
            let results = try await RuleEngine(source: rule).search(keyword: keyword)
            var seen = Set<URL>()
            return results.compactMap { book in
                guard let url = webURL(book.url.absoluteString, base: base), seen.insert(url).inserted else { return nil }
                return ComicItem(title: book.title, url: url, source: source, coverURL: book.coverURL, author: book.author, summary: book.intro)
            }
        }
        var lastError: Error?
        for base in candidateBases(for: source) {
            do {
                let items = try await listFromBase(source, base: base, keyword: keyword)
                if !items.isEmpty { return items }
            } catch {
                lastError = error
            }
        }
        if let lastError { throw lastError }
        if keyword.isEmpty { throw ComicFailure("未能读取\(source.name)的作品列表") }
        return []
    }

    private static func listFromBase(_ source: ComicSourceEntry, base: URL, keyword: String) async throws -> [ComicItem] {
        let target: URL
        switch source {
        case .baozi:
            target = try url(keyword.isEmpty ? "/classify" : "/search", base: base, query: keyword.isEmpty ? [] : [.init(name: "q", value: keyword)])
        case .manhuagui:
            let encoded = keyword.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
            target = try url(keyword.isEmpty ? "/update/" : "/s/\(encoded).html", base: base)
        default:
            if !keyword.isEmpty {
                let endpoint = try url("/search.ashx", base: base, query: [.init(name: "t", value: keyword), .init(name: "language", value: "1"), .init(name: "isremovehtml", value: "1")])
                if let bytes = try? await data(endpoint, referer: base),
                   let rows = try? JSONSerialization.jsonObject(with: bytes) as? [[String: Any]] {
                    var seen = Set<URL>()
                    let results = rows.compactMap { row -> ComicItem? in
                        guard let title = row["Title"] as? String, !title.isEmpty, let path = row["Url"] as? String,
                              let link = webURL(path, base: base), seen.insert(link).inserted else { return nil }
                        return ComicItem(title: title, url: link, source: source, coverURL: webURL(row["Cover"] as? String, base: base), latest: row["LastPartName"] as? String)
                    }
                    if !results.isEmpty { return results }
                }
                try Task.checkCancellation()
            }
            let path = keyword.isEmpty ? (source == .manhuaren ? "/manhua-new/" : "/manhua-list/") : "/search/"
            target = try url(path, base: base, query: keyword.isEmpty ? [] : [.init(name: source == .manhuaren ? "keywords" : "title", value: keyword)])
        }
        let root = MiniHTML.parse(try await html(target, referer: base))
        let anchors = root.select("a")
        var covers: [String: URL] = [:]
        for link in anchors {
            guard let target = webURL(link.attribute("href"), base: base), let image = link.first("img,amp-img"),
                  let cover = imageURL(image, base: base) else { continue }
            covers[target.path] = cover
        }
        let titleLinks = root.select(".manga-list-2-title a")
        let links = titleLinks.isEmpty ? anchors : titleLinks
        var seen = Set<String>()
        var items: [ComicItem] = []
        for a in links {
            guard let link = webURL(a.attribute("href"), base: base),
                  sameSite(link, base) || source == .baozi else { continue }
            let pattern = source == .manhuagui ? #"^/comic/\d+/?$"# : source == .baozi ? #"^/comic/[^/]+/?$"# : #"^/manhua(?:-[^/]+|\d+)/?$"#
            guard link.path.range(of: pattern, options: .regularExpression) != nil else { continue }
            let name = [a.attribute("title"), a.first("h3")?.allText, a.first("img,amp-img")?.attribute("alt"), a.allText]
                .compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }.first { !$0.isEmpty }
            guard let name, seen.insert(link.path).inserted else { continue }
            // Tracking queries vary between home and search. Use the canonical detail URL for progress.
            items.append(ComicItem(title: name, url: try url(link.path, base: base), source: source, coverURL: covers[link.path]))
        }
        if items.isEmpty && keyword.isEmpty { throw ComicFailure("未能读取\(source.name)的作品列表") }
        return items
    }

    static func webURL(_ value: String?, base: URL) -> URL? {
        guard let value, !value.isEmpty, let url = URL(string: value, relativeTo: base)?.absoluteURL,
              ["http", "https"].contains(url.scheme?.lowercased() ?? ""), url.host != nil else { return nil }
        return url
    }

    private static func imageURL(_ image: MiniHTMLNode, base: URL) -> URL? {
        for attr in ["data-original", "data-src", "src", "content"] {
            if let url = webURL(image.attribute(attr), base: base) { return url }
        }
        return nil
    }

    private static func detailCover(_ root: MiniHTMLNode, base: URL) -> URL? {
        guard let image = root.first("meta[property='og:image'], .detail-main-cover img, .hcover img, .comics-detail__cover, img.detail-bar-img") else { return nil }
        return imageURL(image, base: base)
    }

    // DM5-family search suggestions omit artwork. Resolve it only for visible cards.
    static func missingCover(_ comic: ComicItem) async throws -> URL? {
        switch comic.source {
        case .dm5, .speed, .manhuaren:
            let body = try await html(comic.url, referer: comic.source.base)
            return detailCover(MiniHTML.parse(body), base: comic.url)
        default: return nil
        }
    }

    static func detail(_ comic: ComicItem) async throws -> ComicDetail {
        if comic.source == .jm { return try await JMService.detail(comic) }
        var full = comic
        if case let .rule(rule, _) = comic.source {
            let detail = try await RuleEngine(source: rule).detail(bookURL: comic.url)
            let chapters = detail.chapters.compactMap { chapter -> ComicEpisode? in
                guard let url = webURL(chapter.url.absoluteString, base: comic.url) else { return nil }
                return ComicEpisode(title: chapter.title, url: url)
            }
            guard !chapters.isEmpty else { throw ComicFailure("此源的目录规则没有匹配到章节") }
            full.coverURL = detail.coverURL ?? full.coverURL
            if !detail.intro.isEmpty { full.summary = detail.intro }
            if !detail.author.isEmpty { full.author = detail.author }
            return ComicDetail(comic: full, chapters: chapters)
        }
        let body = try await html(comic.url, referer: comic.source.base)
        let root = MiniHTML.parse(body)
        full.coverURL = full.coverURL ?? detailCover(root, base: comic.url)
        full.author = root.first(".detail-main-info-author a, .comics-detail__author")?.allText.trimmingCharacters(in: .whitespacesAndNewlines) ?? full.author
        full.summary = root.first(".detail-desc, .comics-detail__desc, #intro-all, .book-intro")?.allText.trimmingCharacters(in: .whitespacesAndNewlines)
            ?? root.first("meta[name=description],meta[name=Description]")?.attribute("content") ?? full.summary
        // Baozi redirects older slugs; chapter links use the canonical slug from the detail page.
        let canonical = webURL(root.first("link[rel=canonical]")?.attribute("href"), base: comic.url)
        let slug = (canonical?.host == comic.url.host ? canonical : nil)?.lastPathComponent ?? comic.url.lastPathComponent
        var nodes: [MiniHTMLNode]
        switch comic.source {
        case .manhuagui:
            nodes = root.select("a")
            if let packed = root.first("#__VIEWSTATE")?.attribute("value"),
               let extra = try? payloadFunction("unzipComicText", packed)?.toString() {
                nodes += MiniHTML.parse(extra).select("a")
            }
        case .baozi:
            let directory = root.first("#chapter-items")
            nodes = (directory?.select("a") ?? []) + root.select("a")
        default:
            nodes = root.select(".detail-list-select a, .detail-list-2 a, a.chapteritem, a.detail-list-title")
        }
        var seen = Set<URL>()
        var chapters: [ComicEpisode] = []
        for node in nodes {
            guard var link = webURL(node.attribute("href"), base: comic.url), link.host == comic.url.host else { continue }
            switch comic.source {
            case .manhuagui:
                guard link.deletingLastPathComponent().pathComponents == comic.url.pathComponents,
                      link.lastPathComponent.range(of: #"^\d+\.html$"#, options: .regularExpression) != nil else { continue }
            case .baozi:
                if link.path == "/user/page_direct" {
                    let q = URLComponents(url: link, resolvingAgainstBaseURL: false)?.queryItems ?? []
                    func value(_ key: String) -> String? { q.first { $0.name == key }?.value }
                    guard value("comic_id") == slug, let ch = Int(value("chapter_slot") ?? "") else { continue }
                    link = try url("/comic/chapter/\(slug)/\(Int(value("section_slot") ?? "") ?? 0)_\(ch).html", base: comic.url)
                }
                guard link.path.hasPrefix("/comic/chapter/\(slug)/") else { continue }
            default:
                guard link.path.range(of: #"^/(?:[mt]\d+|ch[\w-]+|vol[\w-]+)/?$"#, options: .regularExpression) != nil else { continue }
            }
            guard seen.insert(link).inserted else { continue }
            let title = node.allText.trimmingCharacters(in: .whitespacesAndNewlines)
            chapters.append(ComicEpisode(title: title.isEmpty ? node.attribute("title") ?? link.lastPathComponent : title, url: link))
        }
        guard !chapters.isEmpty else { throw ComicFailure("源站没有返回可读的章节目录") }
        if comic.source == .baozi {
            return ComicDetail(comic: full, chapters: chapters.sorted { $0.url.lastPathComponent.localizedStandardCompare($1.url.lastPathComponent) == .orderedAscending })
        }
        return ComicDetail(comic: full, chapters: chapters.reversed())
    }

    static func pages(_ episode: ComicEpisode, comic: ComicItem) async throws -> ComicPageList {
        if comic.source == .jm { return try await JMService.pages(episode) }
        let body = try await html(episode.url, referer: comic.url)
        if case let .rule(rule, _) = comic.source, let expression = rule.content?.images, let at = expression.lastIndex(of: "@") {
            let selector = String(expression[..<at]), attr = String(expression[expression.index(after: at)...])
            let urls = MiniHTML.parse(body).select(selector).compactMap { webURL($0.attribute(attr), base: episode.url) }
            guard !urls.isEmpty else { throw ComicFailure("此源的图片规则没有匹配到页面") }
            return ComicPageList(images: urls, referer: episode.url)
        }
        if comic.source == .baozi { return try await baoziPages(body, episode: episode) }
        let paths = try payloadFunction("comicImagePaths", body)?.toArray() as? [String] ?? []
        let images = paths.compactMap { webURL($0, base: episode.url) }
        guard !images.isEmpty else { throw ComicFailure("未能从本话解析出图片") }
        return ComicPageList(images: images, referer: episode.url)
    }

    private static func baoziPages(_ first: String, episode: ComicEpisode) async throws -> ComicPageList {
        var body = first, current = episode.url
        var visited = Set<URL>(), seen = Set<URL>(), images: [URL] = []
        while visited.insert(current).inserted {
            let root = MiniHTML.parse(body)
            var paths = root.select("img,amp-img").compactMap { node -> String? in
                if node.attribute("width") == "1" && node.attribute("height") == "1" { return nil }
                return node.attribute("data-src") ?? node.attribute("src")
            }
            if let embedded = try payloadFunction("baoziStateImages", body)?.toArray() as? [String], !embedded.isEmpty { paths = embedded + paths }
            for path in paths {
                guard let url = webURL(path, base: current), !url.path.contains("/cover/"),
                      url.path.contains("/scomic/") || url.path.contains("/comic/") || url.host?.hasSuffix(".baozicdn.com") == true || url.host?.hasSuffix(".bzcdn.net") == true,
                      seen.insert(url).inserted else { continue }
                images.append(url)
            }
            let next = root.select("a").first { $0.allText.contains("点击进入下一页") || $0.allText.contains("點擊進入下一頁") }
            guard let nextURL = webURL(next?.attribute("href"), base: current), nextURL.host == current.host, !visited.contains(nextURL) else { break }
            guard visited.count < 40 else { throw ComicFailure("本话分页过多，无法完整读取") }
            body = try await html(nextURL, referer: current)
            current = nextURL
        }
        guard !images.isEmpty else { throw ComicFailure("本话没有可读取的图片") }
        return ComicPageList(images: images, referer: URL(string: "https://www.baozimh.com/")!)
    }

    private static let decoderScript = Bundle.main.url(forResource: "ComicPayload", withExtension: "js").flatMap { try? String(contentsOf: $0, encoding: .utf8) }

    // Only our bundled parser is executed. Remote HTML and packed dictionaries are input strings.
    private static func payloadFunction(_ name: String, _ input: String) throws -> JSValue? {
        guard let script = decoderScript, let js = JSContext() else { throw ComicFailure("缺少漫画解析器") }
        js.evaluateScript(script)
        let value = js.objectForKeyedSubscript(name)?.call(withArguments: [input])
        guard js.exception == nil else { throw ComicFailure("章节图片数据格式不受支持") }
        return value
    }
}
