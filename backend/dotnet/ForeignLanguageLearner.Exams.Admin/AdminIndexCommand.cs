using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams.Authoring;

namespace ForeignLanguageLearner.Exams.Admin;

/// <summary>admin-index: states of all digitized exams from ExamSources plus pins, notes and drafts of the local site database.</summary>
internal static class AdminIndexCommand
{
    public static Task<JsonObject> Build(string storageRoot, string sourcesRoot, CancellationToken ct)
    {
        var store = new LocalExamStore(storageRoot);
        var source = new LocalPackageSource(store, storageRoot, new ExamSourcesScanner(sourcesRoot), new byte[32], TimeProvider.System);
        return new AdminService(new LocalAdminStore(storageRoot), source, TimeProvider.System).BuildIndex(ct);
    }
}
