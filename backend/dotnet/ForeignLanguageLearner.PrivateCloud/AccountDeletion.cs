using Amazon.S3;
using Amazon.S3.Model;
using ForeignLanguageLearner.Books;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>
/// Deletes an account at its owner's request: own alignment jobs with every version of their files, feedback, and last the sign-in.
/// The order makes a failed deletion repeatable, because the person can still sign in until everything else is gone.
/// <para>Kept under the person key, a hash: the used trial, the alignments of this day and the audio hours of this month
/// (<see cref="BookAllowances.CarryAlignment"/>), the catalog books that took a
/// place and those of the Premium month, so a recreated account gets no new ones, and Premium with the owner of its
/// subscription, because the store goes on charging for it. Model requests expire by themselves within a day.</para>
/// </summary>
internal sealed class AccountDeletion(BookRepository jobs, BookAllowances allowances, FeedbackRepository feedback, BookFiles files)
{
    public async Task Delete(AccountAccess account, Func<Task> deleteUser, CancellationToken cancellation)
    {
        // Operators own the shared library's jobs and exams; the owner of the project removes them from the group first.
        if (account.IsOperator) throw new CloudException("OPERATOR_ACCOUNT", 409);
        var owner = BookRepository.OwnerOf(account.TrialKey);
        // Jobs before files: without its job a worker cannot finish and publish another result.
        await jobs.DeleteAll(owner, job => allowances.CarryAlignment(account.TrialKey, job, cancellation), cancellation);
        await files.DeleteAll(BookRepository.FilesPrefix(owner), cancellation);
        await allowances.ForgetCatalogEntries(account.TrialKey, cancellation);
        await feedback.DeleteAll(account.UserId, cancellation);
        await deleteUser();
    }
}

/// <summary>The uploads and results of people's own books in the artifact bucket.</summary>
internal sealed class BookFiles(IAmazonS3 s3, string bucket)
{
    /// <summary>Deletes every version of every file under a prefix. The bucket is versioned, so a plain delete would only hide the
    /// files.</summary>
    public async Task DeleteAll(string prefix, CancellationToken cancellation)
    {
        var request = new ListVersionsRequest { BucketName = bucket, Prefix = prefix };
        ListVersionsResponse page;
        do
        {
            page = await s3.ListVersionsAsync(request, cancellation);
            var versions = (page.Versions ?? []).Select(item => new KeyVersion { Key = item.Key, VersionId = item.VersionId }).ToList();
            if (versions.Count > 0)
                await s3.DeleteObjectsAsync(new DeleteObjectsRequest { BucketName = bucket, Objects = versions, Quiet = true }, cancellation);
            request.KeyMarker = page.NextKeyMarker;
            request.VersionIdMarker = page.NextVersionIdMarker;
        } while (page.IsTruncated == true);
    }
}
