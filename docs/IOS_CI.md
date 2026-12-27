# iOS CI execution and release tags

The former single 30-minute macOS job compiled the app, ran every unit/UI test sequentially,
then built device Release. Run 41345712143 reached its limit while still executing UI cases;
Release never started. Logs also exposed stale settings/reader assertions, so increasing the
deadline alone would not produce a successful release.

UI tests run **only on `pull_request` events whose base branch is `main` and whose diff touches iOS inputs**.
Simulator unit tests run when a PR or main push changes iOS inputs, Swift unit tests or
`IosCi.cs` in the .NET release tool. Documentation/backend/tooling-only diffs skip every macOS job,
including device Release compilation, while backend contracts remain required. Explicit manual/reusable
runs retain unit coverage. Missing or invalid diff data fails selection instead of disabling tests.

| Event | Unit tests | UI tests | Device Release | Backend |
| --- | --- | --- | --- | --- |
| PR into `main`, iOS inputs changed | All | All twelve shards | Required | Required |
| PR, docs/backend/tooling only | Not scheduled | Not scheduled | Not scheduled | Required |
| PR, Swift unit tests or iOS runner only | All | Not scheduled | Required | Required |
| Push/merge into `main`, iOS inputs changed | All | Not scheduled | Required | Required |
| Push/merge into `main`, docs/backend/tooling only | Not scheduled | Not scheduled | Not scheduled | Required |
| Manual or reusable run | All | Not scheduled | Required | Required |

`Select UI coverage` reads the PR event's base/head commit SHAs and compares head against their
Git merge base. iOS inputs are `App/`, `Tests/UI/`, `.swiftpm/`, the app's Xcode project/workspace,
`project.yml`, `Package.swift`, `Package.resolved`, `scripts/bootstrap.sh` and `.github/workflows/ci.yml`. These cover app code,
resources, localizations, build/dependency configuration, UI scenarios and the toolchain: `ci.yml` names the runner image and
the Xcode. Documentation, backend, infrastructure, agent rules, the other workflows, the .NET CI tooling and unit-only changes
do not select UI. Renames consider both
removed and added paths, including moving a file out of App. A missing/invalid diff fails CI instead
of silently omitting UI. Full Git history avoids file-list pagination limits and handles fork PRs.

The `CI` workflow has independent jobs:

- **Select UI coverage** computes separate unit/UI event/path decisions. Failure blocks verification.
- **Build iOS test products** is skipped when simulator coverage is not selected. Otherwise it
  has two exhaustive paths. With no UI selected, `ci_ios.py unit` starts
  an owned simulator before compilation, lets first-boot migration overlap the build, discovers
  every unit method and immediately executes the frozen unit plan on that same device. It saves
  diagnostics directly; there is no unit artifact upload/download or second runner/boot. With UI
  selected, the existing producer compiles, separately discovers both bundles and packages Products
  with the complete frozen matrix. The job retains its 25-minute budget.
- **iOS tests (unit/ui-1…ui-12)** runs only when UI coverage is selected. Its consumers restore the
  architecture-bound artifact and execute the exhaustive matrix on separate macOS runners, with
  a fresh simulator for each shard and the existing 25-minute budget. The unit matrix entry still
  runs all unit cases; UI cases are split into twelve balanced groups.
- **Compile iOS device Release** runs in parallel with the test build whenever simulator unit tests are selected, with a
  25-minute budget. Otherwise it is skipped, so a shortage of macOS runners cannot block a backend release tag.
- **Build and test** keeps the required-check name. Selection must succeed.
  Release and the producer must succeed when selected and be intentionally skipped otherwise.
  With UI selected, every matrix job must also succeed. With unit-only coverage selected, the
  matrix must be intentionally skipped and the producer must pass combined unit execution.
  Missing selection, a failed/skipped required producer, failed Release or failed/cancelled
  required matrix jobs fail. A server-only diff requires both simulator jobs and Release to be skipped.
