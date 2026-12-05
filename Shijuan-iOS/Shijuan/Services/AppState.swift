import SwiftUI
import BackgroundTasks
import PDFKit
import UserNotifications

@MainActor
final class AppState: ObservableObject {
    @Published var books: [Book] { didSet { persist() } }
    @Published var searchText = ""
    @Published private(set) var remoteResults: [Book] = []
    @Published private(set) var searched = ""
    private var searchTask: Task<Void, Never>?
    @Published private(set) var isSearching = false
    @Published var searchError: String?
    @Published var proxy: ProxyConfiguration { didSet { persistProxy() } }
    @Published var zlibEnabled = UserDefaults.standard.object(forKey: "source.zlib.enabled") as? Bool ?? true {
        didSet { UserDefaults.standard.set(zlibEnabled, forKey: "source.zlib.enabled") }
    }
    @Published var fanqieBaseURL = UserDefaults.standard.string(forKey: "source.fanqie.url").flatMap(FanqieCatalog.serverURL) {
        didSet { UserDefaults.standard.set(fanqieBaseURL?.absoluteString, forKey: "source.fanqie.url") }
    }
    @Published var fanqieEnabled = UserDefaults.standard.object(forKey: "source.fanqie.enabled") as? Bool ?? true {
        didSet { UserDefaults.standard.set(fanqieEnabled, forKey: "source.fanqie.enabled") }
    }
    @Published private(set) var fanqieSearchError: String?
    private var authorAttempts = Set<UUID>()
    private var cacheRevision = 0
    @Published var sources: [SourceDescriptor] { didSet { persistSources() } }
    @Published var ruleSources: [RuleSource] { didSet { persistRuleSources() } }

    private let storageKey = "shijuan.ios.books.v2"
    private let proxyKey = "shijuan.ios.proxy.v1"
    private let sourcesKey = "shijuan.ios.sources.v1"
    private let ruleSourcesKey = "shijuan.ios.ruleSources.v1"

    private static func loadBuiltinRuleSources() -> [RuleSource] {
        guard let url = Bundle.main.url(forResource: "builtin_rules", withExtension: "json") else {
            NSLog("Bundled novel source rules are missing.")
            return []
        }
        do {
            return try JSONDecoder().decode([RuleSource].self, from: Data(contentsOf: url))
        } catch {
            NSLog("Bundled novel source rules could not be decoded: %@", error.localizedDescription)
            return []
        }
    }

    init() {
        let defaults = UserDefaults.standard
        if defaults.object(forKey: "reader.lineHeight") == nil, defaults.object(forKey: "reader.lineSpacing") != nil {
            let size = defaults.object(forKey: "reader.fontSize") as? Double ?? 18
            let height = UIFont.systemFont(ofSize: size).lineHeight + defaults.double(forKey: "reader.lineSpacing")
            defaults.set(min(2.4, max(1.2, height / max(1, size))), forKey: "reader.lineHeight")
        }
        if defaults.object(forKey: storageKey) != nil && defaults.object(forKey: "reader.paged") == nil { defaults.set(false, forKey: "reader.paged") }
        if let data = UserDefaults.standard.data(forKey: proxyKey),
           var savedProxy = try? JSONDecoder().decode(ProxyConfiguration.self, from: data) {
            savedProxy.migrateDeprecatedDefaults()
            proxy = savedProxy
        } else {
            proxy = ProxyConfiguration()
        }
        if let data = UserDefaults.standard.data(forKey: sourcesKey),
           let savedSources = try? JSONDecoder().decode([SourceDescriptor].self, from: data) {
            sources = savedSources
        } else {
            sources = []
        }
        let builtinRuleSources = Self.loadBuiltinRuleSources()
        if let data = UserDefaults.standard.data(forKey: ruleSourcesKey),
           let savedRuleSources = try? JSONDecoder().decode([RuleSource].self, from: data) {
            let builtinIDs = Set(builtinRuleSources.map(\.id))
            let mergedBuiltins = builtinRuleSources.map { builtin in
                guard var saved = savedRuleSources.first(where: { $0.id == builtin.id }) else { return builtin }
                if saved.id == "esjzone" {
                    if saved.baseURL == "https://esj-proxy.pages.dev" { saved.baseURL = builtin.baseURL }
                    if saved.detail?.author == ".book-detail li:contains(作者)@text##作者：## || .book-detail li:nth-child(1)@text##作者：## || .book-detail li@text" { saved.detail?.author = builtin.detail?.author ?? "" }
                }
                return saved
            }
            ruleSources = mergedBuiltins + savedRuleSources.filter { !builtinIDs.contains($0.id) }
        } else {
            ruleSources = builtinRuleSources
        }
        if let data = UserDefaults.standard.data(forKey: storageKey),
           let saved = try? JSONDecoder().decode([Book].self, from: data) {
            books = saved
        } else {
            books = [
                Book(title: "从零开始的魔法书", author: "虎走かける", progress: 0.42, isDownloaded: true,
                     chapters: (1...12).map { Chapter(id: $0, title: "第\($0)章", content: "这是示例章节内容。\n\n你可以通过导入 TXT 文件替换示例书籍。", isCached: $0 <= 5) }),
                Book(title: "Re:从零开始的异世界生活", author: "长月达平", progress: 0.18,
                     chapters: (1...8).map { Chapter(id: $0, title: "第\($0)章") })
            ]
        }
        ReaderNetwork.configure(proxy, password: ProxyPassword.read())
    }

