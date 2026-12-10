# Exam web migration

This directory is an incomplete authenticated web client, not a deployable site.
It includes initial catalog, attempts, input, and result screens; Cognito hosted
login; and the server client. It still needs browser acceptance for all task
layouts, listening playback/recovery, media URL refresh, accessibility, conflict
resolution, IndexedDB and deadline behavior. It must not be deployed publicly.
`config.example.json` describes the host-generated `config.json` (no secret values).

`sync.mjs` serializes server mutations with durable,
owner-scoped outbox storage, preserving the original request on a retry and
leaving conflicts for the user to resolve. `indexeddb-store.mjs` implements the
browser storage boundary; it still needs browser integration testing.

Run the transport-independent outbox checks with:

```sh
node --test web/exams/*.test.mjs
```

Do not host the separate authoring preview as the student site: it loads the
full examination package including answer keys.
