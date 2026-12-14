"""Exercise the .NET routes with synthetic auth and data in a loopback-only process."""
import json
import os
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from backend.exams.test_service import fixture

project = ROOT / "backend/dotnet/ForeignLanguageLearner.Exams.SmokeHost"
env = dict(os.environ, DOTNET_CLI_HOME="/tmp/foreignlanguagelearner-dotnet-home", DOTNET_NOLOGO="1",
           DOTNET_SKIP_FIRST_TIME_EXPERIENCE="1", DOTNET_CLI_DO_NOT_USE_MSBUILD_SERVER="1", MSBUILDDISABLENODEREUSE="1")
with tempfile.TemporaryDirectory(prefix="exam-http-smoke-") as temp_dir:
    root = Path(temp_dir)
    nuget = root / "NuGet.Config"
    nuget.write_text("<configuration><packageSources><clear /></packageSources></configuration>", encoding="utf-8")
    subprocess.run(["dotnet", "restore", str(project), "--configfile", str(nuget), "-p:NuGetAudit=false", "--disable-parallel", "-m:1"], cwd=project.parent, env=env, check=True)
    subprocess.run(["dotnet", "build", str(project), "--no-restore", "--disable-build-servers", "-p:UseSharedCompilation=false", "-m:1", "--nologo", "-v", "quiet"], cwd=project.parent, env=env, check=True)
    package = root / "package"
    exam = fixture(package)
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    dll = project / "bin/Debug/net10.0/ForeignLanguageLearner.Exams.SmokeHost.dll"
    with tempfile.TemporaryFile(mode="w+") as errors:
        process = subprocess.Popen(["dotnet", str(dll), str(port), str(package / "exam.json"), str(package / "audio.json")], cwd=project.parent, env=env, stdout=errors, stderr=errors)
        try:
            base = f"http://127.0.0.1:{port}"
            def request(path, method="GET", body=None, owner="alice"):
                headers = {} if owner is None else {"Authorization": f"Bearer synthetic-{owner}"}
                data = None if body is None else json.dumps(body).encode()
                if data is not None: headers["Content-Type"] = "application/json"
                req = urllib.request.Request(base + path, data=data, headers=headers, method=method)
                try:
                    with urllib.request.urlopen(req, timeout=1) as response:
                        return response.status, json.loads(response.read()), response.headers
                except urllib.error.HTTPError as error:
                    return error.code, json.loads(error.read() or b"{}"), error.headers

            ready = False
            for _ in range(100):
                if process.poll() is not None: break
                try:
                    status, _, _ = request("/v1/exams", owner=None)
                    if status == 401: ready = True; break
                except (OSError, TimeoutError): time.sleep(0.1)
            if not ready:
                errors.seek(0)
                raise RuntimeError("Loopback API did not start: " + errors.read()[-3000:])
            status, catalog, headers = request("/v1/exams")
            assert status == 200 and catalog["exams"][0]["id"] == exam["id"] and headers.get("Cache-Control") == "no-store"
            status, package_data, _ = request(f"/v1/exams/{exam['id']}/revisions/{exam['revision']}")
            assert status == 200 and '"grading"' not in json.dumps(package_data) and '"keys"' not in json.dumps(package_data)
            status, _, _ = request(f"/v1/exams/{exam['id']}/revisions/{exam['revision']}/sources/keys/download")
            assert status == 404
            attempt_id, change_id = str(uuid.uuid4()), str(uuid.uuid4())
            body = {"attempt_id": attempt_id, "exam_id": exam["id"], "revision": exam["revision"], "mode": "training", "device_id": "device-a", "section_ids": ["reading"]}
            status, attempt, _ = request("/v1/exam-attempts", "POST", body)
            assert status == 200 and attempt["version"] == 1
            status, _, _ = request(f"/v1/exam-attempts/{attempt_id}", owner="bob")
            assert status == 404
            change = {"base_version": 1, "change_id": change_id, "device_id": "device-a"}
            status, updated, _ = request(f"/v1/exam-attempts/{attempt_id}", "PUT", change)
            assert status == 200 and updated["version"] == 2
            status, replay, _ = request(f"/v1/exam-attempts/{attempt_id}", "PUT", change)
            assert status == 200 and replay["version"] == 2
            altered = {**change, "state": "interrupted"}
            status, conflict, _ = request(f"/v1/exam-attempts/{attempt_id}", "PUT", altered)
            assert status == 409 and conflict["error"]["code"] == "EXAM_CHANGE_ID_CONFLICT"
            stale = {"base_version": 1, "change_id": str(uuid.uuid4()), "device_id": "device-a"}
            status, conflict, _ = request(f"/v1/exam-attempts/{attempt_id}", "PUT", stale)
            assert status == 409 and conflict["error"]["code"] == "EXAM_ATTEMPT_CONFLICT"
            assert conflict["error"]["details"]["current_version"] == 2
            other_device = {"base_version": 2, "change_id": str(uuid.uuid4()), "device_id": "device-b"}
            status, conflict, _ = request(f"/v1/exam-attempts/{attempt_id}", "PUT", other_device)
            assert status == 409 and conflict["error"]["code"] == "EXAM_DEVICE_CONFLICT"
            submit = {"base_version": 2, "change_id": str(uuid.uuid4()), "device_id": "device-a", "section_id": "reading"}
            status, graded, _ = request(f"/v1/exam-attempts/{attempt_id}/submit", "POST", submit)
            assert status == 200 and graded["result"]["sections"][0]["section_id"] == "reading"
            print(".NET HTTP smoke: authentication, private projection, attempts, idempotency and submission passed")
        finally:
            process.terminate()
            try: process.wait(timeout=5)
            except subprocess.TimeoutExpired: process.kill(); process.wait()