    var shelfBooks: [Book] { books.filter(\.onShelf) }

    var comicSources: [ComicSourceEntry] {
        ComicSourceEntry.builtins + ruleSources.compactMap { rule in
            guard rule.enabled, rule.content?.images != nil, let base = URL(string: rule.baseURL) else { return nil }
            return .rule(rule, base)
        }
    }
    @Published var comicShelf: [ComicItem] = {
        guard let data = UserDefaults.standard.data(forKey: "comic.shelf") else { return [] }
        return (try? JSONDecoder().decode([ComicItem].self, from: data)) ?? []
    }() {
        didSet { if let data = try? JSONEncoder().encode(comicShelf) { UserDefaults.standard.set(data, forKey: "comic.shelf") } }
    }

    func searchRemote() {
        let keyword = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
        if isSearching && keyword == searched { return }
        searchTask?.cancel()
        searched = keyword
        isSearching = !keyword.isEmpty
        searchError = nil
        fanqieSearchError = nil
        authorAttempts.removeAll()
        remoteResults = []
        guard !keyword.isEmpty else { return }
        remoteResults = shelfBooks.filter { $0.title.localizedCaseInsensitiveContains(keyword) || $0.author.localizedCaseInsensitiveContains(keyword) }
        let catalogs = sources.filter(\.enabled)
        let activeRuleSources = ruleSources.filter { $0.enabled && $0.content?.images == nil }
        let routes = proxy
        let fanqieURL = fanqieEnabled ? fanqieBaseURL : nil
        searchTask = Task {
            var lastError: String?
            var qqReadingError: String?
            await withTaskGroup(of: ([RemoteBook], String?).self) { group in
                if let fanqieURL {
                    group.addTask {
                        do { return (try await FanqieCatalog(baseURL: fanqieURL).search(keyword: keyword), nil) }
                        catch { return ([], "\(FanqieCatalog.name)：\(error.localizedDescription)") }
                    }
                }
                if zlibEnabled {
                    group.addTask {
                        do { return (try await ZLibraryCatalog.search(base: routes.base(.zlib), keyword: keyword), nil) }
                        catch { return ([], "Z-Library：\(error.localizedDescription)") }
                    }
                }
                if activeRuleSources.contains(where: { $0.id == "wenku8" }) {
                    group.addTask { (Wenku8Catalog.search(keyword: keyword), nil) }
                }
                for catalog in catalogs {
                    group.addTask {
                        do { return (try await RemoteCatalog(proxyBaseURL: catalog.baseURL).search(keyword: keyword, sourceName: catalog.name), nil) }
                        catch { return ([], error.localizedDescription) }
                    }
                }
                for source in activeRuleSources {
                    group.addTask {
                        do {
                            return (try await RuleEngine(source: source, timeout: 8, proxy: routes).search(keyword: keyword), nil)
                        } catch {
                            return ([], "\(source.name)：\(error.localizedDescription)")
                        }
                    }
                }
                for await (items, error) in group {
                    guard !Task.isCancelled else { break }
                    if let error {
                        if error.hasPrefix("\(FanqieCatalog.name)：") {
                            fanqieSearchError = error
                        } else {
                            lastError = error
                            if error.hasPrefix("QQ阅读：") { qqReadingError = error }
                        }
                    }
                    var results = remoteResults
                    for item in items {
                        let matches: (Book) -> Bool = { book in
                            guard let url = book.sourceURL else { return false }
                            if url == item.url { return true }
                            guard book.sourceName == item.sourceName, let site = SiteProxy.allCases.first(where: { $0.name == book.sourceName }) else { return false }
                            return routes.canonical(url, site: site) == routes.canonical(item.url, site: site)
                        }
                        let saved = books.firstIndex(where: matches)
                        let row = results.firstIndex(where: matches)
                        var book = saved.map { books[$0] } ?? row.map { results[$0] } ?? Book(title: item.title, author: item.author, sourceURL: item.url,
                            sourceName: item.sourceName, coverURL: item.coverURL, intro: NovelText.plain(item.intro))
                        book.fillSearchMetadata(from: item)
                        if let saved, books[saved] != book { books[saved] = book }
                        if let row { results[row] = book } else { results.append(book) }
                    }
                    if !items.isEmpty { remoteResults = results }
                }
            }
            guard !Task.isCancelled else { return }
            if remoteResults.isEmpty { searchError = qqReadingError ?? lastError ?? "试试其他书名或作者" }
            isSearching = false
        }
    }

