#!/usr/bin/env node
import * as cdk from "aws-cdk-lib";
import * as lambda from "aws-cdk-lib/aws-lambda";
import { ExamWebStack } from "../lib/exam-web-stack";
import { DEPLOYMENT_REGION } from "../lib/region";

const app = new cdk.App();
const codePath = app.node.tryGetContext("examWebLambdaZip") as string | undefined;
const domainPrefix = app.node.tryGetContext("examWebDomainPrefix") as string | undefined;
if (!codePath || !domainPrefix) throw new Error("Provide examWebLambdaZip and examWebDomainPrefix context values");
new ExamWebStack(app, "ForeignLanguageLearnerExamWebTest", {
  env: { account: process.env.CDK_DEFAULT_ACCOUNT, region: DEPLOYMENT_REGION },
  code: lambda.Code.fromAsset(codePath), cognitoDomainPrefix: domainPrefix,
  description: "Isolated test website and .NET exam API; does not modify operator resources",
});
