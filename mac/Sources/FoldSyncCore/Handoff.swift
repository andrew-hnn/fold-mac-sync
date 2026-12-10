import Foundation

extension MessageType {
    public static let handoff = "handoff"
    public static let handoffOpen = "handoff_open"
    public static let handoffTarget = "handoff_target"
    public static let handoffIconRequest = "handoff_icon_req"
    public static let handoffIcon = "handoff_icon"
}

/// Body of `handoff` (Fold -> Mac, protocol v6): the app open on the Fold. See docs/protocol.md, "Handoff (v6)".
public struct HandoffInfo: Equatable {
    public var pkg: String
    public var app: String
    /// http/https/geo/mailto deep link the app's task was opened with.
    public var link: String?
    /// Content hash of the app icon; the bytes come separately (`handoff_icon`) when the Mac lacks them.
    public var iconHash: String?
    /// Decoded PNG sent inline (Fold builds before the icon cache).
    public var icon: Data?

    public init(pkg: String, app: String, link: String? = nil, iconHash: String? = nil, icon: Data? = nil) {
        self.pkg = pkg
        self.app = app
        self.link = link
        self.iconHash = iconHash
        self.icon = icon
    }
}

/// Parsed `handoff`: an app is open, or nothing is.
public enum HandoffUpdate: Equatable {
    case nothingOpen
    case open(HandoffInfo)

    /// Nil if `t` is not `handoff` or the body is malformed (`pkg` neither a non-empty string nor null).
    public init?(message: Message) {
        guard message.t == MessageType.handoff else { return nil }
        self.init(body: message.body)
    }

    public init?(body: [String: JSONValue]) {
        switch body["pkg"] {
        case .null?, nil:
            self = .nothingOpen
        case .string(let pkg)? where !pkg.isEmpty:
            let app = body["app"]?.stringValue.flatMap { $0.isEmpty ? nil : $0 } ?? pkg
            let link = body["link"]?.stringValue.flatMap { $0.isEmpty ? nil : $0 }
            var icon: Data?
            if let b64 = body["icon"]?.stringValue, !b64.isEmpty {
                icon = Data(base64Encoded: b64, options: .ignoreUnknownCharacters)
            }
            let hash = body["iconHash"]?.stringValue.flatMap(HandoffIcon.validHash)
            self = .open(HandoffInfo(pkg: pkg, app: app, link: link, iconHash: hash, icon: icon))
        default:
            return nil
        }
    }
}

/// Body of `handoff_icon` (Fold -> Mac): the app icon the Mac asked for with `handoff_icon_req`.
public struct HandoffIcon: Equatable {
    public var pkg: String
    public var hash: String
    /// Decoded PNG.
    public var png: Data

    public init(pkg: String, hash: String, png: Data) {
        self.pkg = pkg
        self.hash = hash
        self.png = png
    }

    public init?(message: Message) {
        guard message.t == MessageType.handoffIcon else { return nil }
        self.init(body: message.body)
    }

    public init?(body: [String: JSONValue]) {
        guard let pkg = body["pkg"]?.stringValue, !pkg.isEmpty,
              let hash = body["hash"]?.stringValue.flatMap(Self.validHash),
              let b64 = body["icon"]?.stringValue, !b64.isEmpty,
              let png = Data(base64Encoded: b64, options: .ignoreUnknownCharacters), !png.isEmpty
        else { return nil }
        self.init(pkg: pkg, hash: hash, png: png)
    }

    /// Lowercase hex, 8-64 chars (it becomes part of a file name), else nil.
    public static func validHash(_ s: String) -> String? {
        let h = s.lowercased()
        guard (8...64).contains(h.count), h.allSatisfy({ $0.isHexDigit && $0.isASCII }) else { return nil }
        return h
    }

    /// Cache file name for an icon: "<safe pkg>@<hash>.png". Nil for an empty pkg or bad hash.
    public static func fileName(pkg: String, hash: String) -> String? {
        guard let h = validHash(hash), let base = NotifPayload.iconFileName(pkg: pkg) else { return nil }
        return String(base.dropLast(4)) + "@" + h + ".png"
    }
}

/// Body of `handoff_target` (Fold -> Mac): what the deep read found after a Dock click.
public struct HandoffTarget: Equatable {
    public var pkg: String
    public var live: Bool
    public var link: String?
    public var url: String?
    public var place: String?
    public var mediaTitle: String?
    public var mediaArtist: String?
    public var web: [String]

    public init(pkg: String, live: Bool = true, link: String? = nil, url: String? = nil, place: String? = nil,
                mediaTitle: String? = nil, mediaArtist: String? = nil, web: [String] = []) {
        self.pkg = pkg
        self.live = live
        self.link = link
        self.url = url
        self.place = place
        self.mediaTitle = mediaTitle
        self.mediaArtist = mediaArtist
        self.web = web
    }