    // Some search cards only link to a book. Fetch metadata (not its directory) for visible rows.
    func fillSearchAuthor(_ book: Book) async {
        guard Book.knownAuthor(book.author) == nil, let url = book.sourceURL,
              remoteResults.contains(where: { $0.id == book.id }), authorAttempts.insert(book.id).inserted else { return }
        let writer: String?
        if let rule = ruleSources.first(where: { $0.name == book.sourceName }) {
            writer = try? await RuleEngine(source: rule, timeout: 8, proxy: proxy).detailAuthor(at: url)
        } else if let catalog = sources.first(where: { $0.name == book.sourceName }) {
            let item = RemoteBook(title: book.title, author: "", url: url, sourceName: catalog.name)
            writer = try? await RemoteCatalog(proxyBaseURL: catalog.baseURL).detail(for: item).author
        } else { return }
        if Task.isCancelled { authorAttempts.remove(book.id); return }
        guard let name = writer.flatMap(Book.knownAuthor), let index = remoteResults.firstIndex(where: { $0.id == book.id }) else { return }
        remoteResults[index].author = name
        if let i = books.firstIndex(where: { $0.id == book.id }), Book.knownAuthor(books[i].author) == nil { books[i].author = name }
    }

    func persist() {
        guard let data = try? JSONEncoder().encode(books) else { return }
        UserDefaults.standard.set(data, forKey: storageKey)
        persistProxy()
    }

    private func persistProxy() {
        if let data = try? JSONEncoder().encode(proxy) {
            UserDefaults.standard.set(data, forKey: proxyKey)
        }
    }

    private func persistSources() {
        if let data = try? JSONEncoder().encode(sources) {
            UserDefaults.standard.set(data, forKey: sourcesKey)
        }
    }

    private func persistRuleSources() {
        if let data = try? JSONEncoder().encode(ruleSources) {
            UserDefaults.standard.set(data, forKey: ruleSourcesKey)
        }
    }

    // MARK: - Rule-driven sources (Android Sources.kt compatible subset)

    enum RuleSourceError: LocalizedError {
        case invalidJSON, missingBase, noRules
        var errorDescription: String? {
            switch self {
            case .invalidJSON: return "书源 JSON 解析失败"
            case .missingBase: return "书源缺少 base 地址"
            case .noRules: return "书源缺少搜索或目录规则"
            }
        }
    }

    /// Imports one JSON object or a JSON array of rule sources.
    func addRuleSourceJSON(_ json: String, comicsOnly: Bool = false) throws {
        let trimmed = json.trimmingCharacters(in: .whitespacesAndNewlines)
        var decoded: [RuleSource] = []
        if trimmed.hasPrefix("[") {
            decoded = try JSONDecoder().decode([RuleSource].self, from: Data(trimmed.utf8))
        } else {
            decoded = [try JSONDecoder().decode(RuleSource.self, from: Data(trimmed.utf8))]
        }
        guard !decoded.isEmpty else { throw RuleSourceError.invalidJSON }
        for source in decoded {
            guard !source.bases.isEmpty else { throw RuleSourceError.missingBase }
            guard source.search != nil || source.toc != nil else { throw RuleSourceError.noRules }
            if comicsOnly || source.content?.images != nil {
                guard let url = URL(string: source.baseURL), ["https", "http"].contains(url.scheme?.lowercased() ?? ""), url.host != nil,
                      source.search?.url.isEmpty == false, source.toc?.list.isEmpty == false,
                      let expression = source.content?.images, let at = expression.lastIndex(of: "@"),
                      at != expression.startIndex, expression.index(after: at) != expression.endIndex else {
                    throw ComicFailure("漫画源需要有效的 base、search.url、toc.list 和 content.images（选择器@图片属性）")
                }
            }
        }
        var merged = ruleSources
        for source in decoded {
            if let index = merged.firstIndex(where: { $0.id == source.id }) { merged[index] = source }
            else { merged.append(source) }
        }
        ruleSources = merged
    }

    func removeRuleSource(_ source: RuleSource) {
        ruleSources.removeAll { $0.id == source.id }
    }

