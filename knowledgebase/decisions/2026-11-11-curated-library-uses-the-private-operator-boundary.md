---
title: "Curated library uses the private operator boundary"
date: 2026-11-11
status: accepted
---

# Curated library uses the private operator boundary

Catalog and download-link endpoints reuse JWT scope validation, live Cognito GetUser, and the
pinned operator subject. Manually pasted access tokens use a separate device-only Keychain item;
no credentials or refresh tokens are collected. S3 GET links live for 900 seconds and remain bearer
credentials until expiration. A separate retained/versioned storage stack survives operator
compute releases. Catalog publication follows successful content-addressed archive uploads.
The iOS client verifies length/SHA-256 on disk and reuses the existing ZIP import review/commit
workflow, preserving its synchronization and vocabulary checks. Bundled configuration defaults
to the deployed operator API; builds may override BookLibraryAPIBaseURL.
