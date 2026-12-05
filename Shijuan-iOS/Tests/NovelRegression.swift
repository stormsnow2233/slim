import Foundation

private final class FixtureProtocol: URLProtocol {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let url = request.url!
        let body: String
        switch (url.host, URLComponents(url: url, resolvingAgainstBaseURL: true)?.percentEncodedPath) {
        case ("esj.example", "/list/"):
            body = "<div class='card-body'><h5 class='card-title'><a href='/detail/1.html'>样书</a></h5></div>"
        case ("esj.example", "/detail/1.html"):
            body = "<h2>样书</h2><ul class='book-detail'><li>类型: 原创</li><li><strong>作者:</strong> <a>Starstreak</a></li></ul><div id='chapterList'><a href='https://www.esjzone.one/forum/1/2.html'>第一章</a></div>"
        case ("esj.example", "/forum/1/2.html"):
            body = "<div class='forum-content'><p>样例正文</p></div>"
        case ("www.biqugese.com", "/search/result.html"):
            body = "<ul class='librarylist'><li><a class='novelname' href='/book/1'>样书</a><div class='info'><a href='/author/1'>在线作者</a></div></li></ul>"
        case ("book.qq.com", "/book-search/%E4%B8%89%E4%BD%93"):
            body = """
            <div class="book-large result-item"><a title="科技帝国从穿越三体开始" href="//book.qq.com/book-detail/55086950" class="wrap"></a></div>
            <div class="book-large result-item"><a title="三体全集（全三册）" href="//book.qq.com/book-detail/695233" class="wrap">
              <h4><span>三</span><span>体</span>全集（全三册）</h4>
              <object><a href="//book.qq.com/book-writer/4695796503318001">刘慈欣</a></object>
            </a></div>
            """
        case ("book.qq.com", "/book-detail/695233"):
            body = "<h1>三体全集（全三册）</h1><a href='/book-writer/4695796503318001'>刘慈欣</a>"
        case ("book.qq.com", "/book-chapter/695233"):
            body = """
            <div class="book-dir">
              <a class="list-a" href="//book.qq.com/book-read/695233/89"><span class="name">第89章</span></a>
              <a class="list-a" href="//book.qq.com/book-read/695233/1"><span class="name">第1章</span></a>
              <a class="list-a" href="//book.qq.com/book-read/695233/89"><span class="name">第89章</span></a>
            </div>
            """
        case ("book.qq.com", "/book-read/695233/1"):
            body = "<div id='article' class='chapter-content'><p>样例公开正文</p></div>"
        case ("book.qq.com", "/book-read/695233/89"):
            body = "<div id='article' class='chapter-content'><p>样例试读</p></div><div class='purchase'></div>"
        case ("novel.snssdk.com", "/api/novel/channel/homepage/search/search/v1/"):
            let query = URLComponents(url: url, resolvingAgainstBaseURL: false)!
            precondition(query.queryItems?.contains(URLQueryItem(name: "aid", value: "1967")) == true)
            precondition(query.queryItems?.contains(URLQueryItem(name: "device_platform", value: "ios")) == true)
            precondition(query.queryItems?.contains(URLQueryItem(name: "offset", value: "0")) == true)
            switch query.queryItems?.first(where: { $0.name == "q" })?.value {
            case "剑来/样书+作者":
                precondition(query.percentEncodedQuery?.contains("%2B") == true)
                body = #"""
                {"code":0,"data":{"ret_data":[
                    {"book_id":"7654553567902043161","title":"剑来","author":"样例作者","abstract":"样例简介","thumb_url":"https://p6-tt.bytecdn.cn/novel-pic/cover.image","genre":"6"},
                    {"book_id":7654553567902043161,"title":"重复结果","genre":6},
                    {"book_id":"7654553567902043162","title":"有声版","genre":"4"},
                    {"book_id":"7654553567902043163","title":"空白简介","abstract":null,"genre":0},
                    {"book_id":"7654553567902043164","title":"短篇","genre":"8"},
                    {"book_id":"not-an-id","title":"无效结果","genre":0}
                ]}}
                """#
            case "没有结果": body = #"{"code":0,"data":{"ret_data":[]}}"#
            case "暂不可用": body = #"{"code":0,"data":null}"#
            default: preconditionFailure("Unexpected Fanqie search URL: \(url)")
            }
        case ("fanqienovel.com", "/page/7654553567902043161"):
            body = #"<script>window.__INITIAL_STATE__ = {"page":{"bookId":7654553567902043161,"bookName":"剑来","author":"样例作者","abstract":"样例简介","chapterTotal":3}};</script>"#
        case ("fanqienovel.com", "/api/reader/directory/detail"):
            precondition(url.query == "bookId=7654553567902043161")
            body = #"""
            {"code":0,"data":{"chapterListWithVolume":[[
                {"itemId":"7654773729108446232","title":"第一章","needPay":0,"isChapterLock":false},
                {"itemId":"7654773729108446233","title":"第二章","needPay":0,"isChapterLock":true}], [
                {"itemId":"7654773729108446234","title":"第三章","needPay":0,"isChapterLock":false},
                {"itemId":"7654773729108446232","title":"第一章","needPay":0,"isChapterLock":false}
            ]]}}
            """#
        case ("fanqienovel.com", "/reader/7654773729108446232"):
            body = #"<style>@font-face{src:url(dc027189e0ba4cd.woff2)}</style><script>window.__INITIAL_STATE__ = {"reader":{"chapterData":{"itemId":7654773729108446232,"isChapterLock":"False","content":"<?xml version='1.0'?><html><head><title>章节标题</title></head><body><p>\uE4DE段</p><p>第二段：&lt; &amp; &gt;</p></body></html>"}}};</script>"#
        case ("fanqienovel.com", "/reader/7654773729108446233"):
            body = #"<script>window.__INITIAL_STATE__ = {"reader":{"chapterData":{"itemId":"7654773729108446233","needPay":"0","isChapterLock":"True","content":"试读不应缓存"}}};</script>"#
        case ("fanqienovel.com", "/reader/7654773729108446234"):
            body = #"<script>window.__INITIAL_STATE__ = {"reader":{"chapterData":{"itemId":"7654773729108446234","isChapterLock":"False","content":"尚未识别的字体\uE4DE"}}};</script>"#
        default: client?.urlProtocol(self, didFailWithError: URLError(.badURL, userInfo: [NSURLErrorFailingURLStringErrorKey: url.absoluteString])); return
        }
        let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8)); client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

@main struct NovelRegression {
    static func main() async throws {
        let rules = try JSONDecoder().decode([RuleSource].self, from: Data(contentsOf: URL(fileURLWithPath: "Shijuan/Resources/builtin_rules.json")))
        let qqRule = rules.first { $0.id == "qqreading" }!
        if CommandLine.arguments.contains("--qq-live") {
            try await checkQQReading(RuleEngine(source: qqRule), expectedChapters: 89)
            return
        }
        if CommandLine.arguments.contains("--fanqie-live") {
            try await checkFanqieLive()
            return
        }
        let dom = MiniHTML.parse("<article><p>第一段</p><p>第二段<br>换行</p></article>")
        let fragment = RuleEngine.evaluate(expression: "article@html", on: dom, base: nil)
        precondition(NovelText.plain(fragment) == "第一段\n第二段\n换行")
        let escaped = "甲&amp;lt;/p&amp;gt;&amp;lt;p&amp;gt;乙"
        let payload = try JSONSerialization.data(withJSONObject: ["data": ["html": escaped]])
        let body = try RemoteCatalog.decodeContent(payload)
        precondition(body == "甲\n乙")
        precondition(NovelText.plain("甲&#60;/p&#62;&#60;p&#62;乙") == body)
        precondition(NovelText.plain("2 < 3，<山名>，A &amp; B") == "2 < 3，<山名>，A & B")

        let uuid = UUID()
        let oldRecord: [String: Any] = ["id": uuid.uuidString, "title": "原来的书名", "author": "原作者",
            "progress": 0.5, "isDownloaded": true, "sourceName": "样例", "intro": "简介", "isImported": false,
            "currentChapterID": 36, "chapters": [["id": 36, "title": "第二章", "content": escaped, "isCached": true]]]
        var book = try JSONDecoder().decode(Book.self, from: JSONSerialization.data(withJSONObject: oldRecord))
        precondition(book.onShelf && book.id == uuid && book.currentChapterID == 36)
        let missing = try JSONDecoder().decode(RemoteDetail.self, from: Data(#"{"data":{"chapters":[]}}"#.utf8))
        for title in [missing.title, " 未命名 ", "  "] {
            book.mergeMetadata(title: title, author: "未知作者", intro: "", cover: nil)
            precondition(book.title == "原来的书名" && book.author == "原作者")
        }
        book.isShelved = false
        let reopened = try JSONDecoder().decode(Book.self, from: JSONEncoder().encode(book))
        precondition(!reopened.onShelf && reopened.id == uuid && reopened.currentChapterID == 36)
        precondition(NovelText.plain(reopened.chapters[0].content) == body)
        precondition(reopened.chapters[0].isLocked == nil)
        let oldProxy = Data(#"{"wenku8BaseURL":"https://wenku8-proxy.pages.dev","customBaseURL":"https://catalog.example/api"}"#.utf8)
        var proxy = try JSONDecoder().decode(ProxyConfiguration.self, from: oldProxy)
        proxy.migrateDeprecatedDefaults()
        for site in SiteProxy.allCases { precondition(proxy.base(site) == site.standard) }
        proxy.setBase(URL(string: "https://esj.example")!, for: .esjzone)
        let restored = try JSONDecoder().decode(ProxyConfiguration.self, from: JSONEncoder().encode(proxy))
        precondition(restored.customBaseURL == "https://catalog.example/api" && restored.base(.esjzone).host == "esj.example")
        for site in [SiteProxy.wenku8, .zlib, .jm] { precondition(restored.base(site) == site.standard) }
        let oldURL = URL(string: "https://esj-proxy.pages.dev/forum/1/2.html?q=%2B#page")!
        precondition(restored.routed(oldURL, site: .esjzone).absoluteString == "https://esj.example/forum/1/2.html?q=%2B#page")
        let savedZLibraryURL = URL(string: "https://zlib-proxy-bs3.pages.dev/book/123/hash")!
        precondition(restored.canonical(savedZLibraryURL, site: .zlib).absoluteString == "https://z-library.sk/book/123/hash")

        let config = URLSessionConfiguration.ephemeral; config.protocolClasses = [FixtureProtocol.self]
        let session = URLSession(configuration: config)
        try await checkQQReading(RuleEngine(source: qqRule, session: session), expectedChapters: 2)
        try await checkFanqie(session)
        let esj = RuleEngine(source: rules.first { $0.id == "esjzone" }!, proxy: restored, session: session)
        let cards = try await esj.search(keyword: "样书")
        precondition(cards.count == 1 && Book.knownAuthor(cards[0].author) == nil && cards[0].url.host == "www.esjzone.one")
        let writer = try await esj.detailAuthor(at: cards[0].url)
        let info = try await esj.detail(bookURL: cards[0].url)
        precondition(writer == "Starstreak" && info.author == writer && info.chapters.count == 1)
        let chapter = try await esj.content(chapterURL: info.chapters[0].url)
        precondition(chapter == "样例正文")
        let other = RuleEngine(source: rules.first { $0.id == "biqugese" }!, proxy: restored, session: session)
        let rows = try await other.search(keyword: "样书")
        precondition(rows.count == 1 && rows[0].author == "在线作者" && rows[0].title == cards[0].title)
        book.author = "未知作者"; book.fillSearchMetadata(from: rows[0]); book.fillSearchMetadata(from: cards[0])
        precondition(book.author == "在线作者" && book.id == uuid && book.chapters[0].isCached && book.currentChapterID == 36)
        let custom = try JSONDecoder().decode(RemoteBook.self, from: Data(#"{"title":"书","author":"未知作者","writers":[],"authors":["甲","乙"],"url":"/1"}"#.utf8))
        precondition(custom.author == "甲、乙")
        precondition(RuleEngine.isFakeOrCategoryBook(title: "武侠小说", url: URL(string: "https://example.com/sort/3/1.html")!))
        precondition(RuleEngine.isFakeOrCategoryBook(title: "言情小说", url: URL(string: "https://example.com/fenlei/2.html")!))
        precondition(!RuleEngine.isFakeOrCategoryBook(title: "凡人修仙传", url: URL(string: "https://example.com/book/1234.html")!))
        checkPagePosition(bookID: uuid)
        print("Passed: online card author, ESJ detail author, proxied directory and content, proxy migration/isolation/round trip, later and missing authors")
        print("Passed: rule HTML, escaped proxy and legacy bodies, literal text, title merge, bookshelf and progress round trip")
    }

    private static func checkFanqie(_ session: URLSession) async throws {
        let catalog = FanqieCatalog(session: session, glyphs: try fanqieGlyphs())
        let books = try await catalog.search(keyword: " 剑来/样书+作者 ")
        guard let book = books.first else { throw URLError(.resourceUnavailable) }
        precondition(books.map(\.title) == ["剑来", "空白简介", "短篇"])
        precondition(book.url.absoluteString == "https://fanqienovel.com/page/7654553567902043161")
        precondition(book.title == "剑来" && book.author == "样例作者" && book.intro == "样例简介")
        precondition(book.sourceName == FanqieCatalog.name && book.coverURL?.host == "p6-tt.bytecdn.cn")
        let pasted = try await catalog.search(keyword: "https://www.fanqienovel.com/page/7654553567902043161?enter_from=search")
        precondition(pasted.map(\.url) == [book.url])
        let empty = try await catalog.search(keyword: "没有结果")
        precondition(empty.isEmpty)
        do {
            _ = try await catalog.search(keyword: "暂不可用")
            preconditionFailure("Fanqie accepted an unavailable search as a successful empty result")
        } catch FanqieCatalog.Failure.searchUnavailable {}
        let detail = try await catalog.detail(bookURL: book.url)
        precondition(detail.chapters.map(\.title) == ["第一章", "第二章", "第三章"])
        precondition(detail.chapters.map(\.isLocked) == [false, true, false])
        let chapters = detail.chapters.map { Chapter(id: $0.id, title: $0.title, url: $0.url, isLocked: $0.isLocked) }
        precondition(chapters.filter(\.needsCache).map(\.title) == ["第一章", "第三章"])
        let stored = try JSONDecoder().decode([Chapter].self, from: JSONEncoder().encode(chapters))
        precondition(stored == chapters)
        let body = try await catalog.content(chapterURL: detail.chapters[0].url)
        precondition(body == "一段\n第二段：< & >")
        do {
            _ = try await catalog.content(chapterURL: detail.chapters[1].url)
            preconditionFailure("Fanqie accepted a locked chapter as full text")
        } catch FanqieCatalog.Failure.locked {}
        do {
            _ = try await catalog.content(chapterURL: detail.chapters[2].url)
            preconditionFailure("Fanqie accepted an undecoded chapter")
        } catch FanqieCatalog.Failure.unsupportedFont {}
        print("Passed: Fanqie keyword encoding, written-work results, empty/error responses, URL import, directory, glyph mapping, and chapter access")
    }

    private static func fanqieGlyphs() throws -> [String: String] {
        let url = URL(fileURLWithPath: "Shijuan/Resources/fanqie-dc027189e0ba4cd.json")
        let map = try JSONDecoder().decode([String: String].self, from: Data(contentsOf: url))
        precondition(map.count == 362)
        return map
    }

    private static func checkFanqieLive() async throws {
        let catalog = FanqieCatalog(glyphs: try fanqieGlyphs())
        let sampleID = "7654553567902043161"
        let authorID = "7143038691944959011"
        let expected = [("剑来：我有无敌剑神系统", sampleID), ("十日终焉", authorID), ("杀虫队队员", authorID)]
        var books: [RemoteBook] = []
        for (keyword, id) in expected {
            let matches = try await catalog.search(keyword: keyword)
            guard let book = matches.first(where: { $0.url.lastPathComponent == id }) else {
                print("Fanqie live search \(keyword): missing expected book \(id) among \(matches.count) results")
                throw URLError(.resourceUnavailable)
            }
            precondition(!book.title.isEmpty && !book.author.isEmpty)
            print("Passed: Fanqie live search \(keyword) → \(book.title) / \(book.author) [\(matches.count) results]")
            books.append(book)
        }
        let detail = try await catalog.detail(bookURL: books[0].url)
        guard let first = detail.chapters.first, let locked = detail.chapters.first(where: { $0.isLocked == true }) else { throw URLError(.resourceUnavailable) }
        let body = try await catalog.content(chapterURL: first.url)
        precondition(body.contains("东原王国，汉阳郡，云华宗。"))
        do {
            _ = try await catalog.content(chapterURL: locked.url)
            preconditionFailure("Fanqie accepted a locked chapter as full text")
        } catch FanqieCatalog.Failure.locked {}
        print("Passed: Fanqie live search to detail, \(detail.chapters.count) chapters, decoded public text and locked chapter")
    }

    private static func checkQQReading(_ engine: RuleEngine, expectedChapters: Int) async throws {
        let keyword = "三体"
        let bookURL = URL(string: "https://book.qq.com/book-detail/695233")!
        let results = try await engine.search(keyword: keyword)
        print("QQ 阅读 search: \(results.count) results")
        guard let book = results.first(where: { $0.url == bookURL }) else { throw URLError(.resourceUnavailable) }
        precondition(book.title == "三体全集（全三册）" && book.author == "刘慈欣")
        let related = Book.searchTitleKey("科技帝国从穿越三体开始")
        let published = Book.searchTitleKey(book.title)
        precondition(Book.searchTitleRank(published, keyword: keyword) < Book.searchTitleRank(related, keyword: keyword))
        precondition(Book.searchTitleRank(Book.searchTitleKey("《三体》"), keyword: keyword) < Book.searchTitleRank(published, keyword: keyword))

        let detail = try await engine.detail(bookURL: bookURL)
        precondition(detail.chapters.count == expectedChapters)
        let first = detail.chapters.first!.url
        let last = detail.chapters.last!.url
        precondition(first.lastPathComponent == "1" && last.lastPathComponent == "89")
        let publicText = try await engine.content(chapterURL: first)
        precondition(!publicText.isEmpty)
        do {
            _ = try await engine.content(chapterURL: last)
            preconditionFailure("QQ 阅读 subscription chapter was accepted as full text")
        } catch RuleEngineError.qqReadingSubscriptionRequired {
            print("Passed: QQ 阅读 三体 (\(expectedChapters) chapters), public text, subscription gate")
        }
    }

    private static func checkPagePosition(bookID: UUID) {
        let suite = "novel-regression-\(bookID.uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }

        let position = NovelPagePosition(bookID: bookID, chapterID: 36, defaults: defaults)
        let pages = [NSRange(location: 0, length: 100), NSRange(location: 100, length: 120)]
        defaults.set(1, forKey: "novel.page.\(bookID.uuidString).36")
        let legacy = position.resolve(in: pages, keeping: nil)
        precondition(legacy?.page == 1 && legacy?.offset == 100)

        let resized = [NSRange(location: 0, length: 60), NSRange(location: 60, length: 80), NSRange(location: 140, length: 80)]
        let sameText = position.resolve(in: resized, keeping: legacy?.offset)
        precondition(sameText?.page == 1 && sameText?.offset == 100)
        position.save(page: 1, offset: 100)
        let reopened = position.resolve(in: [NSRange(location: 0, length: 220)], keeping: nil)
        precondition(reopened?.page == 0 && reopened?.offset == 100)
        let shortened = position.resolve(in: [NSRange(location: 0, length: 50)], keeping: nil)
        precondition(shortened?.page == 0 && shortened?.offset == 49)
        let next = NovelPagePosition(bookID: bookID, chapterID: 37, defaults: defaults)
        precondition(next.resolve(in: pages, keeping: nil)?.offset == 0)
        precondition(position.resolve(in: [], keeping: nil) == nil)
        print("Passed: legacy page migration, position after repagination/reopening, and chapter isolation")
    }
}
