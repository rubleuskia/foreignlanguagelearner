---
title: "Catalog navigation owns one stable typed path"
date: 2026-11-17
status: accepted
---

# Catalog navigation owns one stable typed path

The catalog tab owns one NavigationStack path of CatalogRoute values: requests, genre ID
and book ID. Register destinations at the stack root outside lazy content. Resolve book
metadata from the current catalog or saved import request; status updates must not define
route identity. Use this path consistently for catalog screens, including links from the
requests list and collections, so a value push does not discard a view-based destination.
