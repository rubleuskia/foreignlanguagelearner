# Documents

One line per document, so that a reader (or an agent) opens only what the task needs. A new document gets a line here;
a document that no longer describes the code gets a status line at its top and moves to the matching group below.
What the system is now is in [`knowledgebase/PROJECT.md`](../knowledgebase/PROJECT.md); the reasons are in
[`knowledgebase/DECISIONS.md`](../knowledgebase/DECISIONS.md).

## Product behaviour (current reference)

- [ACCOUNTS.md](ACCOUNTS.md) — Google sign-in through the Cognito pool, per-account local profiles, guest data, the operator role, what is not done yet.
- [MEDIA_LIBRARY.md](MEDIA_LIBRARY.md) — the media library: book packages, tracks, languages, import and resource menu, dictionary language rules.
- [BOOK_LIBRARY.md](BOOK_LIBRARY.md) — the curated built-in audiobook library downloaded through the operator API.
- [CATALOG.md](CATALOG.md) — the Wolne Lektury discovery catalog: routes, shared jobs, long books, limits.
- [CLOUD_BOOK_ALIGNMENT.md](CLOUD_BOOK_ALIGNMENT.md) — aligning an own book (audio plus text) in the cloud: workflow, limits, worker image, recovery.
- [PURCHASES.md](PURCHASES.md) — Premium as an App Store and Google Play subscription: StoreKit 2 and Play Billing in the apps, verification and notifications in the backend, stand-ins for tests and Debug builds.
- [PARALLEL_TEXT.md](PARALLEL_TEXT.md) — parallel text modes and "Ask about the sentence" on iOS, Android and the backend (the authoritative contract).
- [AUTO_TRANSLATION_REQUIREMENTS.md](AUTO_TRANSLATION_REQUIREMENTS.md) — the original automatic sentence translation while reading (RU); PARALLEL_TEXT.md supersedes the behaviour.
- [YOUTUBE_IMPORT.md](YOUTUBE_IMPORT.md) — why adding YouTube videos was withdrawn, what is left, and the conditions for its return.
- [WORD_AUDIO_TIMINGS.md](WORD_AUDIO_TIMINGS.md) — word-level phrase audio, timing sidecars and phrase-audio updates.
- [DICTIONARY_BACKUP.md](DICTIONARY_BACKUP.md) — dictionary JSON and library-state backup formats and restoration.
- [TRANSLATION_REQUEST_SETTINGS.md](TRANSLATION_REQUEST_SETTINGS.md) — per-request model and reasoning settings of the translation routes.
- [UI_PLAYBOOK.md](UI_PLAYBOOK.md) — the main iOS user scenarios to walk through by hand or on a simulator (RU).
- [CODING_RULES.md](CODING_RULES.md) — rules for .NET and Kotlin code: typed JSON, typed repositories, builders, Compose without business logic.
- [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) — licences of the iOS and Android dependencies.
- [book.schema.json](book.schema.json), [dictionary.schema.json](dictionary.schema.json) — JSON schemas of the book package manifest and the portable dictionary.

## Operations, cloud and release

- [OPERATOR_CLOUD.md](OPERATOR_CLOUD.md) — the operator (account) backend: what is included, free books and Premium, preparation, the Google OAuth client, publishing from the dashboard.
- [LIVE_TESTING.md](LIVE_TESTING.md) — checking the model features against the real backend and model as the synthetic test user, without a person signing in.
- [EVALS.md](EVALS.md) — measuring the quality of translations and book timings by hand from Cloud Control: the examples, the grading, when to run, how to add an example.
- [TRANSLATION_MODEL_BENCHMARK.md](TRANSLATION_MODEL_BENCHMARK.md) — the sentences to try on a translation model or prompt, the hard one first, and the results of 2026-12-31.
- [CLOUD_CONTROL.md](CLOUD_CONTROL.md) — the local Cloud Control panel: connecting AWS, release tags, prepare, deploy, roll back, API suites.
- [CLOUD_CONTROL_OBSERVABILITY.md](CLOUD_CONTROL_OBSERVABILITY.md) — diagnostics and manual API tests in the panel.
- [CLOUD_ROLLOUT.md](CLOUD_ROLLOUT.md) — the two-stage rollout: the private operator backend (deployed) and the paid service (not implemented).
- [DOTNET_AWS_DEPLOYMENT_PLAN.md](DOTNET_AWS_DEPLOYMENT_PLAN.md) — the .NET backend deployment plan with scale-to-zero for the book worker (2026-12-18).
- [ALIGNMENT_BENCHMARKS.md](ALIGNMENT_BENCHMARKS.md) — the cloud alignment benchmark procedure and its deferred pipeline gate.
- [AUDIO_PILOT_BENCHMARK.md](AUDIO_PILOT_BENCHMARK.md) — the measured Polish audio pilot runs (2026-11-10).
- [RELEASING.md](RELEASING.md) — Apple and Google Play credentials, GitHub environments, first-release steps.
- [PRODUCTION_CHECKLIST.md](PRODUCTION_CHECKLIST.md) — every action still needed before the first publication; add to it in the same PR that creates the need.
- [IOS_CI.md](IOS_CI.md) — how the iOS CI runs, shards and verified release tags work.
- [PREVENTING_GENERATED_PROJECT_DRIFT.md](PREVENTING_GENERATED_PROJECT_DRIFT.md) — XcodeGen: regenerate the project after file changes; diagnosing "cannot find type".
- [FUTURE_IMPROVEMENTS.md](FUTURE_IMPROVEMENTS.md) — deferred product work and the conditions under which it becomes current.
- [AGENT_MEMORY_RESEARCH_2026-12.md](AGENT_MEMORY_RESEARCH_2026-12.md) — how coding agents keep project memory in 2026 and why the repository is laid out as it is (RU).

