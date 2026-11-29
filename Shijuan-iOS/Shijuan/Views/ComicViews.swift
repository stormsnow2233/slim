import SwiftUI
import WebKit

struct ComicRuleImportView: View {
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

struct ComicDirectory: View {
    let comic: ComicItem
    @State private var detail: ComicDetail?
    @State private var attempt = 0
    @State private var error: String?
    @State private var selected: ReaderStart?
    @State private var descending = false
    @State private var preview: ComicPageList?
    @State private var previewError: String?
    @State private var previewAttempt = 0
    @State private var lastChapter: String?
    private var key: String { "comic.chapter." + comic.url.absoluteString }
    private var full: ComicItem { detail?.comic ?? comic }
    private var chapters: [ComicEpisode] { detail?.chapters ?? [] }
    private var resume: ComicEpisode? { chapters.first { $0.url.absoluteString == lastChapter } }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 18) {
                HStack(alignment: .top, spacing: 16) {
                    ComicCover(comic: full).frame(width: 108)
                    VStack(alignment: .leading, spacing: 8) {
                        Text(full.title).font(.title3.bold())
                        Text([full.source.name, full.author].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · "))
                            .font(.subheadline).foregroundStyle(.secondary)
                        if let latest = full.latest, !latest.isEmpty { Text("最新：" + latest).font(.caption) }
                        Button {
                            if let ch = resume ?? chapters.first { selected = ReaderStart(chapter: ch) }
                        } label: { Label(resume.map { "继续看 · " + $0.title } ?? "开始阅读", systemImage: "book.fill").lineLimit(2) }
                        .buttonStyle(.borderedProminent).disabled(chapters.isEmpty)
                    }
                    Spacer(minLength: 0)
                }.padding(14).background(Color.accentColor.opacity(0.08), in: RoundedRectangle(cornerRadius: 16))
                if let summary = full.summary, !summary.isEmpty {
                    Text("简介").font(.headline)
                    Text(summary).font(.subheadline).foregroundStyle(.secondary)
                }
                if let error { Text(error); Button("重新加载目录") { attempt += 1 } }
                else if chapters.isEmpty { ProgressView("正在加载目录…") }
                if let first = chapters.first {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("试读预览 · " + first.title).font(.headline)
                        if let preview {
                            ScrollView(.horizontal, showsIndicators: false) {
                                HStack(spacing: 8) {
                                    ForEach(0..<min(6, preview.images.count), id: \.self) { index in
                                        Button { selected = ReaderStart(chapter: first, page: index) } label: {
                                            PageThumbnail(pages: preview, index: index, jm: full.source == .jm).frame(width: 82)
                                        }.buttonStyle(.plain)
                                    }
                                }
                            }
                        } else if let previewError {
                            Text(previewError).font(.caption); Button("重试预览") { previewAttempt += 1 }
                        } else { ProgressView("正在加载预览…") }
                    }.task(id: previewAttempt) {
                        guard preview == nil else { return }
                        previewError = nil
                        do {
                            let pages = try await ComicCatalog.pages(first, comic: full)
                            try Task.checkCancellation(); preview = pages
                        } catch { if !Task.isCancelled { previewError = error.localizedDescription } }
                    }
                    HStack {
                        Text("话数 · \(chapters.count)").font(.headline); Spacer()
                        Button { descending.toggle() } label: { Label(descending ? "倒序" : "正序", systemImage: "arrow.up.arrow.down") }
                    }
                    ForEach(descending ? Array(chapters.reversed()) : chapters) { chapter in
                        Button { selected = ReaderStart(chapter: chapter) } label: {
                            HStack {
                                Text(chapter.title).foregroundStyle(.primary); Spacer()
                                if resume == chapter { Text("看到这").font(.caption) }
                                Image(systemName: "chevron.right").font(.caption).foregroundStyle(.secondary)
                            }.contentShape(Rectangle())
                        }
                        Divider()
                    }
                }
            }.padding(16)
        }
        .navigationTitle("漫画详情")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: attempt) {
            error = nil
            lastChapter = UserDefaults.standard.string(forKey: key)
            guard detail == nil else { return }
            do { detail = try await ComicCatalog.detail(comic) }
            catch { if !Task.isCancelled { self.error = error.localizedDescription } }
        }
        .fullScreenCover(item: $selected, onDismiss: { lastChapter = UserDefaults.standard.string(forKey: key) }) { start in
            ComicReader(comic: full, chapters: chapters, start: start, preview: start.chapter == chapters.first ? preview : nil)
        }
    }
}

