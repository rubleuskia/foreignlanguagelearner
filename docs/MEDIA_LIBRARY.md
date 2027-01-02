# Media library

## Source language

New imports use one of English (`en`), French (`fr`), Spanish (`es`), German (`de`), Italian (`it`) or Polish (`pl`). The confirmation screen remembers the previous new-book choice, initially Polish; supported manifest metadata takes precedence. Unsupported new package languages produce an explicit error. Reading does not require an available/downloaded Apple-to-Russian pair. Historical books outside the supported import list remain readable with original metadata.

Saved phrases inherit their book's language and keep it after deletion of the book. Dictionary and Practice share an independent language selection; it does not edit book or phrase language. Reading forms are shared within canonical languages, including supported regional tags, and isolated across languages. Before the existing read-history lock, the reader's language change updates linked phrases and invalidates generated translations/analyses.


The app uses **transcript segment** for a timed subtitle passage throughout the implementation.

## Use

1. Choose **Add book** from Library, then **Audio and text** to have both [synchronized in the cloud](CLOUD_BOOK_ALIGNMENT.md), or only TXT or one audio file. Archives are not offered for new books. The additional **Audio or video with SRT / VTT subtitles** option retains single-file timed import.
2. Select files and check their contents. TXT must be UTF-8 under 10 MB. A synchronized book prepared by the service arrives as a ZIP with the strict book manifest contract and opens in the same wizard.
3. Choose **Add book** after reviewing title, language and composition. Files are copied into Application Support and never reach the backend; the app only asks it whether the account has Premium, which adding an own book needs ([purchases](PURCHASES.md#when-premium-ends)). Text-only reading and audio-only listening are supported.
4. Open the item. Use the bottom controls to play, pause, skip ten seconds, or seek.
5. Long-press transcript text and extend the native selection handles across words or paragraphs, including by dragging toward the scrolling edge. Choose **Add to Dictionary**.
6. Open the **Dictionary** tab to see saved phrases and **Practice** to repeat them. Swipe to delete an entry.

Text and audio can be supplemented later through the vertical **⋮** menu of an own book, on its row, its page or in either reader. On iOS a catalog book has no such menu: in the reader its **⋮** holds only **Show tutorial**. **Replace text** resets its position, completion and dependent synchronization; **Replace audio** replaces the entire audio set and clears old phrase audio links. Card text, translations, learning levels and previously studied forms survive. Replacement previews explain the effects and require explicit confirmation. **Book files** shows the attached resources.

On Android **Add synchronization** also accepts a complete package made from the current recordings. Matching uses exact audio hashes in the displayed order and normalized current text; filenames alone are insufficient. Existing track identities and valid manual phrase intervals remain. Timing-only phrase refinements are also still available in the audiobook reader.

Unsynchronized books open full text directly. There is no inferred text-to-track mapping or phrase audio for untimed selections. Full-text reading stores a character anchor separately from audio playback; text-only books use explicit completion rather than a fabricated duration-based percentage.

The empty library offers **Open the library**: the built-in library opens with Alicja w Krainie Czarów (Alice in Wonderland) first, marked as the place to start. It is on the free-book whitelist, so it downloads without signing in. Opening it starts a guided tour of every reader button, then of the selection dock after the first tapped word. Settings → **Help and tutorial** provides the guide, tip toggle and tutorial-only reset.

SRT/WebVTT segments drive highlighting and automatic scrolling. Plain text remains selectable but has no synchronization. Manual scrolling or text selection suspends following; **Follow audio** resumes it after selection is dismissed. Continuous text allows selection across subtitle boundaries without changing pages.

## Structure

- SwiftData stores learning items, transcript segments, resume positions, and dictionary entries.
- `MediaImportService` copies security-scoped files, parses transcripts, validates AVFoundation playback, and cleans up failed imports.
- `BookImportService` stages independent text/audio or checked ZIP contents. Partial local books do not weaken the strict external manifest schema.
- `BookResourceUpdateService` publishes uniquely named resource generations and journals the move before updating model references. Failure restores explicit book/dictionary snapshots and restages files for retry. Startup recovery removes unpublished generations and cleans known obsolete resources after a successful database save.
- `TranscriptParser` handles SRT and WebVTT timestamps, optional identifiers/settings, basic markup, and plain text. Invalid segments fail import with an error. Transcript size is capped at 10 MB. Styling and positioning metadata are intentionally flattened into readable text.
- `TranscriptDocument` maps UTF-16 ranges to segment indexes and looks up the most recently started segment by playback time. For overlapping segments, that segment takes precedence until it ends; gaps have no highlight.
- `PlaybackController` owns AVPlayer and a 200 ms time observer. The reader releases it when dismissed.
- `TranscriptTextView` bridges UITextView for native selection and the dictionary edit-menu action. Highlight changes preserve the text and selection.
- Video uses the same storage, player, and transcript model, with a video region above the transcript.

Media stays local; background playback, local deletion and phrase translation are supported. Lock-screen controls, cloud library sync, arbitrary track editing and automatic alignment of untimed text remain outside the supported workflow. Contextual cloud translation requires explicit opt-in and goes through the account backend within the account's request allowance; the app has no personal OpenAI key.

## Validation

Run `bash scripts/test.sh` once the Xcode iOS platform and simulator runtime are installed. CI runs unit/UI tests and a Release device build. Unit tests cover parsing, timing boundaries, Unicode ranges, backward seeking, overlap policy, and dictionary persistence. UI tests cover the initial library, import sheet, and dictionary navigation.

Before release, manually verify with a long transcript on iPhone and iPad: selection across paragraphs and while dragging at screen edges, VoiceOver, large Dynamic Type sizes, seeking while paused/playing, file-provider downloads, unsupported media, app relaunch/resume, and audio interruptions. These device interactions are not established by parser unit tests.
