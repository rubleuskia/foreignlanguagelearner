# Foreign Language Learner

New books support **English, French, Spanish, German, Italian and Polish**, with Russian translations and explanations. Dictionary and Practice share a remembered source-language dropdown, independent training progress and unfinished sessions for each language. Reading knowledge is shared within a language; older books and backups retain their original language metadata.


Native SwiftUI iPhone and iPad app, targeting iOS 18+. Includes a local media library with single-file and multi-track audiobook import, synchronized selectable transcripts, a phrase dictionary with Apple automatic translation and opt-in OpenAI contextual explanations, interactive learning rounds, portable JSON dictionary files, simulator CI, and signed publishing infrastructure. See [media library details](docs/MEDIA_LIBRARY.md).

## First use

Choose **Add book** to start with a UTF-8 TXT, one audio file, audio tracks in a ZIP, or a complete synchronized book package. Text alone supports reading and phrase capture; audio alone supports listening. Use a book’s vertical **⋮** menu to add or replace text, audio or compatible synchronization later. Text and audio without timing work independently; the app never guesses timestamps from the text.

The built-in library (**Open the library** on an empty shelf, or the library icon in the toolbar) offers free books with audio and synchronized text; download **Alicja w Krainie Czarów** and the app shows you every button of the reader as you read. No account or API key is needed for reading/listening. Ordinary phrase translation into Russian may need Apple language packs; OpenAI contextual analysis remains optional. Settings → **Help and tutorial** contains the guide, tip toggle and reset. Resetting tips does not reset books, cards or learning progress.

## Start developing

1. Install full Xcode 27.2 or later (it needs macOS 26.6 or later), open it once, and install an iOS simulator runtime. Publishing uses Xcode 27.2; the CI tests still run with Xcode 26.6, so keep the code compiling with both.
2. Select it: `sudo xcode-select -s /Applications/Xcode.app/Contents/Developer`.
3. Install [Homebrew](https://brew.sh), then run `brew install xcodegen` (2.45 or newer).
4. Run `bash scripts/bootstrap.sh`.
5. Open `ForeignLanguageLearner.xcodeproj` and run the `ForeignLanguageLearner` scheme on a simulator.

For a physical device, set your development team in Xcode and use a registered bundle identifier. Project settings are generated: persist changes in `project.yml`, then regenerate. The default bundle identifier is a placeholder until registered in your Apple account.

Debug builds use `App/PersonalTeam.entitlements` (no restricted capabilities), so a free Personal Team can sign local device builds. Release builds retain Sign in with Apple and require an Apple Developer Program team. Native Apple reauthentication/recovery is available only in a build signed with that capability; use a paid team and the Release configuration when testing it. Browser-based cloud login still requires the separately configured Apple web service. After updating signing settings, run `bash scripts/bootstrap.sh`, reopen the project, select your team, and build again.

Sign-in (Google, on iOS also Apple) goes through the operator Cognito pool; each account gets its own local storage, and the `operator` group adds the full library. See [accounts](docs/ACCOUNTS.md).

If a newly added Swift type is reported as missing, regenerate the ignored Xcode project with `bash scripts/bootstrap.sh` before changing imports or access control. See [generated project drift prevention](docs/PREVENTING_GENERATED_PROJECT_DRIFT.md) for the diagnosis and workflow.

## Generate subtitles from a book and audio

Use the standalone [TXT + audio subtitle utility](tools/subtitle-aligner/README.md) to align a matching transcript and narration into SRT/WebVTT for the app. Its README covers installation, Polish examples, chapter offsets, validation, and import steps.

For audiobooks already divided into tracks, the batch command consumes explicit word ranges from a v1 book manifest and publishes a local `.book.zip` only when every track succeeds.

## Tests

```sh
bash scripts/test.sh
# To choose a particular installed simulator:
SIMULATOR_ID=<simulator-udid> bash scripts/test.sh
```

Unit tests cover subtitle parsing, timing lookup, Unicode ranges, dictionary persistence, learning levels, and JSON dictionary transfer. UI tests exercise the empty library, import sheet, and dictionary navigation. Tests use in-memory state, with no network or credentials. Add model tests under `Tests/Unit` and user journey tests under `Tests/UI`; regenerate the project after adding files. Xcode also runs both suites with Command-U. Test results and coverage are saved in `build/*.xcresult`; open these in Xcode.

## Automation

- **iOS CI:** pull requests, pushes to `main`, and manual runs; unit/UI tests with coverage, unsigned device Release compilation, and test artifacts.
- **Publish iOS:** manual runs from `main`, after tests pass; signed archive and upload to TestFlight or an App Store draft. App Store review submission and public release remain manual.
- Dependabot checks GitHub Actions weekly.

Workflows become available after these files are pushed to GitHub. See [release setup](docs/RELEASING.md) for Apple credentials, GitHub environment configuration, and first release steps, and [the production checklist](docs/PRODUCTION_CHECKLIST.md) for everything still needed before the first publication.

## Layout

- `App/`: SwiftUI screens, UIKit transcript selection, SwiftData models, media services, and assets.
- `Tests/`: XCTest unit and UI suites; `Tests/Fixtures/` are golden fixtures shared with the Android tests.
- `android/`: the Android client ([android/README.md](android/README.md)).
- `backend/`, `infra/`, `tools/`: the .NET backend, CDK infrastructure and tools ([backend/dotnet/README.md](backend/dotnet/README.md)).
- `project.yml`: XcodeGen source of truth; generated Xcode project is ignored.
- `scripts/`: local setup, testing, and CI signing import.
- `fastlane/`: signed archive and App Store Connect upload.
- `.github/workflows/`: CI and release pipelines.
- `docs/`: reference, procedures and plans, one line each in [docs/README.md](docs/README.md).
- `knowledgebase/`: what the system is now ([PROJECT.md](knowledgebase/PROJECT.md)), why ([DECISIONS.md](knowledgebase/DECISIONS.md)) and what changed when ([CHANGELOG.md](knowledgebase/CHANGELOG.md)).
- `AGENTS.md`: the rules for coding agents and the map of where project knowledge lives; `CLAUDE.md`, `GEMINI.md` and `.cursor/rules/` import it.

The shipped app uses SwiftData and local file storage. ZIPFoundation is pinned for streamed local archive inspection. The address of the account backend, the deployed operator stack, is built into both clients ([PROJECT.md](knowledgebase/PROJECT.md), [cloud rollout](docs/CLOUD_ROLLOUT.md)); the app has no analytics. The app icon is a development placeholder; replace it before release.
