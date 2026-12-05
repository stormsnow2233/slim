import SwiftUI
import UIKit

struct ReaderView: View {
    let bookID: UUID
    @State private var chapterID: Int
    @EnvironmentObject private var state: AppState
    @EnvironmentObject private var novelBackground: NovelBackground
    @AppStorage("reader.fontSize") private var fontSize: Double = 19
    @AppStorage("reader.lineHeight") private var lineHeight: Double = 1.75
    private var lineSpacing: Double { max(0, fontSize * lineHeight - UIFont.systemFont(ofSize: fontSize).lineHeight) }
    @AppStorage("reader.theme") private var readerTheme = 0
    @AppStorage("reader.showProgress") private var showProgress = false
    @AppStorage("reader.paged") private var paged = true
    @State private var showSettings = false
    @State private var controls = true
    @State private var showDirectory = false
    @State private var loadedChapterID: Int?
    @State private var retry = 0
    @State private var bodyText = ""
    @State private var chapterError: Error?

    init(bookID: UUID, chapterID: Int) {
        self.bookID = bookID
        _chapterID = State(initialValue: chapterID)
    }

    private var readerBackground: Color {
        switch readerTheme { case 1: return Color(red: 0.96, green: 0.91, blue: 0.78); case 2: return .black; default: return Color(uiColor: .systemBackground) }
    }
    private var readerForeground: Color {
        switch readerTheme { case 1: return .black; case 2: return .white; default: return Color(uiColor: .label) }
    }

    private var background: some View {
        readerBackground.overlay {
            if let image = novelBackground.image {
                GeometryReader { bounds in
                    Image(uiImage: image).resizable().scaledToFill()
                        .frame(width: bounds.size.width, height: bounds.size.height)
                        .clipped().opacity(0.34)
                }
            }
        }.ignoresSafeArea().allowsHitTesting(false).accessibilityHidden(true)
    }

    private var book: Book? { state.books.first(where: { $0.id == bookID }) }
    private var chapter: Chapter? { book?.chapters.first(where: { $0.id == chapterID }) }
    private var loading: Bool { loadedChapterID != chapterID }
    private var hasNextChapter: Bool {
        guard let book, let index = book.chapters.firstIndex(where: { $0.id == chapterID }) else { return false }
        return index + 1 < book.chapters.count
    }

