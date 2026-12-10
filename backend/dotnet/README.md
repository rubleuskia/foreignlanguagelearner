# .NET exam migration

This is an **incomplete, unintegrated domain port**. It does not expose an HTTP
API, configure authentication, connect to DynamoDB or replace the Python
backend. Do not deploy it as a website or route iOS traffic to it.

The current library implements the existing student projection, objective
grading and pure attempt transitions. Persistence must atomically record a
version-checked change together with its idempotency identifier, and persist
deadline transitions even when a late mutation is rejected.

Run the cross-language contract checks from the repository root:

```sh
python3 backend/dotnet/test_projection_parity.py
```

The checks use synthetic source-linked data; they do not prove AWS or browser
integration. They require Python and the .NET 10 SDK but no NuGet packages.
`UnicodeCaseFold.json` is derived from Python's Unicode 15.0.0 `str.casefold`
mapping to preserve the existing server's case-insensitive scoring behavior.
Changes to that mapping or the source runtime require parity revalidation.
