"""Evaluate independently annotated SYNTHETIC documents; never exports source or prediction contents.
JSONL manifest: id, subjectCode, documentText OR file (relative path), expected rows,
expectedIdentityBlock (bool). Expected row: conceptCode, value, unit, comparator.
Live mode deliberately requires explicit confirmation and standard key."""
import argparse,sys,json,os,base64,time
from pathlib import Path
from collections import Counter
from decimal import Decimal
parser=argparse.ArgumentParser()
parser.add_argument("manifest",type=Path)
parser.add_argument("--live",action="store_true")
parser.add_argument("--confirm-synthetic-paid",action="store_true")
parser.add_argument("--max-cases",type=int,default=10)
parser.add_argument("--output",type=Path)
args=parser.parse_args()
if not 1<=args.max_cases<=500:parser.error("max cases 1-500")
if args.live:
    if not args.confirm_synthetic_paid or os.getenv("GLM_MODE")!="live" or os.getenv("MEDICAL_SYNTHETIC_CLOUD_ALLOWED")!="true" or not os.getenv("GLM_API_KEY"):
        parser.error("Live synthetic paid confirmation, GLM_MODE=live, cloud permission and key required")
else:os.environ["GLM_MODE"]="mock"
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"form-agent-ai"))
from form_agent.medical_api import extract_medical,MedicalRequest
def row_key(row):
    n=row.get("normalized",row)
    if not isinstance(n,dict):return (row.get("conceptCode"),None,None,None)
    value=n.get("value")
    try:
        if value is not None:value=str(Decimal(str(value)).normalize())
    except Exception:value=str(value)
    return (row.get("conceptCode"),value,n.get("unit"),n.get("comparator"))
cases=[json.loads(line) for line in args.manifest.read_text(encoding="utf-8").splitlines() if line.strip()]
if len(cases)>args.max_cases:parser.error("Manifest exceeds explicit max-cases; use a smaller manifest or raise limit")
if not cases or len({c["id"] for c in cases})!=len(cases):parser.error("Unique nonempty cases required")
totals=Counter();latencies=[];details=[]
root=args.manifest.resolve().parent
for c in cases:
    text=c.get("documentText","");image=""
    if c.get("file"):
        path=(root/c["file"]).resolve()
        if not path.is_relative_to(root) or path.stat().st_size>10_000_000:parser.error("Unsafe fixture path or file size")
        mime={".pdf":"application/pdf",".png":"image/png",".jpg":"image/jpeg",".jpeg":"image/jpeg"}.get(path.suffix.lower())
        if not mime:parser.error("Unsupported fixture")
        image="data:"+mime+";base64,"+base64.b64encode(path.read_bytes()).decode()
    expected=Counter(row_key(r) for r in c["expected"])
    started=time.monotonic()
    try:
        result=extract_medical(MedicalRequest(subjectCode=c["subjectCode"],documentText=text,imageDataUri=image,syntheticConfirmed=True))
        observed=Counter(row_key(r) for r in result["observations"])
        valid_identity=("subject_unverified_or_mismatch" in result["issues"])==c["expectedIdentityBlock"]
        # evidence existence is weaker than correct visual association.
        ids={b["id"] for b in result["evidence"]}
        evidence=sum(bool(r["evidenceBlockIds"]) and set(r["evidenceBlockIds"])<=ids for r in result["observations"])
        totals.update(tp=sum((expected&observed).values()),fp=sum((observed-expected).values()),fn=sum((expected-observed).values()),identity_ok=int(valid_identity),evidence=evidence,rows=sum(observed.values()))
        details.append({"id":c["id"],"exactRows":expected==observed,"identityGateCorrect":valid_identity})
    except Exception:
        totals.update(errors=1,fn=sum(expected.values()))
        details.append({"id":c["id"],"error":True})
    latencies.append(round((time.monotonic()-started)*1000))
den=2*totals["tp"]+totals["fp"]+totals["fn"]
out={"mode":"live" if args.live else "mock","cases":len(cases),"rowExactF1":2*totals["tp"]/den if den else None,"identityGateAccuracy":totals["identity_ok"]/len(cases),"evidenceIdExistence":totals["evidence"]/totals["rows"] if totals["rows"] else None,"errors":totals["errors"],"p95Ms":sorted(latencies)[max(0,int(.95*len(latencies)+.999)-1)],"details":details,"warning":"Accuracy depends on independently annotated fixtures; evidence ID existence is not coordinate accuracy"}
if args.output:args.output.write_text(json.dumps(out,ensure_ascii=False,indent=2),encoding="utf-8")
print(json.dumps(out,ensure_ascii=False,indent=2))
if totals["errors"]:sys.exit(1)
