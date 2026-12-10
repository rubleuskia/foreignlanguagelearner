"""Compare .NET's student projection with the existing Python contract.

Run from the repository root: python3 backend/dotnet/test_projection_parity.py
The JSON input is synthetic and contains deliberately private fields at each level.
"""
import json
import os
import subprocess
import sys
import tempfile
import copy
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from backend.exams.contract import fingerprint, grade_sections, student_audio, student_projection
from backend.exams.test_service import fixture
from backend.exams.service import Service

ref = [{"source_id": "paper", "page": 2, "private": "x"},
       {"source_id": "keys", "page": 3, "private": "x"}]
exam = {
    "schema_version": "1.1", "id": "pl-b1", "revision": "a" * 64,
    "title": "Egzamin", "language": "pl", "level": "B1", "audience": "adults",
    "session": "2024", "interactive_section_ids": ["reading"], "secret": "NO",
    "sources": [{"id": "paper", "path": "paper.pdf", "bytes": 4, "sha256": "sha", "media_type": "application/pdf", "secret": "NO"},
                {"id": "keys", "path": "keys.pdf", "bytes": 5, "secret": "NO"},
                {"id": "audio", "path": "sound.mp3", "bytes": 4, "sha256": "sha", "media_type": "audio/mpeg"}],
    "sections": [{"id": "reading", "title": "Czytanie", "source_refs": ref, "secret": "NO", "tasks": [{
        "id": "t1", "title": "Task", "source_refs": ref, "secret": "NO",
        "presentation": {"layout": "table", "source_refs": ref, "secret": "NO", "rows": [{"label": "1", "statement": "tekst", "source_refs": ref, "secret": "NO"}]},
        "blocks": [{"type": "example", "is_scored": False, "answer": "example", "source_refs": ref},
                   {"type": "question", "is_scored": True, "answer": "NO", "source_refs": ref}],
        "options": [{"id": "a", "text": "A", "source_refs": ref, "secret": "NO"}],
        "items": [{"id": "q1", "prompt": "?", "response_type": "choice", "grading": {"answer": "NO"}, "source_refs": ref,
                   "input": {"format": "text", "slot_count": 1, "max_tokens": 2, "answer": "NO", "source_refs": ref}}]
    }]}]
}
audio = {"schema_version": "1", "timestamp_unit": "ms", "review_status": "reviewed", "secret": "NO",
         "source": {"source_id": "audio", "sha256": "sha", "duration_ms": 100, "secret": "NO"},
         "tasks": [{"task_label": "t1", "secret": "NO", "occurrences": [{"id": "o1", "source_id": "audio", "start_ms": 0, "end_ms": 100, "role": "primary", "review_status": "reviewed", "secret": "NO"}]}]}

project = ROOT / "backend/dotnet/ForeignLanguageLearner.Exams.ContractTests"
env = dict(os.environ, DOTNET_CLI_HOME="/tmp/foreignlanguagelearner-dotnet-home", DOTNET_NOLOGO="1", DOTNET_SKIP_FIRST_TIME_EXPERIENCE="1", DOTNET_CLI_DO_NOT_USE_MSBUILD_SERVER="1", MSBUILDDISABLENODEREUSE="1")
with tempfile.TemporaryDirectory(prefix="exam-nuget-") as temp_dir:
    config = Path(temp_dir) / "NuGet.Config"
    config.write_text("<configuration><packageSources><clear /></packageSources></configuration>", encoding="utf-8")
    subprocess.run(["dotnet", "restore", str(project), "--configfile", str(config), "-p:NuGetAudit=false", "--disable-parallel", "-m:1"], cwd=project.parent, env=env, check=True)
subprocess.run(["dotnet", "build", str(project), "--no-restore", "--disable-build-servers", "-p:UseSharedCompilation=false", "-m:1", "--nologo", "-v", "quiet"], cwd=project.parent, env=env, check=True)
with tempfile.TemporaryDirectory(prefix="exam-parity-") as temp_dir:
    package = Path(temp_dir) / "package"
    realistic_exam = fixture(package)
    realistic_audio = json.loads((package / "audio.json").read_text(encoding="utf-8"))
