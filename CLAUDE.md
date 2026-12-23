@AGENTS.md

# Claude Code notes

Everything that applies to every agent is in `AGENTS.md`, imported above. This file holds only what is specific to
Claude Code.

- `.claude/rules/*.md` are path-scoped: a rule loads when a file matching its `paths:` is read or edited
  (`aws-agent-toolkit.md` for the backend and infrastructure, `ios-project.md`, `android.md`, `backend-dotnet.md`).
  They repeat nothing from `AGENTS.md`; they point at the documents for that area. A rule without `paths:` would load
  in every session, so do not add one.
- Auto memory (`~/.claude/projects/<repo>/memory/`) is personal and stays on this machine. Keep there only what is
  about this machine or this person: local paths and running processes, how a procedure was run here, preferences.
  Anything the next agent or person needs goes into the repository instead: a procedure into `docs/`, a decision into
  `knowledgebase/decisions/`, a fact about the system into `knowledgebase/PROJECT.md`. When a memory turns out to
  duplicate the repository, delete the memory.
- A memory that names a file, flag, process or procedure may be stale: check that it still exists before acting on it.
- `/doctor prompt-audit` reports contradictions between this file, `AGENTS.md` and the rules; `/context` shows what
  was loaded.
