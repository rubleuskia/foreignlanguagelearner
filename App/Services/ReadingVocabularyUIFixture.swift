#if DEBUG
import AVFoundation
import Foundation
import SwiftData

@MainActor enum ReadingVocabularyUIFixture {
    static func seed(context: ModelContext) throws {
        guard ProcessInfo.processInfo.arguments.contains("--reading-vocabulary-fixture"),
              try context.fetchCount(FetchDescriptor<LearningItem>()) == 0 else { return }
        let id = UUID()
        let directory = MediaImportService.directory(for: id)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let format = AVAudioFormat(standardFormatWithSampleRate: 8000, channels: 1)!
        let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 160_000)!
        buffer.frameLength = buffer.frameCapacity
        let audio = try AVAudioFile(forWriting: directory.appending(path: "media.wav"), settings: format.settings)
        try audio.write(from: buffer)
        try "Kot i pies śpi.".write(to: directory.appending(path: "text.txt"), atomically: true, encoding: .utf8)
        try "1\n00:00:00,000 --> 00:00:10,000\nKot i kot.\n".write(to: directory.appending(path: "one.srt"), atomically: true, encoding: .utf8)
        let item = LearningItem(id: id, title: "Reading vocabulary story", mediaKind: "audio", mediaFilename: "",
            transcriptFilename: "text.txt", duration: 40, segments: [], tracks: [
                .init(id: "one", title: "Chapter one", mediaFilename: "media.wav", subtitleFilename: "one.srt", duration: 20, alignmentStatus: .aligned),
                .init(id: "two", title: "Chapter two", mediaFilename: "media.wav", duration: 20)
            ], lastTrackID: "one")
        if ProcessInfo.processInfo.arguments.contains("--chapter-end-fixture") {
            item.tracks[0].lastPosition = 19
        }
        if ProcessInfo.processInfo.arguments.contains("--chapter-scroll-fixture") {
            item.tracks = (1...100).map { number in
                .init(id: "chapter-\(number)", title: "Chapter \(number)", mediaFilename: "media.wav",
                      subtitleFilename: "one.srt", duration: 20, alignmentStatus: .aligned)
            }
            item.lastTrackID = item.tracks.first?.id
        }
        if ProcessInfo.processInfo.arguments.contains("--paused-scroll-fixture") {
            let sentence = String(repeating: "Kot i pies czytają książkę przy oknie. ", count: 8)
            let subtitles = (0..<200).map { index in
                let start = String(format: "00:00:%02d,%03d", index / 10, (index % 10) * 100)
                let next = index + 1
                let end = String(format: "00:00:%02d,%03d", next / 10, (next % 10) * 100)
                return "\(index + 1)\n\(start) --> \(end)\n\(sentence)\n"
            }.joined(separator: "\n")
            try subtitles.write(to: directory.appending(path: "one.srt"), atomically: true, encoding: .utf8)
        }
        if ProcessInfo.processInfo.arguments.contains("--phrase-pages-fixture") {
            let phrase = String(repeating: "Kot i pies czytają książkę przy oknie. ", count: 8)
            // With gaps, the narrator is silent at 0:00 and at every even second: 9.0–9.5 is a phrase, 10.0 is a pause.
            let gaps = ProcessInfo.processInfo.arguments.contains("--cue-gaps-fixture")
            let subtitles = (0..<10).map { index in
                let start = String(format: "00:00:%02d,000", index * 2 + (gaps ? 1 : 0))
                let end = gaps ? String(format: "00:00:%02d,500", index * 2 + 1)
                    : String(format: "00:00:%02d,000", (index + 1) * 2)
                return "\(index + 1)\n\(start) --> \(end)\n\(phrase)\n"
            }.joined(separator: "\n")
            try subtitles.write(to: directory.appending(path: "one.srt"), atomically: true, encoding: .utf8)
        }
        if ProcessInfo.processInfo.arguments.contains("--chapter-texts-fixture") {
            // Two chapters of several pages; every sentence has a word of its own, so every page has something to translate.
            let letters = Array("abcdefghij")
            for (track, animal, word) in [(0, "Kot", "słowo"), (1, "Pies", "zdanie")] {
                let subtitles = (0..<10).map { index in
                    let text = (0..<6).map { "\(animal) czyta \(word)\(letters[index])\(letters[$0]) przy oknie w dużym pokoju." }.joined(separator: " ")
                    return String(format: "%d\n00:00:%02d,000 --> 00:00:%02d,000\n%@\n", index + 1, index * 2, index * 2 + 2, text)
                }.joined(separator: "\n")
                try subtitles.write(to: directory.appending(path: "text-\(track).srt"), atomically: true, encoding: .utf8)
                item.tracks[track].subtitleFilename = "text-\(track).srt"
                item.tracks[track].alignmentStatus = .aligned
            }
        }
        if ProcessInfo.processInfo.arguments.contains("--long-sentences-fixture") {
            // Sentences of one line up to more than a landscape page, each a cue with a word of its own.
            let letters = Array("abcdefghijklmnopqrstuvwxyz")
            let subtitles = (0..<20).map { index in
                let clause = "stary listonosz szedł powoli przez cały park i długo patrzył na wysokie drzewa"
                let count = [1, 2, 0, 4, 1][index % 5]
                let text = (["Zdanie słowo\(letters[index])"] + Array(repeating: clause, count: count)).joined(separator: ", ") + "."
                return String(format: "%d\n00:00:%02d,000 --> 00:00:%02d,000\n%@\n", index + 1, index, index + 1, text)
            }.joined(separator: "\n")
            try subtitles.write(to: directory.appending(path: "text-0.srt"), atomically: true, encoding: .utf8)
            item.tracks[0].subtitleFilename = "text-0.srt"
        }
        if ProcessInfo.processInfo.arguments.contains("--split-sentence-fixture") {
            // A sentence over two lines of one cue and over the next cue, as in "Mały Książę".
            try """
                1
                00:00:00,000 --> 00:00:02,000
                Pies śpi. Kot ma ważny powód: ten
                duży pies to jego najlepszy przyjaciel na

                2
                00:00:02,000 --> 00:00:04,000
                świecie. Potem kot idzie spać.
                """.write(to: directory.appending(path: "one.srt"), atomically: true, encoding: .utf8)
        }
        if ProcessInfo.processInfo.arguments.contains("--long-audio-fixture") {
            // Five minutes, so a book started by a test is still playing at its end.
            let minutes = try AVAudioFile(forWriting: directory.appending(path: "long.wav"), settings: format.settings)
            for _ in 0..<15 { try minutes.write(from: buffer) }
            item.tracks[0].mediaFilename = "long.wav"
            item.tracks[0].duration = 300
            item.duration = 320
        }
        if ProcessInfo.processInfo.arguments.contains("--punctuation-pages-fixture") {
            let text = "Leon począł biegać po pokoju i trząść rękoma. — Co za lód w tych sercach!... co za chłód!... co za upodlenie!... — wołał — jeżeli nawet taki człowiek jak ty jeszcze nie ufa. Więc przypomnij sobie, coś już zrobił w tak krótkim czasie: tyle umiesz, że mógłbyś dzisiaj zdawać egzamin... — Co ja tam zrobię!... — westchnął Stach."
            try "1\n00:00:00,000 --> 00:00:20,000\n\(text)\n".write(
                to: directory.appending(path: "one.srt"), atomically: true, encoding: .utf8)
            let known = try VocabularyTokenizer.forms(in: text).subtracting(["biegać", "upodlenie", "umiesz"])
            ReadingKnowledge.insert(try ReadingKnowledge.encode(known), language: "pl", context: context)
        }
        if ProcessInfo.processInfo.arguments.contains("--legacy-reader-fixture") {
            item.tracks = []
            item.lastTrackID = nil
            let long = ProcessInfo.processInfo.arguments.contains("--long-audio-fixture")
            item.mediaFilename = long ? "long.wav" : "media.wav"
            item.duration = long ? 300 : 20
            item.segments = [.init(start: 0, end: 20, text: "Kot i kot.")]
            item.parts = [.init(start: 0, end: item.duration)]
        }
        if ProcessInfo.processInfo.arguments.contains("--youtube-fixture") {
            item.tracks = []
            item.lastTrackID = nil
            item.mediaKind = "youtube"
            item.youtubeVideoID = "jNQXAC9IVRw"
            item.duration = 20
            item.segments = (0..<10).map {
                .init(start: Double($0) * 2, end: Double($0 + 1) * 2, text: "Kot i pies czytają książkę przy oknie.")
            }
        }
        if ProcessInfo.processInfo.arguments.contains("--many-new-words-fixture") {
            // 3 159 different words with the two of the subtitles, as in Mały Książę: a number with a thousands separator.
            let letters = Array("abcdefghijklmnop")
            let words = (0..<3_157).map { number in
                "słowo" + String([letters[number / 256], letters[number / 16 % 16], letters[number % 16]])
            }
            try words.joined(separator: " ").write(to: directory.appending(path: "text.txt"), atomically: true, encoding: .utf8)
        }
        // The book was opened before, so the tests enter it through "Continue reading".
        if !item.isYouTube, !ProcessInfo.processInfo.arguments.contains("--never-opened-fixture") { item.lastPlayedAt = .now }
        item.readingVocabularyMigrationVersion = 1
        context.insert(item)
        if ProcessInfo.processInfo.arguments.contains("--audio-boundary-fixture") {
            let entry = DictionaryEntry(text: "Kot", item: item, segmentIndex: 0,
                                        audioStart: 2, audioEnd: 3, sourceTrackID: "one")
            if ProcessInfo.processInfo.arguments.contains("--dual-audio-fixture") {
                entry.phraseAudioStart = 1
                entry.phraseAudioEnd = 5
            }
            if ProcessInfo.processInfo.arguments.contains("--editing-context-fixture") {
                entry.contextText = "Kot i kot."
                entry.contextSelectionLocation = 0
                entry.contextSelectionLength = 3
                entry.contextTranslationText = "Kot — kot — кот"
            }
            entry.translationText = "Кот"
            entry.translationStatus = .ready
            context.insert(entry)
        }
        try context.save()
    }
}
#endif
