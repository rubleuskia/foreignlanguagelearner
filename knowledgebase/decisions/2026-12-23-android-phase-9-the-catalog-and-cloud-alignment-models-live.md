---
title: "Android phase 9: the catalog and cloud alignment models live in `app`, results are imported without the wizard"
date: 2026-12-23
status: accepted
---

# Android phase 9: the catalog and cloud alignment models live in `app`, results are imported without the wizard

`network` depends on `data` (for `SessionSecrets`), so `data` cannot see `CatalogBook`, `CloudAlignmentJob` or
`CloudAlignmentClient`. The pure file work that needs neither (`CloudAlignmentFiles`: staging, validation and the
`input.zip` package) is in `data/cloud`; the models that hold network types (`CatalogCache`, `CatalogModel`,
`CloudAlignmentModel`, `CloudAlignmentImporter`) are in the `app` module under `catalog/` and `cloud/`, provided
per profile by `CatalogProfileModule` (`ProfileComponent`) and reached through `CatalogEntryPoint`. Other choices:

- The catalog cache sits under the profile's caches root (`BookCatalog/metadata.json`), the import bookkeeping and
  the alignment draft under the profile's files root (`CloudAlignment/`), so a profile switch sees its own data.
- Polling of pending imports is a process-wide `CatalogPoller` on `ProcessLifecycleOwner`, created with the first
  catalog view model; iOS polls from `ContentView.task(id: scenePhase)`. The wizard and the request page poll from
  their own view models while the screen is started.
- iOS opens the import wizard on a finished cloud result; Android imports it directly through `BookImportService`
  and `LibraryBookImporter.commitNew` with the request's language, because the Android wizard is driven by a
  library item and the cloud result needs no choices from the learner.
- The account guard stays a `StateFlow` (`CatalogModel.busy`) that `AccountModel` reads later; the library's menu
  entry for `Route.CloudAlignment` and the reader's "Report a sync issue" button come with those screens.
