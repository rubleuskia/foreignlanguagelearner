---
title: "Consent to cloud analysis is asked at the first Explain or Ask"
date: 2026-12-25
status: accepted
supersedes: 2026-12-24-consent-to-cloud-analysis-is-given-only-by-the-users-own-switch.md
---

# Consent to cloud analysis is asked at the first Explain or Ask

Contextual translation was off until the learner found its switch, so a signed-in learner who tapped Explain got a failure. Now the first
Explain or Ask of an account opens a question that says what is sent (the selected text and the sentences around it), to whom (OpenAI, through
our server) and has two answers, "Turn on" and "Not now". After "Turn on" the request runs at once. App Review guideline 5.1.2(i) asks for
explicit permission before personal data goes to a third-party AI: nothing is sent before the answer.

- After "Not now" the question does not open by itself again on this account; a button in place of the result opens it, and the switch in
  Settings stays.
- What the superseded decision ruled out stays ruled out: neither a sign-in nor a restored backup gives the consent.
- Each account still has its own consent ([decision](2026-12-24-each-account-has-its-own-consent-to-cloud-analysis.md)).
- The alternative was a step right after the sign-in. There the learner would agree before seeing what the feature is for.

Android still has the switch only ([future work](../../docs/FUTURE_IMPROVEMENTS.md)).
