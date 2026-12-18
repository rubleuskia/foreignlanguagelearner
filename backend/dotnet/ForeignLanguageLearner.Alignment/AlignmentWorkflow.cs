using Amazon.ECS;
using Amazon.ECS.Model;
using Amazon.StepFunctions;
using Amazon.StepFunctions.Model;

namespace ForeignLanguageLearner.Alignment;

internal sealed class AlignmentWorkflow(IAmazonStepFunctions stepFunctions, IAmazonECS ecs, string definition, string cluster)
{
    public async Task<string> Start(string name, string input, CancellationToken cancellation)
    {
        try
        {
            var response = await stepFunctions.StartExecutionAsync(new StartExecutionRequest
            {
                StateMachineArn = definition, Name = name, Input = input,
            }, cancellation);
            return response.ExecutionArn;
        }
        catch (ExecutionAlreadyExistsException)
        {
            var pieces = definition.Split(':');
            return string.Join(':', pieces.Take(5).Concat(["execution", pieces[6], name]));
        }
    }

    public async Task<string?> ExecutionState(string arn, CancellationToken cancellation) =>
        (await stepFunctions.DescribeExecutionAsync(new DescribeExecutionRequest { ExecutionArn = arn }, cancellation)).Status?.Value;

    public System.Threading.Tasks.Task StopExecution(string arn, CancellationToken cancellation) =>
        stepFunctions.StopExecutionAsync(new StopExecutionRequest
        {
            ExecutionArn = arn, Error = "Cancelled", Cause = "Requested by job capability",
        }, cancellation);

    public System.Threading.Tasks.Task StopTask(string arn, CancellationToken cancellation) =>
        ecs.StopTaskAsync(new StopTaskRequest { Cluster = cluster, Task = arn, Reason = "Alignment cancellation requested" }, cancellation);

    public async Task<bool> IsTaskStopped(string arn, CancellationToken cancellation)
    {
        var response = await ecs.DescribeTasksAsync(new DescribeTasksRequest { Cluster = cluster, Tasks = [arn] }, cancellation);
        return response.Tasks?.FirstOrDefault()?.LastStatus == "STOPPED";
    }

    public async Task<string[]> TaggedTasks(string backend, string id, int limit, CancellationToken cancellation)
    {
        var found = new List<string>(limit);
        var request = new ListTasksRequest { Cluster = cluster, DesiredStatus = DesiredStatus.RUNNING, MaxResults = Math.Min(100, limit) };
        do
        {
            var page = await ecs.ListTasksAsync(request, cancellation);
            foreach (var task in page.TaskArns ?? [])
            {
                var response = await ecs.ListTagsForResourceAsync(new Amazon.ECS.Model.ListTagsForResourceRequest { ResourceArn = task }, cancellation);
                var tags = response.Tags ?? [];
                if (!tags.Any(tag => tag.Key == "Backend" && tag.Value == backend) || !tags.Any(tag => tag.Key == "JobId" && tag.Value == id)) continue;
                found.Add(task);
                if (found.Count >= limit) return found.ToArray();
            }
            request.NextToken = page.NextToken;
        } while (!string.IsNullOrEmpty(request.NextToken));
        return found.ToArray();
    }
}
