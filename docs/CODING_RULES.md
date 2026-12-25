# Coding rules

Rules for writing and reviewing code in this repository. They apply to new code and to code being changed; existing violations are fixed when the surrounding code is touched.

## .NET backend

### Use typed objects for JSON, never untyped JSON containers

All JSON, read or written, goes through typed models: `record`/`class` with `[JsonPropertyName]` where the wire name differs from the C# name (snake_case, AWS PascalCase, etc.). `JsonElement`, `JsonNode`, `JsonObject` and `JsonArray` are allowed only where a public contract genuinely requires an open, untyped shape (for example a field that is documented as arbitrary JSON and passed through unchanged); such places are commented with the reason.

Reading:

- Do not read individual fields out of untyped JSON with helpers such as `Text("...")`, `Integer("...")`, `Child("...")`, `GetProperty`, or indexers. Deserialize the payload once, at the boundary, into a typed model and work with that model.
- Applies to Lambda events, Step Functions inputs, HTTP request bodies, DynamoDB items converted to JSON, worker manifests and outcomes, output of external tools (`docker`, AWS CLI).
- Required fields are non-nullable properties; optional fields are nullable. Missing or malformed input fails at deserialization, not deep inside business logic.
- Pass the typed model further; do not pass the raw `JsonElement` into domain code.

Writing:

- Do not build responses, reports, events or stored documents by filling a `JsonObject` (`new JsonObject { ["field"] = ... }`, `report["key"] = ...`). Declare a typed model and serialize it.
- Optional output fields are nullable properties with `[JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]` instead of conditionally adding keys.

Examples to fix:

- `AlignmentCompletion.Complete(JsonElement source, ...)` in `backend/dotnet/ForeignLanguageLearner.Alignment/AlignmentCompletion.cs` takes the raw Step Functions payload and pulls `job_id`, `worker_exit_code`, `task.Containers[0].ExitCode`, `manifest_key`, `outcome`, `safe_failure` and others field by field. It should accept a typed `AlignmentCompletionInput` deserialized from the event.
- `WorkerImage.Run` in `tools/deployment/dotnet/ForeignLanguageLearner.Release/WorkerImage.cs` builds the build-provenance report as a `JsonObject` and conditionally adds `workerRepositoryName` / `workerImageDigest`, and reads the `worker-contract` smoke output with `GetProperty`. Both should be typed records (`WorkerBuildReport`, `WorkerContractReport`).

### Repositories work with typed entities

Every repository has typed classes that describe the structure of the data stored in its table. Repository methods accept and return these entities, never `JsonObject`, `Dictionary<string, AttributeValue>` or other untyped item representations.

- One entity per stored record type. In a single-table design each `pk`/`sk` kind gets its own entity (for example `AlignmentJob` for `JOB#{id}`/`METADATA`, `IdempotencyRecord` for `IDEMP#{hash}`, `TokenBinding` for `TOKEN#{hash}`, counters).
- The entity is the single place that documents the stored schema: every attribute, its type, whether it is required, and the schema version. Fields that appear later in the record's lifecycle are nullable properties on the entity, not ad-hoc keys added elsewhere.
- Closed sets of values are enums (for example job `status`), not strings.
- Mapping between the entity and the storage format (DynamoDB attributes, key construction) lives inside the repository. Callers never build keys or attribute names themselves.
- Partial updates go through typed repository methods (for example `MarkCancelling(jobId, now)`), not through dictionaries of field names passed in from callers.

Example to fix: `AlignmentRepository` in `backend/dotnet/ForeignLanguageLearner.Alignment/AlignmentRepository.cs` returns and accepts `JsonObject`; the job record's shape is spread across `AlignmentApi.Create`, `AlignmentAdmissions`, `AlignmentRepository` and `AlignmentCompletion`, and fields are read by string name (`job.Text("status")`).

### Hide composite construction behind builders

A method must not assemble several interdependent entities inline. When an object needs many collaborators and parameters to be built (a Step Functions state machine with its states, roles and policies; a Fargate worker with its task definition, container, roles, log group and security group; an HTTP API with its routes and authorizer), its construction lives behind a dedicated abstraction, typically a builder or a CDK `Construct`, that owns all of that object's dependencies.

