#!/bin/sh
set -eu

repo_root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
output_dir="$repo_root/build/exam-web"
stage_dir=$(mktemp -d "${TMPDIR:-/tmp}/fll-exam-web.XXXXXX")
trap 'rm -rf "$stage_dir"' EXIT HUP INT TERM
mkdir -p "$output_dir"
cd "$repo_root/backend/dotnet"
dotnet publish ForeignLanguageLearner.Exams.Aws/ForeignLanguageLearner.Exams.Aws.csproj \
  --configuration Release --runtime linux-x64 --self-contained false --output "$stage_dir"
rm -f "$output_dir/exam-web-lambda.zip"
(cd "$stage_dir" && zip -q -r "$output_dir/exam-web-lambda.zip" .)
printf '%s\n' "$output_dir/exam-web-lambda.zip"
