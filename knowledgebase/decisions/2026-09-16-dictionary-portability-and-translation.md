---
title: "Dictionary portability and translation"
date: 2026-09-16
status: accepted
---

# Dictionary portability and translation

Dictionary detail prioritizes the source phrase with inline playback and icon-only copy controls, without a playback-speed menu, followed by the saved translation and a compact Meaning in context block. Copy controls throughout the app use icons with descriptive accessibility labels and a checkmark confirmation. The Progress section permits direct selection of levels 1–4, saved immediately with the previous value restored on save failure; level 4 marks a phrase learnt and lowering it makes a translated, ready phrase eligible for practice again. Legacy Word-by-word help and its per-word definition UI are no longer exposed on this card; stored word-help data remains compatible. Contextual explanations and the overall translation remain selectable without dedicated copy buttons.

Dictionary backups use readable JSON v3 (v2 details plus reading vocabulary) with stable entry identity, source context, translation origin, progress, contextual analysis, personal notes, cached word help and exact audio-source links. V1 and V2 remain readable. Restore backup explicitly replaces fields on matching identities and adds missing records without removing unrelated entries; merge and translations-only preserve existing progress and notes. Interrupted requests are not resumed as in-flight state. Export validates its output against the importer and includes source context by default in the UI. Media files and library records remain outside dictionary JSON: audio links work only with the original local item/track identity and available files; reimporting a book under a new UUID does not automatically relink it. The architecture keeps source/target language metadata extensible, with Russian as the initial product need.

Ordinary automatic translation uses Apple Translation for explicit Translate Again/Force/Retry,
legacy pending-entry recovery, dictionary imports without translations and source-language changes.
Source-language pickers also use Apple language availability. These remain supported offline-capable
workflows. The unreachable legacy word-by-word translator has been removed. Contextual translation
uses OpenAI Responses API structured output so one request resolves the selected expression
against its saved surrounding text and returns a direct translation plus a short explanation. It is
explicitly enabled by the user and is not an offline feature.

The app follows a BYOK boundary: the user supplies an OpenAI API key, which is stored with
`kSecAttrAccessibleWhenUnlockedThisDeviceOnly` in Keychain and sent in the HTTPS authorization
header directly to OpenAI. The app contains no shared credential, relay URL, account system, or
project-operated quota. Costs and rate limits belong to the key owner's OpenAI account. A relay is
deferred unless a future product version supplies shared credentials, sells quota, or requires
centralized authentication and abuse controls.

The production translation prompt has a versioned default in code and may be overridden locally in
settings for experimentation. Reset removes the override instead of copying another default into
preferences. The strict output contract and instruction that selected text/context are untrusted
data remain application-owned and are appended after either prompt; users can tune translation
behavior without disabling decoding and prompt-injection boundaries.

Both dictionary and reader use one bounded application-wide analysis service with at most one
active and one queued request. Reader Translate in Context remains a preview until an explicit
Add to Dictionary action. That action saves both the primary contextual translation and word
breakdown; direct Add to Dictionary first requests contextual analysis, so failed analysis creates
no partial entry. Capture therefore requires the existing cloud opt-in and user key. A reader
retains only its last successful selection result, keyed by text, full selection context, source,
languages and audio identity, for reuse if the popup is reopened. Dismissal cancels pending saving;
duplicate taps cannot insert twice. New contextual translations use the `openAI` origin in the
existing raw-string field and portable JSON contract.

The v4 request includes `words_to_explain`: whitespace-delimited selected tokens after a
language-specific function-word filter (Polish, English, German, French and Spanish). Filtering
ignores case and surrounding punctuation, never token length; unsupported languages keep their
words. The strict output must match this exact list, including order and repetitions, with source
word, lemma and meaning. The complete selected text and context still reach the model for the
overall phrase translation. Function-word-only selections have an empty breakdown and a required
nonempty overall translation, which remains saveable. UI formatting adds blank lines and hides
empty breakdown controls. The application-owned contract excludes grammar commentary even with a custom
prompt. Empty overall translations, missing expected words, mismatched and oversized results are rejected. Existing dictionary
results are persisted separately from the primary translation;
existing manual/imported text changes only through explicit acceptance. Request identity and
revision checks reject stale completion after retry or dismissal, and failed refresh does not erase
the previous successful pair. The full contract lives in
`docs/FOUNDATION_MODELS_CONTEXTUAL_TRANSLATION_PLAN.md`; the explicit reader-save and v4 output
rules above supersede its earlier preview-only and explanation-format assumptions.

Context errors display an acknowledgement alert and write bounded local JSON diagnostics (last
200 events). Logs contain timestamp, event/error code, model, request UUID, prompt version and HTTP
status when available. API keys, headers, prompt/input text and model response bodies are excluded.
Export logs uses the system file exporter and is available from settings and translation details.
No diagnostic upload is automatic.

The retired Polish Wiktionary definition lookup has no UI or production caller and is removed,
including its parser, coordinator and write-only error logging. The SGJP resolver and compressed
pack existed solely to provide fallback lemmas for that lookup, so they and their exclusive pack
builder are removed too. Reading vocabulary counts surface forms and has never depended on SGJP;
contextual lemmas come from the current cloud analysis. SQLite remains required by VocabularyIndex.
Existing installed morphology files are left untouched; no startup deletion or store migration is
needed. Git history retains the retired implementation.

Persisted WordHelpItem and PolishDictionaryResult shapes, including optional lemma references,
remain in the model for SwiftData and JSON v2/v3 compatibility. Historical Polish lookup diagnostics
retain their Codable shape and a read-only adapter for backup export. No legacy result, attribution,
translation origin, status or backup field is dropped. See docs/LEGACY_TRANSLATION_AUDIT.md for the
call-path audit and retained functionality.
