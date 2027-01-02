---
title: "A book download needs a key beside its address"
date: 2027-01-02
status: accepted
---

# A book download needs a key beside its address

Decided on 2027-01-02. The server checks the right to a book and then gives a presigned S3 address, which anyone it was passed to could use for 15
minutes. The owner asked that another person cannot download a book with a received link.

The address is now signed together with a header whose value, 32 random bytes, comes beside it (`headers` in the answer). The address shows only
the header's name, so alone it gets 403 from S3. The key belongs to one address and is neither stored nor logged. The same is done for the results of own
books and for the operator's library.

It protects against passing a link on and is no single-use link: the same app may repeat the request for 15 minutes, which
[resuming a broken download](2026-12-27-a-broken-book-download-is-resumed.md) needs. Who takes both the address and the key out of the traffic,
or passes on the file, is not stopped.

Considered and not done:

- **A shorter life of the address.** S3 checks it when a download is resumed too, and iOS cannot move its resume data to another address, so it would
  start long books over.
- **A link that works once.** S3 has none; Lambda@Edge is not available in this AWS project, and sending the files through a server of our own
  costs money all the time.
