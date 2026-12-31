# Release setup

Before the first publication, also work through [the production checklist](PRODUCTION_CHECKLIST.md).

## One-time Apple setup

1. Enroll in the Apple Developer Program.
2. Register the final explicit bundle identifier and create its App Store Connect app record. Update `PRODUCT_BUNDLE_IDENTIFIER` in `project.yml` (and the test identifiers).
3. Create an Apple Distribution certificate with its private key, export it as a password-protected `.p12`, and create an App Store distribution provisioning profile for that certificate and identifier.
4. Create a team App Store Connect API key with access to the app and permission to upload builds (App Manager is suitable for both lanes). Record its key ID and issuer ID and download the `.p8` once.

## GitHub setup

In repository Settings → Environments, create **app-store**. Restrict deployment branches to `main` and configure required reviewers where your GitHub plan supports them.

Environment variables:

| Variable | Value |
| --- | --- |
| `APP_IDENTIFIER` | Registered bundle identifier |
| `APPLE_TEAM_ID` | Apple Developer team ID |

Environment secrets:

| Secret | Value |
| --- | --- |
| `IOS_CERTIFICATE_BASE64` | Base64-encoded distribution `.p12`, including private key |
| `IOS_CERTIFICATE_PASSWORD` | Password for that `.p12` |
| `IOS_PROFILE_BASE64` | Base64-encoded App Store `.mobileprovision` |
| `ASC_KEY_ID` | App Store Connect API key ID |
| `ASC_ISSUER_ID` | App Store Connect issuer ID |
| `ASC_KEY_CONTENT` | Base64-encoded API key `.p8` |

On macOS, `base64 -i /path/to/file | pbcopy` copies an encoded file without printing it. Paste directly into the matching GitHub secret. Never commit credentials. Rotate certificates/profiles before expiry. The workflow uses an ephemeral keychain and removes signing files in an always-run cleanup step on a disposable hosted runner.

Enable GitHub Actions, then configure a `main` branch ruleset requiring pull requests and the **Build and test** CI check after its first run. Workflow files alone cannot create repository settings or Apple credentials.

## Publish

1. Merge the app changes to `main`. Replace the placeholder icon and verify on a physical device. Complete App Store metadata, screenshots, privacy disclosures, age rating, and export compliance as appropriate for the actual app.
2. In Actions → **Publish iOS** → Run workflow, select `main`, version `X.Y.Z`, and `testflight` or `app-store`.
3. Tests must pass before the deployment environment is entered. Approve the environment deployment if reviewers are configured.
4. The workflow sets the marketing version from your input and uses `run_number.run_attempt` as the build number, signs an archive, and uploads it. Keep build numbers increasing if you also upload outside this workflow.
5. For TestFlight, wait for Apple processing and resolve any compliance prompts, then select tester groups in App Store Connect. Upload does not automatically distribute to external testers.

### TestFlight from a Mac when GitHub has no `xcode-27` machine

Used on 2026-12-30: the job waits about 15 minutes and is cancelled with "The job was not acquired by Runner of type hosted". The Mac needs
the Apple Distribution certificate of the team in the keychain and Xcode signed in to an account that may upload.

1. Check out the merged `main` with no local changes and run `bash scripts/bootstrap.sh`; it must exit with 0.
2. Choose a build number above the last one and below the next run of the workflow: after run 4 that is `4.100`.
3. `xcodebuild archive -project ForeignLanguageLearner.xcodeproj -scheme ForeignLanguageLearner -configuration Release -destination 'generic/platform=iOS' -archivePath build/release/App.xcarchive MARKETING_VERSION=X.Y.Z CURRENT_PROJECT_VERSION=N`
4. `xcodebuild -exportArchive -archivePath build/release/App.xcarchive -exportOptionsPlist <plist> -exportPath build/release/ipa -allowProvisioningUpdates`
   with `method` `app-store-connect`, `signingStyle` `automatic`, the `teamID`, `manageAppVersionAndBuildNumber` `false` and `destination`
   `export`. Check the version and the signature of the `.ipa`, then repeat with `destination` `upload`.
   The first export works from the certificate alone and says nothing about the account. `Failed to Use Accounts` with `missing Xcode-Token`
   on the upload means that the Apple session of Xcode has expired: sign in again in Xcode → Settings → Accounts and repeat only the upload.

