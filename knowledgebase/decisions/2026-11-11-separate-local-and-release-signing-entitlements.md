---
title: "Separate local and release signing entitlements"
date: 2026-11-11
status: accepted
---

# Separate local and release signing entitlements

Debug uses an empty PersonalTeam.entitlements file to support free Personal Team device builds.
Release retains ForeignLanguageLearner.entitlements with Sign in with Apple for native account
reauthentication. Native Apple recovery must be tested with the paid-team Release configuration;
this does not bypass Apple membership or web-service configuration requirements.
