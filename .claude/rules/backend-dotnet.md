---
paths:
  - "backend/**"
  - "infra/**"
  - "tools/**/*.cs"
  - "tools/**/*.csproj"
  - "ForeignLanguageLearner.sln"
---

# .NET backend, infrastructure and tools

- Layout, build and test commands: `backend/dotnet/README.md`. The solution `ForeignLanguageLearner.sln` holds the
  backend, the CDK assemblies (`infra/dotnet/`), the tools and the tests.
- Rules: `docs/CODING_RULES.md` — typed models for all JSON (no `JsonElement`/`JsonObject` in domain code), repositories
  return typed entities, builders for composite construction. Existing violations are fixed when the code is touched.
- The operator backend and its stacks: `docs/OPERATOR_CLOUD.md`; deployment only through the local Cloud Control panel
  (`docs/CLOUD_CONTROL.md`), never by hand; the book worker and alignment: `docs/CLOUD_BOOK_ALIGNMENT.md`; the catalog:
  `docs/CATALOG.md`; accounts and limits: `docs/ACCOUNTS.md`.
- The exam projects (`ForeignLanguageLearner.Exams*`) are parked: keep them building, change nothing else there.