    func setRuleSourceEnabled(_ id: String, enabled: Bool) {
        guard let index = ruleSources.firstIndex(where: { $0.id == id }) else { return }
        ruleSources[index].enabled = enabled
    }

    /// Fetches detail/toc through the rule engine when the book belongs to a
    /// rule source (sourceName matches the rule source name), falling back to
    /// the proxy catalog otherwise.
    func loadDetailForBook(bookID: UUID) async throws {
        guard let index = books.firstIndex(where: { $0.id == bookID }) else { return }
        let book = books[index]
        if let url = FanqieCatalog.bookURL(for: book) {
            guard let baseURL = fanqieBaseURL else { throw FanqieCatalog.Failure.notConfigured }
            let detail = try await FanqieCatalog(baseURL: baseURL).detail(bookURL: url)
            try Task.checkCancellation()
            guard baseURL == fanqieBaseURL else { throw CancellationError() }
            mergeRemoteDetail(bookID: bookID, detail: detail)
            return
        }
        if book.sourceName == Wenku8Catalog.sourceName, let url = book.sourceURL,
           let aid = Wenku8Catalog.bookID(from: url) {
            if book.title == "未命名", let title = await Wenku8Catalog.indexedTitle(for: aid),
               let current = books.firstIndex(where: { $0.id == bookID && $0.title == "未命名" }) { books[current].title = title }
            if book.chapters.isEmpty { try await loadWenku8Book(bookID: bookID, aid: aid) }
            return
        }
        if let ruleSource = ruleSources.first(where: { $0.name == book.sourceName }),
           let bookURL = book.sourceURL {
            let detail = try await RuleEngine(source: ruleSource, proxy: proxy).detail(bookURL: bookURL)
            try Task.checkCancellation()
            mergeRemoteDetail(bookID: bookID, detail: detail)
            return
        }
        try await loadRemoteDetail(bookID: bookID)
    }

    /// Loads chapter content when empty (UI entry point). Downloads route
    /// through loadChapter, which already prefers the rule engine.
    func loadContentForChapter(bookID: UUID, chapterID: Int) async {
        guard let chapter = books.first(where: { $0.id == bookID })?.chapters.first(where: { $0.id == chapterID }),
              !chapter.isCached, chapter.content.isEmpty, chapter.url != nil else { return }
        await loadChapter(bookID: bookID, chapterID: chapterID)
    }

    func addSource(name: String, baseURL: String) throws {
        guard let url = URL(string: baseURL.trimmingCharacters(in: .whitespacesAndNewlines)),
              url.scheme == "http" || url.scheme == "https", url.host != nil else { throw SourceError.invalidURL }
        sources.append(SourceDescriptor(name: name.isEmpty ? (url.host ?? "自定义书源") : name, baseURL: url))
    }

    func removeSource(_ source: SourceDescriptor) {
        sources.removeAll { $0.id == source.id }
    }

    func setSourceEnabled(_ sourceID: UUID, enabled: Bool) {
        guard let index = sources.firstIndex(where: { $0.id == sourceID }) else { return }
        sources[index].enabled = enabled
    }

    enum SourceError: LocalizedError { case invalidURL; var errorDescription: String? { "书源地址无效" } }

    func openResult(_ result: Book) -> UUID {
        if let saved = books.first(where: { $0.id == result.id || (result.sourceURL != nil && $0.sourceURL == result.sourceURL) }) { return saved.id }
        var record = result
        record.isShelved = false
        books.insert(record, at: 0)
        return record.id
    }

    func mergeRemoteDetail(bookID: UUID, detail: RemoteDetail) {
        guard let index = books.firstIndex(where: { $0.id == bookID }) else { return }
        var book = books[index]
        book.mergeMetadata(title: detail.title, author: detail.author, intro: detail.intro, cover: detail.coverURL)
        if let row = remoteResults.firstIndex(where: { $0.id == bookID }) { remoteResults[row].author = book.author }
        guard !detail.chapters.isEmpty else { books[index] = book; return }
        var previous: [URL: Chapter] = [:]
        let site = SiteProxy.allCases.first { $0.name == book.sourceName }
        func canonical(_ url: URL) -> URL { site.map { proxy.canonical(url, site: $0) } ?? url }
        for chapter in book.chapters { if let url = chapter.url { previous[canonical(url)] = chapter } }
        var usedChapterIDs = Set(book.chapters.map(\.id))
        var seen = Set<URL>()
        book.chapters = detail.chapters.enumerated().compactMap { offset, summary in
            guard seen.insert(summary.url).inserted else { return nil }
            if let old = previous[canonical(summary.url)] {
                return Chapter(id: old.id, title: summary.title, url: summary.url, content: old.content,
                               isCached: old.isCached || summary.isCached, isLocked: summary.isLocked ?? old.isLocked)
            }
            var chapterID = summary.id
            if usedChapterIDs.contains(chapterID) {
                chapterID = offset
                while usedChapterIDs.contains(chapterID) {
                    chapterID += 1
                }
            }
            usedChapterIDs.insert(chapterID)
            return Chapter(id: chapterID, title: summary.title, url: summary.url, isCached: summary.isCached, isLocked: summary.isLocked)
        }
        book.isDownloaded = !book.chapters.isEmpty && book.chapters.allSatisfy(\.isCached)
        books[index] = book
    }

