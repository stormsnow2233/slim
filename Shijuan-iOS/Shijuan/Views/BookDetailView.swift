import SwiftUI

struct BookDetailView: View {
    @EnvironmentObject private var state: AppState
    let bookID: UUID
    @State private var isCaching = false
    @State private var cacheError: String?
    @State private var isLoadingDetail = false
    @State private var detailError: String?
    @State private var expanded = false
    @State private var descending = false
    @State private var directory = false
    @State private var chapterFilter = ""
    @State private var selectedChapter = 0
    @State private var reading = false

    private var book: Book? { state.books.first(where: { $0.id == bookID }) }

    var body: some View {
        Group {
            if let book {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 16) {
                        HStack(alignment: .top, spacing: 16) {
                            NovelCover(book: book).frame(width: 108)
                            VStack(alignment: .leading, spacing: 8) {
                                Text(book.title).font(.title3.bold())
                                Text("作者：\(Book.knownAuthor(book.author) ?? "书源未提供")").foregroundStyle(.secondary)
                                if !book.sourceName.isEmpty { Text(book.sourceName).font(.caption).foregroundStyle(Color.accentColor) }
                                let active = book.chapters.first { $0.id == book.currentChapterID }
                                if book.sourceName == SiteProxy.zlib.name, let url = book.sourceURL {
                                    Link("打开书籍页面", destination: state.proxy.canonical(url, site: .zlib)).buttonStyle(.borderedProminent)
                                } else { Button { if let chapter = active ?? book.chapters.first { read(chapter) } } label: {
                                    Label(active.map { "继续阅读 · " + $0.title } ?? (isLoadingDetail ? "加载中…" : "开始阅读"), systemImage: "book.fill").lineLimit(2)
                                }
                                .buttonStyle(.borderedProminent).disabled(book.chapters.isEmpty) }
                            }
                        }
                        if !book.intro.isEmpty {
                            Text(book.intro).lineLimit(expanded ? nil : 3).font(.subheadline).foregroundStyle(.secondary)
                            Button(expanded ? "收起" : "展开简介") { expanded.toggle() }.font(.caption)
                        }
                        HStack {
                            if !book.isImported && book.sourceURL != nil {
                                Button { var updated = book; updated.isShelved = !book.onShelf; state.updateBook(updated) } label: {
                                    Label(book.onShelf ? "已在书架" : "加入书架", systemImage: book.onShelf ? "bookmark.fill" : "bookmark")
                                }
                            }
                            if book.sourceName != SiteProxy.zlib.name {
                                Button("目录") { directory = true }.disabled(book.chapters.isEmpty)
                                Button(descending ? "倒序" : "正序") { descending.toggle() }
                            }
                            if let url = FanqieCatalog.bookURL(for: book) {
                                Link("官网", destination: url)
                            }
                            Spacer(); if let last = book.chapters.last { Button("看最新") { read(last) } }
                        }.font(.subheadline)
                        if book.sourceURL != nil && !book.chapters.isEmpty {
                            cacheStatus(book)
                            if let cacheError { Text(cacheError).font(.footnote).foregroundStyle(.secondary) }
                        }
                        if book.sourceName != SiteProxy.zlib.name { Text("目录 · \(book.chapters.count) 章").font(.headline) }
                        if isLoadingDetail { ProgressView("正在加载目录…") }
                        else if book.chapters.isEmpty, book.sourceURL != nil, book.sourceName != SiteProxy.zlib.name {
                            Text(detailError ?? "书源没有返回章节").font(.subheadline).foregroundStyle(.secondary)
                            Button("重新加载目录") { Task { await loadDetail() } }
                        } else if let detailError {
                            Text(detailError).font(.subheadline).foregroundStyle(.secondary)
                        }
                        ForEach(Array((descending ? Array(book.chapters.reversed()) : book.chapters).prefix(12))) { chapter in
                            chapterRow(chapter, current: book.currentChapterID)
                        }
                        if book.chapters.count > 12 { Button("查看全部 \(book.chapters.count) 章") { directory = true } }
                    }.padding(16)
                }
                .sheet(isPresented: $directory) {
                    NavigationStack {
                        List {
                            ForEach((descending ? Array(book.chapters.reversed()) : book.chapters).filter { chapterFilter.isEmpty || $0.title.localizedCaseInsensitiveContains(chapterFilter) }) { chapter in
                                chapterRow(chapter, current: book.currentChapterID)
                            }
                        }
                        .searchable(text: $chapterFilter, prompt: "搜索章节").navigationTitle("目录").navigationBarTitleDisplayMode(.inline)
                        .toolbar { Button("完成") { directory = false } }
                    }
                }
                .navigationDestination(isPresented: $reading) { ReaderView(bookID: book.id, chapterID: selectedChapter) }
                .navigationTitle("详情")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    if FanqieCatalog.bookURL(for: book) != nil && !book.chapters.isEmpty {
                        ToolbarItem(placement: .navigationBarTrailing) {
                            Button("刷新目录") { Task { await loadDetail() } }.disabled(isLoadingDetail)
                        }
                    }
                }
                .task(id: book.id) {
                    if book.sourceName != SiteProxy.zlib.name && book.sourceURL != nil && (book.chapters.isEmpty || book.title == "未命名") { await loadDetail() }
                }
            } else {
                Text("书籍不存在").foregroundStyle(.secondary)
            }
        }
    }

    private func loadDetail() async {
        guard !isLoadingDetail else { return }
        isLoadingDetail = true; detailError = nil
        defer { isLoadingDetail = false }
        do { try await state.loadDetailForBook(bookID: bookID) }
        catch { if !Task.isCancelled { detailError = error.localizedDescription } }
    }

    private func chapterRow(_ chapter: Chapter, current: Int?) -> some View {
        Button { read(chapter) } label: {
            HStack {
                Text(chapter.title); Spacer()
                if chapter.id == current { Text("读到这").font(.caption).foregroundStyle(Color.accentColor) }
                if chapter.isCached { Image(systemName: "checkmark.circle").foregroundStyle(.secondary) }
                else if chapter.isLocked == true { Image(systemName: "lock").accessibilityLabel("未开放正文") }
            }.padding(.vertical, 4).contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    private func cacheStatus(_ book: Book) -> some View {
        let cached = book.chapters.filter(\.isCached).count
        let locked = book.chapters.filter { $0.isLocked == true && !$0.isCached }.count
        return HStack {
            Image(systemName: "arrow.down.circle")
            VStack(alignment: .leading) {
                Text("已缓存 \(cached) / \(book.chapters.count - locked) 章")
                if locked > 0 { Text("\(locked) 章未开放正文").font(.caption).foregroundStyle(.secondary) }
            }
            Spacer()
            if isCaching { Button("暂停") { state.pauseCaching() } }
            else if state.isCachingPaused { Button("恢复") { cacheError = nil; state.resumeCaching() } }
            else if book.chapters.contains(where: \.needsCache) { Button(locked > 0 ? "缓存可读章节" : "整本缓存") { cacheRemaining() } }
        }.font(.subheadline).padding(12).background(.quaternary, in: RoundedRectangle(cornerRadius: 12))
    }

    private func read(_ chapter: Chapter) {
        selectedChapter = chapter.id; directory = false; reading = true
    }

    private func cacheRemaining() {
        guard let current = book else { return }
        isCaching = true
        cacheError = nil
        Task {
            let failure = await state.cacheRemaining(bookID: current.id)
            if FanqieCatalog.bookURL(for: current) != nil { cacheError = failure }
            isCaching = false
        }
    }
}