    public init?(message: Message) {
        guard message.t == MessageType.handoffTarget else { return nil }
        self.init(body: message.body)
    }

    public init?(body: [String: JSONValue]) {
        guard let pkg = body["pkg"]?.stringValue, !pkg.isEmpty else { return nil }
        func str(_ k: String) -> String? { body[k]?.stringValue.flatMap { $0.isEmpty ? nil : $0 } }
        self.pkg = pkg
        if case .bool(let b)? = body["live"] { live = b } else { live = true }
        link = str("link")
        url = str("url")
        place = str("place")
        if case .object(let m)? = body["media"] {
            mediaTitle = m["title"]?.stringValue.flatMap { $0.isEmpty ? nil : $0 }
            mediaArtist = m["artist"]?.stringValue.flatMap { $0.isEmpty ? nil : $0 }
        } else {
            mediaTitle = nil
            mediaArtist = nil
        }
        if case .array(let a)? = body["web"] {
            web = a.compactMap { $0.stringValue }.filter { !$0.isEmpty }
        } else {
            web = []
        }
    }
}

extension Message {
    /// `handoff_open` (Mac -> Fold): the Dock icon for `pkg` was clicked.
    public static func handoffOpen(from: String, pkg: String) -> Message {
        Message(t: MessageType.handoffOpen, from: from, body: ["pkg": .string(pkg)])
    }

    /// `handoff_icon_req` (Mac -> Fold): the Mac has no cached icon for `pkg` with `hash`.
    public static func handoffIconRequest(from: String, pkg: String, hash: String) -> Message {
        Message(t: MessageType.handoffIconRequest, from: from, body: ["pkg": .string(pkg), "hash": .string(hash)])
    }
}

/// What a click on the Dock icon does on the Mac.
public enum HandoffAction: Equatable {
    /// Open with the default handler (browser, Mail).
    case open(URL)
    /// Launch the installed Mac app with this bundle id.
    case launchApp(String)
    case nothing
}

/// Android package -> Mac counterpart. Bundle ids are tried in order; `site` is the web fallback.
public struct HandoffAppEntry: Equatable {
    public var macBundleIds: [String]
    public var site: String?
    /// Search URL prefix for media titles (query appended, percent-encoded).
    public var mediaSearch: String?

    public init(macBundleIds: [String] = [], site: String? = nil, mediaSearch: String? = nil) {
        self.macBundleIds = macBundleIds
        self.site = site
        self.mediaSearch = mediaSearch
    }
}

public enum HandoffResolver {
    /// Known apps. Packages not listed fall back to the Fold's verified web domains.
    public static let apps: [String: HandoffAppEntry] = [
        "com.google.android.youtube": .init(site: "https://www.youtube.com",
                                            mediaSearch: "https://www.youtube.com/results?search_query="),
        "com.google.android.apps.youtube.music": .init(site: "https://music.youtube.com",
                                                       mediaSearch: "https://music.youtube.com/search?q="),
        "com.spotify.music": .init(macBundleIds: ["com.spotify.client"], site: "https://open.spotify.com",
                                   mediaSearch: "https://open.spotify.com/search/"),
        "com.netflix.mediaclient": .init(site: "https://www.netflix.com", mediaSearch: "https://www.netflix.com/search?q="),
        "com.google.android.apps.maps": .init(site: "https://www.google.com/maps"),
        "com.google.android.gm": .init(site: "https://mail.google.com"),
        "com.google.android.apps.docs.editors.docs": .init(site: "https://docs.google.com/document/"),
        "com.google.android.apps.docs.editors.sheets": .init(site: "https://docs.google.com/spreadsheets/"),
        "com.google.android.apps.docs.editors.slides": .init(site: "https://docs.google.com/presentation/"),
        "com.google.android.apps.docs": .init(site: "https://drive.google.com"),
        "com.google.android.calendar": .init(site: "https://calendar.google.com"),
        "com.google.android.apps.photos": .init(site: "https://photos.google.com"),
        "com.google.android.apps.messaging": .init(site: "https://messages.google.com/web"),
        "com.google.android.keep": .init(site: "https://keep.google.com"),
        "com.google.android.apps.tachyon": .init(site: "https://meet.google.com"),
        "notion.id": .init(macBundleIds: ["notion.id"], site: "https://www.notion.so"),
        "com.zing.zalo": .init(macBundleIds: ["com.vng.zalo"], site: "https://chat.zalo.me"),
        "org.telegram.messenger": .init(macBundleIds: ["ru.keepcoder.Telegram", "org.telegram.desktop"],
                                        site: "https://web.telegram.org"),
        "com.facebook.orca": .init(macBundleIds: ["com.facebook.archon.developerID", "com.facebook.archon"],
                                   site: "https://www.messenger.com"),
        "com.whatsapp": .init(macBundleIds: ["net.whatsapp.WhatsApp"], site: "https://web.whatsapp.com"),
        "com.Slack": .init(macBundleIds: ["com.tinyspeck.slackmacgap"], site: "https://app.slack.com"),
        "com.discord": .init(macBundleIds: ["com.hnc.Discord"], site: "https://discord.com/app"),
        "com.anthropic.claude": .init(macBundleIds: ["com.anthropic.claudefordesktop"], site: "https://claude.ai"),
        "com.openai.chatgpt": .init(macBundleIds: ["com.openai.chat"], site: "https://chatgpt.com"),
        "com.onepassword.android": .init(macBundleIds: ["com.1password.1password"]),
        "com.twitter.android": .init(site: "https://x.com"),
        "com.instagram.android": .init(site: "https://www.instagram.com"),
        "com.instagram.barcelona": .init(site: "https://www.threads.com"),
        "com.reddit.frontpage": .init(site: "https://www.reddit.com"),
        "com.ss.android.ugc.trill": .init(site: "https://www.tiktok.com"),
        "com.zhiliaoapp.musically": .init(site: "https://www.tiktok.com"),
        "com.shopee.vn": .init(site: "https://shopee.vn"),
        "com.grabtaxi.passenger": .init(site: "https://www.grab.com"),
        "com.samsung.android.app.notes": .init(macBundleIds: ["com.apple.Notes"]),
        "com.samsung.android.calendar": .init(macBundleIds: ["com.apple.iCal"]),
        "com.sec.android.app.clockpackage": .init(macBundleIds: ["com.apple.clock"]),
        "com.sec.android.app.popupcalculator": .init(macBundleIds: ["com.apple.calculator"]),
        "com.termux": .init(macBundleIds: ["com.apple.Terminal"]),
    ]

