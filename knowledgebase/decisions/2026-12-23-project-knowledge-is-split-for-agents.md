---
title: "Project knowledge is split for agents: a thin AGENTS.md, one file per decision, one changelog file per month, indexes"
date: 2026-12-23
status: accepted
---

# Project knowledge is split for agents: a thin AGENTS.md, one file per decision, one changelog file per month, indexes

Agents start every session with nothing but the repository, so the repository is the project's memory. Until now that
memory was three growing files (`DECISIONS.md` 205 KB, `CHANGELOG.md` 196 KB, `PROJECT.md` opening with the parked exam
domain), fifty documents without an index, and an always-loaded `AGENTS.md` whose three quarters were the AWS toolkit
block, duplicated in `CLAUDE.md`, `GEMINI.md` and a Cursor rule. The practices of 2026 (Claude Code's memory docs, the
AGENTS.md standard, Anthropic's context-engineering guidance, the preprints on repository guidance and on agent memory
systems; see `docs/AGENT_MEMORY_RESEARCH_2026-12.md`) agree on three points: keep the always-loaded layer short and made of
pointers, load detail progressively by area or on demand, and replace stale facts instead of appending to them.

Decided:

- `AGENTS.md` is the one always-loaded file for every tool and stays under 200 lines: the rules, a table of the four
  kinds of knowledge (what the system is, why, what changed when, how) and a map of where to look. `CLAUDE.md` and
  `GEMINI.md` import it with `@AGENTS.md`; `.cursor/rules/project.mdc` points at it. The AWS toolkit guidance lives
  once, in the path-scoped rule `.claude/rules/aws-agent-toolkit.md`, which the map names for every tool.
- One file per decision in `knowledgebase/decisions/` with front matter (`title`, `date`, `status`, `supersedes`,
  `superseded_by`), indexed in `DECISIONS.md`; a changed decision is a new file, the old one is marked superseded. The
  alternative, keeping the single file and trimming it, was rejected: it cannot mark a decision superseded and could not
  be read in one go.
- One changelog file per month in `knowledgebase/changelog/`, indexed in `CHANGELOG.md`; the entry rules of 2026-12-23
  (PR #188) are unchanged.
- `PROJECT.md` describes the present only, in the order a reader needs (purpose, scope, boundaries first; the parked exam
  domain last) and is edited in place, never appended with dated notes.
- `docs/README.md` lists every document in one line with its group and status; a document that no longer describes the
  code says so at its top.
- Personal tool memory (Claude Code auto memory) holds only machine- or person-specific notes; team knowledge goes into
  the repository.

The migration was a script: texts of the 152 decisions and 199 changelog entries were not changed, dates of 26 undated
decisions were taken from the first commit that added them, relative links were adjusted for the deeper directory.
Superseded statuses of old decisions were not assigned retroactively; the next change that touches one sets them.
