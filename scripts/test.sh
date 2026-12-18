#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
exec dotnet run --project tools/deployment/dotnet/ForeignLanguageLearner.Release -- ios-ci local-tests "$@"
