# Bundled book covers

Six original, generated illustrations (a bookshelf, a lined page, a leather binding, a night sky, a lattice
medallion and a sunrise) are shipped as local JPEG resources. They are drawn with CoreGraphics by a small
script, so the app carries no photographs and no third-party image licences; the earlier Unsplash preview
photographs with their watermarks were replaced on 2026-12-22. Filenames are stable identifiers persisted in
SwiftData and optional library-backup metadata, so they keep their historical names (`cover-white`,
`cover-yellow`, …). `cover-books` is the default for existing books.

Images are 800 × 1200 pixels, JPEG quality 82; the complete collection is about 356 KB. No network requests
or full-resolution originals are needed. Custom and archive covers are separately normalized by
`BookCoverService` to a maximum edge of 1,200 pixels and JPEG quality 75, then published with the staged
book transaction.