## Plans and design records (dated; the code may have moved on)

- [MONITORING_PLAN_2027-01.md](MONITORING_PLAN_2027-01.md) — monitoring after go-live without third-party SDKs: the owner's decision on SDKs, the three phases, metrics, alarms, open questions; not decided or implemented yet (RU, 2027-01-02).
- [MONITORING_AUDIT_2027-01.md](MONITORING_AUDIT_2027-01.md) — what the code records today about errors, crashes, purchases, book downloads, new-book uploads and timings, and what is missing; the basis of the monitoring plan (RU, 2027-01-02).
- [ANDROID_IMPLEMENTATION_PLAN.md](ANDROID_IMPLEMENTATION_PLAN.md) — the plan and phase table of the Android port, with status per phase (RU).
- [MOBILE_UX_REDESIGN.md](MOBILE_UX_REDESIGN.md) — the iOS screen redesign proposal and its implementation notes (RU, 2026-12-19).
- [NEW_USER_FLOW_REVIEW.md](NEW_USER_FLOW_REVIEW.md) — a review of the first-run flow before the first users (RU, 2026-12-22).
- [ONBOARDING_IMPLEMENTATION_PLAN.md](ONBOARDING_IMPLEMENTATION_PLAN.md) — onboarding and progressive book import; implemented, kept as the contract (RU).
- [IMPLEMENTATION_PLAN_LEARNING_UX.md](IMPLEMENTATION_PLAN_LEARNING_UX.md) — learning and playback improvements (RU, 2026-09-22).
- [DICTIONARY_TRANSLATION_LEARNING_PLAN.md](DICTIONARY_TRANSLATION_LEARNING_PLAN.md) — dictionary translation and learning levels; implemented, kept as the acceptance record.
- [READING_VOCABULARY_ARCHITECTURE.md](READING_VOCABULARY_ARCHITECTURE.md), [READING_VOCABULARY_INDEX_ARCHITECTURE.md](READING_VOCABULARY_INDEX_ARCHITECTURE.md), [READING_VOCABULARY_VALIDATION.md](READING_VOCABULARY_VALIDATION.md) — words learnt from reading: contract, the SQLite index, the validation run (RU/EN, 2026-10).
- [MULTI_TRACK_AUDIOBOOK_ARCHITECTURE.md](MULTI_TRACK_AUDIOBOOK_ARCHITECTURE.md) — multi-track audiobooks: the reviewed design (RU, 2026-09-22).
- [MULTILINGUAL_SOURCE_IMPLEMENTATION_PLAN.md](MULTILINGUAL_SOURCE_IMPLEMENTATION_PLAN.md) — six source languages; historical record with pre-migration paths.
- [AWS_ALIGNMENT_BACKEND_ARCHITECTURE.md](AWS_ALIGNMENT_BACKEND_ARCHITECTURE.md) — the anonymous public-test alignment backend proposal (not deployed).
- [ALIGNMENT_BACKEND_CODE_REVIEW.md](ALIGNMENT_BACKEND_CODE_REVIEW.md) — historical review of the Python alignment backend.
- [FOUNDATION_MODELS_CONTEXTUAL_TRANSLATION_PLAN.md](FOUNDATION_MODELS_CONTEXTUAL_TRANSLATION_PLAN.md) — contextual translation through OpenAI, the v1 architecture (RU).
- [LEGACY_TRANSLATION_AUDIT.md](LEGACY_TRANSLATION_AUDIT.md) — the translation-path audit after PR #46 (2026-10-25).

