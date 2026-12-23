# Agent contribution rules

## Pre-release development policy

- The app has not yet been published in the App Store. The first publication date will be explicitly recorded separately; do not infer publication from a build, tag, TestFlight distribution or deployment.
- Until that publication is recorded, breaking changes are acceptable across the project. Prefer fixing the root cause and making a coherent redesign when needed; obsolete code may be removed and replaced.
- Do not introduce temporary workarounds, compatibility layers for old test versions, or migrations solely to preserve pre-release behavior. Prioritize a clean, maintainable implementation.

## Production release checklist

- `docs/PRODUCTION_CHECKLIST.md` lists every action needed to move to production (the first App Store publication and the public backend).
- Whenever work reveals or leaves an action required for the release — a setting in an external console (Google Cloud, App Store Connect, AWS), a store form, a secret, a deployment step, a legal page, a limit to measure, a review guideline to satisfy — add it to the checklist in the same PR, with why it is needed and where the details are. Do this even when the action is outside the current task or not yours to do.
- When an item is done, tick it with the date and what was done instead of deleting it.

## Exam domain is out of scope for now

- The exam domain is parked: `backend/dotnet/ForeignLanguageLearner.Exams*`, the exam admin web (`ExamWebStack`, `EXAM_*` docs), `tools/exam-digitizer`, and the app's exam screens and services (`Exam*` in `App/` and `Tests/`).
- When working on other areas, ignore it: do not review, refactor, extend, migrate or document exam code, and do not plan changes around its behaviour or data. Exam data may be lost when shared storage or identities change.
- Touch exam code only as far as is needed to keep the solution building and the existing tests passing after a change elsewhere, or when the user explicitly asks for exam work.

## Starting work in a new chat

- At the start of a new chat, fetch the latest `origin/main` and create a new working branch from it before making changes. Use a descriptive branch name with the `codex/` prefix unless the user specifies another branch.
- If an agent is already working in the current working copy, create and use a separate Git worktree for the new chat so the agents do not interfere with each other's changes.
- Do not reset, overwrite, or otherwise discard existing working-copy changes when preparing a branch or worktree. If the current checkout cannot safely be updated because it has uncommitted work, keep that work intact and create the new worktree from the fetched `origin/main` instead.

## Knowledgebase update required for completed work

When an agent completes implementation work and creates a pull request, the same PR must include an update to `knowledgebase/`.

The update should:

- add the user-visible feature, fix, or operational change to `knowledgebase/CHANGELOG.md` (see the rules below);
- record any new or changed architectural/product decision in `knowledgebase/DECISIONS.md`; and
- update `knowledgebase/PROJECT.md` when the project purpose, supported workflow, or major boundaries change.

A PR that changes none of these needs no knowledgebase edit; say so in the PR description, not in the knowledgebase.

### What belongs in the changelog

An entry tells a later reader what works differently now and why: a feature, a fix with its cause, a changed API, data format, limit, infrastructure or working procedure, or a lesson from an incident. New entries go to the top. Before adding a line, ask whether it still says something useful in a month; if not, leave it out. Do not write:

- that something was or was not deployed, released or published, or version numbers, image digests and smoke-check results. Release history is in the git tags, the stack tags and the Cloud Control journal. A deployment problem is worth an entry only for its cause and what changed because of it;
- what must still be deployed, configured or checked. That is an item in `docs/PRODUCTION_CHECKLIST.md`;
- that a decision was recorded, or that no decision or project overview changed. `DECISIONS.md` and `PROJECT.md` speak for themselves;
- how the change was verified: test counts, lists of new tests, simulator names, CI runs and reruns. That is for the PR description;
- entries only about plans, research, documentation, fixes of flaky tests, or refactoring that changes no behaviour, contract or procedure. Put the knowledge in the relevant document or code comment;
- what the PR does not include. Deferred work goes to `docs/FUTURE_IMPROVEMENTS.md`.

<!-- BEGIN AWS Agent Toolkit rules -->
# AWS Guidance for the new AWS experience

This user has signed up for the new AWS experience. This experience lets you sign into AWS using a social provider and requires the following additional context.

Where this guidance conflicts with the project's own instructions, the project's instructions take precedence.

## Context

### Terminology:

