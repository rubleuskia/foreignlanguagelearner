---
title: "Feedback has its own table, is answered from Cloud Control, and three messages may wait at once"
date: 2026-12-24
status: accepted
---

# Feedback has its own table, is answered from Cloud Control, and three messages may wait at once

Settings in both apps have "Send feedback": a text goes to `POST /v1/feedback`, and `GET /v1/feedback` returns the
account's messages with their status (`pending`, `answered`) and answer. The operator answers in Cloud Control.

- **A table of its own, without a TTL.** `Feedback` (`owner`, `id`) is retained and has point-in-time recovery. Sync reports
  were not extended: they expire after 180 days, carry a cue window and have no reply, while an answer must stay readable.
- **The limit is a set of identifiers, changed in the same transaction as the message.** The item `id = pending` of each owner
  holds `feedback_ids`; a message is stored only while the set has fewer than three members, and an answer removes its
  identifier. Counting pending messages before the write would let two devices pass the check at once. A plain counter would
  drift on a repeated request; removing an identifier twice changes nothing.
- **Cloud Control writes the answer straight to DynamoDB** with the operator's AWS credentials, as one transaction that
  requires `status = pending`, so an answer is never overwritten. A backend route for answers was rejected: it would put
  an administrative write on the public API for a panel that already works through the AWS CLI. This is the
  panel's only write of user data.
- **Sign-in is required.** The answer needs an account to come back to, and the limit needs a person to count. A guest sees
  the sign-in button in the form's place.
- **No push notification.** The answer is seen on opening the screen; notifications would need APNs and FCM.

Code: `Feedback.cs` (operator API), `ControlFeedback.cs` and `web/feedback.js` (panel), `FeedbackModel.swift`,
`FeedbackViewModel.kt`. The attribute names are shared by the API and the panel; change them together.