- The caller asks for the finished thing with a small, typed set of inputs, for example `new AlignmentWorkflow(this, "Workflow", new AlignmentWorkflowProps { Worker = worker, Finalizer = finalizer })`, and receives a typed result exposing only what other parts need (ARNs, version, grant methods).
- Everything that exists only to support that object (internal states, catch branches, helper roles, IAM statements, log groups, tags, version resources) is created inside the abstraction, not in the caller.
- Each abstraction is responsible for one entity group. A stack or other top-level method only wires these groups together and should read as a short list of high-level steps.
- Mode-specific variation (public / operator) is passed in as typed options; the abstraction does not reach into other stacks' internals.
- The same applies outside CDK: any factory method that creates several cooperating objects with many parameters is split into builders per entity group.

Example to fix: the `AlignmentStack` constructor in `infra/dotnet/ForeignLanguageLearner.Infrastructure/AlignmentStack.cs` (≈240 lines) builds storage, VPC and security group, the Fargate worker, the Step Functions state machine with its states, catches, policies and version, three Lambda functions with their permissions, HTTP routes, the reconcile schedule and alarms, all inline. It should be composed from constructs such as `AlignmentStorage`, `AlignmentWorkerTask`, `AlignmentWorkflow`, `AlignmentFunctions`, `AlignmentHttpRoutes` and `AlignmentMonitoring`. Review the other stacks in the same folder (`BookAlignment`, `ExamWebStack`, `OperatorStack`) against this rule as well.

## Android app (Kotlin)

The Android app in `android/` follows the same principles; the rules below are the Kotlin forms of them.

### Typed JSON through `@Serializable`, never `JsonObject` in the domain

All JSON, read or written, goes through `@Serializable` classes with `@SerialName` where the wire name differs. The
portable formats shared with iOS (book manifest, dictionary JSON v3, library backup, word-timing sidecars, backend
requests and responses) are typed models in `core` with explicit serializers for UUIDs, dates and the flat
`Map<UUID, Int>` array, so the bytes match the Swift encoders.

- `JsonObject`, `JsonElement`, `JsonArray` and `JsonPrimitive` are allowed only at a boundary that genuinely carries an
  open shape and is documented as such; the place is commented with the reason, and the value never reaches domain code.
- Do not read fields with `jsonObject["key"]`, `jsonPrimitive.content` and the like; deserialize once into the model.
- Required fields are non-nullable properties; optional fields are nullable with a default. Malformed input fails at
  decoding, not deep inside a coordinator.
- Optional output fields are nullable properties with `explicitNulls = false` on the `Json` instance, not keys added
  conditionally.

### Room repositories return entities

Each stored record type is a Room `@Entity` that documents its schema (every column, its type, nullability, the schema
version in `@Database`). DAOs and repositories accept and return entities or typed projections, never `Cursor`,
`Map<String, Any?>` or JSON. Closed sets of values are enums with type converters. Partial updates are typed DAO
methods (`markCompleted(id, at)`), not column names passed by callers. Entities stay in `data`; the UI sees them
through `Flow` from the repository.

### Compose screens without business logic

A `@Composable` screen renders state and reports events. It does not read files, call the network, compute learning
rules or decide what to persist. That work lives in a `ViewModel` (which calls `core` and `data`) and in `core`
functions that have unit tests. A screen receives a state object and lambdas; `hiltViewModel()` is obtained at the
screen's entry point only. `LaunchedEffect` is for UI effects (scrolling, focus, announcements), not for loading data.

A tap moves between pages only through `openPage`, `closePage`, `replacePage` and `selectTab`
(`ui/PageNavigation.kt`, `ui/TabNavigation.kt`): they act once per double tap and never leave an empty screen. `navigate` and `popBackStack` are
for moves the program makes itself; a page that closes itself names its own route (`popBackStack<Route.X>(inclusive = true)`).

### Also

- `core` has no Android dependency; anything that needs `Context` lives in `data` or above.
- Settings keys reuse the iOS names (`interface.language.v1`, `account.guest-transferred.v1`, `source-language.*`,
  `learning.*`, `onboarding.*`); device-level keys go to the device DataStore, profile keys to the profile DataStore.
- `detekt` runs in CI; formatting follows its ktlint rules (`./gradlew detekt --auto-correct`).
- `testTag` values are the iOS `accessibilityIdentifier`s (`library.search`, `book.continue`, `import.check`, …) so
  the UI tests of both platforms describe the same screen; new tags follow the same `area.element[.id]` form.
- `data` and `app` never copy a `core` algorithm: when a service needs a parser, validator, tokenizer, serializer or
  model that `core` lacks, add it to `core` with a test mirroring `Tests/Unit` and call it from there. `core`
  exceptions (`BookManifestException`, `DictionaryTransferException`) are translated at the `data` boundary into the
  error the screen shows (`importChecked`, `LibraryBackupException`).
