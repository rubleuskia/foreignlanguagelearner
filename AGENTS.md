# Agent contribution rules

This is the one file every agent loads at the start of a session; keep it under 200 lines. Everything else is read
when a task needs it, from [the map](#where-to-find-what) at the end. `CLAUDE.md`, `GEMINI.md` and `.cursor/rules/`
import this file; tool-specific notes live there.

## Pre-release development policy

- The app has not yet been published in the App Store. The first publication date will be explicitly recorded separately; do not infer publication from a build, tag, TestFlight distribution or deployment.
- Until that publication is recorded, breaking changes are acceptable across the project. Prefer fixing the root cause and making a coherent redesign when needed; obsolete code may be removed and replaced.
- Do not introduce temporary workarounds, compatibility layers for old test versions, or migrations solely to preserve pre-release behavior. Prioritize a clean, maintainable implementation.

## Production release checklist

- `docs/PRODUCTION_CHECKLIST.md` lists every action needed to move to production (the first App Store publication and the public backend).
- Whenever work reveals or leaves an action required for the release — a setting in an external console (Google Cloud, App Store Connect, AWS), a store form, a secret, a deployment step, a legal page, a limit to measure, a review guideline to satisfy — add it to the checklist in the same PR, with why it is needed and where the details are. Do this even when the action is outside the current task or not yours to do.
- When an item is done, tick it with the date and what was done instead of deleting it.

## Exam domain is out of scope for now

- The exam domain is parked: `backend/dotnet/ForeignLanguageLearner.Exams*`, the exam admin web (`ExamWebStack`, `EXAM_*` docs), `tools/exam-digitizer`, and the app's exam screens and services (`Exam*` in `App/` and `Tests/`).
- When working on other areas, ignore it: do not review, refactor, extend, migrate or document exam code, and do not plan changes around its behaviour or data. Exam data may be lost when shared storage or identities change.
- Touch exam code only as far as is needed to keep the solution building and the existing tests passing after a change elsewhere, or when the user explicitly asks for exam work.
- Exam tests do not run by default, locally or in CI. The .NET ones run with `-p:RunExamTests=true` (`dotnet test <project> -p:RunExamTests=true`;
  the exam evidence tests also need Poppler and FFmpeg), the web ones with `node --test web/*/*.test.mjs` and
  `node tools/exam-digitizer/web/test.mjs`; `Tests/Unit/ExamServicesTests.swift` is excluded in `project.yml`. Turn them back on in CI when the exam work resumes.

## Starting work in a new chat

- At the start of a new chat, fetch the latest `origin/main` and create a new working branch from it before making changes. Use a descriptive branch name with the `codex/` prefix unless the user specifies another branch.
- If an agent is already working in the current working copy, create and use a separate Git worktree for the new chat so the agents do not interfere with each other's changes.
- Do not reset, overwrite, or otherwise discard existing working-copy changes when preparing a branch or worktree. If the current checkout cannot safely be updated because it has uncommitted work, keep that work intact and create the new worktree from the fetched `origin/main` instead.

## Finishing work: test, open a pull request, merge

This is the default for every agent; an explicit instruction from the user for the task (no PR, leave the PR open, wait for CI) overrides it.

1. Before opening the PR, run the tests that cover the code you changed, on the final state of the branch. Pick the
   affected projects, modules or test classes, not the whole suite; the commands are in the documents listed in
   [the map](#where-to-find-what). A change with no code to test (documentation only) needs no test run.
2. If those tests fail or cannot be run, do not merge: fix the cause, or tell the user what is failing or could not be run.
3. Open the PR against `main` and say in its description which tests were run and their result.
4. Merge it right away with a squash merge, without waiting for CI checks: `gh pr merge <number> --squash --admin`.
   `--admin` is needed because `main` asks for an approving review; use it only for your own PR for the task at hand.
   On a merge conflict, merge `origin/main` into the branch, rerun the tests from step 1 and try again.

## The repository is the project's memory

Agents start every session empty; what they know about this project is what the repository tells them. Knowledge is
kept in files of four kinds, each answering one question, and a pull request that changes behaviour, a contract, a
limit or a working procedure updates them in the same PR:

| Question | Where | How it is kept |
| --- | --- | --- |
| What is the product and the system **now**? | `knowledgebase/PROJECT.md` | Present tense, merged behaviour only. Change the sentence that describes what changed; never append a dated note or describe planned or removed work as current. |
| **Why** is it built this way? | `knowledgebase/decisions/` (index: `knowledgebase/DECISIONS.md`) | One file per decision with front matter (`title`, `date`, `status`). A changed decision is a new file that names the old one in `supersedes:`; the old file gets `status: superseded`. Old reasoning is never rewritten. |
| **What changed, when?** | `knowledgebase/changelog/YYYY-MM.md` (index: `knowledgebase/CHANGELOG.md`) | One file per month, newest entry at the top; the rules for an entry are below. |
| **How** does something work, how is it done? | `docs/` (index: `docs/README.md`) and the READMEs of `android/`, `backend/dotnet/`, `tools/*` | Reference and procedures. A new document gets a line in the index; a document that no longer describes the code gets a status line at its top (historical record, superseded by …) instead of being left as if current. |

Also: deferred product work goes to `docs/FUTURE_IMPROVEMENTS.md`, parked decisions to `knowledgebase/DEFERRED_DECISIONS.md`,
release actions to `docs/PRODUCTION_CHECKLIST.md`.

Rules that keep this memory usable:

- Write where the next reader will look, not where it is convenient. A fact in a chat, a PR description or a personal
  tool memory does not exist for the next agent.
- Supersede, do not accumulate: when a new fact contradicts an old one, change or mark the old one in the same PR.
  Stale text misleads more than missing text.
- Dates are absolute (`2026-12-23`), never "yesterday" or "recently".
- Keep each file readable in one go: split a knowledgebase or docs file that passes about 40,000 characters.
- Personal agent memory (Claude Code auto memory, editor notes) holds only what is about one machine or one person's
  preferences. If it matters to the next agent, it belongs in the repository.
- A PR that changes none of the files above needs no knowledgebase edit; say so in the PR description, not in the knowledgebase.

### What belongs in the changelog

An entry tells a later reader what works differently now and why: a feature, a fix with its cause, a changed API, data format, limit, infrastructure or working procedure, or a lesson from an incident. New entries go to the top of the current month's file. Before adding a line, ask whether it still says something useful in a month; if not, leave it out. Do not write:

- that something was or was not deployed, released or published, or version numbers, image digests and smoke-check results. Release history is in the git tags, the stack tags and the Cloud Control journal. A deployment problem is worth an entry only for its cause and what changed because of it;
- what must still be deployed, configured or checked. That is an item in `docs/PRODUCTION_CHECKLIST.md`;
- that a decision was recorded, or that no decision or project overview changed. `DECISIONS.md` and `PROJECT.md` speak for themselves;
- how the change was verified: test counts, lists of new tests, simulator names, CI runs and reruns. That is for the PR description;
- entries only about plans, research, documentation, fixes of flaky tests, or refactoring that changes no behaviour, contract or procedure. Put the knowledge in the relevant document or code comment;
- what the PR does not include. Deferred work goes to `docs/FUTURE_IMPROVEMENTS.md`.

## Where to find what

Read only what the task needs; start from the index files.

- **Product and system as they are:** `knowledgebase/PROJECT.md`. **Why:** `knowledgebase/DECISIONS.md` → `decisions/`.
  **History:** `knowledgebase/CHANGELOG.md` → `changelog/`. **All documents, one line each:** `docs/README.md`.
- **iOS app** (`App/`, `Tests/`, `project.yml`, `Shared/`): the Xcode project is generated; after adding, moving or
  deleting files or switching branches run `bash scripts/bootstrap.sh` (`docs/PREVENTING_GENERATED_PROJECT_DRIFT.md`).
  Tests: `bash scripts/test.sh`. Manual scenarios: `docs/UI_PLAYBOOK.md`. The iOS `Localizable.strings` are the single
  source of user-visible text; Android strings are generated from them by `tools/android-strings/`.
- **Android app** (`android/`): build, modules, tests and release in `android/README.md`; the port plan and inventory in
  `docs/ANDROID_IMPLEMENTATION_PLAN.md`; Kotlin rules in `docs/CODING_RULES.md`.
- **Backend, infrastructure, tools** (`backend/dotnet/`, `infra/dotnet/`, `tools/`, `ForeignLanguageLearner.sln`):
  `backend/dotnet/README.md`; .NET rules (typed JSON, typed repositories, builders) in `docs/CODING_RULES.md`; the
  operator backend in `docs/OPERATOR_CLOUD.md`, deployment through the local panel in `docs/CLOUD_CONTROL.md`, book
  alignment in `docs/CLOUD_BOOK_ALIGNMENT.md`, the catalog in `docs/CATALOG.md`, accounts in `docs/ACCOUNTS.md`.
- **AWS:** before any AWS work (CDK, CLI, SDK, console questions) read `.claude/rules/aws-agent-toolkit.md`: the
  account is a managed "new AWS experience" project in `eu-north-1`, and the guidance there constrains what may be
  created and how to answer. It is the only copy of that guidance.
- **Release:** `docs/RELEASING.md` (iOS and Android pipelines), `docs/PRODUCTION_CHECKLIST.md`.
- **Research and the reasoning behind this layout:** `docs/AGENT_MEMORY_RESEARCH_2026-12.md`.
