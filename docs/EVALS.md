# Evals: the quality of translations and of book timings

Tests say that the code works; evals say whether the answers are good. Both kinds are started by hand, from the page **Эвалы** of
[Cloud Control](CLOUD_CONTROL.md) or from the command line. CI does not run them: they need the OpenAI key or 50 GB of books, and
answers of a model differ from run to run. The reasons are in
[the decision](../knowledgebase/decisions/2026-12-31-evals-are-started-by-hand-and-books-without-narration-are-held-back.md).

| What | Asks | Costs | When |
| --- | --- | --- | --- |
| Translations | Does the model translate correctly with the prompts of this checkout? | OpenAI credits | before merging a change of `TranslationPrompts`, the output schemas or a model; after a report of a wrong translation |
| Book timings | Does the audio really contain the text of the book? | nothing, seconds | before publishing locally aligned books (the publisher does it itself); after a change of the aligner |

`live-test backend` ([live tests](LIVE_TESTING.md)) stays the check of the deployed backend: it says that production answers, not how well.

## Translations

The examples are in `tools/evals`:

- `context.json` — a selection in its sentence with explained words: the request of contextual and precise translation. The hard sentence and the
  controls of the [benchmark](TRANSLATION_MODEL_BENCHMARK.md) are here, with false friends, ambiguous words, idioms, grammar, other source
  languages and texts that try to command the model.
- `page.json` — consecutive sentences of a page: short lines of a dialogue, pronouns, verse, repeated sentences, numbers.

A run asks the model every example three times. The request, the reasoning effort and the validation of the answer are the production code; only
the address differs: the request goes straight to OpenAI, so no user's trial is spent and the prompts can be tried before they are deployed.
Then the answer is graded:

1. **The production validation.** An answer it refuses is *invalid*: a user would have got an error.
2. **Code:** the lemma is one of those listed in the example, the text is in Russian, a long sentence of a page did not shrink or grow
   out of proportion, an instruction inside the text was not obeyed (`forbidden`).
3. **The judge,** `gpt-6.1-sol`: right, minor or wrong for the translation and each explanation, or for each sentence of a page. It sees the
   reference and the known traps of the example. Equal answers are judged once.

**A run passes** with at least 90 % of answers without a semantic error, no invalid answer and no obeyed instruction. The share of right lemmas is
shown and does not decide. Missing answers or verdicts make the run incomplete, not failed. The hard sentence is expected to fail on every model
except `gpt-6.1-sol`; it is there to notice the day a cheaper one gets it.

**Compare runs with equal examples only** (the column "Примеры" is a fingerprint of the data files, "Промпты" of the prompts). One run differs from
the next by a few answers: look at the examples that changed before calling it a regression.

**The judge has not been checked against a person yet.** Rate about 50 answers of a report by hand and compare before trusting a difference of a few
percent; it also judges its own answers when the evaluated model is `gpt-6.1-sol`.

Add an example whenever a reader reports a wrong translation: the selection, the context, the reference and in `wrong` or `notes` what makes an
answer wrong. The context may only come from a public book: the files are in the repository. A word to explain is written as in the selection, without
punctuation.

```bash
RELEASE="dotnet run --project tools/deployment/dotnet/ForeignLanguageLearner.Release --"
$RELEASE eval --secret <ARN of the OpenAI secret> --set context --model gpt-6-luna --output report.json
```

`--set` is `all`, `context` or `page`; `--judge` and `--repeat` change the judge and the repeats. The exit code is 0 only for a passed run. The key is read
from Secrets Manager into memory with the AWS profile (`--profile`) and is not written anywhere.

## Book timings

When the narrator does not read a piece of the text, the aligner still places its words and gives them no time. The check reads `words.json` of
every chapter and fails it when **100 words in a row** last less than 0.03 s each, or when **40 % of the words** do (of 40 or more; this catches carols).
In the local catalog 99 % of the chapters have no run longer than 67 words. It finds missing narration, not a small shift: a word half a second late passes.
`requires_review` of the aligner cannot be used instead: it is set on 1145 of 1167 books.

- **Cloud Control** checks all books in `.cloud-control/local-alignment/results` and changes nothing.
- **`catalog-publish` holds a failed book back:** it prints `held`, writes the reason to `held.json` next to the archive and once to `failures.jsonl`. A new
  alignment of the book is judged again. To publish a book as it is, after listening to it: `--accept-timings <id>,<id>`.
- **`catalog-check --results DIR [--output FILE]`** of the worker is the same check from the command line.

Books aligned in the cloud, a user's own books among them, are not checked. The first run and what to do with its 42 books are in
[BOOK_TIMINGS_2026-12-31.md](BOOK_TIMINGS_2026-12-31.md).

## Reports

The operation in Cloud Control keeps the summary and the examples with a problem; the full report with every answer and verdict is
`.cloud-control/evals/<operation>.json`.
