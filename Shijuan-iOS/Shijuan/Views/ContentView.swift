import SwiftUI
import UniformTypeIdentifiers

private struct TextExportDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.plainText] }
    var text: String
    init(text: String) { self.text = text }
    init(configuration: ReadConfiguration) throws {
        text = String(data: configuration.file.regularFileContents ?? Data(), encoding: .utf8) ?? ""
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(text.utf8))
    }
}

struct ContentView: View {
    @EnvironmentObject private var state: AppState
    @State private var showingImporter = false
    @State private var importError: String?
    @State private var exportDocument: TextExportDocument?
    @State private var showingExporter = false
    @State private var didRequestNotifications = false
    @State private var selectedTab = HomeTab.shelf
    @State private var drawerOpen = false
    @AppStorage("comic.jm.enabled") private var jmEnabled = false

    var body: some View {
        ZStack(alignment: .leading) {
            NavigationStack {
                Group {
                    switch selectedTab {
                    case .shelf: ShelfView(showingImporter: $showingImporter, exportDocument: $exportDocument, showingExporter: $showingExporter, browse: { selectedTab = $0 })
                    case .search: SearchView()
                    case .comics, .jm: ComicSearchView(jmOnly: selectedTab == .jm).id(selectedTab)
                    case .settings: SettingsView()
                    }
                }.navigationTitle(selectedTab.title)
                    .toolbar { ToolbarItem(placement: .navigationBarLeading) {
                        Button { showDrawer(true) } label: { Label("打开导航", systemImage: "line.3.horizontal") }
                    } }
                    .simultaneousGesture(DragGesture(minimumDistance: 35).onEnded { drag in
                        if drag.startLocation.x < 25 && drag.translation.width > 65 && abs(drag.translation.height) < 45 { showDrawer(true) }
                    })
            }.accessibilityHidden(drawerOpen)
            if drawerOpen {
                Color.black.opacity(0.36).ignoresSafeArea().onTapGesture { showDrawer(false) }
                VStack(alignment: .leading, spacing: 8) {
                    Text("拾卷").font(.largeTitle.bold())
                    Text("看小说，也看漫画").foregroundStyle(.secondary).padding(.bottom, 18)
                    ForEach(HomeTab.allCases.filter { $0 != .jm || jmEnabled }) { tab in
                        if tab == .settings { Divider().padding(.vertical, 8) }
                        Button {
                            selectedTab = tab; showDrawer(false)
                        } label: {
                            HStack(spacing: 14) {
                                Image(systemName: tab.icon).frame(width: 24)
                                VStack(alignment: .leading) { Text(tab.title).font(.headline); Text(tab.subtitle).font(.caption).foregroundStyle(.secondary) }
                                Spacer(); if tab == selectedTab { Image(systemName: "checkmark") }
                            }.padding(12).background(tab == selectedTab ? Color.accentColor.opacity(0.12) : .clear, in: RoundedRectangle(cornerRadius: 14))
                        }.buttonStyle(.plain)
                    }
                    Spacer()
                }.padding(18).frame(maxWidth: 312).frame(maxHeight: .infinity).background(Color(uiColor: .systemBackground).ignoresSafeArea())
                    .transition(.move(edge: .leading)).accessibilityAction(.escape) { showDrawer(false) }
            }
        }
        .onChange(of: jmEnabled) { if !$0 && selectedTab == .jm { selectedTab = .comics } }
        .background(CloudflareSolverHost())
        .task {
            guard !didRequestNotifications else { return }
            didRequestNotifications = true
            await state.requestCacheNotifications()
        }
        .fileExporter(isPresented: $showingExporter, document: exportDocument, contentType: .plainText, defaultFilename: "拾卷导出.txt") { _ in }
        .fileImporter(isPresented: $showingImporter, allowedContentTypes: [.plainText, .pdf, UTType(filenameExtension: "epub") ?? .data], allowsMultipleSelection: false) { result in
            guard case .success(let urls) = result, let url = urls.first else { return }
            do { try state.addImportedBook(from: url) }
            catch { importError = error.localizedDescription }
        }
        .alert("导入失败", isPresented: Binding(get: { importError != nil }, set: { if !$0 { importError = nil } })) {
            Button("好", role: .cancel) { importError = nil }
        } message: { Text(importError ?? "未知错误") }
    }

