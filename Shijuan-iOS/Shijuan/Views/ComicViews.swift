import SwiftUI
import WebKit

struct ComicSearchView: View {
    @EnvironmentObject private var state: AppState
    @AppStorage("comic.jm.enabled") private var jmEnabled = false

    var body: some View {
        NavigationStack {
            List {
                Section("我的源") {
                    ForEach(state.ruleSources.filter { $0.enabled && $0.content?.images != nil }) { rule in
                        if let base = URL(string: rule.baseURL) {
                            NavigationLink(rule.name) { ComicListView(source: .rule(rule, base)) }
                        }
                    }
                    NavigationLink("导入漫画源") { ComicRuleImportView() }
                }
                Section("内置漫画源") {
                    ForEach(ComicSourceEntry.builtins) { source in
                        NavigationLink(source.name) { ComicListView(source: source) }
                    }
                }
                if jmEnabled {
                    Section("独立漫画源") { NavigationLink("JM源") { ComicListView(source: .jm) } }
                }
            }
            .navigationTitle("漫画")
        }
    }
}

private struct ComicRuleImportView: View {
    @EnvironmentObject private var state: AppState
    @Environment(\.dismiss) private var dismiss
    @State private var json = ""
    @State private var error: String?

    var body: some View {
        Form {
            Section("粘贴拾卷规则 JSON（单个或数组）") {
                TextEditor(text: $json).frame(minHeight: 180).autocorrectionDisabled().textInputAutocapitalization(.never)
                if json.isEmpty {
                    Button("填入格式示例") {
                        json = """
                        {
                          "name": "我的漫画站", "base": "https://example.org",
                          "search": {"url":"/search?q={key}", "list":".result a", "fields":{"title":"@text", "url":"@href"}},
                          "toc": {"list":".chapters a"},
                          "content": {"images":".reader img@data-src"}
                        }
                        """
                    }
                }
                Text("按源站填写搜索、目录和图片规则。导入后可在设置的「规则书源」中启停或删除。")
                    .font(.caption).foregroundStyle(.secondary)
            }
            if let error { Text(error).foregroundStyle(.red) }
            Button("导入") {
                do { try state.addRuleSourceJSON(json, comicsOnly: true); dismiss() }
                catch { self.error = error.localizedDescription }
            }.disabled(json.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }.navigationTitle("导入漫画源")
    }
}

private struct ComicListView: View {
    let source: ComicSourceEntry
    @State private var input = ""
    @State private var keyword = ""
    @State private var attempt = 0
    @State private var items: [ComicItem] = []
    @State private var loading = true
    @State private var error: String?
    @State private var recent: ComicItem?

    var body: some View {
        List {
            if let recent {
                Section("继续看") { NavigationLink(recent.title) { ComicDirectory(comic: recent) } }
            }
            Section(keyword.isEmpty ? "最近更新" : "搜索结果") {
                if loading { ProgressView("正在加载…") }
                else if let error { Text(error); Button("重试") { attempt += 1 } }
                else if items.isEmpty { Text(keyword.isEmpty ? "输入漫画名搜索本源" : "没有找到作品").foregroundStyle(.secondary) }
                else {
                    ForEach(items) { comic in
                        NavigationLink(comic.title) { ComicDirectory(comic: comic) }
                    }
                }
            }
        }
        .navigationTitle(source.name)
        .searchable(text: $input, prompt: source == .jm ? "漫画名或 JM 编号" : "搜索本源漫画")
        .onSubmit(of: .search) { keyword = input.trimmingCharacters(in: .whitespacesAndNewlines); attempt += 1 }
        .onChange(of: input) { if $0.isEmpty { keyword = "" } }
        .onAppear {
            if let data = UserDefaults.standard.data(forKey: "comic.recent." + source.id),
               let saved = try? JSONDecoder().decode(ComicItem.self, from: data) {
                recent = ComicItem(title: saved.title, url: saved.url, source: source)
            }
        }
        .toolbar {
            if source != .jm {
                NavigationLink { ComicBrowserView(source: source) } label: { Label("打开源站", systemImage: "globe") }
            }
        }
        .task(id: "\(keyword)|\(attempt)") {
            loading = true; error = nil
            do {
                let result = try await ComicCatalog.list(source, keyword: keyword)
                try Task.checkCancellation()
                items = result
            } catch {
                guard !Task.isCancelled else { return }
                self.error = error.localizedDescription
            }
            loading = false
        }
    }
}

private struct ComicDirectory: View {
    let comic: ComicItem
    @State private var chapters: [ComicEpisode] = []
    @State private var attempt = 0
    @State private var error: String?
    @State private var selected: ComicEpisode?
    @State private var lastChapter: String?
    private var key: String { "comic.chapter." + comic.url.absoluteString }

    var body: some View {
        List {
            if let error { Text(error); Button("重试") { attempt += 1 } }
            else if chapters.isEmpty { ProgressView("正在加载目录…") }
            else {
                if let last = chapters.first(where: { $0.url.absoluteString == lastChapter }) {
                    Button("继续看 · \(last.title)") { selected = last }
                }
                Section("目录 · \(chapters.count) 话") {
                    ForEach(chapters) { chapter in Button(chapter.title) { selected = chapter } }
                }
            }
        }
        .navigationTitle(comic.title)
        .navigationBarTitleDisplayMode(.inline)
        .task(id: attempt) {
            error = nil
            lastChapter = UserDefaults.standard.string(forKey: key)
            do { chapters = try await ComicCatalog.chapters(comic) }
            catch { if !Task.isCancelled { self.error = error.localizedDescription } }
        }
        .fullScreenCover(item: $selected, onDismiss: { lastChapter = UserDefaults.standard.string(forKey: key) }) { chapter in
            ComicReader(comic: comic, chapters: chapters, initial: chapter)
        }
    }
}

private struct ComicReader: View {
    let comic: ComicItem
    let chapters: [ComicEpisode]
    @Environment(\.dismiss) private var dismiss
    @State private var chapterIndex: Int
    @State private var page = 0
    @State private var requestedPage: Int?
    @State private var attempt = 0
    @State private var pages: ComicPageList?
    @State private var error: String?
    private var chapter: ComicEpisode { chapters[chapterIndex] }
    private var pageKey: String { "comic.page." + chapter.url.absoluteString }

