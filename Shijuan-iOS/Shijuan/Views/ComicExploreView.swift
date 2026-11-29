import SwiftUI
import ImageIO

private struct ExploreRequest: Equatable {
    var keyword: String
    var sources: [ComicSourceEntry]
    var revision: Int
}

struct ComicSearchView: View {
    @EnvironmentObject private var state: AppState
    let jmOnly: Bool
    @State private var pickedID: String?
    @State private var input = ""
    @State private var keyword = ""
    @State private var revision = 0
    @State private var batches: [String: [ComicItem]] = [:]
    @State private var failures: [String: String] = [:]
    @State private var currentRequest: ExploreRequest?
    @State private var history: [ComicItem] = []
    @State private var terms: [String] = []
    private var termsKey: String { jmOnly ? "comic.special.search.history" : "comic.search.history" }
    @State private var importing = false
    @FocusState private var searching: Bool

    private var sources: [ComicSourceEntry] {
        state.comicSources
    }
    private var selected: ComicSourceEntry? {
        if jmOnly { return .jm }
        return sources.first { $0.id == pickedID }
    }
    private var request: ExploreRequest {
        ExploreRequest(keyword: keyword, sources: selected == .jm ? [.jm] : sources, revision: revision)
    }
    private var visible: [ComicItem] {
        if let selected { return batches[selected.id] ?? [] }
        return ComicCatalog.merge(sources.compactMap { batches[$0.id] }, keyword: keyword)
    }

    var body: some View {
            VStack(alignment: .leading, spacing: 0) {
                searchField.padding(.horizontal, 16).padding(.vertical, 6)
                HStack {
                    Text(keyword.isEmpty ? "热门榜" : "搜索结果").font(.headline)
                    Text("\(visible.count) 部").font(.caption).foregroundStyle(.secondary)
                    Spacer(); if !jmOnly { sourceMenu }
                }.padding(.horizontal, 16).padding(.vertical, 8)
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 16) {
                        if keyword.isEmpty && !terms.isEmpty {
                            Text("最近搜索").font(.headline)
                            ScrollView(.horizontal, showsIndicators: false) { HStack { ForEach(terms, id: \.self) { term in Button(term) { input = term; submit() }.buttonStyle(.bordered) } } }
                        }
                        let recent = history.filter { selected != nil ? $0.source.id == selected?.id : $0.source != .jm }
                        if keyword.isEmpty && !recent.isEmpty {
                            Text("继续看").font(.headline)
                            ScrollView(.horizontal, showsIndicators: false) {
                                LazyHStack(alignment: .top, spacing: 12) {
                                    ForEach(recent) { item in
                                        NavigationLink(value: item) { ComicCard(comic: item).frame(width: 83) }.buttonStyle(.plain)
                                    }
                                }
                            }
                        }
                        results
                    }.padding(.horizontal, 16).padding(.vertical, 10)
                }.id([keyword, selected?.id ?? ""]).scrollDismissesKeyboard(.interactively)
            }
            .navigationTitle(selected == .jm ? "JM 漫画" : "漫画")
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Menu {
                        Button { importing = true } label: { Label("导入漫画源", systemImage: "square.and.arrow.down") }
                        Button { revision += 1 } label: { Label("刷新", systemImage: "arrow.clockwise") }
                        if let selected, selected != .jm {
                            NavigationLink { ComicBrowserView(source: selected) } label: { Label("打开源站", systemImage: "globe") }
                        }
                    } label: { Label("漫画源与刷新", systemImage: "ellipsis.circle") }
                }
            }
            .navigationDestination(for: ComicItem.self) { ComicDirectory(comic: $0) }
            .navigationDestination(isPresented: $importing) { ComicRuleImportView() }
            .onAppear { loadHistory(); terms = UserDefaults.standard.stringArray(forKey: termsKey) ?? [] }
            .task(id: request) { await load(request) }
    }

    private var searchField: some View {
        HStack {
            Button(action: submit) { Label("搜索", systemImage: "magnifyingglass").labelStyle(.iconOnly) }
            TextField(selected == .jm ? "漫画名或 JM 编号" : "搜漫画名，回车开始", text: $input)
                .focused($searching).submitLabel(.search).onSubmit(submit)
                .onChange(of: input) { if $0.isEmpty { keyword = "" } }
            if !input.isEmpty {
                Button { input = "" } label: { Label("清除搜索", systemImage: "xmark.circle.fill").labelStyle(.iconOnly) }
            }
        }.padding(12).background(Color(uiColor: .secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14))
    }

    private var sourceMenu: some View {
        Menu {
            Button("全部来源") { pickedID = nil }
            ForEach(sources) { source in Button(source.name) { pickedID = source.id } }
        } label: { Label(selected?.name ?? "全部来源", systemImage: "line.3.horizontal.decrease.circle").font(.subheadline) }
    }

    @ViewBuilder private var results: some View {
        let items = visible
        if !items.isEmpty {
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 12, alignment: .top), count: 3), alignment: .leading, spacing: 18) {
                ForEach(items) { item in NavigationLink(value: item) { ComicCard(comic: item) }.buttonStyle(.plain) }
            }
        } else if currentRequest != request || (selected.map { batches[$0.id] == nil } ?? (batches.count < request.sources.count)) {
            ProgressView("正在加载漫画…").frame(maxWidth: .infinity).padding()
        } else {
            VStack(spacing: 10) {
                if let selected, let message = failures[selected.id] { Text(message) }
                else if failures.count == request.sources.count { Text("漫画源暂时无法连接") }
                else if keyword.isEmpty, case .rule? = selected { Text("输入漫画名即可搜索此来源") }
                else { Text(keyword.isEmpty ? "暂无作品" : "没找到「\(keyword)」") }
                Button("重新加载") { revision += 1 }
            }.frame(maxWidth: .infinity).padding().foregroundStyle(.secondary)
        }
    }

    private func submit() {
        searching = false
        let term = input.trimmingCharacters(in: .whitespacesAndNewlines)
        if !term.isEmpty { terms = [term] + terms.filter { $0 != term }.prefix(14); UserDefaults.standard.set(terms, forKey: termsKey) }
        if keyword == term { revision += 1 } else { keyword = term }
    }


    @MainActor private func load(_ query: ExploreRequest) async {
        if currentRequest != query {
            currentRequest = query
            batches = [:]; failures = [:]
        }
        loadHistory()
        let remaining = query.sources.filter { batches[$0.id] == nil }
        await withTaskGroup(of: (String, [ComicItem], String?).self) { group in
            for source in remaining {
                group.addTask {
                    do { return (source.id, try await ComicCatalog.list(source, keyword: query.keyword), nil) }
                    catch { return (source.id, [], error.localizedDescription) }
                }
            }
            for await (id, items, error) in group {
                guard !Task.isCancelled, currentRequest == query else { break }
                batches[id] = items; failures[id] = error
            }
        }
    }

    private func loadHistory() {
        history = ComicHistory.items(for: jmOnly ? [.jm] : sources)
    }
}

