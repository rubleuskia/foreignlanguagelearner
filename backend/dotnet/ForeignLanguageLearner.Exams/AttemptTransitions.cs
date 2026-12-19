using System.Globalization;

namespace ForeignLanguageLearner.Exams;

/// <summary>Pure transitions. The repository must atomically persist transitions and change identifiers.</summary>
public static class AttemptTransitions
{
    public static ExamAttempt New(string owner, string attemptId, string device, ExamPaper exam, IReadOnlyList<string> selected, ExamMode mode, string fingerprint, DateTimeOffset now)
    {
        if (selected.Count == 0 || selected.Distinct(StringComparer.Ordinal).Count() != selected.Count || selected.Any(s => !exam.InteractiveSectionIds.Contains(s)))
            throw new ExamException("INVALID_EXAM_SECTION_SELECTION");
        var first = selected[0];
        var section = exam.Section(first);
        var data = new ExamAttempt
        {
            Id = attemptId, OwnerId = owner, ExamId = exam.Id, Revision = exam.Revision,
            Mode = mode, DeviceId = device, ActiveDeviceId = device, SectionIds = [.. selected],
            Version = 1, State = AttemptState.InProgress, Responses = [],
            Progress = new AttemptProgress { SectionId = first, TaskId = section.Tasks.First().Id, AudioCursorMs = 0, ElapsedMs = [] },
            SubmittedSectionIds = [], SectionSubmissionReasons = [], SectionStartedAt = [], SectionDeadlines = [], Assessments = [],
            Result = null, CreatedAt = Iso(now), UpdatedAt = Iso(now), StartedAt = Iso(now), CreationFingerprint = fingerprint,
        };
        StartSection(data, exam, first, now);
        return data;
    }

    public static bool Expire(ExamAttempt data, ExamPaper exam, DateTimeOffset now)
    {
        var submitted = data.SubmittedSectionIds.ToHashSet(StringComparer.Ordinal);
        var due = data.SectionDeadlines.Where(row => !submitted.Contains(row.Key) && DateTimeOffset.Parse(row.Value, CultureInfo.InvariantCulture) <= now)
            .Select(row => row.Key).ToArray();
        foreach (var section in due)
        {
            data.SubmittedSectionIds.Add(section);
            data.SectionSubmissionReasons[section] = SubmissionReason.Deadline;
        }
        if (due.Length == 0) return false;
        data.Version++;
        data.UpdatedAt = Iso(now);
        Refresh(data, exam);
        return true;
    }