The tests the workflow runs first do not run here: run those that cover the changes before the upload.
6. For App Store, the lane uploads a binary and prepares the version without submitting for review or releasing it. Finish the listing and select/submit the build in App Store Connect.

Download IPA/dSYM artifacts within seven days; preserve dSYMs in long-term release storage for production crash symbolication. Test results are retained for fourteen days. A successful upload does not guarantee Apple processing or review acceptance.

## Tooling and troubleshooting

Publish iOS and the device Release job of CI select Xcode 27.2 on the `xcode-27` runner image explicitly (`runs-on` and `DEVELOPER_DIR` in `publish.yml` and `ci.yml`), so the app is built with the iOS 27 SDK that App Store Connect requires from April 2027. The two XCTest jobs of `ci.yml` stay on `macos-26` with Xcode 26.6 until the simulators of the `xcode-27` image work normally ([runner-images 15553](https://github.com/actions/runner-images/issues/15553)); moving them is an item of [the production checklist](PRODUCTION_CHECKLIST.md). GitHub keeps one major Xcode per image: a next major Xcode means another runner label, not only another path. Update both workflow files together as hosted runner images and Apple's upload requirements change; a change to `ci.yml` runs the iOS tests in its pull request. XcodeGen is installed via Homebrew (minimum 2.45); Fastlane is pinned to 2.243.0, with transitive gems resolved at installation. Do not pin it below 2.240.0: `altool` of Xcode 27.2 prints the line `ERROR: … Failed to create URL for 'CDUploaderStateInfoResumeFilePath'` during a successful upload, and older Fastlane fails the job on any `ERROR` line although the build has reached App Store Connect ([fastlane 30586](https://github.com/fastlane/fastlane/issues/30586)). If a publish job fails after `UPLOAD SUCCEEDED with no errors` in its log, the build is uploaded: do not rerun the job, a rerun uploads the same code again under the next build number. For fully locked toolchains, add a Bundler lockfile and pin the project generator once a full Xcode environment is available.

- `xcodebuild requires Xcode`: install full Xcode and select its developer directory.
- No simulator: install an iOS runtime through Xcode Settings.
- Signing failure: check team, bundle identifier, profile expiry, certificate/private key, and App Store distribution profile type.
- Upload failure: check API key permissions, app record, version/build uniqueness, icon, and Apple's current SDK requirements.

References: [XcodeGen project specification](https://github.com/yonaskolb/XcodeGen/blob/master/Docs/ProjectSpec.md), [GitHub Xcode 27 runner inventory](https://github.com/actions/runner-images/blob/main/images/macos/xcode-27-arm64-Readme.md), [Fastlane build](https://docs.fastlane.tools/actions/build_app/), [TestFlight upload](https://docs.fastlane.tools/actions/upload_to_testflight/), [App Store upload](https://docs.fastlane.tools/actions/upload_to_app_store/).

## Android

The Android app (`android/`, package `com.rubleuskia.foreignlanguagelearner`) is published by **Publish Android**
(`.github/workflows/publish-android.yml`): a manual run that builds a signed app bundle and uploads it to a Google
Play testing track. Nothing is published yet; the owner actions before the first upload are in
[the production checklist](PRODUCTION_CHECKLIST.md#google-play-android-app).

### Versioning

- `versionName` is the workflow input `version` (`X.Y.Z`); `versionCode` is the input `version_code` or, when empty,
  the run number of this workflow. Google Play requires every uploaded `versionCode` to be greater than all previous
  ones, so if a bundle is ever uploaded outside the workflow with a larger code, pass an explicit `version_code`
  afterwards. The run numbers of the iOS and Android workflows are unrelated.
- Both values reach Gradle as `-PversionName` and `-PversionCode` (`android/app/build.gradle.kts`); a local build
  without them is `0.0.1 (1)`.

### Signing and Play App Signing

Google Play signs the APKs it delivers with the **app signing key** it holds (Play App Signing, on by default for new
apps). The repository's secrets hold only the **upload key**, which Google uses to check that a bundle came from
the owner; the first uploaded bundle registers its certificate. Generate it once, outside the repository:

```bash
keytool -genkeypair -v -keystore upload-keystore.jks -alias upload -keyalg RSA -keysize 2048 -validity 10000
base64 -i upload-keystore.jks | pbcopy   # paste into ANDROID_UPLOAD_KEYSTORE_BASE64
```

Keep the keystore and both passwords in a password manager. A lost upload key is replaced through Play Console
(Setup → App signing → Request upload key reset); it does not affect installed apps.

In repository Settings → Environments, create **google-play**, restrict deployment branches to `main`, add required
reviewers where available, and set the secrets:

| Secret | Value |
| --- | --- |
| `ANDROID_UPLOAD_KEYSTORE_BASE64` | Base64-encoded upload keystore (`.jks`) |
| `ANDROID_UPLOAD_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_UPLOAD_KEY_ALIAS` | Key alias (`upload` in the command above) |
| `ANDROID_UPLOAD_KEY_PASSWORD` | Key password |
| `PLAY_SERVICE_ACCOUNT_JSON` | The JSON key of the Play service account (plain text) |

The service account is created in a Google Cloud project (IAM → Service accounts → key in JSON) and then invited in
Play Console → Users and permissions with the app-level permissions "View app information" and "Release to testing
tracks" on this app only; the workflow never targets production.

`android/app/build.gradle.kts` reads the keystore path and the three values from the environment
(`ANDROID_UPLOAD_KEYSTORE_PATH`, `ANDROID_UPLOAD_KEYSTORE_PASSWORD`, `ANDROID_UPLOAD_KEY_ALIAS`,
`ANDROID_UPLOAD_KEY_PASSWORD`) or from Gradle properties of the same names; the workflow decodes the keystore into
the runner's temporary directory and deletes it in an always-run step. Without these values the Release build is
signed with the debug keystore, so `assembleRelease` in CI and `bundleRelease` on a developer machine still work;
such a build installs on a device but Play rejects it.

### Publish

1. Merge the app changes to `main`; run the Compose instrumented tests and the device checks from the checklist.
2. Actions → **Publish Android** → Run workflow on `main`: `version` `X.Y.Z`, `version_code` (empty for the run
   number), `track` (`internal` by default; `alpha`/`beta` are the closed and open testing tracks) and
   `release_status`. A new app in Play Console is a draft until its first release is made there, and the Play API
   refuses `completed` releases on a draft app: use `draft` for the first run (then complete the release in the
   console) or upload the first bundle by hand.
3. The run executes the CI workflow first (on `main` only), then in the `google-play` environment builds
   `:app:bundleRelease` with R8 and the upload key, uploads `app-release.aab` and `mapping.txt` to the track with
   `r0adkll/upload-google-play` (pinned to a commit) and saves both as the artifact `android-release-<run>-<attempt>`
   for 30 days.
4. `mapping.txt` (the counterpart of the dSYM) is uploaded to Play as the deobfuscation file of that version code, so
   Android vitals and Play Console crash reports show readable stack traces; also copy it from the artifact to the
   long-term release storage next to the iOS dSYMs, because Play keeps it only for that upload.
5. Internal testing is visible to the testers listed in Play Console → Testing → Internal testing. To go further,
   open that release there → **Promote release** → Closed testing, Open testing or Production; production needs the
   finished listing, the content rating and the Data safety form, and the first production release goes through
   Google's review. Promotion reuses the uploaded bundle, so no second workflow run is needed.

Local check of a signed bundle: export the four `ANDROID_UPLOAD_*` variables (the keystore path pointing at the
`.jks`) and run `./gradlew :app:bundleRelease` from `android/`; `jarsigner -verify -verbose:summary
app/build/outputs/bundle/release/app-release.aab` prints the certificate. `bundletool build-apks --connected-device`
installs a bundle on a device the way Play would.