    init(comic: ComicItem, chapters: [ComicEpisode], initial: ComicEpisode) {
        self.comic = comic; self.chapters = chapters
        _chapterIndex = State(initialValue: chapters.firstIndex(of: initial) ?? 0)
    }

    var body: some View {
        VStack {
            HStack {
                Button("关闭") { dismiss() }
                Spacer(); Text(chapter.title).lineLimit(1); Spacer()
                Menu("目录") {
                    ForEach(chapters.indices, id: \.self) { i in Button(chapters[i].title) { open(i) } }
                }
            }.padding(.horizontal)
            if let pages, pages.images.indices.contains(page) {
                TabView(selection: $page) {
                    ForEach(pages.images.indices, id: \.self) { i in
                        ComicPageImage(url: pages.images[i], referer: pages.referer, jm: comic.source == .jm).tag(i)
                    }
                }
                .tabViewStyle(.page(indexDisplayMode: .never))
                HStack {
                    Button(page == 0 ? "上一话" : "上一页") {
                        if page > 0 { page -= 1 } else { open(chapterIndex - 1, at: Int.max) }
                    }.disabled(page == 0 && chapterIndex == 0)
                    Spacer(); Text("\(page + 1) / \(pages.images.count)").monospacedDigit(); Spacer()
                    Button(page + 1 == pages.images.count ? "下一话" : "下一页") {
                        if page + 1 < pages.images.count { page += 1 } else { open(chapterIndex + 1, at: 0) }
                    }.disabled(page + 1 == pages.images.count && chapterIndex + 1 == chapters.count)
                }.padding(.horizontal)
            } else if let error {
                Spacer(); Text(error); Button("重试") { attempt += 1 }; Spacer()
            } else { Spacer(); ProgressView("正在加载本话…"); Spacer() }
        }
        .onChange(of: page) { value in
            if let pages, pages.images.indices.contains(value) { UserDefaults.standard.set(value, forKey: pageKey) }
        }
        .task(id: "\(chapterIndex):\(attempt)") {
            pages = nil; error = nil
            do {
                let result = try await ComicCatalog.pages(chapter, comic: comic)
                try Task.checkCancellation()
                guard !result.images.isEmpty else { throw ComicFailure("本话没有图片") }
                let defaults = UserDefaults.standard
                let start = requestedPage ?? defaults.integer(forKey: pageKey)
                page = min(max(0, start), result.images.count - 1)
                requestedPage = nil
                defaults.set(page, forKey: pageKey)
                pages = result
                defaults.set(chapter.url.absoluteString, forKey: "comic.chapter." + comic.url.absoluteString)
                if let data = try? JSONEncoder().encode(comic) { defaults.set(data, forKey: "comic.recent." + comic.source.id) }
            } catch { if !Task.isCancelled { self.error = error.localizedDescription } }
        }
    }

    private func open(_ index: Int, at start: Int? = nil) {
        guard chapters.indices.contains(index), index != chapterIndex else { return }
        pages = nil; requestedPage = start; chapterIndex = index
    }
}

private struct ComicPageImage: View {
    let url: URL
    let referer: URL
    let jm: Bool
    @State private var image: UIImage?
    @State private var error: String?
    @State private var attempt = 0

    var body: some View {
        Group {
            if let image {
                GeometryReader { bounds in
                    ScrollView(.vertical) {
                        Image(uiImage: image).resizable().scaledToFit()
                            .frame(width: bounds.size.width)
                            .frame(minHeight: bounds.size.height)
                    }
                }
            } else if let error { VStack { Text(error); Button("重新加载本页") { attempt += 1 } } }
            else { ProgressView() }
        }
        .task(id: "\(url.absoluteString)|\(attempt)") {
            image = nil; error = nil
            do {
                let loaded = try await Self.load(url, referer: referer, jm: jm)
                try Task.checkCancellation()
                image = loaded
            } catch { if !Task.isCancelled { self.error = error.localizedDescription } }
        }
        .onDisappear { image = nil }
    }

    private nonisolated static func load(_ url: URL, referer: URL, jm: Bool) async throws -> UIImage {
        let data = try await ComicCatalog.data(url, referer: referer, headers: jm ? ["X-JM": "1"] : [:])
        try Task.checkCancellation()
        if jm { return try JMService.image(data, url: url) }
        guard let image = UIImage(data: data) else { throw ComicFailure("源站未返回有效图片") }
        return image
    }
}

private struct ComicBrowserView: View {
    let source: ComicSourceEntry
    @State private var reloadID = UUID()

    var body: some View {
        ComicWebView(url: source.base).id(reloadID)
        .navigationTitle(source.name)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                Button {
                    reloadID = UUID()
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
                .accessibilityLabel("重新加载")
            }
        }
    }
}

private struct ComicWebView: UIViewRepresentable {
    let url: URL

    func makeUIView(context: Context) -> WKWebView {
        let webView = WKWebView()
        webView.allowsBackForwardNavigationGestures = true
        webView.load(URLRequest(url: url))
        return webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}
}
