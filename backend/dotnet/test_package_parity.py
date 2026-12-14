"""Compare .NET and Python behavior on externally stored exam packages.

Run the synthetic parity test first to build the .NET adapter, then pass the
external generated-packages directory. This tool reports paths and categories,
never exam contents, responses, keys, or credentials.
"""
import argparse
import json
import os
import subprocess
import sys
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from backend.exams.contract import fingerprint, grade_sections, student_audio, student_projection

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("packages", type=Path, help="Directory containing external exam package directories")
parser.add_argument("--answered", action="store_true", help="Also grade a bounded set of valid objective responses")
args = parser.parse_args()
if not args.packages.is_dir(): parser.error("The package directory does not exist")
dll = ROOT / "backend/dotnet/ForeignLanguageLearner.Exams.ContractTests/bin/Debug/net10.0/ForeignLanguageLearner.Exams.ContractTests.dll"
if not dll.is_file(): parser.error("Build the adapter first with python3 backend/dotnet/test_projection_parity.py")
env = dict(os.environ, DOTNET_CLI_HOME="/tmp/foreignlanguagelearner-dotnet-home", DOTNET_NOLOGO="1")
counts = Counter()
examples = {}
ids = set()
for exam_file in sorted(args.packages.glob("*/exam.json")):
    audio_file = exam_file.with_name("audio.json")
    try:
        exam = json.loads(exam_file.read_text(encoding="utf-8"))
        audio = json.loads(audio_file.read_text(encoding="utf-8")) if audio_file.is_file() else None
        ids.add(exam["id"])
        canonical = {"exam": {key: value for key, value in exam.items() if key != "revision"}, "audio": audio}
        responses = {}
        if args.answered:
            for section in exam["sections"]:
                if section["id"] not in exam["interactive_section_ids"]: continue
                for task in section["tasks"]:
                    for item in task["items"]:
                        grading = item["grading"]
                        if grading["mode"] in {"exact", "set"} and grading.get("accepted_answers"):
                            responses[item["id"]] = grading["accepted_answers"][0]
                        elif grading["mode"] == "token_membership":
                            responses[item["id"]] = " ".join(grading["accepted_answers"][:1])
        expected = {"projection": student_projection(exam), "audio": student_audio(audio),
                    "fingerprint": fingerprint(canonical), "grade": grade_sections(exam, responses, exam["interactive_section_ids"])}
        result = subprocess.run(["dotnet", str(dll)], input=json.dumps({"operation": "full_parity", "exam": exam, "audio": audio, "responses": responses}),
                                capture_output=True, text=True, env=env, timeout=20)
        if result.returncode:
            category = "dotnet-error"
        else:
            actual = json.loads(result.stdout)
            differences = [key for key, value in expected.items() if value != actual.get(key)]
            category = "mismatch:" + ",".join(differences) if differences else "pass"
    except Exception as error:
        category = "error:" + type(error).__name__
    counts[category] += 1
    if category != "pass": examples.setdefault(category, exam_file.parent.name)
print(f"Distinct exam IDs: {len(ids)}")
for category, count in sorted(counts.items()):
    print(f"{category}: {count}" + (f" (example: {examples[category]})" if category in examples else ""))
if not counts or sum(count for category, count in counts.items() if category != "pass"):
    sys.exit(1)
