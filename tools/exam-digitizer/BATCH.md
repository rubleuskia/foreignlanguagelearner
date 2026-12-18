# Archive digitization queue

The archive snapshot contains 44 source sets. The initial June 2024 adult B1 package
is kept unchanged; the batch prepares the other 43. Original filenames, archive
labels, source URLs and SHA-256 values remain authoritative. A scheduling priority
does not normalize or correct an original exam date.

## Separate stages

1. **Evidence extraction:** original PDF page text, full-page PNGs, physical-page
   indices and heading candidates. `evidence_ready` is not a reviewed interactive test.
2. **Rough ASR:** source-bound local recognition of the complete original recording.
   Successful recognition does not prove complete text coverage, task/repetition
   boundaries or word timing. Preserve quality flags and original raw output.
3. **Curation:** independently check the exam hierarchy, text, examples, keys,
   response slots, score rules and presentation against the original paper/key PDFs.
   Record unsupported types and publisher ambiguities instead of adapting them to June.
4. **Audio alignment:** locate actual occurrences using the official per-exam reference,
   then run the existing aligner on the corresponding original intervals. Retain targeted
   ASR recovery evidence and offsets where the full-recording ASR omitted a passage.
5. **Import package:** build and validate a new immutable package only after its profile
   is curated. Acoustic review, source ambiguities and AI limitations remain explicit.

## Start or resume

From the repository root:

```sh
dotnet run --project tools/exam-digitizer/dotnet/ForeignLanguageLearner.ExamDigitizer -- evidence-init \
  --sources-root /Users/arublevsky/dev/ExamSources \
  --batch-root /Users/arublevsky/dev/ExamSources/digitization
dotnet run --project tools/exam-digitizer/dotnet/ForeignLanguageLearner.ExamDigitizer -- evidence-run \
  --sources-root /Users/arublevsky/dev/ExamSources \
  --batch-root /Users/arublevsky/dev/ExamSources/digitization --workers 2
dotnet run --project tools/exam-digitizer/dotnet/ForeignLanguageLearner.ExamDigitizer -- audio-batch \
  --python tools/subtitle-aligner/.venv/bin/python \
  --sources-root /Users/arublevsky/dev/ExamSources \
  --batch-root /Users/arublevsky/dev/ExamSources/digitization \
  --model base --language pl --threads 6
```

Both stages use locks and atomically publish complete outputs. Resuming rechecks
source/artifact identities. Corrupt completed evidence is retained as a failure,
not overwritten as fresh success. A different download manifest needs a new batch
directory. PDF evidence commands require Poppler on the executable search path.
They run independent Poppler processes for extraction and page rendering.
The audio model is loaded once and recordings are processed sequentially.

## Inspect progress and provenance

```sh
dotnet run --project tools/exam-digitizer/dotnet/ForeignLanguageLearner.ExamDigitizer -- evidence-status \
  --batch-root /Users/arublevsky/dev/ExamSources/digitization
```

The batch root contains `batch-index.json`, `evidence-run-status.json` and
`audio-run-status.json`. An exported `curation-index.json` records independently
validated packages and the verification timestamp; it is separate from automated
preparation counts. Each original year/session/level directory contains:

- `evidence-status.json`, `evidence/extracted.json`, `page-index.json`,
  `structure-draft.json`, page PNGs and `artifact-manifest.json`;
- `audio/status.json`, `audio/asr/rough-transcription.json`, adjacent provenance,
  readable text, quality report and artifact manifest. Invalid timestamps remain
  flagged; an invalid subtitle file is not invented.

The batch source/artifact audit is stored as `verification.json` when exported.
It verifies bytes and hashes, not the semantic correctness of questions or ASR.
Curated profiles belong outside Git in `ExamSources/profiles/`; validated exam packages belong in
`ExamSources/generated/`. Do not import heading candidates or raw ASR as exam answers.

## Findings from the next two adult B1 sets

February 2024 contains 125 interactive responses; April contains 126. Their listening
V row/slot counts differ. All numeric rows use membership parsing with the original
slot limit, including one-answer rows. Examples never add points. Writing alternatives
stay in JSON without assuming that the original A/B rubric columns are subtask weights.

Assessment ambiguity notes derive from the actual item's annotated source rubric;
a June task number alone must not inject June's note into another exam. Content-review
images retain their relative subdirectories so paper and key pages with the same name
cannot overwrite each other. Existing immutable packages are never rewritten.

## Native presentation checkpoint — December 8, 2026

External `digitization/native-curation-2026-11-25/CHECKPOINT.json` identifies the latest
28 complete native presentations and their source-specific verification receipts. All 412
previously page-backed tasks are curated: 77 manually source-reviewed, 335 independently
verified against source text/geometry. The final structural inventory covers 44 exam IDs
and 258 immutable revisions, with zero minimum presentation debt. Older revisions and
candidate files are retained as history; use checkpoint package paths, not a filename guess.

Twenty-four new packages await UI acceptance. Native presentation completeness is separate
from semantic review, audio acceptance, import eligibility and cloud publication. Youth B1
March 2022 preserves its original MP3 but lacks complete alignment (historical task-IV
start-anchor failure). The three B2 sets deferred for truncated source audio remain deferred.
C1 November 2022 grammar-V retains the original manual grading status of items 4 and 9.
No publication, activation, paid inference, ASR run or simulator run accompanies this work.

Resume from the checkpoint and its per-package receipts. Do not count automatic candidate
files as accepted work or overwrite previous packages. The current content queue is empty;
remaining work is UI acceptance and resolving the explicitly recorded audio blockers.

### Remaining acceptance work

- Start with `ui_review_pending` in the external checkpoint. For each of the 24 exact
  package revisions, check task layout and solved examples, enter and change answers,
  resume an attempt to verify saved responses, and submit to verify scores against the
  official key. For listening sections, check playback, resume, and task boundaries
  where usable audio is available. Record the package revision, client, result and any
  defects in its external receipt.
- For `pl-b1-2022-03-children-youth`, verify the start of listening task IV against the
  original MP3 and source transcript, regenerate the alignment, and review the task
  boundaries before marking audio accepted.
- Obtain and verify complete recordings for `pl-b2-2022-06-adults`,
  `pl-b2-2021-05-children-youth`, and `pl-b2-2024-06-children-youth`. Check the endings
  against the source transcript, rerun alignment, and build new package revisions.