    private func showDrawer(_ open: Bool) { withAnimation(.easeOut(duration: 0.18)) { drawerOpen = open } }
}

private enum HomeTab: String, CaseIterable, Identifiable {
    case shelf, search, comics, jm, settings

    var id: Self { self }
    var subtitle: String {
        switch self {
        case .shelf: return "藏书与最近在读"
        case .search: return "按书名或作者搜索"
        case .comics: return "漫画榜单与多源搜索"
        case .jm: return "独立漫画来源"
        case .settings: return "书源、代理与应用信息"
        }
    }
    var title: String {
        switch self {
        case .shelf: return "书架"
        case .search: return "小说"
        case .comics: return "漫画"
        case .jm: return "JM 漫画"
        case .settings: return "设置"
        }
    }
    var icon: String {
        switch self {
        case .shelf: return "books.vertical"
        case .search: return "magnifyingglass"
        case .comics: return "photo.on.rectangle.angled"
        case .jm: return "rectangle.stack"
        case .settings: return "gearshape"
        }
    }
}

private struct CloudflareSolverHost: View {
    @ObservedObject private var handler = CloudflareHandler.shared

    var body: some View {
        Group {
            if let pending = handler.pending {
                CloudflareSolverView(url: pending.url, timeout: 20) { solved in
                    handler.handleNavigationCompletion(success: solved)
                }
                .frame(width: 1, height: 1)
                .opacity(0.01)
                .accessibilityHidden(true)
            }
        }
    }
}

private struct ShelfView: View {
    @EnvironmentObject private var state: AppState
    @Binding var showingImporter: Bool
    @Binding var exportDocument: TextExportDocument?
    @Binding var showingExporter: Bool
    let browse: (HomeTab) -> Void
    @State private var recentComics: [ComicItem] = []
    private let columns = Array(repeating: GridItem(.flexible(), spacing: 12, alignment: .top), count: 3)

