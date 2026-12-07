"""Synthetic regression evaluator; no external calls in mock mode.

From repository root: python evals/regression.py
Live is explicit: python evals/regression.py --live --confirm-paid
Requires form-agent-ai requirements installed.
"""
import argparse
import json
import os
import sys
import time
from pathlib import Path
parser=argparse.ArgumentParser()
parser.add_argument("--live",action="store_true")
parser.add_argument("--confirm-paid",action="store_true")
args=parser.parse_args()
if args.live and not args.confirm_paid:
    parser.error("Live evaluation requires --confirm-paid")
os.environ["GLM_MODE"]="live" if args.live else "mock"
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"form-agent-ai"))
from form_agent.graph import graph
from form_agent.document import from_text

samples=[
 {"text":"WBC: 6.25 10^9/L\nHGB: 112 g/L","expected":{"wbc":"6.25","hgb":"112"}},
 {"text":"WBC: 4.2 10^9/L","expected":{"wbc":"4.2","hgb":None}},
 {"text":"HGB: 98 g/L","expected":{"wbc":None,"hgb":"98"}},
 {"text":"Other: 123","expected":{"wbc":None,"hgb":None}},
]
fields=[{"code":"wbc","label":"WBC","type":"decimal","aliases":[],"unit":"10^9/L"},
        {"code":"hgb","label":"HGB","type":"decimal","aliases":[],"unit":"g/L"}]
correct=total=found=evidence_ok=failed=0
latencies=[]
for sample in samples:
    start=time.monotonic()
    try:
        state=graph.invoke({"fields":fields,"blocks":from_text(sample["text"])})
        for code,expected in sample["expected"].items():
            row=state["draft"][code]
            total+=1
            correct+=row["rawValue"]==expected and (expected is None or row["status"]=="found")
            if row["status"]=="found":
                found+=1
                evidence_ok+=not row["issues"]
    except Exception:
        failed+=1
        total+=len(sample["expected"])
    latencies.append(round((time.monotonic()-start)*1000))
report={"mode":os.environ["GLM_MODE"],"documents":len(samples),"failedDocuments":failed,
        "fieldExactMatch":correct/total,"basicEvidenceGatePassRate":evidence_ok/found if found else None,
        "latenciesMs":latencies,"note":"Synthetic smoke cases only; not clinical accuracy or production performance."}
print(json.dumps(report,indent=2,ensure_ascii=False))
if failed or correct!=total:sys.exit(1)
