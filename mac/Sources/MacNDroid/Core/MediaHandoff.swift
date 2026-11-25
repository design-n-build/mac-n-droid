import Foundation

/// Moving what's playing to the other device: the address that plays the same thing there.
///
/// The exact page when it's known (a browser tab with the extension 0.14.5+, a phone that reports it, a Spotify
/// track), at the same spot where the site supports it (YouTube's `t=`). Otherwise a search for the title and
/// artist in the app it was playing in, or YouTube Music.
enum MediaHandoff {
    /// Something playing on the phone → a page to open on this Mac.
    static func macURL(for np: NowPlaying, at now: Date = Date()) -> URL? {
        let seconds = np.position(at: now) / 1000
        if let s = np.url, let url = URL(string: s), url.scheme == "https" { return withTime(url, seconds) }
        return search(app: np.pkg, title: np.title, artist: np.artist)
    }

    static let youTube = "com.google.android.youtube"
    static let youTubeMusic = "com.google.android.apps.youtube.music"

    /// Like `macURL`, but for YouTube and YouTube Music finds the video itself (its id from the phone, or the top
    /// search result for the title and channel) and opens it at the same spot. Calls back on the main queue.
    static func resolveMacURL(for np: NowPlaying, completion: @escaping (URL?) -> Void) {
        let seconds = np.position(at: Date()) / 1000
        if np.url != nil { completion(macURL(for: np)); return }
        let music = np.pkg == youTubeMusic
        guard np.pkg == youTube || music else { completion(macURL(for: np)); return }
        func watch(_ id: String) -> URL? {
            withTime(URL(string: "https://\(music ? "music" : "www").youtube.com/watch?v=\(id)")!, seconds)
        }
        let query = [np.title, np.artist].filter { !$0.isEmpty }.joined(separator: " ")
        func search() {
            firstVideoID(query: query) { id in
                DispatchQueue.main.async { completion(id.flatMap(watch) ?? macURL(for: np)) }
            }
        }
        // The phone's id is used only when YouTube says that video is this song: some apps report an id that
        // isn't the video (or one from earlier in the queue), and that played a different song.
        guard let id = np.mediaId, isVideoID(id) else { search(); return }
        videoTitle(id) { title in
            if let title, titleMatches(np.title, title) { DispatchQueue.main.async { completion(watch(id)) } } else { search() }
        }
    }