- Backend checks remain independent and required for overall workflow success.
- **Android build and tests** runs only when the diff touches `android/`, `Tests/Fixtures/` or `tools/android-strings/`
  (`run_android` from the same selection step): JUnit tests of `core` and `data`, detekt, Android lint and an unsigned
  Release build on Ubuntu with JDK 17. Android-only diffs do not schedule the iOS simulator jobs; `Tests/Fixtures/`
  selects both. The gate requires the job when selected and expects it skipped otherwise. See `android/README.md`.

Run [42710302925](https://github.com/rubleuskia/foreignlanguagelearner/actions/runs/42710302925)
measured 128 seconds of simulator compilation and 561 seconds of first boot plus unit discovery.
The old consumer then booted a second fresh simulator for the same unit bundle. The new path removes
that duplicate lifecycle and artifact handoff, while overlapping boot with compilation. Local
validation executed all 273 unit tests successfully on the reused device with zero skipped tests;
hosted before/after wall time still needs measurement. UI-changing PRs retain the matrix path.

Tagging still requires complete successful **main push CI**, including backend and, when iOS
is selected, unit tests and device Release compilation. If a selected job was cancelled for lack of a macOS runner,
rerun the failed jobs: the tag is created after the rerun succeeds. UI is checked on iOS-changing PRs into main and is not repeated
after merge. There is no manual tag bypass. While macOS runners stay unavailable, an iOS-changing push gets no tag, but the next main push that does not change iOS is tagged without them, and that tag contains everything merged before it, the untagged iOS push included. A commit made before the 2026-12-24 change that skips Release for non-iOS pushes always runs Release on rerun, because a rerun uses that commit's own workflow. Total wall time also depends on available runners;
this change does not promise a tag within ten minutes. Historical successful monolithic runs were
already around 23–25 minutes before the latest tests were added.

XCTest producer/consumers use the standard `macos-26` arm64 image with matching Xcode 26.6
and architecture-bound products. On 2026-12-26 they were tried on `xcode-27` with Xcode 27.2 (image 20261216.0451.1): a simulator
took 2–5 minutes to boot, `xcodebuild` 3–4 minutes to start, and the unit discovery passed its 240-second deadline twice, the second
time by a second, although it succeeded. GitHub reports the overloaded runner as
[runner-images 15553](https://github.com/actions/runner-images/issues/15553). The Intel trial booted successfully but exceeded the 240-second
discovery deadline twice for unit tests, and UI discovery also timed out; additional memory did not
produce a successful hosted discovery. Restore the previously working arm64 execution architecture.
Device Release is independent and runs on `xcode-27` with Xcode 27.2, the toolchain of Publish iOS: it boots no simulator.
The former four 14–15-case UI groups exhausted the 20-minute job budget on hosted runners;
eight 7–8-case groups left more room for boot and Xcode startup. By 2026-12-27 there were 184 UI cases, 23 in a group: a case takes
about 48 seconds on a hosted runner, so a group needed 21–25 minutes of its 25 and most groups were cancelled at the limit. Twelve groups of
15–16 cases need about 17. Raise `UiShards` in `IosCi.cs` when a group passes 18 cases. Queued groups may execute in
waves when GitHub runner concurrency is limited; this is not a fixed wall-time guarantee.
No failed test or app launch is automatically retried.

## Release concurrency

PR updates cancel obsolete checks for the same PR. Push verification is grouped by workflow, event
and commit SHA with automatic cancellation disabled, so another main merge cannot cancel the active
run or replace a pending run for an older SHA. Manual runs use a separate event group. Runner capacity
may still queue jobs; verified tags are created only after each corresponding successful main push CI.

## Coverage and artifact integrity

`IosCi.cs` in the .NET release tool uses Xcode's flat JSON enumeration, not a hand-maintained test allowlist. It rejects
enumeration errors, disabled/duplicate methods, new unhandled targets and empty shards. Every enabled method in the event-selected targets is assigned exactly once. The current discovery has 273 unit methods and 59 UI methods
(8/8/8/7/7/7/7/7); new methods are assigned automatically.

The plan binds source revision, Xcode build and architecture. A consumer rejects products from a
different checkout/toolchain/architecture. An archive preserves executable permissions and framework
symlinks that ordinary artifact file uploads cannot preserve. A stable product artifact name allows
re-running only failed jobs while reusing the successful build from the same workflow; a producer
re-run overwrites that artifact. Shard diagnostic artifact names include the attempt number.

UI matrix discovery targets and execution shards each receive their own fresh simulator. The
unit-only path owns one fresh simulator for discovery and execution together. In both paths,
`bootstatus -b` readiness must complete before XCTest discovery starts. First-boot system migration has a separate 600-second budget;
a readiness timeout fails without recreating the device and repeating migration. Unit and UI discovery are separate invocations to avoid cross-bundle
testmanagerd bootstrap interference. A user-specified SIMULATOR_ID is prewarmed but never erased/deleted.
Owned devices are cleaned up afterward, including on compilation/discovery/test failure. In the
unit-only path compilation runs during boot; a bounded discovery-only retry creates a fresh device
without repeating compilation, then executes on that successfully discovered device. Actual-test
execution is outside the discovery retry handler. UI compilation/discovery/packaging retain separate steps.

Xcode can exit successfully with a partial manifest after losing testmanagerd. Such a manifest is
rejected, including placeholder bundle identifiers. Only XCTest discovery bootstrap loss/timeout after device readiness gets one
bounded attempt on another fresh device; **actual test methods are never retried automatically**.
Unknown discovery failures/disabled selected tests fail immediately. Both attempt manifests and
enumeration xcresults are retained, and failed discovery invalidates the old frozen plan.

Each test has an enabled default 180-second allowance and a 240-second maximum. There are no automatic
retries or silently quarantined UI failures. Each shard writes an xcresult and JSON summary; the helper
checks that the reported test count matches the planned methods, rejecting a successful empty/partial
run. Matrix fail-fast is disabled so other shards can finish and save their diagnostics.

## Reproduce locally

```sh
python3 -m unittest discover -s Tests/CI -p 'test_*.py' -v
# Combined exhaustive unit-only path:
dotnet run --project tools/deployment/dotnet/ForeignLanguageLearner.Release -- ios-ci unit --derived-data build/UnitCIDerivedData

# Separate UI-matrix reproduction (preserve the previous Tests-unit.xcresult first):
dotnet run --project tools/deployment/dotnet/ForeignLanguageLearner.Release -- ios-ci build
mkdir -p build/ci-testing
tar -xzf build/ios-test-products.tar.gz -C build/ci-testing
dotnet run --project tools/deployment/dotnet/ForeignLanguageLearner.Release -- ios-ci run --shard unit
dotnet run --project tools/deployment/dotnet/ForeignLanguageLearner.Release -- ios-ci run --shard ui-1
```

Use the same Xcode and architecture as the producer. `SIMULATOR_ID` selects a particular available
simulator; otherwise the helper chooses an iPhone of the newest general iOS runtime. A runtime made for one device is skipped:
Xcode 27.2 has a second iOS 27.2 runtime with only the foldable iPhone Duo (`iOS-27-2-iPhone19-4`). Run different shards concurrently only on different
simulators. `build/Tests-<shard>.xcresult` must not already exist; preserve/move an old report before
repeating a local shard. `bash scripts/test.sh` remains the ordinary local all-tests command.

Before merging, check every CI job rather than the aggregate name alone. On a failure download
`test-results-<shard>-<attempt>` and its frozen plan. Re-run failed jobs only for a transient runner
failure; fix deterministic UI or application failures. After a merge, a verified main tag is created
only when the corresponding complete main CI succeeds.

The UI assertions now scroll to the personal-key field in the longer settings form, reach New words
through Book actions, and verify completion counts on the library where those counts are presented.
They continue covering cancellation, chapter completion and whole-book completion; removed reader
controls and the removed text-source picker are no longer assumed to exist.

Primary contracts: [Apple XCTest enumeration](https://developer.apple.com/documentation/xcode-release-notes/xcode-15-release-notes),
[Apple test selection](https://developer.apple.com/documentation/xcode/running-tests-and-interpreting-results),
[GitHub matrix jobs](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/run-job-variations),
[sharing workflow artifacts](https://docs.github.com/en/actions/concepts/workflows-and-actions/workflow-artifacts).
