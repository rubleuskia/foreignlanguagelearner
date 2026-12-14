# .NET exam migration

This is an **incomplete, unintegrated port**. It contains an authenticated HTTP
endpoint adapter, but no runnable host, authentication configuration or
DynamoDB implementation. It does not replace the Python backend. Do not deploy
it as a website or route iOS traffic to it.

The current library implements the existing student projection, objective
grading, attempt transitions and application service. Persistence must atomically record a
version-checked change together with its idempotency identifier, and persist
deadline transitions even when a late mutation is rejected.

Run the cross-language contract checks from the repository root:

```sh
python3 backend/dotnet/test_projection_parity.py
python3 backend/dotnet/test_http_smoke.py
```

The checks use synthetic source-linked data and an in-memory test adapter. The
HTTP smoke host uses explicitly fake authentication and binds only to loopback;
it is never packaged for AWS. These checks do not prove Cognito, AWS or browser
integration. They require Python and the .NET 10 SDK but no NuGet packages.
`UnicodeCaseFold.json` is derived from Python's Unicode 15.0.0 `str.casefold`
mapping to preserve the existing server's case-insensitive scoring behavior.
Changes to that mapping or the source runtime require parity revalidation.

To compare the port with existing external packages without copying exam content
into Git, pass their parent directory to `test_package_parity.py` after building
the synthetic test adapter. It reports only counts and failure categories.
