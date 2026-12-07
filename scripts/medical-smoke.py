"""Synthetic medical integration smoke; never calls paid models in mock."""
import json,uuid,urllib.request,urllib.error
BASE="http://localhost:8081/api/medical"
def api(path,body=None,expected=200):
    req=urllib.request.Request(BASE+path,data=None if body is None else json.dumps(body).encode(),headers={"Content-Type":"application/json"})
    try:
        with urllib.request.urlopen(req,timeout=30) as res:code,data=res.status,res.read()
    except urllib.error.HTTPError as e:code,data=e.code,e.read()
    assert code==expected,(path,code,data[:300])
    return json.loads(data)
p=api("/projects",{"code":"P"+uuid.uuid4().hex,"name":"Synthetic"})
c=api("/projects/"+p["id"]+"/centers",{"code":"C01"})
s=api("/centers/"+c["id"]+"/subjects",{"code":"S01"})
sample="检验报告\nSubject: S01\nReport: R001\nCollected: 2026-12-01T08:30:00\nSpecimen: serum\nCREA | 1.2 | mg/dL | 0.6-1.2 | H | serum\neGFR | >90 | mL/min/1.73m² | | | serum"
body={"subjectId":s["id"],"documentText":sample,"syntheticConfirmed":True}
api("/reports",{**body,"syntheticConfirmed":False},403)
r=api("/reports",body)
assert r["analysis"]["mode"]=="mock"
assert r["analysis"]["observations"][0]["normalized"]["value"]=="106.08"
assert r["analysis"]["observations"][1]["normalized"]["comparator"]==">"
assert api("/reports",body)["id"]==r["id"]
assert api("/reports/"+r["id"]+"/source")["content"]==sample
api("/reports/"+r["id"]+"/approve",{"confirmed":True,"notes":{}})
assert len(api("/subjects/"+s["id"]+"/timeline?concept=CREATININE_SERUM&strategy=latest"))==1
assert len(api("/subjects/"+s["id"]+"/timeline?concept=CREATININE_SERUM&strategy=closest&baseline=2026-12-01T08%3A30%3A00&windowDays=1"))==1
assert api("/subjects/"+s["id"]+"/timeline?concept=CREATININE_SERUM&strategy=closest&baseline=2026-11-01T08%3A30%3A00&windowDays=1")==[]
wrong=api("/reports",{**body,"documentText":sample.replace("Subject: S01","Subject: S02").replace("R001","R002")})
api("/reports/"+wrong["id"]+"/approve",{"confirmed":True,"notes":{}},409)
assert len(api("/subjects/"+s["id"]+"/timeline"))==2
print("PASS: medical hierarchy, conversion, comparator, deduplication, identity gate, review and timeline")
