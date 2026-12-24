import Foundation

/// The identity of a saved YouTube video. Adding videos is withdrawn; see `docs/YOUTUBE_IMPORT.md`.
enum YouTubeLink {
    static func videoID(from value: String) -> String? {
        guard let url = URL(string: value.trimmingCharacters(in: .whitespacesAndNewlines)),
              url.scheme == "https", let host = url.host?.lowercased() else { return nil }
        let parts = url.pathComponents.filter { $0 != "/" }
        let id: String?
        if host == "youtu.be" { id = parts.first }
        else if ["youtube.com", "www.youtube.com", "m.youtube.com"].contains(host) {
            if url.path == "/watch" {
                id = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "v" }?.value
            } else if parts.count == 2, ["shorts", "embed"].contains(parts[0]) { id = parts[1] }
            else { id = nil }
        } else { return nil }
        guard let id, id.range(of: "^[A-Za-z0-9_-]{11}$", options: .regularExpression) != nil else { return nil }
        return id
    }
}
