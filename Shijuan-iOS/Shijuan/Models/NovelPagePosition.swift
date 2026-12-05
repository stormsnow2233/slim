import Foundation

struct NovelPagePosition {
    let bookID: UUID
    let chapterID: Int
    var defaults = UserDefaults.standard

    private var suffix: String { "\(bookID.uuidString).\(chapterID)" }
    private var pageKey: String { "novel.page.\(suffix)" }
    private var offsetKey: String { "novel.offset.\(suffix)" }

    func resolve(in pages: [NSRange], keeping anchor: Int?) -> (page: Int, offset: Int)? {
        guard let lastPage = pages.last else { return nil }
        if let saved = anchor ?? defaults.object(forKey: offsetKey) as? Int {
            let offset = min(max(0, saved), NSMaxRange(lastPage) - 1)
            if let page = pages.firstIndex(where: { NSLocationInRange(offset, $0) }) {
                return (page, offset)
            }
        }
        let page = min(max(0, defaults.integer(forKey: pageKey)), pages.count - 1)
        return (page, pages[page].location)
    }

    func save(page: Int, offset: Int) {
        defaults.set(page, forKey: pageKey)
        defaults.set(offset, forKey: offsetKey)
    }
}
