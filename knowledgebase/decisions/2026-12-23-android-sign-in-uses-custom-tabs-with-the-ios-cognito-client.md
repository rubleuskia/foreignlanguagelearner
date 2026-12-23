---
title: "Android sign-in uses Custom Tabs with the iOS Cognito client and callback"
date: 2026-12-23
status: accepted
---

# Android sign-in uses Custom Tabs with the iOS Cognito client and callback

The Android app signs in through the same Cognito app client (`6lsol40jf4jq189v89ar5o73cu`), hosted UI and callback
(`fll://operator/callback`) as iOS, so the backend, the user pool and the `operator` group stay single-platform
concerns. The hosted UI opens in a Chrome Custom Tab from `CognitoLoginFlow` rather than through AppAuth: the PKCE
pair, the authorize URL, the callback validation (exact scheme, host and path, one matching `state`, one non-empty
`code`, the provider error reported first) and the code exchange are ported verbatim from `CognitoLogin.swift` and
tested against the RFC 7636 vector, so a library would add a dependency and an app-level manifest placeholder without
removing any code. `CognitoCallbackActivity` lives in the `network` module with its intent filter so that the app
module declares nothing. A Custom Tab is not an ephemeral session: the browser keeps the Cognito and Google cookies, so
"switch account" opens Cognito's `/logout?client_id&logout_uri` (`CognitoLogin.logoutUrl`) before the next sign-in,
where iOS relies on `prefersEphemeralWebBrowserSession`. The network layer keeps two seams for the app module:
`CloudAnalysisAvailability` (the "cloud analysis" setting) is bound by the app, and `BuiltinLibraryService` only
calls the operator routes when the app passes it the `AccountSession`.
