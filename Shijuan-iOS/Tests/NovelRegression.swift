import Foundation

@main struct NovelRegression {
    static func main() throws {
        let dom = MiniHTML.parse("<article><p>第一段</p><p>第二段<br>换行</p></article>")
        let fragment = RuleEngine.evaluate(expression: "article@html", on: dom, base: nil)
        precondition(NovelText.plain(fragment) == "第一段\n第二段\n换行")
        let escaped = "甲&amp;lt;/p&amp;gt;&amp;lt;p&amp;gt;乙"
        let payload = try JSONSerialization.data(withJSONObject: ["data": ["html": escaped]])
        let body = try RemoteCatalog.decodeContent(payload)
        precondition(body == "甲\n乙")
        precondition(NovelText.plain("甲&#60;/p&#62;&#60;p&#62;乙") == body)
        precondition(NovelText.plain("2 < 3，<山名>，A &amp; B") == "2 < 3，<山名>，A & B")

        let uuid = UUID()
        let oldRecord: [String: Any] = ["id": uuid.uuidString, "title": "原来的书名", "author": "原作者",
            "progress": 0.5, "isDownloaded": true, "sourceName": "样例", "intro": "简介", "isImported": false,
            "currentChapterID": 36, "chapters": [["id": 36, "title": "第二章", "content": escaped, "isCached": true]]]
        var book = try JSONDecoder().decode(Book.self, from: JSONSerialization.data(withJSONObject: oldRecord))
        precondition(book.onShelf && book.id == uuid && book.currentChapterID == 36)
        let missing = try JSONDecoder().decode(RemoteDetail.self, from: Data(#"{"data":{"chapters":[]}}"#.utf8))
        for title in [missing.title, " 未命名 ", "  "] {
            book.mergeMetadata(title: title, author: "未知作者", intro: "", cover: nil)
            precondition(book.title == "原来的书名" && book.author == "原作者")
        }
        book.isShelved = false
        let reopened = try JSONDecoder().decode(Book.self, from: JSONEncoder().encode(book))
        precondition(!reopened.onShelf && reopened.id == uuid && reopened.currentChapterID == 36)
        precondition(NovelText.plain(reopened.chapters[0].content) == body)
        print("Passed: rule HTML, escaped proxy and legacy bodies, literal text, title merge, bookshelf and progress round trip")
    }
}
