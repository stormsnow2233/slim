import SwiftUI
import UIKit

struct ReaderView: View {
    let bookID: UUID
    @State private var chapterID: Int
    @EnvironmentObject private var state: AppState
    @AppStorage("reader.fontSize") private var fontSize: Double = 19
    @AppStorage("reader.lineHeight") private var lineHeight: Double = 1.75
    private var lineSpacing: Double { max(0, fontSize * lineHeight - UIFont.systemFont(ofSize: fontSize).lineHeight) }
    @AppStorage("reader.theme") private var readerTheme = 0
    @AppStorage("reader.showProgress") private var showProgress = false
    @AppStorage("reader.paged") private var paged = true
    @State private var showSettings = false
    @State private var controls = true
    @State private var showDirectory = false
    @State private var loading = true
    @State private var retry = 0
    @State private var bodyText = ""

    init(bookID: UUID, chapterID: Int) {
        self.bookID = bookID
        _chapterID = State(initialValue: chapterID)
    }

    private var readerBackground: Color {
        switch readerTheme { case 1: return Color(red: 0.96, green: 0.91, blue: 0.78); case 2: return .black; default: return Color(uiColor: .systemBackground) }
    }
    private var readerForeground: Color { readerTheme == 2 ? .white : .primary }

    private var book: Book? { state.books.first(where: { $0.id == bookID }) }
    private var chapter: Chapter? { book?.chapters.first(where: { $0.id == chapterID }) }

    var body: some View {
        GeometryReader { bounds in
          if paged && !loading && !bodyText.isEmpty {
              NovelPageView(bookID: bookID, chapterID: chapterID,
                            text: (chapter?.title ?? "") + "\n\n" + bodyText, size: bounds.size, font: fontSize, spacing: lineSpacing,
                            color: readerForeground, toggle: { controls.toggle() }, boundary: switchChapter).id(chapterID)
          } else { ScrollView {
            if loading { ProgressView("正在加载正文…").padding() }
            else if bodyText.isEmpty {
                Text("本章暂无正文。").foregroundStyle(readerForeground).padding()
                if chapter?.url != nil { Button("重新加载正文") { retry += 1 } }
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
                guard !bodyText.isEmpty else { return }
                let fraction = event.location.x / max(bounds.size.width, 1)
                if fraction < 0.28 { switchChapter(-1) }
                else if fraction > 0.72 { switchChapter(1) }
                else { controls.toggle() }
            }) }
        }
        .background(readerBackground.ignoresSafeArea())
        .task(id: "\(bookID.uuidString)-\(chapterID)-\(retry)") {
            let requested = chapterID
            loading = true
            bodyText = state.chapterContent(bookID: bookID, chapterID: chapterID)
            if bodyText.isEmpty, chapter?.url != nil {
                await state.loadChapterWithCloudflareRetry(bookID: bookID, chapterID: requested)
                guard !Task.isCancelled, requested == chapterID else { return }
                bodyText = state.chapterContent(bookID: bookID, chapterID: requested)
            }
            loading = false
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
                            HStack { Text(entry.title); Spacer(); if entry.id == chapterID { Text("读到这").font(.caption) } }
                        }.id(entry.id)
                    }.onAppear { proxy.scrollTo(chapterID, anchor: .center) }
                }.navigationTitle("目录").navigationBarTitleDisplayMode(.inline).toolbar { Button("完成") { showDirectory = false } }
            }
        }
        .sheet(isPresented: $showSettings) {
            NavigationStack {
                Form {
                    NovelPreferences()
                    Picker("背景", selection: $readerTheme) {
                        Text("系统").tag(0); Text("护眼").tag(1); Text("夜间").tag(2)
                    }
                    Toggle("显示阅读进度", isOn: $showProgress)
                    Button("恢复默认") { fontSize = 19; lineHeight = 1.75; paged = true; readerTheme = 0 }
                }.navigationTitle("阅读设置")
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
    let bookID: UUID
    let chapterID: Int
    let text: String
    let size: CGSize
    let font: Double
    let spacing: Double
    let color: Color
    let toggle: () -> Void
    let boundary: (Int) -> Void
    @State private var page = 0
    @State private var ranges: [NSRange] = []
    @State private var restored = false
    private var pageKey: String { "novel.page.\(bookID.uuidString).\(chapterID)" }

    var body: some View {
        TabView(selection: $page) {
            ForEach(ranges.indices, id: \.self) { i in
                PageText(text: (text as NSString).substring(with: ranges[i]), font: font, spacing: spacing, color: color)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                    .padding(.horizontal, 22).padding(.vertical, 12).contentShape(Rectangle())
                    .simultaneousGesture(SpatialTapGesture().onEnded { event in
                        let x = event.location.x / max(1, size.width)
                        if x >= 0.28 && x <= 0.72 { toggle(); return }
                        let delta = x < 0.28 ? -1 : 1
                        if ranges.indices.contains(page + delta) { page += delta } else { boundary(delta) }
                    }).tag(i)
            }
        }.tabViewStyle(.page(indexDisplayMode: .never))
        .onChange(of: page) { value in
            if restored, ranges.indices.contains(value) {
                UserDefaults.standard.set(value, forKey: pageKey)
            }
        }
        .task(id: "\(size)-\(font)-\(spacing)-\(text.hashValue)") {
            let available = CGSize(width: size.width - 44, height: size.height - 24)
            guard available.width > 0, available.height > font * 2 else { return }
            let storage = NSTextStorage(attributedString: PageText.attributed(text, font, spacing, color))
            let layout = NSLayoutManager(); storage.addLayoutManager(layout)
            let anchor = ranges.indices.contains(page) ? ranges[page].location : 0
            var chunks: [NSRange] = []; var end = 0
            while end < storage.length {
                let box = NSTextContainer(size: available); box.lineFragmentPadding = 0; layout.addTextContainer(box)
                let range = layout.characterRange(forGlyphRange: layout.glyphRange(for: box), actualGlyphRange: nil)
                guard NSMaxRange(range) > end else { break }
                chunks.append(range); end = NSMaxRange(range)
            }
            ranges = chunks
            if !restored {
                let saved = UserDefaults.standard.integer(forKey: pageKey)
                page = chunks.isEmpty ? 0 : min(max(0, saved), chunks.count - 1)
                restored = true
            } else {
                page = chunks.firstIndex { NSLocationInRange(anchor, $0) } ?? 0
            }
        }
    }
}

private struct PageText: UIViewRepresentable {
    let text: String; let font: Double; let spacing: Double; let color: Color
    static func attributed(_ text: String, _ font: Double, _ spacing: Double, _ color: Color) -> NSAttributedString {
        let style = NSMutableParagraphStyle(); style.lineSpacing = spacing
        return NSAttributedString(string: text, attributes: [.font: UIFont.systemFont(ofSize: font), .paragraphStyle: style, .foregroundColor: UIColor(color)])
    }
    func makeUIView(context: Context) -> UITextView {
        let view = UITextView()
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

    func updateUIView(_ view: UITextView, context: Context) { view.attributedText = Self.attributed(text, font, spacing, color) }
}