## Research and reports

- [BOOK_TIMINGS_2026-12-31.md](BOOK_TIMINGS_2026-12-31.md) — the 42 locally aligned books whose text is partly not narrated, by cause, and what to do with each group (RU).
- [PREMIUM_ECONOMICS_2026-12.md](PREMIUM_ECONOMICS_2026-12.md) — what a model request, an hour of alignment and a download cost, the margin of Premium at $5.99 / $39.99, and what each limit bounds (RU, 2026-12-25).
- [LANGUAGE_LEARNING_MARKET_RESEARCH.md](LANGUAGE_LEARNING_MARKET_RESEARCH.md) — the market of listening and vocabulary tools (RU, 2026-09-17).
- [SUBTITLE_CONVERSION_REPORT.md](SUBTITLE_CONVERSION_REPORT.md) — the subtitle utility and the Latarnik conversion (2026-09).
- [LALKA_SUBTITLE_PREPARATION.md](LALKA_SUBTITLE_PREPARATION.md) — preparing the 32-hour Lalka audiobook from EPUB and 39 tracks.
- [IOS_QA_NOTES_2026-12-26.md](IOS_QA_NOTES_2026-12-26.md) — the owner's walkthrough of the iOS app on 2026-12-26: 23 remarks and what became of each (RU).
- [QA_REPORT_2026-12-23.md](QA_REPORT_2026-12-23.md) — the device QA of iOS and Android on 2026-12-23: defects, parity gaps, what was fixed (RU); the four agent reports and the parity audit are in [qa-2026-12-23/](qa-2026-12-23/).
- [QA_REPORT_2026-12-24.md](QA_REPORT_2026-12-24.md) — the second QA run, after the fixes of the first: what was confirmed, 45 new defects and what was fixed (RU); the agent reports are in [qa-2026-12-24/](qa-2026-12-24/).
- [QA_REPORT_2026-12-24_RUN4.md](QA_REPORT_2026-12-24_RUN4.md) — the fourth QA run and the first live check of the model features: the new defects, what was fixed and what is left (RU); the agent reports are in [qa-2026-12-24-run4/](qa-2026-12-24-run4/).
- [QA_REPORT_2026-12-25_RUN5.md](QA_REPORT_2026-12-25_RUN5.md) — the fifth QA run, report only: seven major and 35 smaller defects of iOS and Android; the major ones were fixed the same day, the smaller ones are open (RU); the agent reports are in [qa-2026-12-25-run5/](qa-2026-12-25-run5/).
- [qa-2026-12-26-premium/](qa-2026-12-26-premium/) — the Premium QA on iOS 27.3: [buying](qa-2026-12-26-premium/ios-purchase.md) and [the paid functions](qa-2026-12-26-premium/ios-features.md); fixed the same day except the links to the terms and the privacy policy (RU).
- [IOS_FEEDBACK_2026-12-30.md](IOS_FEEDBACK_2026-12-30.md) — remarks on the new selection card, saved answers and the book menu of the iOS reader, all done.
- [IOS_FEEDBACK_2026-12-25.md](IOS_FEEDBACK_2026-12-25.md) — the owner's remarks from a walkthrough of the iOS app on 2026-12-25: 18 items, what was decided and done (RU).
- [QA_REPORT_2026-12-24_RUN3.md](QA_REPORT_2026-12-24_RUN3.md) — the third QA run, after the fixes of the second: what was confirmed, the new defects and what was fixed (RU); the agent reports are in [qa-2026-12-24-run3/](qa-2026-12-24-run3/).

## Parked: the exam domain

Not developed or documented further (`AGENTS.md`). Kept for when the domain reopens.

- [EXAMS.md](EXAMS.md) — data, local API and app (RU).
- [EXAM_ADMIN_API.md](EXAM_ADMIN_API.md), [EXAM_ADMIN_WEB_PLAN.md](EXAM_ADMIN_WEB_PLAN.md) — the admin API and the exam web site plan (RU).
- [EXAM_AWS_IMPORT.md](EXAM_AWS_IMPORT.md) — importing digitised exams into AWS (RU).
- [EXAM_IMPLEMENTATION_PLAN.md](EXAM_IMPLEMENTATION_PLAN.md), [EXAM_WEB_DOTNET_MIGRATION.md](EXAM_WEB_DOTNET_MIGRATION.md), [EXAM_MANUAL_ACCEPTANCE.md](EXAM_MANUAL_ACCEPTANCE.md) — historical plan, migration checkpoint and the manual acceptance of 2026-11-20.
