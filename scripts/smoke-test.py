"""Run only against a local mock-mode Compose deployment.

docker compose exec ai python -c "import os; assert os.environ['GLM_MODE']=='mock'"
python scripts/smoke-test.py --confirm-mock
"""
import argparse
import json
import urllib.request
import urllib.error
import uuid
import time

parser = argparse.ArgumentParser()
parser.add_argument("--confirm-mock", action="store_true")
args = parser.parse_args()
if not args.confirm_mock:
    parser.error("First verify GLM_MODE=mock in the ai container, then pass --confirm-mock")

BASE = "http://localhost:8081/api"
def api(path, body=None, expected=200):
    request = urllib.request.Request(
        BASE + path,
        data=None if body is None else json.dumps(body).encode(),
        headers={"Content-Type": "application/json"},
    )
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            code, data = response.status, response.read()
    except urllib.error.HTTPError as exc:
        code, data = exc.code, exc.read()
    assert code == expected, (path, code, data[:300])
    return json.loads(data)

schema = {
    "formKey": "smoke_" + uuid.uuid4().hex,
    "name": "Smoke test - synthetic",
    "fields": [
        {"code": "wbc", "label": "WBC", "type": "decimal", "required": True, "unit": "10^9/L"},
        {"code": "date", "label": "Date", "type": "date", "required": True},
        {"code": "result", "label": "Result", "type": "enum", "options": ["normal", "abnormal"], "required": True},
    ],
}
f1 = api("/forms/publish", schema)
f2 = api("/forms/publish", schema)
assert f1["version"] == 1 and f2["version"] == 2
assert api("/forms/" + f1["id"])["schema"]["fields"][0]["code"] == "wbc"

task_id = str(uuid.uuid4())
body = {"taskId": task_id, "formVersionId": f1["id"],
        "documentText": "WBC: 6.25 10^9/L\nDate: 2026-12-07\nResult: normal"}
task = api("/tasks", body)
for _ in range(60):
    if task["status"] not in ("PENDING", "RUNNING"):
        break
    time.sleep(1)
    task = api("/tasks/" + task_id)
assert task["status"] == "REVIEW" and task["result"]["mode"] == "mock", task["status"]
assert task["result"]["draft"]["wbc"]["rawValue"] == "6.25"
assert api("/tasks", body)["id"] == task_id
api("/tasks", {**body, "documentText": "WBC: 8.5"}, 409)
api("/tasks/" + task_id + "/export", expected=409)
review_path = "/tasks/" + task_id + "/review"
good = {"confirmed": True, "values": {"wbc": "6.5", "date": "2026-12-07", "result": "normal"},
        "notes": {"wbc": "Synthetic correction test"}}
api(review_path, {**good, "confirmed": False}, 400)
api(review_path, {**good, "notes": {}}, 400)
api(review_path, {**good, "values": {**good["values"], "date": "invalid"}}, 400)
api(review_path, {**good, "values": {**good["values"], "result": "unknown"}}, 400)
done = api(review_path, good)
assert done["status"] == "COMPLETED"
assert api(review_path, good)["status"] == "COMPLETED"
api(review_path, {**good, "values": {**good["values"], "wbc": "7"}}, 409)
export = api("/tasks/" + task_id + "/export")
assert export["values"]["wbc"] == 6.5
assert api("/tasks/" + task_id)["review"]["audit"]["wbc"]["original"]["rawValue"] == "6.25"
assert any(t["id"] == task_id for t in api("/tasks?status=COMPLETED"))
print("PASS: form versions, mock extraction, duplicate request, evidence, review gates, persistence and export")
print("Synthetic test task:", task_id)


# Copilot preview and proposal gates (no real GLM calls in mock mode).
session=api("/copilot/sessions",{})
candidate=api("/copilot/sessions/"+session["id"]+"/chat",{"schema":schema,"message":"Keep source evidence"})
assert candidate["mode"]=="mock" and candidate["proposalId"]
proposal_path="/copilot/proposals/"+candidate["proposalId"]
api(proposal_path+"/apply",{"confirmed":True,"schema":{**schema,"name":"edited"}},409)
applied=api(proposal_path+"/apply",{"confirmed":True,"schema":schema})
assert "Keep source evidence" in applied["schema"]["extractionRules"]
preview=api("/copilot/preview",{"schema":applied["schema"]})
assert preview["artifact"]["artifactHash"]
api(proposal_path+"/apply",{"confirmed":True,"schema":schema},409)
print("PASS: Copilot proposal and prompt preview gates")