    private var comics: [ComicItem] {
        state.comicShelf.compactMap { item in
            guard let source = state.comicSources.first(where: { $0.id == item.source.id }) else { return nil }
            var current = item; current.source = source; return current
        }
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 14) {
                Text("\(state.shelfBooks.count) 本小说 · \(comics.count) 部漫画").font(.subheadline).foregroundStyle(.secondary)
                header("小说书架", count: "\(state.shelfBooks.count) 本", browseTitle: "找小说", tab: .search)
                let recent = state.books.filter { !$0.onShelf && $0.lastReadAt != nil }.sorted { ($0.lastReadAt ?? .distantPast) > ($1.lastReadAt ?? .distantPast) }
                if !recent.isEmpty {
                    Text("最近在读").font(.caption.bold())
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(alignment: .top, spacing: 12) { ForEach(recent) { book in novelCard(book).frame(width: 88) } }
                    }
                }
                if state.shelfBooks.isEmpty { Text("小说书架暂无藏书").foregroundStyle(.secondary) }
                LazyVGrid(columns: columns, spacing: 16) { ForEach(state.shelfBooks) { book in novelCard(book) } }
                Divider()
                header("漫画书架", count: "\(comics.count) 部", browseTitle: "看漫画", tab: .comics)
                let offShelfComics = recentComics.filter { item in !comics.contains { $0.id == item.id } }
                if !offShelfComics.isEmpty {
                    Text("最近在看").font(.caption.bold())
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(alignment: .top, spacing: 12) { ForEach(offShelfComics) { item in comicCard(item).frame(width: 88) } }
                    }
                }
                if comics.isEmpty { Text("漫画书架暂无藏书").foregroundStyle(.secondary) }
                LazyVGrid(columns: columns, spacing: 16) { ForEach(comics) { comicCard($0) } }
            }.padding(16)
        }.onAppear { recentComics = ComicHistory.items(for: state.comicSources) }
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    Button { showingImporter = true } label: { Image(systemName: "square.and.arrow.down") }
                    Menu {
                        ForEach(state.shelfBooks) { book in
                            Button(book.title) {
                                let text = book.chapters.map { chapter in
                                    let body = state.chapterContent(bookID: book.id, chapterID: chapter.id)
                                    return "\(chapter.title)\n\(body)"
                                }.joined(separator: "\n\n")
                                exportDocument = TextExportDocument(text: text)
                                showingExporter = true
                            }
                        }
                    } label: { Image(systemName: "square.and.arrow.up") }
                }
            }
    }

    private func header(_ title: String, count: String, browseTitle: String, tab: HomeTab) -> some View {
        HStack {
            Text(title).font(.title3.bold()); Text(count).font(.caption).padding(5).background(.quaternary, in: Capsule())
            Spacer(); Button { browse(tab) } label: { Label(browseTitle, systemImage: "arrow.right").font(.subheadline) }
        }
    }

    private func novelCard(_ book: Book) -> some View {
        NavigationLink { BookDetailView(bookID: book.id) } label: {
            VStack(alignment: .leading, spacing: 4) {
                NovelCover(book: book)
                Text(book.title).font(.subheadline.weight(.medium)).lineLimit(2)
                Text(book.currentChapterID.flatMap { id in book.chapters.first { $0.id == id }?.title } ?? book.author).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
        }.buttonStyle(.plain).contextMenu {
            Button("删除书籍与本地缓存", role: .destructive) { state.deleteBook(book) }
        }
    }

    private func comicCard(_ item: ComicItem) -> some View {
        NavigationLink { ComicDirectory(comic: item) } label: {
            VStack(alignment: .leading, spacing: 4) { ComicCover(comic: item); Text(item.title).font(.subheadline).lineLimit(2) }
        }.buttonStyle(.plain)
    }
}

struct NovelCover: View {
    let book: Book
    var body: some View {
        RoundedRectangle(cornerRadius: 9).fill(Color.accentColor.opacity(0.13)).aspectRatio(0.71, contentMode: .fit)
            .overlay { AsyncImage(url: book.coverURL) { phase in
                if let image = phase.image { image.resizable().scaledToFill() }
                else { Text(book.title).font(.caption.weight(.medium)).lineLimit(3).multilineTextAlignment(.center).padding(6) }
            } }.clipShape(RoundedRectangle(cornerRadius: 9)).accessibilityHidden(true)
    }
}

private struct SearchView: View {
    @EnvironmentObject private var state: AppState
    @FocusState private var focused: Bool
    @State private var history = UserDefaults.standard.stringArray(forKey: "novel.search.history") ?? []
    @State private var selectedBook: UUID?
    @State private var showingDetail = false
    private let recommendations = ["诡秘之主", "道诡异仙", "十日终焉", "斗破苍穹", "剑来", "狼与香辛料", "全职高手", "三体", "凡人修仙传"]

    private struct Match: Identifiable { let id: String; var editions: [Book] }
    private var matches: [Match] {
        var indices: [String: Int] = [:], result: [Match] = []
        for book in state.remoteResults {
            let key = Book.searchTitleKey(book.title)
            if let i = indices[key] { result[i].editions.append(book) }
            else { indices[key] = result.count; result.append(Match(id: key, editions: [book])) }
        }
        let keyword = Book.searchTitleKey(state.searched)
        return result.sorted { Book.searchTitleRank($0.id, keyword: keyword) < Book.searchTitleRank($1.id, keyword: keyword) }
    }

