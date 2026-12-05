import Foundation
import CommonCrypto
import CryptoKit
import UIKit

enum JMService {
    private static let base = ComicSourceEntry.jm.base
    private static let headers = ["token": "1c6fa345eea2e10d5a30880ec2a7e0b3", "tokenparam": "1700000000,2.0.20", "X-JM": "1"]

    private static func endpoint(_ path: String, _ query: [URLQueryItem]) throws -> URL {
        try ComicCatalog.url(path, base: base, query: query)
    }

    private static func payload(_ url: URL) async throws -> Any {
        let routes = ReaderNetwork.siteRoutes
        let endpoint = routes.routed(url, site: .jm)
        let data = try await ComicCatalog.data(endpoint, referer: routes.routed(base, site: .jm), headers: headers)
        guard let envelope = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              String(describing: envelope["code"] ?? "") == "200", let value = envelope["data"] else { throw ComicFailure("JM 接口未返回有效数据") }
        guard let text = value as? String else { return value }
        guard let encrypted = Data(base64Encoded: text, options: .ignoreUnknownCharacters), !encrypted.isEmpty else { throw ComicFailure("JM 数据编码异常") }
        let key = Array("880c64833265ad47a928afcf1b1220f5".utf8)
        var output = [UInt8](repeating: 0, count: encrypted.count + kCCBlockSizeAES128)
        let capacity = output.count
        var written = 0
        let status = encrypted.withUnsafeBytes { bytes in
            CCCrypt(CCOperation(kCCDecrypt), CCAlgorithm(kCCAlgorithmAES), CCOptions(kCCOptionECBMode | kCCOptionPKCS7Padding),
                    key, key.count, nil, bytes.baseAddress, bytes.count, &output, capacity, &written)
        }
        guard status == kCCSuccess else { throw ComicFailure("JM 数据解码失败") }
        return try JSONSerialization.jsonObject(with: Data(output.prefix(written)))
    }