enum ComicHistory {
    private static let key = "comic.history.items"
    private static var saved: [ComicItem] {
        guard let data = UserDefaults.standard.data(forKey: key) else { return [] }
        return (try? JSONDecoder().decode([ComicItem].self, from: data)) ?? []
    }

    static func record(_ item: ComicItem) {
        let items = [item] + saved.filter { $0.id != item.id }.prefix(39)
        if let data = try? JSONEncoder().encode(items) { UserDefaults.standard.set(data, forKey: key) }
    }

    static func items(for sources: [ComicSourceEntry]) -> [ComicItem] {
        let defaults = UserDefaults.standard
        let legacy = sources.compactMap { source -> ComicItem? in
            guard let data = defaults.data(forKey: "comic.recent." + source.id) else { return nil }
            return try? JSONDecoder().decode(ComicItem.self, from: data)
        }
        var seen = Set<URL>()
        return (saved + legacy).compactMap { item in
            guard let source = sources.first(where: { $0.id == item.source.id }), seen.insert(item.url).inserted else { return nil }
            var current = item; current.source = source
            return current
        }
    }
}

private struct ComicCard: View {
    let comic: ComicItem
    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            ComicCover(comic: comic)
            Text(comic.title).font(.subheadline.weight(.medium)).lineLimit(2)
            if let author = comic.author, !author.isEmpty { Text(author).font(.caption2).foregroundStyle(.secondary).lineLimit(1) }
            if let latest = comic.latest, !latest.isEmpty { Text(latest).font(.caption2).foregroundStyle(.secondary).lineLimit(1) }
            Text(comic.source.name).font(.caption2).foregroundStyle(Color.accentColor)
        }.accessibilityElement(children: .combine)
    }
}

struct ComicCover: View {
    let comic: ComicItem
    @State private var artwork: UIImage?
    private static let cache: NSCache<NSString, UIImage> = {
        let cache = NSCache<NSString, UIImage>(); cache.totalCostLimit = 24 * 1024 * 1024; return cache
    }()
    static func clearCache() { cache.removeAllObjects() }

    var body: some View {
        RoundedRectangle(cornerRadius: 10).fill(Color(uiColor: .secondarySystemBackground))
            .aspectRatio(0.74, contentMode: .fit)
            .overlay {
                if let artwork { Image(uiImage: artwork).resizable().scaledToFill() }
                else { VStack { Image(systemName: "book.closed"); Text(comic.title).font(.caption).lineLimit(2) }.padding(8).foregroundStyle(.secondary) }
            }.clipShape(RoundedRectangle(cornerRadius: 10)).accessibilityHidden(true)
            .task(id: comic) {
                let key = (comic.source.id + "|" + (comic.coverURL ?? comic.url).absoluteString) as NSString
                artwork = Self.cache.object(forKey: key)
                guard artwork == nil else { return }
                do {
                    var url = comic.coverURL
                    if url == nil { url = try await ComicCatalog.missingCover(comic) }
                    guard let url else { return }
                    let image = try await ComicArtwork.load(url, referer: comic.source.base, jm: comic.source == .jm, thumbnail: true, page: false)
                    try Task.checkCancellation()
                    Self.cache.setObject(image, forKey: key, cost: Int(image.size.width * image.size.height) * 4)
                    artwork = image
                } catch { /* Keep a readable title when the source has no usable cover. */ }
            }
    }
}

enum ComicArtwork {
    static func preparedPage(_ url: URL, referer: URL, jm: Bool) async throws -> UIImage {
        let image = try await load(url, referer: referer, jm: jm)
        try Task.checkCancellation()
        return await image.byPreparingForDisplay() ?? image
    }

    static func load(_ url: URL, referer: URL, jm: Bool, thumbnail: Bool = false, page: Bool = true) async throws -> UIImage {
        let data = try await ComicCatalog.data(url, referer: referer, headers: jm ? ["X-JM": "1"] : [:])
        try Task.checkCancellation()
        if thumbnail && !(jm && page), let source = CGImageSourceCreateWithData(data as CFData, nil) {
            let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: 384]
            if let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) { return UIImage(cgImage: cg) }
        }
        if jm && page {
            let restored = try JMService.image(data, url: url)
            if thumbnail, let small = restored.preparingThumbnail(of: CGSize(width: 320, height: 440)) { return small }
            return restored
        }
        guard let image = UIImage(data: data) else { throw ComicFailure("源站未返回有效图片") }
        return image
    }
}