    var body: some View {
        VStack(spacing: 10) {
            HStack {
                HStack {
                    Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                    TextField("书名或作者", text: $state.searchText).focused($focused).submitLabel(.search).onSubmit { search(state.searchText) }
                    if !state.searchText.isEmpty { Button { state.searchText = "" } label: { Label("清空", systemImage: "xmark.circle.fill").labelStyle(.iconOnly) } }
                }.padding(12).background(Color(uiColor: .secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14))
                Button { search(state.searchText) } label: { Label("搜索", systemImage: "arrow.right").labelStyle(.iconOnly).frame(minWidth: 26, minHeight: 32) }
                    .buttonStyle(.borderedProminent).disabled(state.searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            if state.isSearching { ProgressView().controlSize(.small).accessibilityLabel("仍在搜索其他书源") }
            if let error = state.fanqieSearchError {
                Text(error).font(.footnote).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
            }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 14) {
                    if state.searched.isEmpty {
                        if !history.isEmpty {
                            HStack { Text("最近搜索").font(.headline); Spacer(); Button("清空") { history = []; UserDefaults.standard.removeObject(forKey: "novel.search.history") } }
                            keywords(history)
                        }
                        Text("小说推荐").font(.headline); keywords(recommendations)
                    } else if !state.isSearching && state.remoteResults.isEmpty {
                        Text("没找到「\(state.searched)」").font(.headline); Text(state.searchError ?? "换个关键词试试").foregroundStyle(.secondary)
                    } else {
                        ForEach(matches) { match in
                            if let book = match.editions.first(where: { Book.knownAuthor($0.author) != nil }) ?? match.editions.first {
                                VStack(alignment: .leading, spacing: 4) {
                                    Button { open(book) } label: {
                                        HStack(alignment: .top, spacing: 12) {
                                            NovelCover(book: book).frame(width: 68)
                                            VStack(alignment: .leading, spacing: 5) {
                                                Text(book.title).font(.headline).lineLimit(2)
                                                Text("作者：\(Book.knownAuthor(book.author) ?? "书源未提供")").font(.subheadline).foregroundStyle(.secondary)
                                                if !book.intro.isEmpty { Text(book.intro).font(.caption).foregroundStyle(.secondary).lineLimit(2) }
                                            }; Spacer(minLength: 0)
                                        }.contentShape(Rectangle())
                                    }.buttonStyle(.plain)
                                    ScrollView(.horizontal, showsIndicators: false) { HStack { ForEach(match.editions) { edition in
                                        Button(edition.sourceName.isEmpty ? "本地书架" : edition.sourceName) { open(edition) }.font(.caption).buttonStyle(.bordered)
                                    } } }.padding(.leading, 80)
                                }.task(id: match.editions.map(\.id)) {
                                    for edition in match.editions where Book.knownAuthor(edition.author) == nil {
                                        guard !Task.isCancelled, !state.remoteResults.contains(where: { candidate in match.editions.contains(where: { $0.id == candidate.id }) && Book.knownAuthor(candidate.author) != nil }) else { break }
                                        await state.fillSearchAuthor(edition)
                                    }
                                }
                                Divider()
                            }
                        }
                    }
                }.frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 8)
            }.id(state.searched).scrollDismissesKeyboard(.interactively)
        }.padding(.horizontal, 16)
        .onChange(of: state.searchText) { if $0.isEmpty { state.searchRemote() } }
        .navigationDestination(isPresented: $showingDetail) { if let selectedBook { BookDetailView(bookID: selectedBook) } }
    }

    private func keywords(_ values: [String]) -> some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 98))], alignment: .leading) {
            ForEach(values, id: \.self) { value in Button(value) { search(value) }.lineLimit(1).font(.caption).buttonStyle(.bordered) }
        }
    }
    private func search(_ value: String) {
        let term = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !term.isEmpty else { return }
        focused = false; state.searchText = term; state.searchRemote()
        history = [term] + history.filter { $0 != term }.prefix(14)
        UserDefaults.standard.set(history, forKey: "novel.search.history")
    }
    private func open(_ book: Book) { focused = false; selectedBook = state.openResult(book); showingDetail = true }
}

private struct AddSourceRow: View {
    @EnvironmentObject private var state: AppState
    @State private var name = ""
    @State private var url = ""
    @State private var error: String?

