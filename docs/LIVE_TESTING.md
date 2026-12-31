# Live tests of the model features

How an agent checks contextual translation, precise translation, word explanations, listening choices, sentence questions and page translation against the deployed backend and
the real model without a person signing in. The reasons are in
[the decision](../knowledgebase/decisions/2026-12-24-live-tests-sign-in-as-a-synthetic-cognito-user.md).

The commands need a fresh `aws login` session of the project (profile `default`, or `--profile`). They run against production and spend
OpenAI credits, a few cheap requests and one precise translation per run (36 units of the trial in all): use them after a change of the key, the model, the prompts or the backend, not in a loop.

```bash
RELEASE="dotnet run --project tools/deployment/dotnet/ForeignLanguageLearner.Release --"
$RELEASE live-test backend                        # one request of each kind; the answers and the provider failures
$RELEASE live-test ios --device <simulator udid>  # opens the installed debug build signed in as the test user
$RELEASE live-test android --device <adb serial>  # the same on an emulator or a debuggable build
```

- **`backend`** exits with 0 only when every request succeeded and the log has no provider failure or fallback answer. A `PROVIDER` line
  names the reason (`credential_unavailable`, `unauthorized`, `quota_exhausted`, `model_unavailable`, …), see
  [the operator guide](OPERATOR_CLOUD.md). A failed request is not repeated.
- **`ios`, `android`** need a debug build of the app on the device. The app opens the profile "Live test" with cloud analysis on; the guest's
  data stays with the guest. Then drive the screens as in [the playbook](UI_PLAYBOOK.md). Run the command again when the session ends,
  and on Android also when the app opens as a guest right after a first install or cleared data (the command reports success all the same).
  Start with `backend`: when it fails, the apps cannot work.

It says that production answers, not how good the answers are: that is measured by [the evals](EVALS.md).

## The test user

`live-test` is a user of the production Cognito pool without the operator role, created by the first run. Its password is random, set anew
by every run and stored nowhere. The app client allows the admin password flow, which needs AWS credentials of the project; people still
sign in only with Google or Apple. Runs at the same moment may disturb each other's sign-in: repeat the command.

It has the limits of a free user, 100 model requests for life. When fewer are left than one `backend` run needs, the command deletes the
user and creates a new one, which starts a new trial. Never add it to the `operator` group.

The debug apps read the session from a file that `live-test` puts into the app's own container and delete the file at once. Release builds
do not read it.

## What it does not cover

- The hosted Google and Apple sign-in, and the consent switch being off for a new account.
- The operator's model `gpt-6.1-terra`: users, the test user included, are served by `trialModel` (`gpt-6-luna`).
- The quality of the translations: that is [the benchmark](TRANSLATION_MODEL_BENCHMARK.md).
- Exam assessments.
