import Foundation

/// Executes RuleSource definitions over the network using MiniHTML for parsing.
/// Mirrors the Android Rules.kt subset: `selector@field`, `||` fallback,
/// `##regex##replacement`, text/html/href/src/absUrl field extraction and
/// relative URL resolution.
struct RuleEngine {
    let source: RuleSource
    var timeout: TimeInterval = 15
    var proxy = ProxyConfiguration()
    var session = ReaderNetwork.session

    private static let userAgents = [
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
    ]

    private func request(_ url: URL, method: String = "GET", body: Data? = nil) async throws -> String {
        var req = URLRequest(url: url)
        req.httpMethod = method
        if let body {
            req.httpBody = body
            req.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        }
        req.timeoutInterval = timeout
        req.setValue(Self.userAgents[0], forHTTPHeaderField: "User-Agent")
        let (data, response) = try await session.data(for: req)
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
            throw URLError(.badServerResponse)
        }
        // Honor charset if declared; default to UTF-8.
        if let charset = (http.value(forHTTPHeaderField: "Content-Type") ?? "")
            .split(separator: ";").map({ $0.trimmingCharacters(in: .whitespaces).lowercased() })
            .first(where: { $0.hasPrefix("charset=") }) {
            let name = String(charset.dropFirst("charset=".count))
            let encoding = CFStringConvertIANACharSetNameToEncoding(name as CFString)
            if encoding != kCFStringEncodingInvalidId,
               let decoded = String(data: data, encoding: String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(encoding))) {
                return decoded
            }
        }
        if let utf8 = String(data: data, encoding: .utf8) { return utf8 }
        let gb = CFStringConvertIANACharSetNameToEncoding("GB18030" as CFString)
        return String(data: data, encoding: .init(rawValue: CFStringConvertEncodingToNSStringEncoding(gb))) ?? String(decoding: data, as: UTF8.self)
    }

    private func resolve(_ raw: String, relativeTo base: URL) -> URL? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        if let url = URL(string: trimmed), url.scheme != nil { return url }
        return URL(string: trimmed, relativeTo: base)?.absoluteURL
    }

    // MARK: - Expression evaluation

    /// Evaluates an expression like `.booklist a@href##/ads/##` against a node tree.
    static func evaluate(expression: String, on node: MiniHTMLNode, base: URL?) -> String {
        let expr = expression.trimmingCharacters(in: .whitespaces)
        if expr.contains("||") {
            for alternative in splitAlternatives(expr) {
                let value = evaluate(expression: alternative, on: node, base: base)
                if !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return value }
            }
            return ""
        }
        // ##regex##replacement rewrite
        if let range = expr.range(of: "##") {
            let head = String(expr[..<range.lowerBound])
            let rest = String(expr[range.upperBound...])
            var pattern = rest
            var replacement = ""
            if let r2 = rest.range(of: "##") {
                pattern = String(rest[..<r2.lowerBound])
                replacement = String(rest[r2.upperBound...])
            }
            if let first = evaluateSelector(head, on: node, base: base) {
                return first.replacingOccurrences(of: pattern, with: replacement, options: .regularExpression)
            }
            return ""
        }
        return evaluateSelector(expr, on: node, base: base) ?? ""
    }

    private static func evaluateSelector(_ expr: String, on node: MiniHTMLNode, base: URL?) -> String? {
        // `||` fallback chain
        for alternative in splitAlternatives(expr) {
            if let value = evaluateSingle(alternative, on: node, base: base),
               !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                return value
            }
        }
        return nil
    }

    private static func splitAlternatives(_ expr: String) -> [String] {
        var parts: [String] = []
        var current = ""
        var i = expr.startIndex
        while i < expr.endIndex {
            if expr[i] == "|", expr.index(after: i) < expr.endIndex, expr[expr.index(after: i)] == "|" {
                parts.append(current)
                current = ""
                i = expr.index(i, offsetBy: 2)
            } else {
                current.append(expr[i])
                i = expr.index(after: i)
            }
        }
        parts.append(current)
        return parts
    }

    private static func evaluateSingle(_ expr: String, on node: MiniHTMLNode, base: URL?) -> String? {
        let trimmed = expr.trimmingCharacters(in: .whitespaces)
        guard !trimmed.isEmpty else { return nil }
        let (selector, field) = splitAtField(trimmed)
        let effectiveSelector = selector.trimmingCharacters(in: .whitespaces)
        let target = effectiveSelector.isEmpty ? node : node.first(effectiveSelector)
        guard let target else { return nil }
        return extractField(target, field: field, base: base)
    }

    private static func splitAtField(_ expr: String) -> (String, String) {
        guard let at = expr.lastIndex(of: "@") else { return (expr, "text") }
        // "@field" must follow a selector; a lone "@" means root text.
        let field = String(expr[expr.index(after: at)...]).lowercased()
        if field.isEmpty { return (String(expr[..<at]), "text") }
        return (String(expr[..<at]), field)
    }

    private static func extractField(_ node: MiniHTMLNode, field: String, base: URL?) -> String? {
        switch field {
        case "text", "texts":
            return node.allText.trimmingCharacters(in: .whitespacesAndNewlines)
        case "html":
            return innerHTML(node)
        case "outer":
            return outerHTML(node)
        case "own":
            return node.ownText.trimmingCharacters(in: .whitespacesAndNewlines)
        case "href", "src", "absurl":
            guard let raw = node.attribute(field == "absurl" ? "href" : field) else { return nil }
            guard let base else { return raw }
            return resolveURL(raw, base: base)
        default:
            return node.attribute(field)
        }
    }

    private static func resolveURL(_ raw: String, base: URL) -> String {
        if let url = URL(string: raw.trimmingCharacters(in: .whitespaces)), url.scheme != nil { return url.absoluteString }
        return URL(string: raw.trimmingCharacters(in: .whitespaces), relativeTo: base)?.absoluteURL.absoluteString ?? raw
    }

    private static func innerHTML(_ node: MiniHTMLNode) -> String {
        node.children.map { render($0) }.joined()
    }

    private static func outerHTML(_ node: MiniHTMLNode) -> String { render(node) }

    private static func render(_ node: MiniHTMLNode) -> String {
        if node.tag == "#text" { return node.textContent }
        if node.tag == "#document" { return node.children.map { render($0) }.joined() }
        let attrs = node.attributes.map { " \($0.key)=\"\($0.value)\"" }.joined()
        let inner = node.children.map { render($0) }.joined()
        return "<\(node.tag)\(attrs)>\(inner)</\(node.tag)>"
    }

    // MARK: - Operations

    func search(keyword: String) async throws -> [RemoteBook] {
        guard let rule = source.search else { return [] }
        let bases = source.bases.compactMap { raw -> URL? in
            guard let url = URL(string: raw.trimmingCharacters(in: .whitespaces)),
                  url.scheme == "http" || url.scheme == "https",
                  url.host != nil else { return nil }
            return url
        }
        guard !bases.isEmpty else { throw RuleEngineError.badBase }
        let queryAllowed = CharacterSet.urlQueryAllowed.subtracting(CharacterSet(charactersIn: "&=+#%"))
        let encodedKeyword = keyword.addingPercentEncoding(withAllowedCharacters: queryAllowed) ?? keyword
        let templated = rule.url
            .replacingOccurrences(of: "{key}", with: encodedKeyword)
            .replacingOccurrences(of: "{page}", with: "1")
        let bodyTemplate = rule.body
            .replacingOccurrences(of: "{key}", with: encodedKeyword)
            .replacingOccurrences(of: "{page}", with: "1")
        let body = rule.method == "POST" && !bodyTemplate.isEmpty ? Data(bodyTemplate.utf8) : nil
        var attemptedURLs = Set<String>()
        var lastError: Error?
        let site = SiteProxy(rawValue: source.id)
        let routes = site.map { [proxy.base($0)] + bases.filter { $0.host != "esj-proxy.pages.dev" } } ?? bases
        for route in routes {
            try Task.checkCancellation()
            let base = site.map { proxy.canonical(route, site: $0) } ?? route
            guard let url = resolve(templated, relativeTo: route) else { throw RuleEngineError.badURL }
            guard attemptedURLs.insert(url.absoluteString).inserted else { continue }
            do {
                let response = try await request(url, method: rule.method, body: body)
                let results: [RemoteBook]
                if source.id == "sfacg" {
                    results = try sfacgSearchResults(from: response, base: base)
                } else {
                    let dom = MiniHTML.parse(response)
                    let rows = rule.list.isEmpty ? [dom] : dom.select(rule.list)
                    results = rows.prefix(100).compactMap { row in
                        let title = Self.evaluate(expression: rule.fields["title"] ?? "@text", on: row, base: base)
                        let rawURL = Self.evaluate(expression: rule.fields["url"] ?? "a@href", on: row, base: base)
                        guard let bookURL = resolve(rawURL, relativeTo: base), !title.isEmpty else { return nil }
                        let canonicalURL = site.map { proxy.canonical(bookURL, site: $0) } ?? bookURL
                        guard !Self.isFakeOrCategoryBook(title: title, url: canonicalURL) else { return nil }
                        let author = Self.author(on: row, rule: rule.fields["author"], base: base)
                        let intro = rule.fields["intro"].map { Self.evaluate(expression: $0, on: row, base: base) } ?? ""
                        let coverRaw = rule.fields["cover"].map { Self.evaluate(expression: $0, on: row, base: base) } ?? ""
                        return RemoteBook(title: title, author: author.isEmpty ? "未知作者" : author,
                                          url: canonicalURL, sourceName: source.name,
                                          coverURL: coverRaw.isEmpty ? nil : resolve(coverRaw, relativeTo: base),
                                          intro: intro)
                    }
                }
                if !results.isEmpty { return results }
            } catch {
                lastError = error
            }
        }
        if let lastError { throw lastError }
        return []
    }

    private func sfacgSearchResults(from response: String, base: URL) throws -> [RemoteBook] {
        guard let data = response.data(using: .utf8),
              let payload = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let rawNovels = payload["Novels"] else {
            throw RuleEngineError.invalidResponse
        }
        guard let novels = rawNovels as? [[String: Any]] else { return [] }
        return novels.compactMap { novel in
            guard let title = novel["NovelName"] as? String,
                  let idValue = novel["NovelID"],
                  !(idValue is NSNull),
                  let url = URL(string: "/i/\(idValue)/", relativeTo: base)?.absoluteURL else {
                return nil
            }
            let rawCover = novel["NovelCover"] as? String ?? ""
            let coverURL: URL?
            if rawCover.isEmpty {
                coverURL = nil
            } else if let absolute = URL(string: rawCover), absolute.scheme != nil {
                coverURL = absolute
            } else {
                coverURL = URL(string: "https://rs.sfacg.com/web/novel/images/NovelCover/Big/\(rawCover)")
            }
            return RemoteBook(
                title: title,
                author: novel["AuthorName"] as? String ?? "未知作者",
                url: url,
                sourceName: source.name,
                coverURL: coverURL
            )
        }
    }

    private static let categoryNames: Set<String> = [
        "首页", "书库", "书架", "排行", "排行榜", "分类", "完本", "全本", "连载", "最近更新",
        "玄幻", "玄幻小说", "玄幻奇幻", "奇幻", "奇幻小说", "武侠", "武侠小说", "武侠仙侠",
        "仙侠", "仙侠小说", "修真", "修真小说", "都市", "都市小说", "言情", "言情小说",
        "历史", "历史小说", "历史军事", "军事", "军事小说", "科幻", "科幻小说", "科幻灵异",
        "灵异", "灵异小说", "游戏", "游戏小说", "游戏竞技", "竞技", "体育", "悬疑", "悬疑小说",
        "轻小说", "同人", "同人小说", "耽美", "纯爱", "穿越", "重生", "女频", "男频", "其他", "其他小说",
    ]

    private static let categoryPathTokens = [
        "/sort/", "/fenlei/", "/category/", "/type/", "/list/", "/rank/", "/top/", "/shuku/", "/wanben/", "/quanben/",
    ]

    static func isFakeOrCategoryBook(title: String, url: URL) -> Bool {
        let clean = title.trimmingCharacters(in: .whitespacesAndNewlines)
        if clean.isEmpty || categoryNames.contains(clean) { return true }
        let path = url.path.lowercased()
        if categoryPathTokens.contains(where: { path.contains($0) }) { return true }
        return false
    }

    static func author(on node: MiniHTMLNode, rule: String?, base: URL) -> String {
        let fallbacks = ["meta[property='og:novel:author']@content", "meta[name='author']@content", "[itemprop=author]@text", "a[rel=author]@text", ".author@text", "a[href*='/author/']@text"]
        for expr in [rule].compactMap({ $0 }) + fallbacks {
            if let name = Book.knownAuthor(evaluate(expression: expr, on: node, base: base)) { return name }
        }
        return ""
    }

    private func pageHTML(_ url: URL) async throws -> String {
        guard let site = SiteProxy(rawValue: source.id) else { return try await request(url) }
        let routed = proxy.routed(url, site: site)
        do { return try await request(routed) }
        catch { try Task.checkCancellation(); let original = proxy.canonical(url, site: site); guard original != routed else { throw error }; return try await request(original) }
    }

    func detailAuthor(at url: URL) async throws -> String {
        let dom = MiniHTML.parse(try await pageHTML(url))
        return Self.author(on: dom, rule: source.detail?.author, base: url)
    }

    func detail(bookURL: URL) async throws -> RemoteDetail {
        let base = SiteProxy(rawValue: source.id).map { proxy.canonical(bookURL, site: $0) } ?? bookURL
        let html = try await pageHTML(bookURL)
        let dom = MiniHTML.parse(html)
        let rule = source.detail ?? RuleDetail()
        let title = rule.title.isEmpty ? dom.first("h1")?.allText.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            : Self.evaluate(expression: rule.title, on: dom, base: base)
        let author = Self.author(on: dom, rule: rule.author, base: base)
        let intro = rule.intro.isEmpty ? "" : Self.evaluate(expression: rule.intro, on: dom, base: base)
        let coverRaw = rule.cover.isEmpty ? "" : Self.evaluate(expression: rule.cover, on: dom, base: base)
        let coverURL = coverRaw.isEmpty ? nil : resolve(coverRaw, relativeTo: bookURL)
        // TOC may live on the same page or a separate one via toc rule.
        let chapters = try await toc(from: dom, base: base, pageURL: bookURL)
        let metaTitle = dom.first("meta[property='og:novel:book_name']")?.attribute("content")
        return RemoteDetail(title: title.isEmpty ? metaTitle ?? "" : title,
                            author: author,
                            intro: intro,
                            chapters: chapters,
                            coverURL: coverURL)
    }

    private func toc(from dom: MiniHTMLNode, base: URL, pageURL: URL) async throws -> [ChapterSummary] {
        if source.id == "qqreading" {
            return try await qqReadingToc(pageURL: pageURL)
        }
        guard let rule = source.toc else { return [] }
        let selector = rule.list.replacingOccurrences(of: "||", with: ",")
        var rows = dom.select(selector)
        // Follow toc pagination links up to 10 pages when the rule declares `nextPage`.
        if let nextPageExpr = (try? JSONDecoder().decode(RuleTocNext.self, from: Data()))?.nextPage {
            _ = nextPageExpr // placeholder; pagination handled below via attribute scan
        }
        var nextURL: URL? = nil
        let nextNode = dom.select("a").first(where: {
            let text = $0.allText.trimmingCharacters(in: .whitespaces)
            return text == "下一页" || text == "下页" || text == "下一頁"
        })
        if let nextNode, let href = nextNode.attribute("href") {
            nextURL = resolve(href, relativeTo: pageURL)
        }
        var page = 0
        while page < 10, let url = nextURL {
            let html = try await pageHTML(url)
            let nextDom = MiniHTML.parse(html)
            rows += nextDom.select(selector)
            nextURL = nextDom.select("a").first(where: {
                let text = $0.allText.trimmingCharacters(in: .whitespaces)
                return text == "下一页" || text == "下页" || text == "下一頁"
            }).flatMap { $0.attribute("href") }.flatMap { resolve($0, relativeTo: url) }
            page += 1
        }
        var seen = Set<String>()
        var chapters: [ChapterSummary] = []
        for row in rows {
            let name = Self.evaluate(expression: rule.name, on: row, base: base)
            let rawURL = Self.evaluate(expression: rule.url, on: row, base: base)
            guard let url = resolve(rawURL, relativeTo: base), !name.isEmpty else { continue }
            let chapterURL = SiteProxy(rawValue: source.id).map { proxy.canonical(url, site: $0) } ?? url
            guard seen.insert(chapterURL.absoluteString).inserted else { continue }
            chapters.append(ChapterSummary(id: chapters.count, title: name, url: chapterURL))
        }
        return chapters
    }

    private func qqReadingToc(pageURL: URL) async throws -> [ChapterSummary] {
        let digits = pageURL.path.split(separator: "/").last.map(String.init) ?? ""
        guard !digits.isEmpty, digits.allSatisfy(\.isNumber),
              let tocURL = URL(string: "https://book.qq.com/book-chapter/\(digits)") else {
            return []
        }
        let html = try await pageHTML(tocURL)
        let dom = MiniHTML.parse(html)
        let prefix = "https://book.qq.com/book-read/\(digits)/"
        var map: [Int: ChapterSummary] = [:]
        for node in dom.select(".book-dir a.list-a[href]") {
            guard let href = node.attribute("href"),
                  let url = resolve(href, relativeTo: tocURL),
                  url.absoluteString.hasPrefix(prefix),
                  let num = Int(url.absoluteString.dropFirst(prefix.count)) else { continue }
            let name = (node.first(".name")?.allText ?? node.allText).trimmingCharacters(in: .whitespacesAndNewlines)
            if !name.isEmpty {
                map[num] = ChapterSummary(id: num, title: name, url: url)
            }
        }
        return map.keys.sorted().enumerated().compactMap { idx, key in
            guard let item = map[key] else { return nil }
            return ChapterSummary(id: idx, title: item.title, url: item.url)
        }
    }

    func content(chapterURL: URL) async throws -> String {
        let base = chapterURL
        let rule = source.content
        let html = try await pageHTML(chapterURL)
        if source.id == "qqreading", MiniHTML.parse(html).first(".purchase") != nil {
            throw NSError(domain: "Shijuan", code: 402, userInfo: [
                NSLocalizedDescriptionKey: "QQ 阅读仅公开了本章试读，请前往官网继续。"
            ])
        }
        var text: String
        if let rule, !rule.body.isEmpty {
            let dom = MiniHTML.parse(html)
            text = Self.evaluate(expression: rule.body, on: dom, base: base)
            if text.isEmpty { text = dom.first(rule.body.split(separator: "@").first.map(String.init) ?? rule.body)?.allText ?? "" }
        } else {
            let dom = MiniHTML.parse(html)
            // Common content containers fallback.
            let candidate = dom.select("#content, .content, .readcontent, .chapter-content, #chaptercontent").first
            text = Self.innerHTML(candidate ?? dom)
        }
        text = text.replacingOccurrences(of: "(?m)^\\s*[-–—_·*\\s]{4,}\\s*$", with: "", options: .regularExpression)
        return NovelText.plain(text)
    }
}

private struct RuleTocNext: Codable { var nextPage: String? }