    var body: some View {
        VStack(spacing: 8) {
            TextField("名称", text: $name)
            TextField("https://example.com", text: $url).textInputAutocapitalization(.never).autocorrectionDisabled()
            Button("添加书源") {
                do { try state.addSource(name: name, baseURL: url); name = ""; url = "" }
                catch let addError { error = addError.localizedDescription }
            }
            if let error { Text(error).font(.caption).foregroundStyle(.red) }
        }
    }
}

private struct AddRuleSourceRow: View {
    @EnvironmentObject private var state: AppState
    @State private var json = ""
    @State private var error: String?

    var body: some View {
        VStack(spacing: 8) {
            Text("粘贴书源 JSON（支持单个对象或数组）")
                .font(.caption).foregroundStyle(.secondary)
            TextEditor(text: $json)
                .font(.system(size: 12, design: .monospaced))
                .frame(minHeight: 80)
                .border(.quaternary)
            Button("导入规则书源") {
                do { try state.addRuleSourceJSON(json); json = ""; error = nil }
                catch let importError { error = importError.localizedDescription }
            }
            .disabled(json.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            if let error { Text(error).font(.caption).foregroundStyle(.red) }
        }
    }
}

private struct FanqieSourceView: View {
    @EnvironmentObject private var state: AppState
    @State private var address: String
    @State private var checking: URL?
    @State private var feedback = ""

    init(baseURL: URL?) {
        _address = State(initialValue: baseURL?.absoluteString ?? "")
    }

    var body: some View {
        Form {
            Section {
                Toggle("参与小说搜索", isOn: $state.fanqieEnabled)
                TextField("http://192.168.1.10:8088", text: $address)
                    .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .disabled(checking != nil)
                Button(checking == nil ? "保存并测试" : "正在测试…", action: save).disabled(checking != nil)
                if !feedback.isEmpty { Text(feedback).font(.footnote) }
            } header: {
                Text("番茄小说接口")
            } footer: {
                Text("填写 fanqie.py 服务地址。用同一局域网里的电脑时，请填电脑的局域网 IP 和端口。")
            }
        }
        .navigationTitle(FanqieCatalog.name)
        .task(id: checking) {
            guard let checking else { return }
            do {
                try await FanqieCatalog(baseURL: checking).checkHealth()
                guard !Task.isCancelled else { return }
                feedback = "已保存，接口可连接。"
            } catch {
                guard !Task.isCancelled else { return }
                feedback = "已保存，接口检测失败：\(error.localizedDescription)"
            }
            self.checking = nil
        }
    }

    private func save() {
        let input = address.trimmingCharacters(in: .whitespacesAndNewlines)
        if input.isEmpty {
            state.fanqieBaseURL = nil
            feedback = "已清除接口地址。"
            return
        }
        guard let baseURL = FanqieCatalog.serverURL(input) else {
            feedback = "请输入有效的 HTTP 或 HTTPS 服务地址。"
            return
        }
        state.fanqieBaseURL = baseURL
        address = baseURL.absoluteString
        feedback = ""
        checking = baseURL
    }
}

struct SourceManagementView: View {
    @EnvironmentObject private var state: AppState
    @State private var probeStatus: [String: String] = [:]
    @State private var probing = false