    private static func id(_ value: Any?) -> String? {
        let text = value.map { String(describing: $0) } ?? ""
        return text.range(of: #"^[0-9]{1,12}$"#, options: .regularExpression) == nil ? nil : text
    }

    private static func item(_ row: [String: Any], host: URL) throws -> ComicItem? {
        guard let aid = id(row["id"]), let name = row["name"] as? String, !name.isEmpty else { return nil }
        return try ComicItem(title: name, url: endpoint("/album", [.init(name: "id", value: aid)]), source: .jm,
                             coverURL: host.appendingPathComponent("media/albums/\(aid)_3x4.jpg"),
                             author: (row["author"] as? [String])?.joined(separator: "、") ?? row["author"] as? String,
                             summary: row["description"] as? String)
    }

    static func list(_ keyword: String) async throws -> [ComicItem] {
        func album(_ aid: String) async throws -> [ComicItem] {
            let row = try await payload(endpoint("/album", [.init(name: "id", value: aid)])) as? [String: Any] ?? [:]
            return try await item(row, host: imageHost()).map { [$0] } ?? []
        }
        let number = keyword.replacingOccurrences(of: #"^(?i:JM)\s*[-:]?\s*"#, with: "", options: .regularExpression)
        if let aid = id(number) { return try await album(aid) }
        let query = keyword.isEmpty ? [URLQueryItem(name: "page", value: "1"), .init(name: "c", value: ""), .init(name: "order", value: ""), .init(name: "o", value: "mr")] :
            [.init(name: "page", value: "1"), .init(name: "o", value: "mr"), .init(name: "main_tag", value: "0"), .init(name: "search_query", value: keyword)]
        let value = try await payload(endpoint(keyword.isEmpty ? "/categories/filter" : "/search", query))
        let object = value as? [String: Any]
        let rows = value as? [[String: Any]] ?? object?["content"] as? [[String: Any]] ?? []
        let host = await imageHost()
        let items = try rows.compactMap { try item($0, host: host) }
        if items.isEmpty, let aid = id(object?["redirect_aid"]), aid != "0" { return try await album(aid) }
        return items
    }

    static func detail(_ comic: ComicItem) async throws -> ComicDetail {
        guard let row = try await payload(comic.url) as? [String: Any], let aid = id(row["id"]) else { throw ComicFailure("JM 作品没有目录") }
        let series = row["series"] as? [[String: Any]] ?? []
        let episodes = try series.enumerated().compactMap { index, part -> ComicEpisode? in
            guard let cid = id(part["id"]) else { return nil }
            let name = part["name"] as? String ?? ""
            return try ComicEpisode(title: name.isEmpty ? "第 \(index + 1) 话" : name, url: endpoint("/chapter", [.init(name: "id", value: cid)]))
        }
        var full = comic
        full.summary = row["description"] as? String ?? full.summary
        full.author = (row["author"] as? [String])?.joined(separator: "、") ?? full.author
        if full.coverURL == nil { full.coverURL = await imageHost().appendingPathComponent("media/albums/\(aid)_3x4.jpg") }
        if !episodes.isEmpty { return ComicDetail(comic: full, chapters: episodes) }
        return try ComicDetail(comic: full, chapters: [ComicEpisode(title: comic.title, url: endpoint("/chapter", [.init(name: "id", value: aid)]))])
    }

    private static func imageHost() async -> URL {
        if let settings = try? await payload(base.appendingPathComponent("setting")) as? [String: Any],
           let text = settings["img_host"] as? String, let url = URL(string: text), url.scheme == "https", url.host != nil { return url }
        return URL(string: "https://cdn-msp2.jmdanjonproxy.vip/")!
    }

    static func pages(_ chapter: ComicEpisode) async throws -> ComicPageList {
        async let host = imageHost()
        guard let row = try await payload(chapter.url) as? [String: Any], let cid = id(row["id"]),
              let files = row["images"] as? [String], !files.isEmpty else { throw ComicFailure("JM 章节没有返回图片") }
        let directory = await host.appendingPathComponent("media/photos/\(cid)", isDirectory: true)
        let urls = files.compactMap { ComicCatalog.webURL($0, base: directory) }
        guard !urls.isEmpty else { throw ComicFailure("JM 章节图片地址无效") }
        return ComicPageList(images: urls, referer: ReaderNetwork.siteRoutes.routed(base, site: .jm))
    }

    static func image(_ data: Data, url: URL) throws -> UIImage {
        guard let image = UIImage(data: data), let cg = image.cgImage else { throw ComicFailure("无法解码图片") }
        guard url.pathExtension.lowercased() != "gif", let aid = Int(url.deletingLastPathComponent().lastPathComponent), aid >= 220980 else { return image }
        let count: Int
        if aid < 268850 { count = 10 } else {
            let input = "\(aid)\(url.deletingPathExtension().lastPathComponent)"
            let nibble = Int(Insecure.MD5.hash(data: Data(input.utf8)).suffix(1).first ?? 0) & 15
            let ascii = nibble < 10 ? 48 + nibble : 87 + nibble
            count = 2 + 2 * (ascii % (aid < 421926 ? 10 : 8))
        }
        let height = cg.height, width = cg.width
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let renderer = UIGraphicsImageRenderer(size: CGSize(width: CGFloat(width), height: CGFloat(height)), format: format)
        var complete = true
        let restored = renderer.image { _ in
            var top = 0
            for index in 0..<count {
                let rows = height / count + (index == 0 ? height % count : 0)
                guard rows > 0 else { continue }
                let src = CGRect(x: 0, y: CGFloat(height - top - rows), width: CGFloat(width), height: CGFloat(rows))
                guard let strip = cg.cropping(to: src) else { complete = false; return }
                UIImage(cgImage: strip).draw(at: CGPoint(x: 0, y: CGFloat(top)))
                top += rows
            }
        }
        guard complete else { throw ComicFailure("无法还原本页图片") }
        return restored
    }
}
