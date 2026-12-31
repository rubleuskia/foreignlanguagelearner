---
title: "A precise translation is asked for and costs 30 requests; answers are kept for a month"
date: 2026-12-31
status: accepted
---

# A precise translation is asked for and costs 30 requests; answers are kept for a month

`gpt-6-luna` translates ordinary phrases well and fails on verse with a displaced word order; neither more reasoning nor a better prompt nor
`gpt-6.1-terra` helped, `gpt-6.1-sol` did ([benchmark](../../docs/TRANSLATION_MODEL_BENCHMARK.md)). Decided with the owner:

- **Users stay on `gpt-6-luna`, and "More precise" in the selection card asks `gpt-6.1-sol` about the same phrase.** Sol for everything would
  cost about 24 times more and take more than twice as long, for sentences that are rare.
- **One precise translation takes 30 requests of the trial or the month**, and the button says so before it is tapped. Thirty requests to Luna
  cost more than one to Sol, so the economics of Premium do not change. When fewer are left, nothing is taken.
- **It is a route, not a `model` field.** The client still cannot choose a model: `POST /v1/precise-translations` takes the body of
  `/v1/context-analyses`.
- **The fallback key uses Sol as well.** Its cheaper model would give for 30 requests the answer the person already has.
- **Answers of the model are kept on the device for 30 days, not forever and not in Caches,** which the system may empty although the
  answers were paid for. A phrase in the dictionary belongs to the learner and has no term.
- **"Reset saved answers" does not empty the dictionary.** Phrases keep their translation until each is opened and gets a new one: asking for all
  at once could use up the month, and a person without a connection would be left with nothing. The new translation is the usual one, also where
  the old one was precise, because 30 requests are only ever spent by a tap on the button.
