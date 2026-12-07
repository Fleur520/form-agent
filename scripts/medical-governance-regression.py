"""CI-only seeded database regression: nonempty retention and cost aggregation.
No paid API calls, no production database use. Runs after the authenticated Mock smoke tests.
"""
import os,base64,json,uuid,subprocess,time,urllib.request,urllib.error
from decimal import Decimal
if os.environ.get("GITHUB_ACTIONS")!="true" or os.environ.get("GLM_MODE")!="mock":
    raise SystemExit("Requires isolated GitHub Actions mock deployment")
subprocess.run(["docker","compose","exec","-T","ai","python","-c","import os; assert os.environ.get('GLM_MODE')=='mock'"],check=True)
BASE="http://localhost:8081/api"
AUTH="Basic "+base64.b64encode(("admin:"+os.environ["FORMAGENT_ADMIN_PASSWORD"]).encode()).decode()
def api(path,body=None,method=None,expected=200):
    req=urllib.request.Request(BASE+path,data=json.dumps(body).encode() if body is not None else None,
       method=method,headers={"Authorization":AUTH,"Content-Type":"application/json"})
    try:
        with urllib.request.urlopen(req,timeout=30) as r:code,data=r.status,r.read()
    except urllib.error.HTTPError as e:code,data=e.code,e.read()
    assert code==expected,(path,code,data[:200])
    return json.loads(data,parse_float=Decimal) if code==200 else None
def sql(statement):
    p=subprocess.run(["docker","compose","exec","-T","postgres","sh","-c",
      'exec psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'],input=statement,text=True,capture_output=True,check=True)
    return p.stdout.strip()
def fixture():
    p=api("/medical/projects",{"code":"RET"+uuid.uuid4().hex,"name":"Synthetic retention regression"})
    c=api("/medical/projects/"+p["id"]+"/centers",{"code":"C01"})
    s=api("/medical/centers/"+c["id"]+"/subjects",{"code":"DEMO01"})
    path="/admin/medical/projects/"+p["id"]+"/policy"
    api(path,{"cloudAllowed":False,"purpose":"Synthetic CI","batchRetentionDays":1},"PUT")
    sample="检验报告\nSubject: DEMO01\nReport: R001\nCollected: 2026-12-01T08:30:00\nSpecimen: serum\nCREA | 1.2 | mg/dL | | | serum"
    body={"subjectId":s["id"],"batchId":str(uuid.uuid4()),"syntheticConfirmed":True,
          "sources":[{"documentText":sample}]}
    b=api("/medical/batches",body)
    for _ in range(40):
        b=api("/medical/batches/"+b["id"])
        if b["items"][0]["status"] in ("DONE","FAILED"):break
        time.sleep(.5)
    assert b["items"][0]["status"]=="DONE"
    return p,s,path,sample,body,b
p,s,path,sample,body,b=fixture()
other,_,other_path,_,_,other_b=fixture()
report=b["items"][0]["report_id"]
api("/medical/reports/"+report+"/approve",{"confirmed":True,"notes":{}})
expired=b["items"][0]["id"];other_expired=other_b["items"][0]["id"]
active=str(uuid.uuid4());fresh=str(uuid.uuid4())
# Only synthetic rows created above are aged; worker never claims these fixture RUNNING/DONE rows.
sql(f"""
UPDATE medical_batch_item SET created_at=now()-interval '3 days' WHERE id IN ('{expired}','{other_expired}');
INSERT INTO medical_batch_item(id,batch_id,ordinal,source_json,status,created_at,lease_until)
VALUES ('{active}','{b["id"]}',1,'{{"documentText":"Synthetic active"}}','RUNNING',now()-interval '3 days',now()+interval '1 hour');
INSERT INTO medical_batch_item(id,batch_id,ordinal,source_json,status)
VALUES ('{fresh}','{b["id"]}',2,'{{"documentText":"Synthetic fresh"}}','DONE');
""")
assert api(path+"/retention-preview")["eligibleBatchCopies"]==1
assert api(other_path+"/retention-preview")["eligibleBatchCopies"]==1
api(path+"/purge-batch-copies",{"confirmed":False},expected=400)
assert api(path+"/purge-batch-copies",{"confirmed":True})["purged"]==1
assert api(path+"/purge-batch-copies",{"confirmed":True})["purged"]==0
assert api(other_path+"/retention-preview")["eligibleBatchCopies"]==1
assert sql(f"SELECT (source_json='{{}}'::jsonb AND source_purged_at IS NOT NULL)::text FROM medical_batch_item WHERE id='{expired}'")=="true"
assert sql(f"SELECT count(*) FROM medical_batch_item WHERE id IN ('{active}','{fresh}','{other_expired}') AND source_purged_at IS NULL AND source_json<>'{{}}'::jsonb")=="3"
assert api("/medical/reports/"+report)["status"]=="APPROVED"
assert api("/medical/reports/"+report+"/source")["content"]==sample
api("/medical/batches",body,expected=409)
print("PASS: nonempty retention, active/fresh/other-project preservation, approved source preservation and repeat purge")

# Seed synthetic provider usage directly, rather than making any paid model calls.
model="ci-"+uuid.uuid4().hex
unknown=model+"-unknown"
unpriced=model+"-unpriced"
sql(f"""
INSERT INTO model_usage_event(id,endpoint,model,success,duration_ms,input_tokens,output_tokens,total_tokens) VALUES
(gen_random_uuid(),'chat/completions','{model}',true,100,1000000,200000,1200000),
(gen_random_uuid(),'chat/completions','{model}',false,300,NULL,NULL,NULL),
(gen_random_uuid(),'chat/completions','{unknown}',false,10,NULL,NULL,NULL),
(gen_random_uuid(),'chat/completions','{unpriced}',true,20,100,10,110);
""")
for name in (model,unknown):
    api("/admin/model-usage/rates",{"endpoint":"chat/completions","model":name,"inputCnyPerMillion":"1.25","outputCnyPerMillion":"2.50"})
summary={r["model"]:r for r in api("/admin/model-usage")}
row=summary[model]
assert row["calls"]==2 and row["failures"]==1 and row["unknown_usage"]==1 and row["priced_calls"]==1
assert row["input_tokens"]==1000000 and row["output_tokens"]==200000
assert Decimal(str(row["estimated_cny"]))==Decimal("1.75")
assert summary[unknown]["estimated_cny"] is None and summary[unknown]["priced_calls"]==0
assert summary[unpriced]["estimated_cny"] is None and summary[unpriced]["priced_calls"]==0
print("PASS: numeric model cost aggregation, unknown usage and missing rate excluded")
