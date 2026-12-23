---
title: "Catalog books arrive aligned; cloud alignment is for own uploads"
date: 2026-12-23
status: accepted
---

# Catalog books arrive aligned; cloud alignment is for own uploads

Decided by the owner: every new catalog book is added with its alignment already prepared by the local run. Adding a
catalog book is then only a download of a finished package, the same for every user, and costs no compute. Cloud alignment
exists for personal uploads, where nobody can prepare the result in advance.

- A spending cap on catalog imports, considered earlier, is not needed once only prepared books are offered.
- Books that a metadata refresh brings in or changes stay unavailable to ordinary accounts until a local run publishes them.
- The server enforces it, not the app: for ordinary accounts the catalog list omits unprepared books and the import route
  refuses them (`409 BOOK_NOT_PREPARED`) without taking a free place. Only the operator can start cloud alignment of a
  catalog book.
