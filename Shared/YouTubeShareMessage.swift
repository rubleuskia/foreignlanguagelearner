import Foundation

/// What the Safari share extension says; the raw value is the key in `Localizable.strings`.
enum YouTubeShareMessage: String, CaseIterable {
    case loading = "Loading YouTube subtitles…"
    case openInSafari = "Open the YouTube video in Safari, enable subtitles, then use Safari’s Share button. You can also paste the video link in Language Learner."
    case noSharedStorage = "Safari import requires the signed app with shared storage. In this build, paste the video link in Language Learner."
    case question = "Save this video to Language Learner?"
    case save = "Save to Language Learner"
    case saved = "Saved. Open Language Learner to review and add the video to your library."
    case cancel = "Cancel"
    case done = "Done"

    func text(in language: String) -> String { AppLanguage.text(rawValue, language: language) }

    static func summary(of video: YouTubeImport, in language: String) -> String {
        let segments = AppLanguage.format("%d subtitle segments", language: language, video.cues.count)
        return "\(video.title)\n\n\(video.language.uppercased()) · \(segments)\n\n\(question.text(in: language))"
    }
}