private struct ReaderStart: Identifiable {
    let chapter: ComicEpisode
    var page: Int?
    var id: URL { chapter.url }
}

private struct PageThumbnail: View {
    let pages: ComicPageList
    let index: Int
    let jm: Bool
    @State private var image: UIImage?
    @State private var failed = false

    var body: some View {
        RoundedRectangle(cornerRadius: 8).fill(Color(uiColor: .secondarySystemBackground))
            .aspectRatio(0.72, contentMode: .fit)
            .overlay {
                if let image { Image(uiImage: image).resizable().scaledToFill() }
                else if failed { Image(systemName: "photo").foregroundStyle(.secondary) }
                else { ProgressView() }
            }.clipShape(RoundedRectangle(cornerRadius: 8))
            .overlay(alignment: .bottomTrailing) {
                Text("\(index + 1)").font(.caption2.bold()).foregroundStyle(.white).padding(4)
                    .background(.black.opacity(0.65), in: Capsule()).padding(3)
            }
            .accessibilityLabel("第 \(index + 1) 页")
            .task(id: pages.images[index]) {
                image = nil; failed = false
                do {
                    let loaded = try await ComicArtwork.load(pages.images[index], referer: pages.referer, jm: jm, thumbnail: true)
                    try Task.checkCancellation(); image = loaded
                } catch { if !Task.isCancelled { failed = true } }
            }.onDisappear { image = nil }
    }
}

private struct ComicReader: View {
    let comic: ComicItem
    let chapters: [ComicEpisode]
    @Environment(\.dismiss) private var dismiss
    @AppStorage("comic.reader.vertical") private var vertical = true
    @State private var controls = true
    @State private var overview = false
    let start: ReaderStart
    let preview: ComicPageList?
    @State private var chapterIndex: Int
    @State private var page = 0
    @State private var requestedPage: Int?
    @State private var attempt = 0
    @State private var pages: ComicPageList?
    @State private var error: String?
    private var chapter: ComicEpisode { chapters[chapterIndex] }
    private var pageKey: String { "comic.page." + chapter.url.absoluteString }

    init(comic: ComicItem, chapters: [ComicEpisode], start: ReaderStart, preview: ComicPageList?) {
        self.comic = comic; self.chapters = chapters
        self.start = start; self.preview = preview
        _chapterIndex = State(initialValue: chapters.firstIndex(of: start.chapter) ?? 0)
        _requestedPage = State(initialValue: start.page)
    }

