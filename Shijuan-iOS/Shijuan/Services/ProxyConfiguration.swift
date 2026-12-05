import Foundation
import CFNetwork
import Network
import Security

enum SiteProxy: String, CaseIterable, Identifiable {
    case wenku8, esjzone, zlib, jm
    var id: Self { self }
    var name: String {
        switch self { case .wenku8: return "轻小说文库"; case .esjzone: return "ESJ Zone"; case .zlib: return "Z-Library"; case .jm: return "JMcomic" }
    }
    var standard: URL {
        let prefix = self == .esjzone ? "esj" : rawValue
        return URL(string: "https://\(prefix)-proxy.us.ci")!
    }
    var origins: [String] {
        switch self {
        case .wenku8: return ["www.wenku8.cc", "www.wenku8.net", "wenku8.net", "wenku8.cc", "wenku8-proxy.pages.dev", "wenku8-proxy.storm-snow.workers.dev"]
        case .esjzone: return ["www.esjzone.one", "esjzone.one", "www.esjzone.cc", "esjzone.cc", "esjzone.net", "www.esjzone.net", "esj-proxy.pages.dev"]
        case .zlib: return ["z-library.sk", "singlelogin.rs", "zlib-proxy-bs3.pages.dev"]
        case .jm: return ["www.cdnhth.club", "18comic.vip", "jm-proxy.pages.dev", "jm-proxy.storm-snow.workers.dev"]
        }
    }
}

struct ProxyConfiguration: Codable {
    var wenku8BaseURL = SiteProxy.wenku8.standard
    var customBaseURL = ""
    private var siteURLs: [String: URL]?
    var local: LocalProxy?
    var jmDirect: Bool?

    func base(_ site: SiteProxy) -> URL {
        if site == .wenku8 { return wenku8BaseURL }
        return siteURLs?[site.rawValue] ?? site.standard
    }

    mutating func setBase(_ url: URL, for site: SiteProxy) {
        if site == .wenku8 { wenku8BaseURL = url }
        else { if siteURLs == nil { siteURLs = [:] }; siteURLs?[site.rawValue] = url }
    }

    static func origin(_ text: String) -> URL? {
        guard let c = URLComponents(string: text.trimmingCharacters(in: .whitespacesAndNewlines)),
              ["https", "http"].contains(c.scheme?.lowercased()), c.host?.isEmpty == false,
              c.user == nil, c.password == nil, c.query == nil, c.fragment == nil,
              c.path.isEmpty || c.path == "/" else { return nil }
        return c.url
    }

    // Keep book/chapter identities independent of the user's current network route.
    func canonical(_ url: URL, site: SiteProxy) -> URL {
        guard let host = url.host?.lowercased(), site.origins.contains(host) || host == site.standard.host || host == base(site).host else { return url }
        return Self.replaceOrigin(url, with: URL(string: "https://" + site.origins[0])!)
    }

    func routed(_ url: URL, site: SiteProxy) -> URL {
        let original = canonical(url, site: site)
        guard original.host == site.origins[0] else { return url }
        if site == .jm && jmDirect == true { return original }
        return Self.replaceOrigin(original, with: base(site))
    }

    private static func replaceOrigin(_ url: URL, with base: URL) -> URL {
        guard var c = URLComponents(url: url, resolvingAgainstBaseURL: true) else { return url }
        c.scheme = base.scheme; c.host = base.host; c.port = base.port
        return c.url ?? url
    }

    var isValidCustomURL: Bool {
        guard let url = URL(string: customBaseURL.trimmingCharacters(in: .whitespacesAndNewlines)) else { return false }
        return (url.scheme == "https" || url.scheme == "http") && url.host != nil
    }

    mutating func migrateDeprecatedDefaults() {
        for site in SiteProxy.allCases {
            let host = base(site).host ?? ""
            if site.origins.contains(host) && (host.hasSuffix(".pages.dev") || host.hasSuffix(".workers.dev")) { setBase(site.standard, for: site) }
        }
    }
}

struct LocalProxy: Codable, Equatable {
    var enabled = false
    var socks = false
    var host = "127.0.0.1"
    var port = "7890"
    var username = ""
    var valid: Bool { !host.isEmpty && !host.contains(where: { $0.isWhitespace || $0 == "/" }) && UInt16(port).map { $0 > 0 } == true }
}

enum ReaderNetwork {
    private static let lock = NSLock()
    private static var current = URLSession.shared
    private static var routes = ProxyConfiguration()
    static var session: URLSession { lock.lock(); defer { lock.unlock() }; return current }
    static var siteRoutes: ProxyConfiguration { lock.lock(); defer { lock.unlock() }; return routes }

    static func configure(_ routes: ProxyConfiguration, password: String) {
        var next = URLSession.shared
        if let local = routes.local, local.enabled, local.valid, let port = UInt16(local.port), let endpointPort = NWEndpoint.Port(rawValue: port) {
            let config = URLSessionConfiguration.default
            if #available(iOS 17, macOS 14, *) {
                let endpoint = NWEndpoint.hostPort(host: .init(local.host), port: endpointPort)
                let proxy = local.socks ? Network.ProxyConfiguration(socksv5Proxy: endpoint) : Network.ProxyConfiguration(httpCONNECTProxy: endpoint)
                if !local.username.isEmpty { proxy.applyCredential(username: local.username, password: password) }
                config.proxyConfigurations = [proxy]
            } else if local.socks {
                config.connectionProxyDictionary = ["SOCKSEnable": 1, "SOCKSProxy": local.host, "SOCKSPort": Int(port)]
            } else {
                config.connectionProxyDictionary = ["HTTPEnable": 1, "HTTPProxy": local.host, "HTTPPort": Int(port), "HTTPSEnable": 1, "HTTPSProxy": local.host, "HTTPSPort": Int(port)]
            }
            next = URLSession(configuration: config)
        }
        lock.lock(); let previous = current; current = next; self.routes = routes; lock.unlock()
        if previous !== URLSession.shared { previous.finishTasksAndInvalidate() }
    }
}

enum ProxyPassword {
    private static var key: [String: Any] { [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: "com.storm.shijuan.local-proxy", kSecAttrAccount as String: "proxy"] }
    static func read() -> String {
        var query = key; query[kSecReturnData as String] = true
        var value: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &value) == errSecSuccess, let data = value as? Data else { return "" }
        return String(decoding: data, as: UTF8.self)
    }
    static func save(_ text: String) throws {
        let status: OSStatus
        if text.isEmpty { status = SecItemDelete(key as CFDictionary) }
        else {
            let fields = [kSecValueData as String: Data(text.utf8), kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly] as [String: Any]
            let update = SecItemUpdate(key as CFDictionary, fields as CFDictionary)
            status = update == errSecItemNotFound ? SecItemAdd(key.merging(fields) { _, new in new } as CFDictionary, nil) : update
        }
        guard status == errSecSuccess || (text.isEmpty && status == errSecItemNotFound) else { throw NSError(domain: NSOSStatusErrorDomain, code: Int(status)) }
    }
}
