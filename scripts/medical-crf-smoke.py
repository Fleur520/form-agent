"""Synthetic P0.2 workflow, run against mock Compose only."""
import json,uuid,time,urllib.request,urllib.error,io,zipfile
BASE="http://localhost:8081/api"
def api(path,body=None,expected=200):
    req=urllib.request.Request(BASE+path,data=None if body is None else json.dumps(body).encode(),headers={"Content-Type":"application/json"})
    try:
        with urllib.request.urlopen(req,timeout=30) as res:code,data=res.status,res.read()
    except urllib.error.HTTPError as e:code,data=e.code,e.read()
    assert code==expected,(path,code,data[:300])
    return json.loads(data)
p=api("/medical/projects",{"code":"P"+uuid.uuid4().hex,"name":"Synthetic CRF"})
c=api("/medical/projects/"+p["id"]+"/centers",{"code":"C01"})
s=api("/medical/centers/"+c["id"]+"/subjects",{"code":"S01"})
sample="检验报告\nSubject: S01\nReport: R001\nCollected: 2026-12-01T08:30:00\nSpecimen: serum\nCREA | 1.2 | mg/dL | 0.6-1.2 | H | serum\neGFR | >90 | mL/min/1.73m² | | | serum"
body={"batchId":str(uuid.uuid4()),"subjectId":s["id"],"syntheticConfirmed":True,"sources":[{"documentText":sample},{"documentText":sample.replace("S01","S02").replace("R001","R002")},{"imageDataUri":"invalid"}]}
batch=api("/medical/batches",body)
assert api("/medical/batches",body)["id"]==batch["id"]
for _ in range(90):
    batch=api("/medical/batches/"+batch["id"])
    if all(i["status"] in ("DONE","FAILED") for i in batch["items"]):break
    time.sleep(1)
assert [i["status"] for i in batch["items"]]==["DONE","DONE","FAILED"],batch
report=batch["items"][0]["report_id"]
api("/medical/reports/"+report+"/approve",{"confirmed":True,"notes":{}})
api("/medical/reports/"+batch["items"][1]["report_id"]+"/approve",{"confirmed":True,"notes":{}},409)
visit=api("/medical/subjects/"+s["id"]+"/visits",{"code":"BASELINE","anchorAt":"2026-12-01T08:30:00"})
schema={"formKey":"crf_"+uuid.uuid4().hex,"name":"Lab CRF","domain":"medical","fields":[
 {"code":"crea","label":"Creatinine","type":"decimal","unit":"μmol/L","medicalConcept":"CREATININE_SERUM","medicalValue":"quantity","required":True},
 {"code":"egfr_raw","label":"eGFR","type":"string","medicalConcept":"EGFR","medicalValue":"raw","required":True}
]}
version=api("/forms/publish",schema)
assert version["schema"]["fields"][0]["medicalConcept"]=="CREATININE_SERUM"
crf=api("/medical/visits/"+visit["id"]+"/crfs",{"formVersionId":version["id"],"windowDays":1,"reportId":report})
assert crf["snapshot"]["fields"]["crea"]["value"]==106.08
assert crf["snapshot"]["fields"]["egfr_raw"]["value"]==">90"
assert crf["snapshot"]["fields"]["crea"]["source"]["reportId"]==report
api("/medical/crfs/"+crf["id"]+"/approve",{"confirmed":False},400)
assert api("/medical/crfs/"+crf["id"]+"/approve",{"confirmed":True})["status"]=="APPROVED"
schema["fields"][1]={"code":"egfr","label":"eGFR","type":"decimal","unit":"mL/min/1.73m²","medicalConcept":"EGFR","medicalValue":"quantity","required":True}
v2=api("/forms/publish",schema)
bad=api("/medical/visits/"+visit["id"]+"/crfs",{"formVersionId":v2["id"],"windowDays":1})
assert bad["snapshot"]["fields"]["egfr"]["status"]=="comparator_requires_explicit_mapping"
api("/medical/crfs/"+bad["id"]+"/approve",{"confirmed":True},409)
with urllib.request.urlopen(BASE+"/medical/projects/"+p["id"]+"/export.xlsx",timeout=30) as r:
    with zipfile.ZipFile(io.BytesIO(r.read())) as z:
        assert len([n for n in z.namelist() if n.startswith("xl/worksheets/sheet") and n.endswith(".xml")])==4
        shared=z.read("xl/sharedStrings.xml").decode()
        assert "106.08" in shared and "egfr_raw" in shared and "CREATININE_SERUM" in shared
print("PASS: medical batch isolation, approved-only CRF mapping, comparator gate, source lineage, project XLSX")