    var body: some View {
        Form {
            Section("电子书") { Toggle("Z-Library", isOn: $state.zlibEnabled) }
            Section("小说书源") {
                NavigationLink {
                    FanqieSourceView(baseURL: state.fanqieBaseURL)
                } label: {
                    LabeledContent(FanqieCatalog.name, value: state.fanqieBaseURL == nil ? "未配置" : (state.fanqieEnabled ? "已启用" : "已停用"))
                }
            }
            customSourcesSection
            ruleSourcesSection
        }
        .navigationTitle("书源管理")
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                Button(probing ? "测试中…" : "全部测试") { testAllSources() }
                    .disabled(probing)
            }
        }
    }

    @ViewBuilder
    private var customSourcesSection: some View {
        Section("自定义书源") {
            ForEach(state.sources) { source in
                customSourceRow(source)
                    .swipeActions {
                        Button(role: .destructive) { state.removeSource(source) } label: { Label("删除", systemImage: "trash") }
                    }
            }
            AddSourceRow()
        }
    }

    @ViewBuilder
    private var ruleSourcesSection: some View {
        Section("规则书源") {
            ForEach(state.ruleSources) { source in
                ruleSourceRow(source)
                    .swipeActions {
                        Button(role: .destructive) { state.removeRuleSource(source) } label: { Label("删除", systemImage: "trash") }
                    }
            }
            AddRuleSourceRow()
        }
    }

    private func customSourceRow(_ source: SourceDescriptor) -> some View {
        let status = probeStatus[source.id.uuidString]
        return HStack {
            VStack(alignment: .leading) {
                Text(source.name)
                if let status {
                    Text(status)
                        .font(.caption2)
                        .foregroundStyle(status.hasPrefix("可用") ? .green : .red)
                }
            }
            Spacer()
            Toggle("启用", isOn: Binding(
                get: { source.enabled },
                set: { state.setSourceEnabled(source.id, enabled: $0) }
            ))
            .labelsHidden()
        }
    }

    private func ruleSourceRow(_ source: RuleSource) -> some View {
        let status = probeStatus[source.id]
        return HStack {
            VStack(alignment: .leading) {
                Text(source.name)
                if let status {
                    Text(status)
                        .font(.caption2)
                        .foregroundStyle(status.hasPrefix("可用") ? .green : .red)
                }
            }
            Spacer()
            Button("测试") { testRuleSource(source) }
                .buttonStyle(.borderless)
                .font(.caption)
                .disabled(probing)
            Toggle("启用", isOn: Binding(
                get: { source.enabled },
                set: { state.setRuleSourceEnabled(source.id, enabled: $0) }
            ))
            .labelsHidden()
        }
    }

    private func probeKeyword(for id: String) -> String {
        switch id {
        case "qqreading", "wenku8", "lnovel", "sfacg", "esjzone":
            return "三体"
        default:
            return "凡人修仙传"
        }
    }

    private func testRuleSource(_ source: RuleSource) {
        probeStatus[source.id] = "测试中…"
        let keyword = probeKeyword(for: source.id)
        Task {
            let start = Date()
            do {
                let books = try await RuleEngine(source: source, proxy: state.proxy).search(keyword: keyword)
                let ms = Int(Date().timeIntervalSince(start) * 1000)
                await MainActor.run {
                    probeStatus[source.id] = books.isEmpty ? "失败：无搜索结果" : "可用 · \(ms)ms（\(books.count)本）"
                }
            } catch {
                await MainActor.run {
                    probeStatus[source.id] = "失败：\(error.localizedDescription)"
                }
            }
        }
    }

    private func testAllSources() {
        guard !probing else { return }
        probing = true
        let rules = state.ruleSources
        let customs = state.sources
        let proxy = state.proxy
        Task {
            await withTaskGroup(of: (String, String).self) { group in
                for source in rules {
                    let keyword = probeKeyword(for: source.id)
                    group.addTask {
                        let start = Date()
                        do {
                            let books = try await RuleEngine(source: source, proxy: proxy).search(keyword: keyword)
                            let ms = Int(Date().timeIntervalSince(start) * 1000)
                            return (source.id, books.isEmpty ? "失败：无搜索结果" : "可用 · \(ms)ms（\(books.count)本）")
                        } catch {
                            return (source.id, "失败：\(error.localizedDescription)")
                        }
                    }
                }
                for source in customs {
                    group.addTask {
                        let start = Date()
                        do {
                            let books = try await RemoteCatalog(proxyBaseURL: source.baseURL).search(keyword: "凡人修仙传", sourceName: source.name)
                            let ms = Int(Date().timeIntervalSince(start) * 1000)
                            return (source.id.uuidString, books.isEmpty ? "失败：无搜索结果" : "可用 · \(ms)ms（\(books.count)本）")
                        } catch {
                            return (source.id.uuidString, "失败：\(error.localizedDescription)")
                        }
                    }
                }
                for await (id, msg) in group {
                    await MainActor.run { probeStatus[id] = msg }
                }
            }
            await MainActor.run { probing = false }
        }
    }
}
