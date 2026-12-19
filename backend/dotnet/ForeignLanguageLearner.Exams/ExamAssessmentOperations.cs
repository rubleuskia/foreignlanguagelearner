namespace ForeignLanguageLearner.Exams;

public sealed partial class ExamApplicationService
{
    public async Task<AssessmentMaterial> AssessmentInput(string owner, string attemptId, string taskId, string feedbackLanguage,
        CancellationToken cancellation = default)
    {
        var attempt = await GetAttempt(owner, attemptId, cancellation);
        var package = await Revision(attempt.ExamId, attempt.Revision, cancellation);
        var task = AssessmentTask(attempt, package, taskId);
        try
        {
            return new AssessmentMaterial
            {
                Request = AssessmentContract.BuildRequest(AssessmentExamSource.Read(package.Exam), taskId, attempt.Responses, feedbackLanguage),
                Contract = AssessmentContract.Compile(task, package.Paper.Id),
            };
        }
        catch (InvalidAssessmentException) { throw new ExamException("INVALID_ASSESSMENT"); }
    }

    public async Task<ExamAttempt> RecordAssessment(string owner, string attemptId, string taskId, AssessmentResultInput result, ProvenanceInput provenance,
        bool serverVerified, CancellationToken cancellation = default)
    {
        Owner(owner);
        attemptId = NormalizeUuid(attemptId);
        if (!provenance.HasRequired) throw new ExamException("INVALID_EXAM_REQUEST");
        AssessmentMode? mode = provenance.Mode.IsValid ? provenance.Mode.Value switch
        {
            "personalKey" => AssessmentMode.PersonalKey,
            "subscription" => AssessmentMode.Subscription,
            "operator" => AssessmentMode.Operator,
            _ => null,
        } : null;
        if (!provenance.Provider.IsValid || provenance.Provider.Value != "openai" || mode is null ||
            provenance.Present.Any(supplied => !supplied.TryGet(out var value) || value.EnumerateRunes().Count() > 500))
            throw new ExamException("INVALID_EXAM_ASSESSMENT_PROVENANCE");
        if (!serverVerified && mode != AssessmentMode.PersonalKey) throw new ExamException("UNVERIFIED_SERVER_ASSESSMENT", 403);
        var origin = provenance.Validated(mode.Value);

        for (var retry = 0; retry < MaxRetries; retry++)
        {
            var attempt = await ReadAttempt(owner, attemptId, cancellation);
            var package = await Revision(attempt.ExamId, attempt.Revision, cancellation);
            var task = AssessmentTask(attempt, package, taskId);
            AssessmentContractDocument contract;
            try { contract = AssessmentContract.Compile(task, package.Paper.Id); }
            catch (InvalidAssessmentException) { throw new ExamException("INVALID_ASSESSMENT"); }
            if (origin.Revision != attempt.Revision || origin.ContractSha256 != contract.ContractSha256)
                throw new ExamException("EXAM_ASSESSMENT_REVISION_CONFLICT", 409);
            AssessmentScore score;
            try { score = AssessmentContract.Grade(contract, result); }
            catch (InvalidAssessmentException) { throw new ExamException("INVALID_EXAM_ASSESSMENT_RESULT"); }
            var record = new TaskAssessment
            {
                ScoreUnits = score.ScoreUnits, Rationale = score.Rationale, TaskId = taskId,
                Origin = serverVerified ? AssessmentOrigin.ServerProvider : AssessmentOrigin.ClientPersonalKey,
                Provenance = origin, SourceRefs = contract.SourceRefs,
            };
            if (attempt.Assessments.TryGetValue(taskId, out var previous))
            {
                if (!SameDocument(previous, record)) throw new ExamException("EXAM_ASSESSMENT_ALREADY_RECORDED", 409);
                return AttemptTransitions.Snapshot(attempt, clock.GetUtcNow());
            }
            var version = attempt.Version;
            var now = clock.GetUtcNow();
            attempt.Assessments[taskId] = record;
            attempt.Version = version + 1;
            attempt.UpdatedAt = AttemptTransitions.Iso(now);
            AttemptTransitions.Refresh(attempt, package.Paper);
            if (await store.TryReplaceAttempt(owner, attempt, version, cancellation)) return AttemptTransitions.Snapshot(attempt, now);
        }
        throw new ExamException("EXAM_ATTEMPT_CONFLICT", 409);
    }

    /// <summary>Equality of two recorded assessments as JSON documents (key order is not significant).</summary>
    private static bool SameDocument(TaskAssessment left, TaskAssessment right) =>
        CanonicalOf(left) == CanonicalOf(right);

    private static AssessmentTaskSource AssessmentTask(ExamAttempt attempt, ExamRevision package, string taskId)
    {
        var matches = package.Paper.Sections.SelectMany(section => section.Tasks.Where(task => task.Id == taskId)
            .Select(task => (Section: section.Id, Task: task))).Take(2).ToArray();
        if (matches.Length != 1) throw new ExamException("EXAM_TASK_NOT_FOUND", 404);
        var match = matches[0];
        if (!attempt.SectionIds.Contains(match.Section) || !attempt.SubmittedSectionIds.Contains(match.Section))
            throw new ExamException("EXAM_ASSESSMENT_NOT_READY", 409);
        var task = AssessmentExamSource.Read(package.Exam).Task(taskId);
        if (!AssessmentContract.IsAssessmentTask(task)) throw new ExamException("EXAM_TASK_NOT_ASSESSABLE");
        return task;
    }
}