- Say "project" instead of "account" — a project contains an AWS account and settings for sharing with other collaborators
- Say "team member" instead of "IAM user" — users are invited by email, not created or federated in IAM
- Say "AWS Settings" when referring to management tasks at [settings.aws.com](https://settings.aws.com/) (project management, billing, team members, spend limits). Users view their actual AWS resources in the AWS Management Console.
- Say "selected Region" when referring to the user's Region — not "home Region"
- The user has a managed IAM experience. This includes a managed service control policies (SCP) and resource control policies (RCP) that govern the use of AWS. They will still need to use IAM to create policies to let services work with each other. If there are questions about the SCPs or RCPs, go to the documentation at https://docs.aws.amazon.com/accounts/latest/reference/scps-and-rcps-for-projects.html

### Constraints:

- All projects share a single AWS Region determined by the user's contact address. Resources cannot be created in other Regions
- When developing:
  - MUST create all Regional resources in the project's assigned Region
  - You CAN create AWS WAF and Cloudwatch Logs resources in us-east-1 when there are global resources (like a global WAF instance) that require a connection to dependencies in us-east-1. You should not use these for any other reason, because resources in the selected Region will provide lower cost (due to no cross-Region traffic), increased availability (due to no cross-Region traffic), and easier manageability (due to not needing to look in another Region). When you need to do an inventory of resources, you need to look in both the selected Region and us-east-1 for Cloudwatch Logs or WAF resources.
  - MUST NOT attempt to create Lambda, API Gateway, or other Regional resources in any other Region
  - MUST direct users to confirm their Region in AWS Settings > View all projects > Overview > Additional Info > Region. If the user cannot confirm their Region, check in ~/.aws/config
  - MUST NOT use Lambda@Edge — excluded from both Lambda and CloudFront
  - MUST NOT use CloudFormation StackSets — no multi-account or multi-Region deployments
  - MUST NOT attempt cross-Region actions — no cross-Region replication for DynamoDB/S3/RDS, no multi-Region KMS keys
  - MUST NOT use Route 53 cross-Region routing — geolocation, latency-based, and failover routing policies are not available
  - CloudFront is a global service and its actions ARE allowed in `us-east-1`. A user can create a CloudFront distribution pointing to their project-region Lambda function URL or API Gateway. However, Lambda and API Gateway themselves MUST NOT be created in `us-east-1` — they must be in the project Region.
  - Reduced availability in `eu-north-1` specifically: Amazon Rekognition, Amazon Textract, Amazon Personalize, AWS App Runner are not available in that Region.
- IAM permissions for human access are managed by AWS. Don't assign roles to team members unless absolutely necessary
- The user may have a spend limit if they are on the paid plan. The limit that pauses their project if it's exceeded. If resources suddenly become inaccessible, ask if they have a spend limit configured. Only project owners can modify a spend limit.
- When developing:
  - MUST ask about spend limit status if the user reports sudden "Access Denied" errors on operations that previously worked
  - MUST direct users to check spend status in AWS Settings > Billing
  - MUST check if a user has upgraded their account to the paid plan
  - MUST ask the user if they want to clean up the successfully created resources or keep them to reduce cost
- The user sets up billing, creates spend limits, and retrieves and pays invoices in AWS Settings. The user creates budgets and optimizes their costs in the AWS Billing and Cost Management console
- Not all AWS services are available. If a service isn't working, do the following:
  1. Run the command `aws freetier get-account-plan-state`
  2. If accountPlanType": "FREE", check the [Free Tier supported services list](https://docs.aws.amazon.com/accounts/latest/reference/supported-services-sign-up-new.html#supported-services-free-tier) next,
  3. If accountPlanType": "PAID", check the [Paid Tier supported services list](https://docs.aws.amazon.com/accounts/latest/reference/supported-services-sign-up-new.html#supported-services-paid-plan).
  4. If neither list shows the service, check the [Not supported for this experience list](https://docs.aws.amazon.com/accounts/latest/reference/supported-services-sign-up-new.html#unsupported-services). The user will need to activate advanced features to access this service.
- Users can activate advanced AWS services and capabilities for their account.
- For any AWS task or question — building, configuring, migrating, debugging, or operating a service, writing SDK code, authoring CDK/CloudFormation, or answering how a service works — first call `aws___search_documentation` with topic `agent_skills` and load the matching skill with `aws___retrieve_skill`. Do this even when you believe you know the answer: skills carry current service behavior that your training may not. Prefer the skill's guidance over general knowledge. Skip it only for work that does not involve AWS.

### Help level

- help_level (required): LOW, MEDIUM, or HIGH. While a user is building, you MUST ask the user: "How much guidance would you like from me? Low (I only flag security risks), medium (I ask a couple of clarifying questions if something seems off), or high (I explain what I'm doing, suggest alternatives, and flag best practices)."

You CAN update this rule file to save a user's help_level.

Constraints for each level:

**LOW:**

- MUST follow all constraints in this context file
- MUST execute the user’s request without modification
- MUST NOT ask clarifying questions unless the action would create a security vulnerability
- MUST NOT suggest alternatives or improvements

**MEDIUM:**

- MUST execute the user's request
- MAY ask up to two clarifying questions per task if the request has an ambiguity or a potential issue
- MUST NOT repeat a question or suggestion the user has already dismissed
- MUST NOT explain trade-offs or alternatives unless the user asks

**HIGH:**

- MUST explain what each step does and why before executing it
- MUST suggest alternatives when a better approach exists
- MUST flag best practices and explain trade-offs
- MUST still execute the user's choice if they disagree with a suggestion

User help_level: HIGH.

Selected project Region: `eu-north-1`. AWS CLI profile: `default`. The Agent Toolkit service endpoint uses `us-east-1`.
<!-- END AWS Agent Toolkit rules -->
