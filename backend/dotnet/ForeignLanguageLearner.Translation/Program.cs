using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Translation;

var functions = new TranslationFunctions();
await (CloudLambda.Handler switch
{
    nameof(TranslationFunctions.RequestApi) => CloudLambda.Run(functions.RequestApi),
    nameof(TranslationFunctions.Dispatch) => CloudLambda.Run(functions.Dispatch),
    nameof(TranslationFunctions.Inference) => CloudLambda.Run(functions.Inference),
    nameof(TranslationFunctions.Maintenance) => CloudLambda.Run(functions.Maintenance),
    _ => throw new InvalidOperationException("Unknown Translation Lambda handler"),
});