    var body: some View {
        GeometryReader { bounds in
          if paged && !loading && !bodyText.isEmpty {
              NovelPageView(position: NovelPagePosition(bookID: bookID, chapterID: chapterID),
                            text: (chapter?.title ?? "") + "\n\n" + bodyText, size: bounds.size, font: fontSize, spacing: lineSpacing,
                            color: readerForeground, hasNextChapter: hasNextChapter,
                            toggle: { controls.toggle() }, boundary: switchChapter).id(chapterID)
          } else { ScrollView {
            if loading { ProgressView("正在加载正文…").padding() }
            else if bodyText.isEmpty {
                Text(chapterError?.localizedDescription ?? "本章暂无正文。").foregroundStyle(readerForeground).padding()
                if let url = chapter?.url {
                    if (chapterError as? RuleEngineError) == .qqReadingSubscriptionRequired {
                        Link("前往 QQ 阅读", destination: url).buttonStyle(.borderedProminent)
                    } else if let failure = chapterError as? FanqieCatalog.Failure, failure.opensWebsite {
                        Link("前往番茄小说", destination: url).buttonStyle(.borderedProminent)
                    } else {
                        Button("重新加载正文") { retry += 1 }
                    }
                }
            } else {
                VStack(alignment: .leading, spacing: 16) {
                    Text(chapter?.title ?? "").font(.title2.bold())
                    Text(bodyText)
                    .font(.system(size: fontSize))
                    .lineSpacing(lineSpacing)
                    .textSelection(.enabled)
                }.foregroundStyle(readerForeground).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 22).padding(.vertical, 12)
            }
          }.id(chapterID).frame(maxWidth: .infinity).contentShape(Rectangle())
            .simultaneousGesture(SpatialTapGesture().onEnded { event in
                 guard !loading, !bodyText.isEmpty else { return }
                let fraction = event.location.x / max(bounds.size.width, 1)
                if fraction < 0.28 { switchChapter(-1) }
                else if fraction > 0.72 { switchChapter(1) }
                else { controls.toggle() }
            }) }
        }
        .background { background }
        .task(id: "\(bookID.uuidString)-\(chapterID)-\(retry)") {
            guard !Task.isCancelled else { return }
            let requested = chapterID
            loadedChapterID = nil
            chapterError = nil
            var content = state.chapterContent(bookID: bookID, chapterID: requested)
            if content.isEmpty, chapter?.url != nil {
                do {
                    try await state.loadChapterWithCloudflareRetry(bookID: bookID, chapterID: requested)
                } catch {
                    guard !Task.isCancelled, requested == chapterID else { return }
                    chapterError = error
                }
                guard !Task.isCancelled, requested == chapterID else { return }
                content = state.chapterContent(bookID: bookID, chapterID: requested)
            }
            bodyText = content
            loadedChapterID = requested
            if !bodyText.isEmpty { updateProgress() }
        }
        .navigationTitle(book?.title ?? "阅读").navigationBarTitleDisplayMode(.inline)
        .toolbar(controls ? .visible : .hidden, for: .navigationBar)
        .safeAreaInset(edge: .bottom) {
            if controls, let book, let index = book.chapters.firstIndex(where: { $0.id == chapterID }) {
                VStack(spacing: 8) {
                    if showProgress { Text("\(index + 1) / \(book.chapters.count)").font(.caption) }
                    HStack {
                        Button("上一章") { switchChapter(-1) }.disabled(index == 0)
                        Spacer(); Button("目录") { showDirectory = true }
                        Spacer(); Button("设置") { showSettings = true }
                        Spacer(); Button("下一章") { switchChapter(1) }.disabled(index + 1 >= book.chapters.count)
                    }
                }.padding().background(.regularMaterial)
            }
        }
        .sheet(isPresented: $showDirectory) {
            NavigationStack {
                ScrollViewReader { proxy in
                    List(book?.chapters ?? []) { entry in
                        Button { chapterID = entry.id; showDirectory = false } label: {
                            HStack {
                                Text(entry.title)
                                Spacer()
                                if entry.id == chapterID { Text("读到这").font(.caption) }
                                if entry.isLocked == true && !entry.isCached { Image(systemName: "lock").accessibilityLabel("未开放正文") }
                            }
                        }.id(entry.id)
                    }.onAppear { proxy.scrollTo(chapterID, anchor: .center) }
                }.navigationTitle("目录").navigationBarTitleDisplayMode(.inline).toolbar { Button("完成") { showDirectory = false } }
            }
        }
        .sheet(isPresented: $showSettings) {
            NavigationStack {
                Form { NovelPreferences() }.navigationTitle("阅读设置")
                    .toolbar { Button("完成") { showSettings = false } }
            }
        }
    }

    private func switchChapter(_ delta: Int) {
        guard let book, let current = book.chapters.firstIndex(where: { $0.id == chapterID }),
              book.chapters.indices.contains(current + delta) else { controls = true; return }
        chapterID = book.chapters[current + delta].id
    }

    private func updateProgress() {
        guard let book, let index = book.chapters.firstIndex(where: { $0.id == chapterID }), !book.chapters.isEmpty else { return }
        var updated = book
        updated.progress = Double(index + 1) / Double(book.chapters.count)
        updated.currentChapterID = chapterID
        updated.lastReadAt = Date()
        state.updateBook(updated)
    }
}

private struct NovelPageView: View {
    let position: NovelPagePosition
    let text: String
    let size: CGSize
    let font: Double
    let spacing: Double
    let color: Color
    let hasNextChapter: Bool
    let toggle: () -> Void
    let boundary: (Int) -> Void
    @State private var page = 0
    @State private var ranges: [NSRange] = []
    @State private var anchor: Int?
    private static let nextChapterTag = -1

    private struct Layout: Equatable {
        let size: CGSize
        let font: Double
        let spacing: Double
        let text: String
    }