cases = [(exam, audio), (exam, None), (realistic_exam, realistic_audio)]
for sample_exam, sample_audio in cases:
    expected = {"exam": student_projection(sample_exam), "audio": student_audio(sample_audio)}
    result = subprocess.run(["dotnet", str(project / "bin/Debug/net10.0/ForeignLanguageLearner.Exams.ContractTests.dll")], input=json.dumps({"exam": sample_exam, "audio": sample_audio}),
                            capture_output=True, text=True, cwd=project.parent, env=env, check=True)
    actual = json.loads(result.stdout)
    assert actual == expected, f"Projection differs from Python reference:\n{actual}\n{expected}"
    encoded = json.dumps(actual)
    assert '"NO"' not in encoded and 'keys.pdf' not in encoded and 'private_transcript' not in encoded, "Private data leaked"
print(".NET/Python student projection parity and private-field tests passed")

def dotnet_grade(exam, responses, section_ids, assessments=None):
    payload = {"operation": "grade", "exam": exam, "responses": responses,
               "section_ids": section_ids, "assessments": assessments}
    result = subprocess.run(["dotnet", str(project / "bin/Debug/net10.0/ForeignLanguageLearner.Exams.ContractTests.dll")], input=json.dumps(payload),
                            capture_output=True, text=True, cwd=project.parent, env=env, check=True)
    actual = json.loads(result.stdout)
    expected = grade_sections(exam, responses, section_ids, assessments)
    assert actual == expected, f"Grading differs from Python reference:\n{actual}\n{expected}"

section_ids = ["listening", "reading", "grammar"]
dotnet_grade(realistic_exam, {}, section_ids)
answers = {}
for section in realistic_exam["sections"]:
    if section["id"] not in section_ids:
        continue
    for task in section["tasks"]:
        for item in task["items"]:
            grading = item["grading"]
            if grading["mode"] in {"exact", "set"} and grading.get("accepted_answers"):
                answers[item["id"]] = grading["accepted_answers"][0]
            elif grading["mode"] == "token_membership":
                answers[item["id"]] = " ".join(grading["accepted_answers"][:1])
dotnet_grade(realistic_exam, answers, section_ids)
dotnet_grade(realistic_exam, answers, section_ids, {"grammar-V": {"task_id": "grammar-V", "score_units": 25}})
unicode_exam = copy.deepcopy(realistic_exam)
unicode_item = unicode_exam["sections"][1]["tasks"][0]["items"][0]
unicode_item["response_type"] = "text"
unicode_item.pop("option_ids", None)
unicode_item["grading"] = {"mode": "exact", "accepted_answers": ["Straße"], "ignore_case": True}
dotnet_grade(unicode_exam, {unicode_item["id"]: "STRASSE"}, ["reading"])
unicode_item["grading"] = {"mode": "token_membership", "accepted_answers": ["K"], "token_pattern": "[A-Z]", "max_tokens": 1, "ignore_case": True}
dotnet_grade(unicode_exam, {unicode_item["id"]: "K"}, ["reading"])
print(".NET/Python objective and pending AI grading parity passed")

def dotnet_transition(operation, **fields):
    payload = {"operation": operation, "exam": realistic_exam, "now": 1800000000, **fields}
    result = subprocess.run(["dotnet", str(project / "bin/Debug/net10.0/ForeignLanguageLearner.Exams.ContractTests.dll")], input=json.dumps(payload),
                            capture_output=True, text=True, cwd=project.parent, env=env, check=True)
    return json.loads(result.stdout)

