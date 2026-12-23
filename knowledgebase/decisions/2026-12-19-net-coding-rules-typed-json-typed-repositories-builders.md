---
title: ".NET coding rules: typed JSON, typed repositories, builders"
date: 2026-12-19
status: accepted
---

# .NET coding rules: typed JSON, typed repositories, builders

All .NET code follows `docs/CODING_RULES.md`. JSON is read and written through
typed models with `[JsonPropertyName]`; `JsonElement`/`JsonNode`/`JsonObject`
remain only where a public contract needs an open or hashed shape, with a
comment. Each repository exposes typed entities per stored record type, enums
for closed value sets and typed partial-update methods; keys and attribute
names stay inside the repository. Composite construction (stacks, workflows,
deployments, package builds) goes through builder classes. CDK builders create
resources in the stack scope rather than as child constructs, so CloudFormation
logical IDs never change because of a refactor. Typed reads are strict: an
unknown enum value or a missing required attribute fails instead of passing
through, so data changes need matching model changes.
