import SwiftUI
import UIKit

struct ReaderView: View {
    let bookID: UUID
    @State private var chapterID: Int
    @EnvironmentObject private var state: AppState
    @AppStorage("reader.fontSize") private var fontSize: Double = 18
    @AppStorage("reader.lineSpacing") private var lineSpacing: Double = 8
    @AppStorage("reader.theme") private var readerTheme = 0
    @AppStorage("reader.showProgress") private var showProgress = false
    @State private var showSettings = false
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
        ScrollView {
            if loading { ProgressView("正在加载正文…").padding() }
            else if bodyText.isEmpty {
                Text("本章暂无正文。").foregroundStyle(readerForeground).padding()
                if chapter?.url != nil { Button("重新加载正文") { retry += 1 } }
            } else {
                Text(bodyText)
                    .font(.system(size: fontSize))
                    .lineSpacing(lineSpacing)
                    .foregroundStyle(readerForeground)
                    .textSelection(.enabled)
                    .padding()
            }
        }
        .id(chapterID)
        .background(readerBackground.ignoresSafeArea())
        .task(id: "\(bookID.uuidString)-\(chapterID)-\(retry)") {
            let requested = chapterID
            loading = true
            bodyText = state.chapterContent(bookID: bookID, chapterID: chapterID)
            if bodyText.isEmpty { bodyText = chapter?.content ?? "" }
            if bodyText.isEmpty, chapter?.url != nil {
                await state.loadChapterWithCloudflareRetry(bookID: bookID, chapterID: requested)
                guard !Task.isCancelled, requested == chapterID else { return }
                bodyText = state.chapterContent(bookID: bookID, chapterID: requested)
            }
            loading = false
            if !bodyText.isEmpty { updateProgress() }
        }
        .navigationTitle(chapter?.title ?? "阅读")
        .safeAreaInset(edge: .bottom) {
            if let book, let index = book.chapters.firstIndex(where: { $0.id == chapterID }) {
                HStack {
                    Button("上一章") { chapterID = book.chapters[index - 1].id }.disabled(index == 0)
                    Spacer()
                    if showProgress { Text("\(index + 1) / \(book.chapters.count)").font(.caption) }
                    Spacer()
                    Button("下一章") { chapterID = book.chapters[index + 1].id }.disabled(index + 1 >= book.chapters.count)
                }.padding().background(.regularMaterial)
            }
        }
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                Button { showSettings = true } label: { Label("排版", systemImage: "textformat.size") }
            }
        }
        .sheet(isPresented: $showSettings) {
            NavigationStack {
                Form {
                    Text("字号 \(Int(fontSize))")
                    Slider(value: $fontSize, in: 14...28, step: 1) { Text("字号") }
                    Text("行距 \(Int(lineSpacing))")
                    Slider(value: $lineSpacing, in: 0...20, step: 1) { Text("行距") }
                    Picker("背景", selection: $readerTheme) {
                        Text("系统").tag(0); Text("护眼").tag(1); Text("夜间").tag(2)
                    }
                    Toggle("显示阅读进度", isOn: $showProgress)
                    Button("恢复默认") { fontSize = 18; lineSpacing = 8; readerTheme = 0 }
                }.navigationTitle("阅读设置")
                    .toolbar { Button("完成") { showSettings = false } }
            }
        }
    }

    private func updateProgress() {
        guard let book, let index = book.chapters.firstIndex(where: { $0.id == chapterID }), !book.chapters.isEmpty else { return }
        var updated = book
        updated.progress = Double(index + 1) / Double(book.chapters.count)
        updated.currentChapterID = chapterID
        state.updateBook(updated)
    }
}