    /// The title YouTube gives a video id (oEmbed), or nil.
    static func videoTitle(_ id: String, completion: @escaping (String?) -> Void) {
        guard let url = URL(string: "https://www.youtube.com/oembed?format=json&url=https://www.youtube.com/watch?v=\(id)") else {
            completion(nil); return
        }
        URLSession.shared.dataTask(with: URLRequest(url: url, timeoutInterval: 5)) { data, _, _ in
            let json = data.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] }
            completion(json?["title"] as? String)
        }.resume()
    }

    /// Every word of the song's name (without "(Male)", "[Remix]"…) is in the video's title.
    static func titleMatches(_ song: String, _ video: String) -> Bool {
        func words(_ s: String) -> [String] {
            s.lowercased().components(separatedBy: CharacterSet.alphanumerics.inverted).filter { !$0.isEmpty }
        }
        let base = song.replacingOccurrences(of: #"\s*[\(\[].*?[\)\]]"#, with: "", options: .regularExpression)
        let want = words(base.isEmpty ? song : base)
        let have = Set(words(video))
        return !want.isEmpty && want.allSatisfy(have.contains)
    }

    /// The phone app that plays this kind of page (a YouTube link and the YouTube app).
    static func samePlayerSite(np: NowPlaying, _ url: URL) -> Bool {
        let host = url.host?.lowercased() ?? ""
        switch np.pkg {
        case youTubeMusic: return host == "music.youtube.com" || host.hasSuffix("youtube.com") || host == "youtu.be"
        case youTube: return host.hasSuffix("youtube.com") || host == "youtu.be"
        case "com.spotify.music": return host.hasSuffix("spotify.com") || host == "spotify.link"
        default: return false
        }
    }

    static func isVideoID(_ s: String) -> Bool {
        s.count == 11 && s.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") }
    }

    /// The first video in YouTube's results for `query` (from the results page), or nil.
    static func firstVideoID(query: String, completion: @escaping (String?) -> Void) {
        var c = URLComponents(string: "https://www.youtube.com/results")!
        c.queryItems = [URLQueryItem(name: "search_query", value: query)]
        guard let url = c.url, !query.isEmpty else { completion(nil); return }
        var req = URLRequest(url: url, timeoutInterval: 6)
        req.setValue("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15",
                     forHTTPHeaderField: "User-Agent")
        req.setValue("en", forHTTPHeaderField: "Accept-Language")
        URLSession.shared.dataTask(with: req) { data, _, _ in
            guard let data, let html = String(data: data, encoding: .utf8),
                  // A real result (videoRenderer), not an ad, a Short or a playlist.
                  let r = html.range(of: #""videoRenderer":\{"videoId":"([A-Za-z0-9_-]{11})""#, options: .regularExpression)
                    ?? html.range(of: #""videoId":"([A-Za-z0-9_-]{11})""#, options: .regularExpression) else {
                completion(nil); return
            }
            completion(String(html[r].suffix(13).dropFirst(1).dropLast(1)))
        }.resume()
    }

    /// Something playing on this Mac → a page for the phone to open (it opens in the matching app).
    static func phoneURL(for t: MacMediaMonitor.Track) -> URL? {
        if let s = t.url, let url = URL(string: s), url.scheme == "https" { return withTime(url, t.position) }
        if t.bundle == MacMediaMonitor.spotify, t.id.hasPrefix("spotify:track:") {
            return URL(string: "https://open.spotify.com/track/" + t.id.dropFirst("spotify:track:".count))
        }
        let app = t.bundle == MacMediaMonitor.spotify ? "spotify" : t.app.lowercased()
        return search(app: app, title: t.title, artist: t.artist)
    }

    /// The same page, starting where it is now (YouTube and YouTube Music understand `t`).
    static func withTime(_ url: URL, _ seconds: Double) -> URL {
        guard seconds >= 5, let host = url.host?.lowercased(),
              host.hasSuffix("youtube.com") || host == "youtu.be",
              var c = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return url }
        var items = (c.queryItems ?? []).filter { $0.name != "t" }
        items.append(URLQueryItem(name: "t", value: "\(Int(seconds))s"))
        c.queryItems = items
        return c.url ?? url
    }

    /// Two addresses are the same page if they only differ in the start time, a share tag (YouTube's `si`), "www."
    /// or "m.", or the part after "#". A youtu.be link is the same as its watch page.
    static func samePage(_ a: URL, _ b: URL) -> Bool {
        func key(_ u: URL) -> String? {
            guard var c = URLComponents(url: u, resolvingAgainstBaseURL: false), var host = c.host?.lowercased() else { return nil }
            for p in ["www.", "m."] where host.hasPrefix(p) { host.removeFirst(p.count) }
            if host == "youtu.be" {
                let id = c.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
                host = "youtube.com"; c.path = "/watch"
                c.queryItems = [URLQueryItem(name: "v", value: id)] + (c.queryItems ?? [])
            }
            let ignored: Set<String> = ["t", "si", "feature", "pp", "start"]
            let items = (c.queryItems ?? []).filter { !ignored.contains($0.name) }.sorted { $0.name < $1.name }
            return "\(host)\(c.path)?" + items.map { "\($0.name)=\($0.value ?? "")" }.joined(separator: "&")
        }
        return key(a) != nil && key(a) == key(b)
    }

    /// A search for the title and artist in the right service. `app` is an Android package, "spotify", or a
    /// site name from the browser extension.
    private static func search(app: String, title: String, artist: String) -> URL? {
        let query = [title, artist].filter { !$0.isEmpty }.joined(separator: " ")
        guard !query.isEmpty else { return nil }
        var c: URLComponents
        let a = app.lowercased()
        if a.contains("spotify") {
            c = URLComponents(string: "https://open.spotify.com/search/")!
            c.path += query
        } else if a == "com.google.android.youtube" || a == "youtube" || a.hasSuffix(".youtube") {
            c = URLComponents(string: "https://www.youtube.com/results")!
            c.queryItems = [URLQueryItem(name: "search_query", value: query)]
        } else {
            c = URLComponents(string: "https://music.youtube.com/search")!
            c.queryItems = [URLQueryItem(name: "q", value: query)]
        }
        return c.url
    }
}
