import * as assert from "node:assert/strict";
import * as fs from "node:fs";
import * as os from "node:os";
import * as path from "node:path";
import * as cdk from "aws-cdk-lib";
import * as lambda from "aws-cdk-lib/aws-lambda";
import { Match, Template } from "aws-cdk-lib/assertions";
import { ExamWebStack } from "../lib/exam-web-stack";

const app = new cdk.App();
const codeDir = fs.mkdtempSync(path.join(os.tmpdir(), "exam-web-test-"));
fs.writeFileSync(path.join(codeDir, "placeholder.txt"), "synthetic deployment asset");
const stack = new ExamWebStack(app, "ExamWebTest", {
  env: { account: "123456789012", region: "eu-north-1" },
  code: lambda.Code.fromAsset(codeDir), cognitoDomainPrefix: "fll-exam-test-example",
});
const template = Template.fromStack(stack);
template.hasResourceProperties("AWS::Cognito::UserPool", {
  AdminCreateUserConfig: { AllowAdminCreateUserOnly: false }, AutoVerifiedAttributes: ["email"],
});
template.hasResourceProperties("AWS::Cognito::UserPoolClient", {
  GenerateSecret: false, AllowedOAuthFlows: ["code"], AllowedOAuthScopes: Match.arrayWith(["openid", "email"]),
});
template.hasResourceProperties("AWS::Lambda::Function", {
  Runtime: "dotnet10", ReservedConcurrentExecutions: 5,
  Environment: { Variables: Match.objectLike({ EXAMS_TABLE: Match.anyValue(), EXAMS_BUCKET: Match.anyValue(), EXAMS_JWT_ISSUER: Match.anyValue(), EXAMS_JWT_CLIENT_ID: Match.anyValue() }) },
});
template.hasResourceProperties("AWS::CloudFront::Distribution", {
  DistributionConfig: Match.objectLike({ DefaultRootObject: "index.html", Origins: Match.arrayWith([Match.objectLike({ OriginAccessControlId: Match.anyValue() })]) }),
});
const routes = Object.values(template.findResources("AWS::ApiGatewayV2::Route"));
assert.equal(routes.length, 9);
for (const route of routes) {
  assert.equal((route as any).Properties.AuthorizationType, "JWT");
  assert.ok((route as any).Properties.AuthorizerId);
}
assert.throws(() => new ExamWebStack(app, "WrongRegion", {
  env: { account: "123456789012", region: "us-east-1" }, code: lambda.Code.fromAsset(codeDir), cognitoDomainPrefix: "test-domain",
}), /eu-north-1/);
fs.rmSync(codeDir, { recursive: true, force: true });
console.log("PASS: isolated exam web stack, Cognito code flow, private origin, JWT routes and region guard");
