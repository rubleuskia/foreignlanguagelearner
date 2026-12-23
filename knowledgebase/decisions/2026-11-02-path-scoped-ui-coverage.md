---
title: "Path-scoped UI coverage"
date: 2026-11-02
status: accepted
---

# Path-scoped UI coverage

The operator narrows PR-only UI coverage to PRs targeting main that actually change iOS inputs.
App sources/resources, UI scenarios, app project/workspace/dependency configuration and bootstrap
require all UI groups. Documentation, backend, infrastructure, agent rules, CI tooling and unit-only
changes do not. This supersedes running UI on every PR into main; main/manual/reusable runs still
omit UI and require backend, all unit tests and device Release.

Use a dedicated selection job and a full-history merge-base Git diff of PR event base/head SHAs.
This excludes unrelated main changes, supports forks, avoids API file-list limits and treats renames
as removal plus addition so moves out of App still require UI. NUL-delimited paths preserve spaces
and unusual file names. Invalid refs/history fail the selection job and the strict aggregate; do not
silently return false on lookup errors. The existing producer emits only the selected test matrix.
