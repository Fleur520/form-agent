"""Bounded local mock batch concurrency test. Creates synthetic records; does not auto delete."""
import argparse,subprocess,json,uuid,time,urllib.request,concurrent.futures,statistics
parser=argparse.ArgumentParser()
parser.add_argument("--confirm-mock",action="store_true",required=True)
parser.add_argument("--batches",type=int,default=10)
parser.add_argument("--workers",type=int,default=4)
args=parser.parse_args()
if not 1<=args.batches<=50 or not 1<=args.workers<=10:parser.error("batches 1-50, workers 1-10")
# Verify actual running container config before any requests.
subprocess.run(["docker","compose","exec","-T","ai","python","-c","import os; assert os.environ.get('GLM_MODE')=='mock'"],check=True)
BASE="http://localhost:8081/api/medical"
def api(path,body=None):
    r=urllib.request.Request(BASE+path,data=json.dumps(body).encode() if body is not None else None,headers={"Content-Type":"application/json"})
    with urllib.request.urlopen(r,timeout=30) as res:return json.load(res)
p=api("/projects",{"code":"LOAD"+uuid.uuid4().hex,"name":"Synthetic load fixture"})
c=api("/projects/"+p["id"]+"/centers",{"code":"C01"})
s=api("/centers/"+c["id"]+"/subjects",{"code":"S01"})
def submit(i):
    t=time.monotonic()
    sources=[{"documentText":f"检验报告\nSubject: S01\nReport: R{i:03}{j:02}\nCollected: 2026-12-01T08:30:00\nSpecimen: serum\nCREA | 1.2 | mg/dL | | | serum"} for j in range(2)]
    b=api("/batches",{"subjectId":s["id"],"batchId":str(uuid.uuid4()),"syntheticConfirmed":True,"sources":sources})
    return b["id"],round((time.monotonic()-t)*1000)
start=time.monotonic()
with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:submitted=list(pool.map(submit,range(args.batches)))
pending={b for b,_ in submitted};done=failed=0
while pending and time.monotonic()-start<180:
    for b in list(pending):
        state=api("/batches/"+b)["items"]
        if all(i["status"] in ("DONE","FAILED") for i in state):
            done+=sum(i["status"]=="DONE" for i in state);failed+=sum(i["status"]=="FAILED" for i in state);pending.remove(b)
    if pending:time.sleep(1)
elapsed=time.monotonic()-start
lat=sorted(ms for _,ms in submitted)
print(json.dumps({"mode":"mock","batches":args.batches,"submittedReports":args.batches*2,"done":done,"failed":failed,"unfinishedBatches":len(pending),"elapsedSeconds":round(elapsed,2),"reportsPerSecond":round(done/elapsed,2),"submitP95Ms":lat[max(0,int(.95*len(lat)+.999)-1)],"projectId":p["id"]},indent=2))
if failed or pending or done!=args.batches*2:raise SystemExit(1)