    // MARK: - File-backed chapter bodies

    /// Removes the record and its downloaded bodies.
    func deleteBook(_ book: Book) {
        ContentStore.shared.remove(bookID: book.id)
        books.removeAll { $0.id == book.id }
        remoteResults.removeAll { $0.id == book.id }
    }

    func clearRemoteCache(bookID: UUID? = nil) {
        cacheRevision += 1
        for index in books.indices where books[index].sourceURL != nil && !books[index].isImported && (bookID == nil || books[index].id == bookID) {
            var book = books[index]
            ContentStore.shared.remove(bookID: book.id)
            for i in book.chapters.indices { book.chapters[i].content = ""; book.chapters[i].isCached = false }
            book.isDownloaded = false
            books[index] = book
        }
        if bookID == nil { URLCache.shared.removeAllCachedResponses(); ComicCover.clearCache() }
    }

    /// Loads a remote book's directory using the configured proxy.
    private func loadRemoteDetail(bookID: UUID) async throws {
        guard let book = books.first(where: { $0.id == bookID }),
              let sourceURL = book.sourceURL else { return }
        let remote = RemoteBook(title: book.title, author: book.author, url: sourceURL, sourceName: book.sourceName)
        let detail = try await RemoteCatalog(proxyBaseURL: catalogBase(for: book)).detail(for: remote)
        try Task.checkCancellation()
        mergeRemoteDetail(bookID: bookID, detail: detail)
    }

    private func loadWenku8Book(bookID: UUID, aid: Int) async throws {
        guard let book = books.first(where: { $0.id == bookID }) else { return }
        let version = cacheRevision
        let bodies = try await Wenku8Catalog.downloadChapters(bookID: aid, proxy: proxy.base(.wenku8))
        try Task.checkCancellation()
        guard version == cacheRevision else { throw CancellationError() }
        let summaries = bodies.enumerated().map { index, body in
            ChapterSummary(id: index, title: body.title,
                           url: URL(string: "wenku8://\(aid)/chapter/\(index)")!,
                           isCached: true)
        }
        mergeRemoteDetail(bookID: bookID,
                          detail: RemoteDetail(title: book.title, author: book.author,
                                               intro: book.intro, chapters: summaries,
                                                coverURL: book.coverURL))
        guard let chapters = books.first(where: { $0.id == bookID })?.chapters else { return }
        for (chapter, body) in zip(chapters, bodies) {
            ContentStore.shared.save(body.content, bookID: bookID, chapterID: chapter.id)
        }
    }

    private func catalogBase(for book: Book) -> URL {
        if let source = sources.first(where: { $0.name == book.sourceName }) { return source.baseURL }
        if proxy.isValidCustomURL, let url = URL(string: proxy.customBaseURL) { return url }
        return proxy.wenku8BaseURL
    }

    /// Loads one chapter: first through the rule engine when applicable,
    /// falling back to the proxy catalog. Body is written to ContentStore.
    @discardableResult
    func loadChapter(bookID: UUID, chapterID: Int) async -> String? {
        do {
            try await loadChapterOrThrow(bookID: bookID, chapterID: chapterID)
        } catch FanqieCatalog.Failure.locked {
            return nil
        } catch is CancellationError {
            return nil
        } catch {
            guard !Task.isCancelled else { return nil }
            let message = "加载章节失败：\(error.localizedDescription)"
            searchError = message
            return message
        }
        return nil
    }

    /// Resolves a chapter's displayable body, reading from files on demand.
    func chapterContent(bookID: UUID, chapterID: Int) -> String {
        guard let book = books.first(where: { $0.id == bookID }) else { return "" }
        let body = ContentStore.shared.content(bookID: bookID, chapterID: chapterID)
            ?? book.chapters.first { $0.id == chapterID }?.content ?? ""
        guard book.sourceURL != nil, FanqieCatalog.bookURL(for: book) == nil, body.contains("<") || body.contains("&") else { return body }
        let plain = NovelText.plain(body)
        if plain != body { ContentStore.shared.save(plain, bookID: bookID, chapterID: chapterID) }
        return plain
    }

    // MARK: - Cloudflare clearance

