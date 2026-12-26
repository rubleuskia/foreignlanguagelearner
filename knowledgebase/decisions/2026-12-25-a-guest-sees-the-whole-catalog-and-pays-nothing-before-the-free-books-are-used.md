---
title: "A guest sees the whole catalog, and Premium is offered after the free books, not before"
date: 2026-12-25
status: superseded
superseded_by: 2026-12-26-only-three-chosen-books-are-free-and-everything-else-is-premium.md
---

# A guest sees the whole catalog, and Premium is offered after the free books, not before

A guest saw one free book and a sentence about signing in, so nothing showed what an account gives. Now the prepared books of the catalog stand
under the free ones. The page of such a book offers "Sign in and read for free", and after the sign-in the same page is open again.

- **The server gives metadata without a sign-in, never files.** `GET /v1/catalog/public-books` and `/{id}` list only the books any account may
  take. Separate routes, because API Gateway's JWT authorizer cannot be optional on one route. The import and the download still need an account
  and one of its places.
- **The paywall comes when the 3 free books are used.** The alternative, a paywall at the first tap, asks for money for what a sign-in gives for
  free. Before that the page of a book says how many free books are left.
- **Offers to buy are shown only while the server sells Premium** (`purchases` in `GET /v1/me`).
- **Ask is offered to everyone.** For a guest it opens the sign-in; without Premium it uses the shared 100 free requests, so it can be tried
  before it is bought.
