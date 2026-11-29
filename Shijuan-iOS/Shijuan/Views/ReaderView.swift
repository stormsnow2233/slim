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
          ScrollView {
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
            })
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
