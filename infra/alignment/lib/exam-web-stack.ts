import * as path from "node:path";
import * as cdk from "aws-cdk-lib";
import * as cognito from "aws-cdk-lib/aws-cognito";
import * as cloudfront from "aws-cdk-lib/aws-cloudfront";
import * as origins from "aws-cdk-lib/aws-cloudfront-origins";
import * as s3 from "aws-cdk-lib/aws-s3";
import * as deployment from "aws-cdk-lib/aws-s3-deployment";
import * as lambda from "aws-cdk-lib/aws-lambda";
import * as apigw from "aws-cdk-lib/aws-apigatewayv2";
import { HttpJwtAuthorizer } from "aws-cdk-lib/aws-apigatewayv2-authorizers";
import { HttpLambdaIntegration } from "aws-cdk-lib/aws-apigatewayv2-integrations";
import * as logs from "aws-cdk-lib/aws-logs";
import { Construct } from "constructs";
import { ExamStorage } from "./exams";
import { DEPLOYMENT_REGION } from "./region";

export interface ExamWebStackProps extends cdk.StackProps {
  readonly code: lambda.Code;
  /** Globally unique Cognito hosted-login prefix; no production identity pool is modified. */
  readonly cognitoDomainPrefix: string;
}

/** Isolated staging environment for the new student website. */
export class ExamWebStack extends cdk.Stack {
  constructor(scope: Construct, id: string, props: ExamWebStackProps) {
    super(scope, id, props);
    if (props.env?.region !== DEPLOYMENT_REGION) throw new Error(`Exam web requires ${DEPLOYMENT_REGION}`);
    if (!/^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(props.cognitoDomainPrefix)) throw new Error("Invalid Cognito hosted-login prefix");

    const siteBucket = new s3.Bucket(this, "SiteAssets", {
      blockPublicAccess: s3.BlockPublicAccess.BLOCK_ALL, enforceSSL: true,
      encryption: s3.BucketEncryption.S3_MANAGED, removalPolicy: cdk.RemovalPolicy.RETAIN,
    });
    const distribution = new cloudfront.Distribution(this, "SiteDistribution", {
      defaultRootObject: "index.html",
      defaultBehavior: { origin: origins.S3BucketOrigin.withOriginAccessControl(siteBucket),
        viewerProtocolPolicy: cloudfront.ViewerProtocolPolicy.REDIRECT_TO_HTTPS,
        responseHeadersPolicy: cloudfront.ResponseHeadersPolicy.SECURITY_HEADERS },
    });
    const siteOrigin = `https://${distribution.distributionDomainName}`;

    const pool = new cognito.UserPool(this, "Students", {
      selfSignUpEnabled: true, signInAliases: { email: true }, autoVerify: { email: true },
      accountRecovery: cognito.AccountRecovery.EMAIL_ONLY, deletionProtection: true,
      removalPolicy: cdk.RemovalPolicy.RETAIN,
      passwordPolicy: { minLength: 12, requireDigits: true, requireLowercase: true, requireUppercase: true, requireSymbols: true },
    });
    const domain = pool.addDomain("HostedLogin", { cognitoDomain: { domainPrefix: props.cognitoDomainPrefix } });
    const client = pool.addClient("BrowserClient", {
      generateSecret: false, preventUserExistenceErrors: true,
      oAuth: { flows: { authorizationCodeGrant: true }, scopes: [cognito.OAuthScope.OPENID, cognito.OAuthScope.EMAIL],
        callbackUrls: [`${siteOrigin}/`], logoutUrls: [`${siteOrigin}/`] },
      accessTokenValidity: cdk.Duration.hours(1), idTokenValidity: cdk.Duration.hours(1),
    });
    const storage = new ExamStorage(this, "StudentExamStorage");
    storage.bucket.addCorsRule({ allowedOrigins: [siteOrigin], allowedMethods: [s3.HttpMethods.GET],
      allowedHeaders: ["Range"], exposedHeaders: ["Accept-Ranges", "Content-Range", "Content-Length", "ETag"], maxAge: 300 });

    const handlerLogs = new logs.LogGroup(this, "ExamHandlerLogs", { retention: logs.RetentionDays.ONE_WEEK });
    const handler = new lambda.Function(this, "ExamHandler", {
      runtime: lambda.Runtime.DOTNET_10, handler: "ForeignLanguageLearner.Exams.Aws", code: props.code,
      memorySize: 512, timeout: cdk.Duration.seconds(28), reservedConcurrentExecutions: 5, logGroup: handlerLogs,
      environment: { EXAMS_JWT_ISSUER: pool.userPoolProviderUrl, EXAMS_JWT_CLIENT_ID: client.userPoolClientId, EXAMS_WEB_ORIGIN: siteOrigin },
    });
    storage.bind(handler);
    const api = new apigw.HttpApi(this, "StudentApi", {
      corsPreflight: { allowOrigins: [siteOrigin], allowHeaders: ["authorization", "content-type"],
        allowMethods: [apigw.CorsHttpMethod.GET, apigw.CorsHttpMethod.POST, apigw.CorsHttpMethod.PUT], maxAge: cdk.Duration.minutes(5) },
    });
    const authorizer = new HttpJwtAuthorizer("StudentJwt", pool.userPoolProviderUrl, { jwtAudience: [client.userPoolClientId] });
    const integration = new HttpLambdaIntegration("StudentIntegration", handler);
    const routes: [apigw.HttpMethod, string][] = [
      [apigw.HttpMethod.GET, "/v1/exams"], [apigw.HttpMethod.GET, "/v1/exams/{id}"],
      [apigw.HttpMethod.GET, "/v1/exams/{id}/revisions/{revision}"],
      [apigw.HttpMethod.GET, "/v1/exams/{id}/revisions/{revision}/sources/{source_id}/download"],
      [apigw.HttpMethod.GET, "/v1/exam-attempts"], [apigw.HttpMethod.POST, "/v1/exam-attempts"],
      [apigw.HttpMethod.GET, "/v1/exam-attempts/{id}"], [apigw.HttpMethod.PUT, "/v1/exam-attempts/{id}"],
      [apigw.HttpMethod.POST, "/v1/exam-attempts/{id}/submit"],
    ];
    for (const [method, route] of routes) api.addRoutes({ path: route, methods: [method], authorizer, integration });
    const stage = api.defaultStage!.node.defaultChild as apigw.CfnStage;
    stage.defaultRouteSettings = { throttlingBurstLimit: 10, throttlingRateLimit: 5 };
    const apiLogs = new logs.LogGroup(this, "ApiAccessLogs", { retention: logs.RetentionDays.ONE_WEEK });
    stage.accessLogSettings = { destinationArn: apiLogs.logGroupArn, format: JSON.stringify({ requestId: "$context.requestId", status: "$context.status", routeKey: "$context.routeKey", latency: "$context.responseLatency" }) };

    new deployment.BucketDeployment(this, "PublishWebsite", {
      destinationBucket: siteBucket, distribution, distributionPaths: ["/*"], prune: false,
      sources: [deployment.Source.asset(path.resolve(__dirname, "../../../web/exams"), { exclude: ["*.test.mjs", "README.md", "config.example.json", "config.json"] }),
        deployment.Source.jsonData("config.json", { cognitoDomain: `https://${domain.domainName}.auth.${DEPLOYMENT_REGION}.amazoncognito.com`,
          clientId: client.userPoolClientId, redirectUri: `${siteOrigin}/`, apiBase: api.apiEndpoint })],
    });
    new cdk.CfnOutput(this, "SiteUrl", { value: `${siteOrigin}/` });
    new cdk.CfnOutput(this, "ApiUrl", { value: api.apiEndpoint });
    new cdk.CfnOutput(this, "UserPoolId", { value: pool.userPoolId });
  }
}