    var body: some View {
        TabView(selection: Binding(get: { page }, set: selectPage)) {
            ForEach(ranges.indices, id: \.self) { i in
                PageText(text: (text as NSString).substring(with: ranges[i]), font: font, spacing: spacing, color: color)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                    .padding(.horizontal, 22).padding(.vertical, 12).contentShape(Rectangle())
                    .simultaneousGesture(SpatialTapGesture().onEnded { event in
                        let x = event.location.x / max(1, size.width)
                        if x >= 0.28 && x <= 0.72 { toggle(); return }
                        let delta = x < 0.28 ? -1 : 1
                        let target = page + delta
                        if ranges.indices.contains(target) { selectPage(target) } else { boundary(delta) }
                    }).tag(i)
            }
            // A real trailing page lets the native pager finish the swipe before changing chapters.
            if hasNextChapter && !ranges.isEmpty {
                Text("下一章").foregroundStyle(color.opacity(0.65))
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .tag(Self.nextChapterTag)
            }
        }.tabViewStyle(.page(indexDisplayMode: .never))
        .task(id: Layout(size: size, font: font, spacing: spacing, text: text)) {
            if !Task.isCancelled { paginate() }
        }
    }

    private func selectPage(_ index: Int) {
        guard ranges.indices.contains(page), index != page else { return }
        if index == Self.nextChapterTag, hasNextChapter, page == ranges.count - 1 {
            page = index
            boundary(1)
            return
        }
        guard ranges.indices.contains(index) else { return }
        page = index
        let offset = ranges[index].location
        anchor = offset
        position.save(page: index, offset: offset)
    }

    private func paginate() {
        let available = CGSize(width: size.width - 44, height: size.height - 24)
        guard available.width > 0, available.height > font * 2 else { return }
        let storage = NSTextStorage(attributedString: PageText.attributed(text, font, spacing))
        let layout = NSLayoutManager()
        storage.addLayoutManager(layout)
        var chunks: [NSRange] = []
        var end = 0
        while end < storage.length {
            let box = NSTextContainer(size: available)
            box.lineFragmentPadding = 0
            layout.addTextContainer(box)
            let range = layout.characterRange(forGlyphRange: layout.glyphRange(for: box), actualGlyphRange: nil)
            guard NSMaxRange(range) > end else { break }
            chunks.append(range)
            end = NSMaxRange(range)
        }
        guard let restored = position.resolve(in: chunks, keeping: anchor) else { return }
        ranges = chunks
        page = restored.page
        anchor = restored.offset
        position.save(page: restored.page, offset: restored.offset)
    }
}

private struct PageText: UIViewRepresentable {
    let text: String; let font: Double; let spacing: Double; let color: Color
    static func attributed(_ text: String, _ font: Double, _ spacing: Double, color: Color? = nil) -> NSAttributedString {
        let style = NSMutableParagraphStyle()
        style.lineSpacing = spacing
        var attributes: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: font), .paragraphStyle: style]
        if let color { attributes[.foregroundColor] = UIColor(color) }
        return NSAttributedString(string: text, attributes: attributes)
    }
    func makeUIView(context: Context) -> UITextView {
        let view = UITextView(usingTextLayoutManager: false)
        view.isEditable = false
        view.isScrollEnabled = false
        view.backgroundColor = .clear
        view.textContainerInset = .zero
        view.textContainer.lineFragmentPadding = 0
        view.textContainer.maximumNumberOfLines = 0
        view.textContainer.lineBreakMode = .byWordWrapping
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        view.setContentCompressionResistancePriority(.defaultLow, for: .vertical)
        return view
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UITextView, context: Context) -> CGSize? {
        let width = max(1, proposal.width ?? UIScreen.main.bounds.width - 44)
        let fitted = uiView.sizeThatFits(CGSize(width: width, height: .greatestFiniteMagnitude))
        return CGSize(width: width, height: proposal.height ?? fitted.height)
    }

    func updateUIView(_ view: UITextView, context: Context) {
        let content = Self.attributed(text, font, spacing, color: color)
        if view.attributedText != content { view.attributedText = content }
    }
}
