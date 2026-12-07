"""Actual HTTP project access verification against isolated auth-enabled mock."""
import os,json,base64,uuid,urllib.request,urllib.error
BASE="http://localhost:8081/api"
admin=("admin",os.environ["FORMAGENT_ADMIN_PASSWORD"])
password="synthetic-test-account-password-"+uuid.uuid4().hex
user="member_"+uuid.uuid4().hex
member=(user,password)
def api(path,body=None,expected=200,cred=admin,method=None):
    token=base64.b64encode(":".join(cred).encode()).decode()
    req=urllib.request.Request(BASE+path,data=None if body is None else json.dumps(body).encode(),headers={"Content-Type":"application/json","Authorization":"Basic "+token},method=method)
    try:
        with urllib.request.urlopen(req,timeout=30) as r:code,data=r.status,r.read()
    except urllib.error.HTTPError as e:code,data=e.code,e.read()
    assert code==expected,(path,code,data[:300])
    return json.loads(data) if expected==200 else None
def setup():
    p=api("/medical/projects",{"code":"P"+uuid.uuid4().hex,"name":"Synthetic access"})
    c=api("/medical/projects/"+p["id"]+"/centers",{"code":"C01"})
    s=api("/medical/centers/"+c["id"]+"/subjects",{"code":"S01"})
    sample="检验报告\nSubject: S01\nReport: R001\nCollected: 2026-12-01T08:30:00\nSpecimen: serum\nCREA | 1.2 | mg/dL | | | serum"
    r=api("/medical/reports",{"subjectId":s["id"],"documentText":sample,"syntheticConfirmed":True})
    return p,c,s,r,sample
a,ac,asub,ar,sample=setup()
b,bc,bsub,br,_=setup()
api("/admin/medical/accounts",{"username":user,"role":"collector","password":password})
grant="/admin/medical/projects/"+a["id"]+"/members/"+user
api(grant,method="PUT")
assert [p["id"] for p in api("/medical/projects",cred=member)]==[a["id"]]
api("/medical/reports/"+ar["id"],cred=member)
api("/medical/reports/"+br["id"],expected=404,cred=member)
api("/medical/reports/"+br["id"]+"/source",expected=404,cred=member)
api("/medical/subjects/"+bsub["id"]+"/timeline",expected=404,cred=member)
api("/medical/projects/"+b["id"]+"/export.xlsx",expected=404,cred=member)
api("/medical/reports",{"subjectId":bsub["id"],"documentText":sample,"syntheticConfirmed":True},expected=404,cred=member)
api("/medical/batches",{"subjectId":bsub["id"],"batchId":str(uuid.uuid4()),"syntheticConfirmed":True,"sources":[{"documentText":sample}]},expected=404,cred=member)
api("/medical/reports/"+ar["id"]+"/approve",{"confirmed":True,"notes":{}},expected=403,cred=member)
api("/medical/projects",expected=403,cred=("collector",os.environ["FORMAGENT_COLLECTOR_PASSWORD"]))
api(grant,method="DELETE")
api("/medical/reports/"+ar["id"],expected=404,cred=member)
api("/admin/medical/accounts/"+user+"/enabled",{"enabled":False},method="PUT")
api("/medical/projects",expected=401,cred=member)
print("PASS: named account project membership, cross-project reads/writes/export rejection, role and revocation")
