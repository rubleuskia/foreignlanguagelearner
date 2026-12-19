using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.PrivateCloud;

await (CloudLambda.Handler switch
{
    nameof(OperatorFunctions.Operator) => CloudLambda.Run(OperatorFunctions.Operator),
    nameof(BookFunctions.BookApi) => CloudLambda.Run(BookFunctions.BookApi),
    nameof(BookFunctions.BookDispatch) => CloudLambda.Run(BookFunctions.BookDispatch),
    nameof(BookFunctions.BookScale) => CloudLambda.Run(BookFunctions.BookScale),
    _ => throw new InvalidOperationException("Unknown Private Cloud Lambda handler"),
});