service = Service.__new__(Service)
service.now = lambda: 1800000000
selected = ["reading", "grammar"]
attempt = service._new_attempt("alice", "attempt-id", "device-a", realistic_exam, selected, "exam", "fingerprint")
actual = dotnet_transition("new_attempt", owner="alice", attempt_id="attempt-id", device_id="device-a", section_ids=selected, mode="exam", fingerprint="fingerprint")
assert actual == attempt, "Initial attempt differs from Python"
first_item = realistic_exam["sections"][1]["tasks"][0]["items"][0]
answer = answers.get(first_item["id"], "")
payload = {"base_version": 1, "change_id": "unused", "device_id": "device-a", "responses": {first_item["id"]: answer}, "progress": {"elapsed_ms": {"reading": 100}}}
changed = service._change_data(attempt, realistic_exam, realistic_audio, payload, False, "device-a")
actual = dotnet_transition("change_attempt", attempt=attempt, audio=realistic_audio, payload=payload, submit=False, device_id="device-a")
assert actual == changed, "Attempt update differs from Python"
payload = {"base_version": 2, "change_id": "unused", "device_id": "device-a", "section_id": "reading"}
submitted = service._change_data(changed, realistic_exam, realistic_audio, payload, True, "device-a")
actual = dotnet_transition("change_attempt", attempt=changed, audio=realistic_audio, payload=payload, submit=True, device_id="device-a")
assert actual == submitted, "Attempt submission differs from Python"
expired = copy.deepcopy(attempt)
service.now = lambda: 1800100000
expected_changed = service._expire_data(expired, realistic_exam)
actual = dotnet_transition("expire_attempt", attempt=attempt, now=1800100000)
assert actual == {"changed": expected_changed, "attempt": expired}, "Attempt expiration differs from Python"
stale = dotnet_transition("change_attempt", attempt=changed, audio=realistic_audio, payload={"base_version": 1}, submit=False, device_id="device-a")
assert stale["error"] == "EXAM_ATTEMPT_CONFLICT" and stale["status"] == 409 and stale["details"]["current_version"] == 2
other_device = dotnet_transition("change_attempt", attempt=changed, audio=realistic_audio, payload={"base_version": 2}, submit=False, device_id="device-b")
assert other_device["error"] == "EXAM_DEVICE_CONFLICT" and other_device["status"] == 409
payload = {"base_version": 2, "takeover": True, "progress": {"section_id": "grammar"}}
expected = service._change_data(changed, realistic_exam, realistic_audio, payload, False, "device-b")
actual = dotnet_transition("change_attempt", attempt=changed, audio=realistic_audio, payload=payload, submit=False, device_id="device-b", now=1800100000)
assert actual == expected, "Device takeover differs from Python"
training = dotnet_transition("new_attempt", owner="alice", attempt_id="attempt-id", device_id="device-a", section_ids=["grammar"], mode="training", fingerprint="fingerprint")
assert training["section_deadlines"] == {}, "Training must not start a deadline"
print(".NET/Python attempt creation, update, submission, and deadline parity passed")
scenario = dotnet_transition("service_scenario", audio=realistic_audio)
assert scenario["initial"] == scenario["replay_create"]
assert scenario["updated"] == scenario["replay"] and scenario["updated"]["version"] == 2
assert scenario["other_owner"] == "EXAM_ATTEMPT_NOT_FOUND"
assert scenario["conflict"] == "EXAM_CHANGE_ID_CONFLICT"
assert scenario["deadline"]["version"] == 3 and scenario["deadline"]["section_submission_reasons"]["reading"] == "deadline"
assert scenario["keys_access"] == "EXAM_SOURCE_NOT_FOUND"
public = scenario["package"]["exam"]
assert {source["id"] for source in public["sources"]} == {"paper", "audio"}
assert all("download_url" in source and "download_path" not in source for source in public["sources"])
assert '"grading"' not in json.dumps(public) and '"keys"' not in json.dumps(public)
print(".NET service idempotency, owner isolation, and deadline persistence passed")
payload = {"operation": "update", "payload": {"responses": {"abc": "zażółć 😀 \n"}, "base_version": 3}}
assert dotnet_transition("fingerprint", value=payload)["digest"] == fingerprint(payload), "Cross-language idempotency fingerprint differs"
revision_source = {"exam": {k: v for k, v in realistic_exam.items() if k != "revision"}, "audio": realistic_audio}
assert dotnet_transition("fingerprint", value=revision_source)["digest"] == fingerprint(revision_source), "Cross-language exam revision fingerprint differs"
print(".NET/Python Unicode request fingerprint parity passed")
