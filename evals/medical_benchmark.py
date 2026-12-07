"""Deterministic synthetic regression generator; not an independent clinical gold dataset."""
import argparse,json,sys,random
from decimal import Decimal
from pathlib import Path
parser=argparse.ArgumentParser()
parser.add_argument("--count",type=int,default=500)
parser.add_argument("--output",type=Path)
args=parser.parse_args()
if not 1<=args.count<=10000:parser.error("count must be 1..10000")
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"form-agent-ai"))
from form_agent.medical import analyze
from form_agent.document import from_text
rng=random.Random(20261207)
fixtures=[];tp=fp=fn=exact=evidence=identity_ok=0
for i in range(args.count):
    raw=Decimal(rng.randint(50,200))/100
    expected=str(raw*Decimal("88.4"))
    text=f"检验报告\nSubject: S{i:04}\nReport: R{i:04}\nCollected: 2026-12-01T08:30:00\nSpecimen: serum\n"
    if i%2:text+=f"| 项目 | 参考范围 | 结果 | 单位 |\n| --- | --- | --- | --- |\n| CREA | 0.6-1.2 | {raw} | mg/dL |"
    else:text+=f"CREA | {raw} | mg/dL | 0.6-1.2 | | serum"
    wrong=i%10==0
    subject="OTHER" if wrong else f"S{i:04}"
    result=analyze(from_text(text),subject)
    identity_ok+=("subject_unverified_or_mismatch" in result["issues"])==wrong
    expected_row={"conceptCode":"CREATININE_SERUM","value":expected,"unit":"μmol/L","comparator":"="}
    observations=result["observations"]
    matches=[r for r in observations if r["conceptCode"]==expected_row["conceptCode"]]
    tp+=bool(matches);fn+=not matches;fp+=len(observations)-bool(matches)
    if len(matches)==1:
        row=matches[0];n=row.get("normalized") or {}
        exact+=n.get("value")==expected and n.get("unit")==expected_row["unit"] and n.get("comparator")=="="
        by_id={b["id"]:b["text"] for b in result["evidence"]}
        evidence+=any("CREA" in by_id.get(k,"") and str(raw) in by_id.get(k,"") for k in row["evidenceBlockIds"])
    fixtures.append({"id":i,"documentText":text,"subjectCode":subject,"expected":expected_row,"expectedIdentityBlock":wrong})
if args.output:
    args.output.write_text("\n".join(json.dumps(f,ensure_ascii=False) for f in fixtures)+"\n",encoding="utf-8")
report={"mode":"mock_synthetic","cases":args.count,"conceptF1":2*tp/(2*tp+fp+fn),"valueUnitComparatorExact":exact/args.count,"basicEvidenceHit":evidence/args.count,"identityGateAccuracy":identity_ok/args.count,"warning":"Repeated generated fixtures, not real OCR or independent gold data"}
print(json.dumps(report,ensure_ascii=False,indent=2))
if min(report[k] for k in ("conceptF1","valueUnitComparatorExact","basicEvidenceHit","identityGateAccuracy"))!=1:sys.exit(1)
