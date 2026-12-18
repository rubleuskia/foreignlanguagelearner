using ForeignLanguageLearner.Billing;
using ForeignLanguageLearner.Cloud;

var functions = new BillingFunctions();
await (CloudLambda.Handler switch
{
    nameof(BillingFunctions.Account) => CloudLambda.Run(functions.Account),
    nameof(BillingFunctions.DeleteAccount) => CloudLambda.Run(functions.DeleteAccount),
    nameof(BillingFunctions.Sync) => CloudLambda.Run(functions.Sync),
    nameof(BillingFunctions.Webhook) => CloudLambda.Run(functions.Webhook),
    nameof(BillingFunctions.IdentityWebhook) => CloudLambda.Run(functions.IdentityWebhook),
    nameof(BillingFunctions.EventWorker) => CloudLambda.Run(functions.EventWorker),
    nameof(BillingFunctions.Maintenance) => CloudLambda.Run(functions.Maintenance),
    _ => throw new InvalidOperationException("Unknown Billing Lambda handler"),
});