    /// Detects a Cloudflare block (403/503 from the chapter URL) and surfaces
    /// the challenge for the hidden WKWebView solver.
    func loadChapterWithCloudflareRetry(bookID: UUID, chapterID: Int) async throws {
        do {
            try await loadChapterOrThrow(bookID: bookID, chapterID: chapterID)
        } catch let urlError as URLError where urlError.code == .httpTooManyRedirects {
            guard let book = books.first(where: { $0.id == bookID }),
                  FanqieCatalog.bookURL(for: book) == nil,
                  let url = book.chapters.first(where: { $0.id == chapterID })?.url else { throw urlError }
            guard await solveCloudflare(url: url) else {
                throw NSError(domain: "Shijuan", code: 403, userInfo: [NSLocalizedDescriptionKey: "Cloudflare 验证未通过，请稍后重试"])
            }
            try Task.checkCancellation()
            try await loadChapterOrThrow(bookID: bookID, chapterID: chapterID)
        }
    }

    /// Like loadChapter but throws instead of only setting searchError.
    private func loadChapterOrThrow(bookID: UUID, chapterID: Int) async throws {
        guard let book = books.first(where: { $0.id == bookID }),
              let chapter = book.chapters.first(where: { $0.id == chapterID }),
              let url = chapter.url else { return }
        if url.scheme == "wenku8", let aid = url.host.flatMap(Int.init) { try await loadWenku8Book(bookID: bookID, aid: aid); return }
        let version = cacheRevision
        let content: String
        if FanqieCatalog.bookURL(for: book) != nil {
            if chapter.isLocked == true { throw FanqieCatalog.Failure.locked }
            guard let baseURL = fanqieBaseURL else { throw FanqieCatalog.Failure.notConfigured }
            do {
                content = try await FanqieCatalog(baseURL: baseURL).content(chapterURL: url)
            } catch FanqieCatalog.Failure.locked {
                try Task.checkCancellation()
                guard version == cacheRevision, baseURL == fanqieBaseURL,
                      books.first(where: { $0.id == bookID })?.chapters.first(where: { $0.id == chapterID })?.url == url else { throw CancellationError() }
                updateChapter(bookID: bookID, chapterID: chapterID, locked: true)
                throw FanqieCatalog.Failure.locked
            }
            guard baseURL == fanqieBaseURL else { throw CancellationError() }
        } else if let ruleSource = ruleSources.first(where: { $0.name == book.sourceName }) {
            content = try await RuleEngine(source: ruleSource, proxy: proxy).content(chapterURL: url)
        } else {
            let base = catalogBase(for: book)
            content = try await RemoteCatalog(proxyBaseURL: base).content(for: ChapterSummary(id: chapter.id, title: chapter.title, url: url))
        }
        guard !content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw URLError(.cannotDecodeContentData)
        }
        try Task.checkCancellation()
        guard version == cacheRevision,
              books.first(where: { $0.id == bookID })?.chapters.first(where: { $0.id == chapterID })?.url == url else { throw CancellationError() }
        ContentStore.shared.save(content, bookID: bookID, chapterID: chapterID)
        updateChapter(bookID: bookID, chapterID: chapterID, content: "", cached: true)
    }

    private func solveCloudflare(url: URL) async -> Bool {
        await withCheckedContinuation { continuation in
            CloudflareHandler.shared.solve(url: url) { solved in
                continuation.resume(returning: solved)
            }
        }
    }

    @discardableResult
    func cacheRemaining(bookID: UUID) async -> String? {
        guard let book = books.first(where: { $0.id == bookID }) else { return nil }
        let version = cacheRevision
        if let chapter = book.chapters.first(where: { !$0.isCached && $0.url?.scheme == "wenku8" }) {
            return await loadChapter(bookID: bookID, chapterID: chapter.id)
        }
        let pending = book.chapters.filter(\.needsCache)
        if !pending.isEmpty, FanqieCatalog.bookURL(for: book) != nil, fanqieBaseURL == nil {
            return FanqieCatalog.Failure.notConfigured.localizedDescription
        }
        // Limit concurrency so a source is not flooded while still making a large
        // cache operation responsive. Each chapter persists independently, so a
        // cancelled task safely resumes from the remaining chapters later.
        let failure = await withTaskGroup(of: String?.self, returning: String?.self) { group in
            guard !Task.isCancelled, !isCachingPaused else { return nil }
            var iterator = pending.makeIterator()
            var firstError: String?
            for _ in 0..<3 {
                guard let chapter = iterator.next() else { break }
                group.addTask { [weak self] in
                    await self?.loadChapter(bookID: bookID, chapterID: chapter.id)
                }
            }
            while let outcome = await group.next() {
                if Task.isCancelled || isCachingPaused || version != cacheRevision { group.cancelAll(); break }
                firstError = firstError ?? outcome
                if let chapter = iterator.next() {
                    group.addTask { [weak self] in
                        await self?.loadChapter(bookID: bookID, chapterID: chapter.id)
                    }
                }
            }
            return firstError
        }
        // Record that this book has an unfinished batch so it can be resumed.
        if let refreshed = books.first(where: { $0.id == bookID }),
           refreshed.chapters.contains(where: \.needsCache) {
            pausedCacheBookIDs.insert(bookID)
        } else {
            pausedCacheBookIDs.remove(bookID)
        }
        return failure
    }

    // MARK: - Cache pause / resume

    @Published private(set) var isCachingPaused = false
    @Published private(set) var pausedCacheBookIDs: Set<UUID> = []

    private var cacheTask: Task<Void, Never>?

    func pauseCaching() {
        isCachingPaused = true
        cacheTask?.cancel()
    }

    /// Resumes unfinished batches, one book at a time.
    func resumeCaching() {
        guard isCachingPaused else { return }
        isCachingPaused = false
        let ids = pausedCacheBookIDs
        pausedCacheBookIDs = []
        cacheTask = Task { [weak self] in
            for id in ids {
                guard let self, !Task.isCancelled else { return }
                await self.cacheRemaining(bookID: id)
            }
        }
    }

    /// Schedules a best-effort background refresh for unfinished remote chapters.
    /// The task is intentionally idempotent: it re-reads persisted books when iOS launches it.
    func scheduleCacheRefresh() {
        let request = BGProcessingTaskRequest(identifier: "com.storm.shijuan.ios.cache")
        request.requiresNetworkConnectivity = true
        request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(request)
    }

    func requestCacheNotifications() async {
        let center = UNUserNotificationCenter.current()
        _ = try? await center.requestAuthorization(options: [.alert, .sound])
    }

    private func postCacheNotification(book: Book, completed: Bool) {
        let content = UNMutableNotificationContent()
        content.title = completed ? "缓存完成" : "缓存未完成"
        content.body = completed ? book.title : "《\(book.title)》仍有章节未缓存"
        content.sound = .default
        let request = UNNotificationRequest(identifier: "cache-\(book.id.uuidString)", content: content, trigger: nil)
        UNUserNotificationCenter.current().add(request)
    }

    func handleCacheRefresh(task: BGTask) {
        guard let task = task as? BGProcessingTask else { return }
        scheduleCacheRefresh()
        let work = Task { @MainActor in
            for book in shelfBooks where !book.isDownloaded && book.sourceURL != nil && book.chapters.contains(where: \.needsCache) {
                await cacheRemaining(bookID: book.id)
                if let refreshed = books.first(where: { $0.id == book.id }) {
                    postCacheNotification(book: refreshed, completed: !refreshed.chapters.contains(where: \.needsCache))
                }
            }
            task.setTaskCompleted(success: true)
        }
        task.expirationHandler = { work.cancel() }
    }

    func updateBook(_ book: Book) {
        guard let index = books.firstIndex(where: { $0.id == book.id }) else { return }
        books[index] = book
    }

    func updateChapter(bookID: UUID, chapterID: Int, content: String? = nil, cached: Bool? = nil, locked: Bool? = nil) {
        guard let bookIndex = books.firstIndex(where: { $0.id == bookID }),
              let chapterIndex = books[bookIndex].chapters.firstIndex(where: { $0.id == chapterID }) else { return }
        if let content { books[bookIndex].chapters[chapterIndex].content = content }
        if let cached { books[bookIndex].chapters[chapterIndex].isCached = cached }
        if let locked { books[bookIndex].chapters[chapterIndex].isLocked = locked }
        let chapters = books[bookIndex].chapters
        // An empty online directory is not a successfully downloaded book.
        books[bookIndex].isDownloaded = !chapters.isEmpty && chapters.allSatisfy(\.isCached)
    }

    func addImportedBook(from url: URL) throws {
        let granted = url.startAccessingSecurityScopedResource()
        defer { if granted { url.stopAccessingSecurityScopedResource() } }
        let ext = url.pathExtension.lowercased()
        if ext == "pdf" {
            guard let document = PDFDocument(url: url) else { throw ImportError.invalidFormat }
            let text = (0..<document.pageCount).compactMap { document.page(at: $0)?.string }.joined(separator: "\n\n")
            guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw ImportError.empty }
            let title = url.deletingPathExtension().lastPathComponent
            let chapters = splitImportedText(text)
            books.insert(Book(title: title, author: "本地导入", progress: 0, isDownloaded: true,
                              chapters: chapters, isImported: true), at: 0)
            return
        }
        if ext == "epub" {
            let texts = try EpubImporter.importBook(from: url, title: url.deletingPathExtension().lastPathComponent)
            let chapters = texts.enumerated().map { idx, body in
                Chapter(id: idx, title: "第\(idx + 1)节", content: body, isCached: true)
            }
            books.insert(Book(title: url.deletingPathExtension().lastPathComponent,
                              author: "本地导入", progress: 0, isDownloaded: true,
                              chapters: chapters, isImported: true), at: 0)
            return
        }
        guard ext == "txt" || ext == "text" || ext.isEmpty else { throw ImportError.invalidFormat }
        let data = try Data(contentsOf: url)
        let text = decodeImportedText(data)
        let title = url.deletingPathExtension().lastPathComponent
        let regex = try NSRegularExpression(pattern: "(?m)^\\s*((第[0-9一二三四五六七八九十百千万]+[章回节卷集幕篇部][^\\r\\n]{0,40})|(Chapter\\s*\\d+[^\\r\\n]{0,40})|(序章|楔子|尾声|后记|番外)[^\\r\\n]{0,40})\\s*$")
        let ns = text as NSString
        let matches = regex.matches(in: text, range: NSRange(location: 0, length: ns.length))
        var chapters: [Chapter] = []
        if matches.count >= 2 {
            for index in matches.indices {
                let start = matches[index].range.location
                let end = index + 1 < matches.count ? matches[index + 1].range.location : ns.length
                let name = ns.substring(with: matches[index].range).trimmingCharacters(in: .whitespacesAndNewlines)
                let body = ns.substring(with: NSRange(location: start, length: end - start)).trimmingCharacters(in: .whitespacesAndNewlines)
                chapters.append(Chapter(id: index, title: name.isEmpty ? "第\(index + 1)章" : name, content: body, isCached: true))
            }
        } else if !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            let chunkSize = 7000
            var offset = 0
            while offset < ns.length {
                let end = min(offset + chunkSize, ns.length)
                chapters.append(Chapter(id: chapters.count, title: "第\(chapters.count + 1)部分", content: ns.substring(with: NSRange(location: offset, length: end - offset)), isCached: true))
                offset = end
            }
        }
        guard !chapters.isEmpty else { throw ImportError.empty }
        books.insert(Book(title: title, author: "本地导入", progress: 0, isDownloaded: true,
                          chapters: chapters, isImported: true), at: 0)
    }

    private func decodeImportedText(_ data: Data) -> String {
        if let utf8 = String(data: data, encoding: .utf8) { return utf8 }
        let encoding = CFStringConvertEncodingToNSStringEncoding(
            CFStringConvertIANACharSetNameToEncoding("GB18030" as CFString)
        )
        if let decoded = String(data: data, encoding: String.Encoding(rawValue: encoding)) {
            return decoded
        }
        return String(decoding: data, as: UTF8.self)
    }

    private func splitImportedText(_ text: String) -> [Chapter] {
        let ns = text as NSString
        let regex = try? NSRegularExpression(pattern: "(?m)^\\s*((第[0-9一二三四五六七八九十百千万]+[章回节卷集幕篇部][^\\r\\n]{0,40})|(Chapter\\s*\\d+[^\\r\\n]{0,40})|(序章|楔子|尾声|后记|番外)[^\\r\\n]{0,40})\\s*$")
        let matches = regex?.matches(in: text, range: NSRange(location: 0, length: ns.length)) ?? []
        if matches.count >= 2 {
            return matches.indices.map { index in
                let start = matches[index].range.location
                let end = index + 1 < matches.count ? matches[index + 1].range.location : ns.length
                let name = ns.substring(with: matches[index].range).trimmingCharacters(in: .whitespacesAndNewlines)
                return Chapter(id: index, title: name.isEmpty ? "第\(index + 1)章" : name,
                               content: ns.substring(with: NSRange(location: start, length: end - start)).trimmingCharacters(in: .whitespacesAndNewlines), isCached: true)
            }
        }
        let chunkSize = 7000
        return stride(from: 0, to: ns.length, by: chunkSize).map { offset in
            let end = min(offset + chunkSize, ns.length)
            return Chapter(id: offset / chunkSize, title: "第\(offset / chunkSize + 1)部分",
                           content: ns.substring(with: NSRange(location: offset, length: end - offset)), isCached: true)
        }
    }

    enum ImportError: LocalizedError {
        case empty
        case invalidFormat
        var errorDescription: String? {
            switch self {
            case .empty: return "文件中没有可读文本"
            case .invalidFormat: return "仅支持 TXT、纯文本、PDF 和 EPUB 文件"
            }
        }
    }
}
