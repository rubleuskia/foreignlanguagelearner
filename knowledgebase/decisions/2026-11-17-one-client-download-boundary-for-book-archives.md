---
title: "One client download boundary for book archives"
date: 2026-11-17
status: accepted
---

# One client download boundary for book archives

Use BookDownloadService for built-in library and synchronized/catalog ZIP results.
Keep authenticated metadata requests in their existing services; never forward their bearer
token to artifact storage. Validate AWS S3 destinations centrally for global and eu-north-1
regional/dual-stack endpoints, including path-style URLs. Preserve signed URLs verbatim.
Apply the same destination policy to redirects and cloud uploads; reject URL credentials,
fragments, nonstandard ports, other services/Regions and lookalike host suffixes.

Accept only positive download sizes up to 4 GiB and a 64-digit SHA-256. Verify actual bytes
and checksum before moving a downloaded temporary file into an owned ZIP; remove temporary
files on HTTP, integrity or cancellation failure. ZIP contents remain the importer's concern.
The separate input-upload limits and server signing/storage configuration are unchanged.
