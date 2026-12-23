---
title: "Android on-device translation: ML Kit instead of Apple Translation, explicit Wi-Fi-only model downloads"
date: 2026-12-23
status: accepted
---

# Android on-device translation: ML Kit instead of Apple Translation, explicit Wi-Fi-only model downloads

The Android dictionary translates phrases on the device with ML Kit Translation, the closest equivalent of the
Apple Translation framework the iOS app uses: both are offline once the language pack is installed, both need a
download per language pair, and both cover the six book languages into Russian. The translation origin stays
`apple` in the stored entry and in dictionary JSON v3 because the formats are shared with iOS and the value means
"translated on the device, replaceable by a better translation"; renaming it would break the backup and export
compatibility contract for no user-visible gain. Unlike iOS, where the system prompts for the pack, ML Kit can
download silently on any network, so the app never downloads implicitly: `MlKitTranslator.availability` reports
`supported` (not installed) and the coordinator marks the entry `needsDownload`; the phrase page offers the
download, Wi-Fi only by default with an explicit "allow mobile data" switch, and the state of each pair is visible
through `LanguageModelDownloads`. English is treated as installed because ML Kit ships it. The cloud calls (context
analysis, word explanations) sit behind `ContextAnalysisGateway` and `WordExplanationGateway` interfaces in `data`
with "unavailable" fakes bound in the app, so the `network` clients can be wired without touching the coordinators.
