"""Run in isolated auth-enabled mock CI. Only synthetic project fixtures."""
import os,base64,json,uuid,urllib.request,urllib.error,datetime
BASE="http://localhost:8081/api"
AUTH="Basic "+base64.b64encode(("admin:"+os.environ["FORMAGENT_ADMIN_PASSWORD"]).encode()).decode()
def api(path,body=None,method=None,expected=200):
    req=urllib.request.Request(BASE+path,data=json.dumps(body).encode() if body is not None else None,method=method,headers={"Authorization":AUTH,"Content-Type":"application/json"})
    try:
        with urllib.request.urlopen(req,timeout=30) as res:code,data=res.status,res.read()
    except urllib.error.HTTPError as exc:code,data=exc.code,exc.read()
    assert code==expected,(path,code,data[:200])
    return json.loads(data) if code==200 else None
p=api("/medical/projects",{"code":"POL"+uuid.uuid4().hex,"name":"Synthetic policy fixture"})
path="/admin/medical/projects/"+p["id"]+"/policy"
assert not api(path)["cloud_allowed"]
policy={"cloudAllowed":True,"purpose":"Synthetic test","batchRetentionDays":30,"syntheticOnlyConfirmed":True,"validUntil":(datetime.datetime.now(datetime.timezone.utc)+datetime.timedelta(days=1)).isoformat()}
api(path,{**policy,"syntheticOnlyConfirmed":False},"PUT",400)
api(path,{**policy,"validUntil":"2000-01-01T00:00:00Z"},"PUT",400)
assert api(path,policy,"PUT")["cloud_allowed"]
assert api(path+"/retention-preview")["eligibleBatchCopies"]==0
api(path+"/purge-batch-copies",{"confirmed":False},expected=400)
assert api(path+"/purge-batch-copies",{"confirmed":True})["purged"]==0
assert not api(path,{**policy,"cloudAllowed":False},"PUT")["cloud_allowed"]
assert isinstance(api("/admin/model-usage"),list)
rate={"endpoint":"chat/completions","model":"synthetic-test-model","inputCnyPerMillion":"1.25","outputCnyPerMillion":"2.50"}
api("/admin/model-usage/rates",{**rate,"inputCnyPerMillion":"-1"},expected=400)
assert api("/admin/model-usage/rates",rate)["saved"]
assert any(r["model"]=="synthetic-test-model" for r in api("/admin/model-usage/rates"))
print("PASS: project authorization policy, expiry validation, retention preview/confirmation and usage API")
