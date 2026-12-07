"""Local synthetic mock verification: quality revision and approval gates."""
import json,uuid,urllib.request,urllib.error
BASE="http://localhost:8081/api/medical"
def api(path,body=None,expected=200):
    req=urllib.request.Request(BASE+path,data=None if body is None else json.dumps(body).encode(),headers={"Content-Type":"application/json"})
    try:
        with urllib.request.urlopen(req,timeout=30) as r:code,data=r.status,r.read()
    except urllib.error.HTTPError as e:code,data=e.code,e.read()
    assert code==expected,(path,code,data[:300])
    return json.loads(data)
p=api("/projects",{"code":"P"+uuid.uuid4().hex,"name":"Quality fixture"})
c=api("/projects/"+p["id"]+"/centers",{"code":"C01"})
s=api("/centers/"+c["id"]+"/subjects",{"code":"S01"})
sample="检验报告\nSubject: S01\nReport: R001\nCollected: 2026-12-01T08:30:00\nSpecimen: serum\n| 项目 | 参考范围 | 结果 | 单位 | 标记 |\n| --- | --- | --- | --- | --- |\n| CREA | 0.6-1.2 | 1.2 | wrong | H |"
r=api("/reports",{"subjectId":s["id"],"documentText":sample,"syntheticConfirmed":True})
path="/reports/"+r["id"]
row=r["analysis"]["observations"][0]
assert row["rawValue"]=="1.2" and "unknown_or_incompatible_unit" in row["issues"]
api(path+"/approve",{"confirmed":True,"notes":{}},409)
correct={"revision":0,"confirmed":True,"name":"CREA","rawValue":"1.2","rawUnit":"mg/dL","specimen":"serum","reference":"0.6-1.2","flag":"H","reason":"Synthetic fixture manual source correction"}
r=api(path+"/rows/"+row["rowId"]+"/correct",correct)
assert r["revision"]==1
assert r["analysis"]["observations"][0]["normalized"]["value"]=="106.08"
api(path+"/rows/"+row["rowId"]+"/correct",correct,409)
api(path+"/approve",{"confirmed":True,"notes":{}},409)
api(path+"/approve",{"confirmed":True,"revision":1,"notes":{}},400)
assert api(path+"/approve",{"confirmed":True,"revision":1,"notes":{row["rowId"]:"Confirmed original fixture"}})["status"]=="APPROVED"
assert len(api(path+"/quality-history")["corrections"])==1
api(path+"/rows/"+row["rowId"]+"/correct",{**correct,"revision":1},409)
print("PASS: table reconstruction, correction lineage, optimistic revision, review gates")
