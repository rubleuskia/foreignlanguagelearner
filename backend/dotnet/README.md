# .NET backend

Open the root `ForeignLanguageLearner.sln` with the SDK selected by
`global.json` (.NET 11). The Solution contains the server libraries,
executables, infrastructure, tests and administrative tooling.

- **Backend / Exams** — application service, student projection, grading,
  assessment, shared package validation, local SQLite administrative/API host,
  DynamoDB/S3 persistence, HTTP and the isolated Cognito-authenticated web Lambda.
- **Backend** — shared Cloud code (Cognito identity, translation prompts and
  schemas, OpenAI failover), Private Cloud (operator API Lambda), Books (catalog
  and book alignment jobs), BookWorker (entry point of the audio worker image)
  and public and operator Alignment. The worker image builds only BookWorker and its references
  (Books, Alignment, Cloud); it must not depend on Private Cloud or exams.
- **Infrastructure** — C# CDK stacks for the isolated exam web site,
  operator backend, alignment and the private benchmark.
- **Tools** — Exam Digitizer, local alignment/book utilities, Cloud Control,
  release packaging, AWS administration, and iOS CI/signing orchestration.
- **Tests** — .NET unit, local DynamoDB, HTTP and CDK contract assertions.
  The exam tests use synthetic source-linked fixtures with expected projections,
  grading, assessment requests and attempt transitions captured from the previous
  implementation.
- **Alignment** — links to direct Python Stable-ts/guided inference, its regression
  tests, the Stable-ts exam transcription entry point and dependency manifests.

The backend Lambda artifacts use self-contained .NET 11.0.1 for Linux x86_64,
app-local ICU and the Amazon Linux 2023 custom runtime. Update the SDK and rebuild
the archives when a .NET security patch is released. The worker image uses a
.NET entrypoint; only model loading, forced alignment and transcription use Python.
The C# host validates the returned timings and creates the subtitles and artifacts.

From the repository root:

```sh
dotnet build ForeignLanguageLearner.sln
dotnet run --project tools/deployment/dotnet/ForeignLanguageLearner.Release -- test-cloud
python3 -m unittest discover -s tools/subtitle-aligner -p 'test_*.py' -v
```

The test-cloud command starts DynamoDB Local and runs all solution tests except the parked exam ones.
Install Java 17, Node 24 (CDK jsii) and FFmpeg for the full verification.
A running loopback DynamoDB Local endpoint can be supplied through
`DYNAMODB_LOCAL_URL`. No AWS resource is created by the tests.

Run the authenticated pilot locally with:

```sh
dotnet run --project backend/dotnet/ForeignLanguageLearner.Exams.Admin -- local --storage-root /absolute/path serve
```

See [exam import](../../docs/EXAM_AWS_IMPORT.md) for explicit administrative
publication commands and [exam domain](../exams/DOMAIN_API.md) for the application
contract. The Unicode case-folding table preserves the previous scoring
semantics. Changes to its Unicode version require revalidation.
