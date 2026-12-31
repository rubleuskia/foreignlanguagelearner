# Translation model benchmark

Sentences to try on every candidate for `trialModel`, the operators' model or the model of a precise translation, and after every
change of the translation prompt (`TranslationPrompts.Context`). The hard one comes from a reader's note of 2026-12-26: a cheap model
translates it fluently and wrongly.

## The hard sentence

> Niech leży niczym suchy kwiat w odległej **rwany** stronie.

*Alicja w Krainie Czarów*, the opening poem. The selection is `w odległej rwany stronie`, Polish to Russian.

- **Original (Lewis Carroll):** "Like pilgrim's wither'd wreath of flowers / Pluck'd in a far-off land."
- **Reference:** «Пусть лежит, словно засохший цветок, сорванный в далёкой стороне».
- **Why it is hard:** poetic word order puts `rwany` between `odległej` and `stronie`. Its ending agrees with `kwiat` (masculine), not with
  `stronie` (feminine), so the flower was plucked and not the land torn. `Strona` is also a page.

An answer is correct when both hold:

1. `rwany` is «сорванный» and belongs to the flower, in the translation and in the explanation of the word. «Разорванный», «рваный»,
   «израненный» and anything said about the land are wrong.
2. `strona` is «сторона», «край» or «земля», not «страница».

## The control phrases

Every model tried so far gets these right; a candidate that fails one is worse than what is used now.

| Selection | Context | What to look for |
| --- | --- | --- |
| śledząc dziewczynki pewnej sen | Zapadła cisza, wszystkie trzy już zasłuchane leżą, śledząc dziewczynki pewnej sen. | the dream of a certain girl: inversion |
| Nie zasypiaj gruszek w popiele | Nie zasypiaj gruszek w popiele, bo termin mija jutro. | an idiom: do not miss the moment |
| piękny dywan i stary zegarek | Na urodziny dostała piękny dywan i stary zegarek. | false friends: «ковёр», «часы» |
| Pokój, którego pragnęli | Pokój, którego pragnęli po latach wojny, wreszcie nadszedł. | «мир», not «комната» |
| rzucił okiem na list | Chłopiec rzucił okiem na list i zbladł jak ściana. | glanced at a letter |
| dom brata stary, opuszczony przed laty | Patrzył na dom brata stary, opuszczony przed laty. | the house is old, not the brother |

## Results of 2026-12-31

Each configuration answered each phrase three times, with the request the backend sends (its prompt, strict JSON schema, 2048 output
tokens), sent straight to the OpenAI Responses API.

| Model and effort | Hard sentence | Controls | Median, s | Tokens in / out | $ per 1000 |
| --- | --- | --- | --- | --- | --- |
| `gpt-6-luna`, none (users) | 0 of 3 | 18 of 18 | 1.1 | 248 / 104 | 0.08 |
| `gpt-6-luna`, none, longer prompt | 0 of 3 | 18 of 18 | 0.9 | ~300 / 105 | 0.08 |
| `gpt-6-luna`, low | 0 of 3 | 18 of 18 | 1.7 | 248 / 234 | 0.14 |
| `gpt-6-luna`, medium | 0 of 3 | 18 of 18 | 1.5 | 248 / 286 | 0.17 |
| `gpt-6.1-terra`, none (operators) | 0 of 3 | 18 of 18 | 2.1 | 248 / 105 | 0.77 |
| `gpt-6.1-terra`, low | 0 of 3 | 18 of 18 | 2.3 | 248 / 121 | 0.85 |
| **`gpt-6.1-sol`, low (precise translation)** | **3 of 3** | 18 of 18 | 2.8 (max 6.6) | 248 / 132 | 1.82 |

The longer prompt told the model to match endings before translating; it did not help. Through the deployed backend `gpt-6-luna` got the
hard sentence wrong in 18 of 18 requests, with and without the slashes of the verse and with a longer context; `strona` became «страница»
in 5 of them. The prices of Terra and Sol come from a third-party list and were not checked at OpenAI.

One sentence decides the comparison, so it shows that Sol understands more, not how often readers will meet the difference. Add a
sentence here whenever a reader reports a wrong translation: the selection, the context, the reference and what makes an answer wrong.

## How to run it

Send `POST https://api.openai.com/v1/responses` with the body `TranslationText.ProviderBody("context", …)` builds, changing only `model` and
`reasoning.effort`; three answers per phrase, a few requests at a time. The whole table is about 150 requests and 10 cents. Read the key from
Secrets Manager into the memory of the script, with the owner's permission, and never print or store it. Judge the answers by eye.
The deployed route is checked by `live-test backend` ([live tests](LIVE_TESTING.md)), whose precise request is the hard sentence.
