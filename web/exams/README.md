# Exam web migration

This directory is an incomplete building block for the authenticated web client,
not a deployable site. `sync.mjs` serializes server mutations with durable,
owner-scoped outbox storage, preserving the original request on a retry and
leaving conflicts for the user to resolve. `indexeddb-store.mjs` implements the
browser storage boundary; it still needs browser integration testing.

Run the transport-independent outbox checks with:

```sh
node --test web/exams/sync.test.mjs
```

Do not host the separate authoring preview as the student site: it loads the
full examination package including answer keys.