    /// Picks what to open. `installed` says whether a Mac app with that bundle id exists.
    /// `info` is the last `handoff` for the app (used alone when no `handoff_target` arrived).
    public static func resolve(info: HandoffInfo, target: HandoffTarget?,
                               installed: (String) -> Bool) -> HandoffAction {
        let entry = apps[info.pkg]
        let link = target?.link ?? info.link
        // 1. The page in the browser, 2. the link the app was opened with.
        for candidate in [target?.url, link] {
            if let u = candidate.flatMap(webURL) { return .open(u) }
        }
        // 3. A place.
        if let place = target?.place, let u = mapsSearch(place) { return .open(u) }
        if let l = link, let q = geoQuery(l), let u = mapsSearch(q) { return .open(u) }
        // 4. Mail.
        if let l = link, l.lowercased().hasPrefix("mailto:"), let u = URL(string: l) { return .open(u) }
        // 5. What's playing.
        if let title = target?.mediaTitle {
            let q = [title, target?.mediaArtist].compactMap { $0 }.joined(separator: " ")
            let prefix = entry?.mediaSearch ?? "https://www.google.com/search?q="
            if let u = search(prefix, q) { return .open(u) }
        }
        // 6. The Mac app, 7. the app's site.
        if let id = entry?.macBundleIds.first(where: installed) { return .launchApp(id) }
        if let site = entry?.site, let u = URL(string: site) { return .open(u) }
        if let domain = target?.web.first, let u = URL(string: "https://\(domain)") { return .open(u) }
        return .nothing
    }

    /// http(s) URLs only.
    static func webURL(_ s: String) -> URL? {
        guard let u = URL(string: s), let scheme = u.scheme?.lowercased(),
              scheme == "http" || scheme == "https", u.host != nil else { return nil }
        return u
    }

    /// The query of a `geo:` URI: `q=` if present, else the coordinates unless they are 0,0.
    static func geoQuery(_ s: String) -> String? {
        guard s.lowercased().hasPrefix("geo:") else { return nil }
        let rest = String(s.dropFirst(4))
        let parts = rest.split(separator: "?", maxSplits: 1).map(String.init)
        if parts.count == 2 {
            for item in parts[1].split(separator: "&") {
                let kv = item.split(separator: "=", maxSplits: 1).map(String.init)
                if kv.count == 2, kv[0] == "q" {
                    let v = kv[1].replacingOccurrences(of: "+", with: " ").removingPercentEncoding ?? kv[1]
                    if !v.isEmpty { return v }
                }
            }
        }
        let coords = (parts.first ?? "").split(separator: ";").first.map(String.init) ?? ""
        let nums = coords.split(separator: ",").compactMap { Double($0) }
        guard nums.count >= 2, !(nums[0] == 0 && nums[1] == 0) else { return nil }
        return coords
    }

    static func mapsSearch(_ query: String) -> URL? {
        search("https://www.google.com/maps/search/?api=1&query=", query)
    }

    static func search(_ prefix: String, _ query: String) -> URL? {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return nil }
        var allowed = CharacterSet.urlQueryAllowed
        allowed.remove(charactersIn: "&=+?#/")
        guard let enc = q.addingPercentEncoding(withAllowedCharacters: allowed) else { return nil }
        return URL(string: prefix + enc)
    }
}