    var body: some View {
        VStack(spacing: 0) {
            if controls {
                HStack {
                    Button { dismiss() } label: { Label("返回详情", systemImage: "chevron.left").labelStyle(.iconOnly) }
                    Text(chapter.title).font(.headline).lineLimit(1); Spacer()
                    Menu {
                        Picker("阅读方式", selection: $vertical) {
                            Text("上下滚动").tag(true); Text("左右翻页").tag(false)
                        }
                    } label: { Label(vertical ? "上下滚动" : "左右翻页", systemImage: vertical ? "arrow.up.and.down" : "arrow.left.and.right").font(.subheadline) }
                }.padding(.horizontal).frame(minHeight: 44)
            }
            if let pages, pages.images.indices.contains(page) {
                Group {
                    if vertical {
                        ComicScrollPages(pages: pages, jm: comic.source == .jm, page: $page, toggleControls: { controls.toggle() })
                            .id(chapter.url)
                    } else {
                        TabView(selection: $page) {
                            ForEach(pages.images.indices, id: \.self) { i in
                                ComicPageImage(url: pages.images[i], referer: pages.referer, jm: comic.source == .jm).tag(i)
                            }
                        }.tabViewStyle(.page(indexDisplayMode: .never))
                            .simultaneousGesture(TapGesture().onEnded { controls.toggle() })
                    }
                }.overlay(alignment: .bottomTrailing) {
                    if !controls { Text("\(page + 1) / \(pages.images.count)").font(.caption.monospacedDigit()).padding(5).background(.regularMaterial, in: Capsule()).padding(8).allowsHitTesting(false) }
                }
                if controls {
                    HStack {
                        Button(vertical || page == 0 ? "上一话" : "上一页") {
                            if !vertical && page > 0 { page -= 1 } else { open(chapterIndex - 1, at: vertical ? 0 : Int.max) }
                        }.disabled((vertical || page == 0) && chapterIndex == 0)
                        Spacer(); Button { overview = true } label: {
                            Label("\(page + 1) / \(pages.images.count)", systemImage: "square.grid.3x3").monospacedDigit()
                        }.accessibilityLabel("页面预览，第 \(page + 1) 页，共 \(pages.images.count) 页")
                        Spacer(); Button(vertical || page + 1 == pages.images.count ? "下一话" : "下一页") {
                            if !vertical && page + 1 < pages.images.count { page += 1 } else { open(chapterIndex + 1, at: 0) }
                        }.disabled((vertical || page + 1 == pages.images.count) && chapterIndex + 1 == chapters.count)
                        Menu {
                            ForEach(chapters.indices, id: \.self) { i in Button(chapters[i].title) { open(i) } }
                        } label: { Label("章节目录", systemImage: "list.bullet").labelStyle(.iconOnly) }
                    }.padding(.horizontal).frame(minHeight: 48)
                }
            } else if let error {
                Spacer(); Text(error); Button("重试") { attempt += 1 }; Spacer()
            } else { Spacer(); ProgressView("正在加载本话…"); Spacer() }
        }
        .sheet(isPresented: $overview) {
            if let pages {
                NavigationStack {
                    ScrollViewReader { proxy in
                        ScrollView {
                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 80, maximum: 120))], spacing: 10) {
                                ForEach(pages.images.indices, id: \.self) { i in
                                    Button { page = i; overview = false } label: {
                                        PageThumbnail(pages: pages, index: i, jm: comic.source == .jm)
                                            .overlay { if i == page { RoundedRectangle(cornerRadius: 8).stroke(Color.accentColor, lineWidth: 3) } }
                                    }.buttonStyle(.plain).id(i)
                                }
                            }.padding()
                        }.onAppear { proxy.scrollTo(page, anchor: .center) }
                    }.navigationTitle("页面预览").navigationBarTitleDisplayMode(.inline)
                        .toolbar { Button("完成") { overview = false } }
                }
            }
        }
        .onChange(of: page) { value in
            if let pages, pages.images.indices.contains(value) { UserDefaults.standard.set(value, forKey: pageKey) }
        }
        .task(id: "\(chapterIndex):\(attempt)") {
            pages = nil; error = nil
            do {
                let result: ComicPageList
                if chapter == start.chapter, let preview { result = preview }
                else { result = try await ComicCatalog.pages(chapter, comic: comic) }
                try Task.checkCancellation()
                guard !result.images.isEmpty else { throw ComicFailure("本话没有图片") }
                let defaults = UserDefaults.standard
                let savedPage = requestedPage ?? defaults.integer(forKey: pageKey)
                page = min(max(0, savedPage), result.images.count - 1)
                requestedPage = nil
                defaults.set(page, forKey: pageKey)
                pages = result
                defaults.set(chapter.url.absoluteString, forKey: "comic.chapter." + comic.url.absoluteString)
                ComicHistory.record(comic)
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
                let loaded = try await ComicArtwork.load(url, referer: referer, jm: jm)
                try Task.checkCancellation()
                image = loaded
            } catch { if !Task.isCancelled { self.error = error.localizedDescription } }
        }
        .onDisappear { image = nil }
    }

}

struct ComicBrowserView: View {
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