    public static ExamAttempt Change(ExamAttempt data, ExamRevision package, AttemptChangeRequest payload, bool submit, string device, DateTimeOffset now)
    {
        var exam = package.Paper;
        if (payload.BaseVersion.Value != data.Version) throw Conflict("EXAM_ATTEMPT_CONFLICT", data, now);
        if (device != data.ActiveDeviceId && !(payload.Takeover.IsPresent && payload.Takeover.Value)) throw Conflict("EXAM_DEVICE_CONFLICT", data, now);
        var selected = data.SectionIds.ToHashSet(StringComparer.Ordinal);
        var submitted = data.SubmittedSectionIds.ToHashSet(StringComparer.Ordinal);
        if (!submit && submitted.SetEquals(selected)) throw new ExamException("EXAM_ATTEMPT_SUBMITTED", 409);
        var changed = data.Clone();
        changed.ActiveDeviceId = device;
        if (submit)
        {
            var toSubmit = payload.SectionId.IsPresent ? [SubmittedSection(payload)] : changed.SectionIds.ToArray();
            if (toSubmit.Any(section => !selected.Contains(section))) throw new ExamException("INVALID_EXAM_SECTION_SELECTION");
            foreach (var section in toSubmit)
                if (submitted.Add(section))
                {
                    changed.SubmittedSectionIds.Add(section);
                    changed.SectionSubmissionReasons[section] = SubmissionReason.User;
                }
        }
        else
        {
            if (payload.Responses.IsPresent && !payload.Responses.IsValid) throw new ExamException("INVALID_EXAM_RESPONSES");
            var lookup = new Dictionary<string, (string SectionId, ExamItem Item)>(StringComparer.Ordinal);
            foreach (var examSection in exam.Sections.Where(s => selected.Contains(s.Id)))
                foreach (var task in examSection.Tasks)
                    foreach (var item in task.Items) lookup.Add(item.Id, (examSection.Id, item));
            foreach (var (itemId, answer) in payload.Responses.IsPresent ? payload.Responses.Value : [])
            {
                if (!lookup.TryGetValue(itemId, out var item)) throw new ExamException("UNKNOWN_EXAM_RESPONSE");
                if (submitted.Contains(item.SectionId)) throw new ExamException("EXAM_SECTION_SUBMITTED", 409);
                if (answer.IsInvalid) throw new ExamException("INVALID_EXAM_RESPONSE");
                ExamGrading.ValidateResponse(item.Item, answer);
                changed.Responses[itemId] = answer;
            }
            if (payload.Progress.IsPresent && !payload.Progress.IsValid) throw new ExamException("INVALID_EXAM_REQUEST");
            var progress = payload.Progress.IsPresent ? payload.Progress.Value : new ProgressChange();
            if (progress.Extra is { Count: > 0 }) throw new ExamException("INVALID_EXAM_REQUEST");
            var prior = changed.Progress;
            var sectionId = progress.SectionId.IsPresent ? Required(progress.SectionId, "INVALID_EXAM_SECTION_SELECTION") : prior.SectionId;
            if (!selected.Contains(sectionId)) throw new ExamException("INVALID_EXAM_SECTION_SELECTION");
            if (submitted.Contains(sectionId) && progress.Count != 0) throw new ExamException("EXAM_SECTION_SUBMITTED", 409);
            var section = exam.Section(sectionId);
            var taskId = progress.TaskId.IsPresent ? Required(progress.TaskId, "INVALID_EXAM_PROGRESS_TASK")
                : sectionId == prior.SectionId ? prior.TaskId : section.Tasks.First().Id;
            if (!section.Tasks.Any(task => task.Id == taskId)) throw new ExamException("INVALID_EXAM_PROGRESS_TASK");
            var cursor = progress.AudioCursorMs.IsPresent ? Required(progress.AudioCursorMs, "INVALID_EXAM_AUDIO_CURSOR") : prior.AudioCursorMs;
            if (cursor < 0 || cursor > package.AudioDurationMs) throw new ExamException("INVALID_EXAM_AUDIO_CURSOR");
            if (progress.ElapsedMs.IsPresent && !progress.ElapsedMs.IsValid) throw new ExamException("INVALID_EXAM_ELAPSED_TIME");
            // Without elapsed_ms the stored, already validated times are kept.
            var elapsed = progress.ElapsedMs.IsPresent ? progress.ElapsedMs.Value : [];
            var updatedElapsed = new Dictionary<string, int>(prior.ElapsedMs);
            foreach (var (elapsedSection, value) in elapsed)
            {
                if (!selected.Contains(elapsedSection) || !value.TryGet(out var ms) || ms < 0 || ms > 604800000)
                    throw new ExamException("INVALID_EXAM_ELAPSED_TIME");
                updatedElapsed[elapsedSection] = ms;
            }
            StartSection(changed, exam, sectionId, now);
            changed.Progress = new AttemptProgress { SectionId = sectionId, TaskId = taskId, AudioCursorMs = cursor, ElapsedMs = updatedElapsed };
            if (payload.State.IsPresent)
                changed.State = Required(payload.State, "INVALID_EXAM_ATTEMPT_STATE") switch
                {
                    "in_progress" => AttemptState.InProgress,
                    "interrupted" => AttemptState.Interrupted,
                    _ => throw new ExamException("INVALID_EXAM_ATTEMPT_STATE"),
                };
            else if (changed.State is not (AttemptState.InProgress or AttemptState.Interrupted)) throw new ExamException("INVALID_EXAM_ATTEMPT_STATE");
        }
        changed.DeviceId = device;
        changed.Version++;
        changed.UpdatedAt = Iso(now);
        Refresh(changed, exam);
        return changed;
    }

    /// <summary>The attempt as returned to the client: without the creation fingerprint, with the server's clock.</summary>
    public static ExamAttempt Snapshot(ExamAttempt data, DateTimeOffset now)
    {
        var result = data.Clone();
        result.CreationFingerprint = null;
        result.ServerTime = Iso(now);
        return result;
    }

    private static void StartSection(ExamAttempt data, ExamPaper exam, string id, DateTimeOffset now)
    {
        if (data.SectionStartedAt.ContainsKey(id)) return;
        data.SectionStartedAt[id] = Iso(now);
        var limit = exam.Section(id).TimeLimitSeconds;
        if (data.Mode == ExamMode.Exam && id is "reading" or "grammar" && limit is > 0)
            data.SectionDeadlines[id] = Iso(now.AddSeconds(limit.Value));
    }

    internal static void Refresh(ExamAttempt data, ExamPaper exam)
    {
        var submitted = data.SubmittedSectionIds.ToArray();
        var result = submitted.Length == 0 ? null : ExamGrading.Grade(exam, data.Responses, submitted, data.Assessments);
        data.Result = result;
        if (submitted.ToHashSet(StringComparer.Ordinal).SetEquals(data.SectionIds))
            data.State = result!.Sections.Any(s => s.Status == SectionGradeStatus.Pending) ? AttemptState.GradingPending : AttemptState.Graded;
    }

    /// <summary>
    /// A submitted <c>section_id</c>: <c>null</c> is an invalid request; other non-string values keep failing as reading them as a
    /// string always has.
    /// </summary>
    /// <summary>The section a submit names; <c>null</c> or any other non-string value is an invalid request.</summary>
    private static string SubmittedSection(AttemptChangeRequest payload) =>
        payload.SectionId.TryGet(out var section) ? section : throw new ExamException("INVALID_EXAM_REQUEST");

    private static ExamException Conflict(string code, ExamAttempt data, DateTimeOffset now) =>
        new(code, 409, new AttemptConflictDetails { CurrentVersion = data.Version, Attempt = Snapshot(data, now) });
    internal static string Iso(DateTimeOffset value) => value.UtcDateTime.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", CultureInfo.InvariantCulture);
    private static T Required<T>(JsonField<T> field, string error) => field.TryGet(out var value) ? value : throw new ExamException(error);
}
