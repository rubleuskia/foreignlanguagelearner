---
title: "Interface language"
date: 2026-10-27
status: accepted
---

# Interface language

The app interface defaults to Russian and offers Russian and English in Settings. This preference is independent of the source language of books and dictionary entries; translations and explanations still target Russian. SwiftUI locale changes at the app root so ordinary interface strings update without restarting. Saved book text, phrases, user notes and editable OpenAI prompts are content and are never translated when the interface changes. The preference is an optional typed field in library-state backup settings; older backups preserve the device's current interface language.
