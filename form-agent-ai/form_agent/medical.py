"""Medical Core: conservative, versioned lab terminology and evidence extraction.
Synthetic/deidentified development only. Not diagnostic software."""
import re
import unicodedata
from decimal import Decimal, InvalidOperation
from datetime import date, datetime
from .gateway import GlmGateway
from .compiler import canonical
from .medical_profiles import LAB_SYSTEM,LAB_PROFILE,LAB_PROFILE_VERSION
from jsonschema import Draft202012Validator

VERSION="medical-lab-v1.4.0"
# Internal concept identifiers, NOT LOINC/ICD codes. Conversion factors require clinical validation.
CONCEPTS={
 "WBC":("白细胞计数",["WBC","白细胞","白细胞计数"],"10^9/L",["whole_blood"]),
 "HGB":("血红蛋白",["HGB","Hb","血红蛋白"],"g/L",["whole_blood"]),
 "PLT":("血小板计数",["PLT","血小板","血小板计数"],"10^9/L",["whole_blood"]),
 "RBC":("红细胞计数",["RBC","红细胞","红细胞计数"],"10^12/L",["whole_blood"]),
 "CREATININE_SERUM":("血肌酐",["Scr","CREA","Cr","肌酐","血肌酐","血清肌酐"],"μmol/L",["serum","plasma"]),
 "CREATININE_URINE":("尿肌酐",["UCr","尿肌酐","CREA","Cr","肌酐"],"mmol/L",["urine"]),
 "UREA":("尿素",["UREA","尿素"],"mmol/L",["serum","plasma"]),
 "BUN":("尿素氮",["BUN","尿素氮"],"mmol/L",["serum","plasma"]),
 "K":("钾",["K","K+","血钾","钾"],"mmol/L",["serum","plasma"]),
 "NA":("钠",["Na","Na+","血钠","钠"],"mmol/L",["serum","plasma"]),
 "GLU":("葡萄糖",["GLU","血糖","葡萄糖"],"mmol/L",["serum","plasma"]),
 "URIC_ACID":("尿酸",["UA","尿酸"],"μmol/L",["serum","plasma"]),
 "EGFR":("估算肾小球滤过率",["eGFR","估算肾小球滤过率"],"mL/min/1.73m²",["serum","plasma"]),
 "URINE_PROTEIN":("尿蛋白",["尿蛋白","PRO","Protein"],None,["urine"]),
 "URINE_GLUCOSE":("尿糖",["尿糖","UGLU"],None,["urine"]),
 "UACR":("尿白蛋白肌酐比",["UACR","ACR","尿白蛋白肌酐比"],"mg/g",["urine"]),
 "ALT":("丙氨酸氨基转移酶",["ALT","丙氨酸氨基转移酶","谷丙转氨酶"],"U/L",["serum","plasma"]),
 "AST":("天门冬氨酸氨基转移酶",["AST","天门冬氨酸氨基转移酶","谷草转氨酶"],"U/L",["serum","plasma"]),
 "ALB":("白蛋白",["ALB","白蛋白"],"g/L",["serum","plasma"]),
 "TP":("总蛋白",["TP","总蛋白"],"g/L",["serum","plasma"]),
 "CL":("氯",["Cl","Cl-","血氯"],"mmol/L",["serum","plasma"]),
 "CA_TOTAL":("总钙",["总钙","Total calcium"],"mmol/L",["serum","plasma"]),
 "PHOSPHATE":("无机磷",["无机磷","PHOS"],"mmol/L",["serum","plasma"]),
 "HCT":("红细胞压积",["HCT","红细胞压积"],"%",["whole_blood"]),
}
def key(v):
    return unicodedata.normalize("NFKC",v or "").strip().casefold().replace(" ","").replace("μ","u").replace("µ","u")
FACTORS={
 ("CREATININE_SERUM","mg/dl"):Decimal("88.4"),
 ("HGB","g/dl"):Decimal("10"),
 ("GLU","mg/dl"):Decimal("0.0555"),
 ("CREATININE_URINE","mg/dl"):Decimal("0.0884"),
}
def dictionary():
    return [{"code":c,"label":n,"aliases":a,"unit":u,"specimens":s} for c,(n,a,u,s) in CONCEPTS.items()]

def resolve(name,specimen):
    matches=[c for c,(_,aliases,_,specimens) in CONCEPTS.items() if key(name) in map(key,aliases) and specimen in specimens]
    return matches[0] if len(matches)==1 else None

def parse_value(raw):
    value=unicodedata.normalize("NFKC",raw.strip())
    missing={"未查":"not_performed","未记录":"not_recorded","无法辨认":"illegible","未检出":"not_detected","":"not_recorded"}
    if value in missing:return {"kind":"missing","reason":missing[value]}
    qualitative={"阴性":"negative","阳性":"positive","negative":"negative","positive":"positive","未见":"negative"}
    if value.casefold() in qualitative:return {"kind":"qualitative","value":qualitative[value.casefold()]}
    if value in ("±","+","++","+++","++++","-"):return {"kind":"semiquantitative","value":value}
    match=re.fullmatch(r"(<=|>=|<|>|≤|≥|=)?\s*([+-]?\d+(?:\.\d+)?)",value)
    if match:
        n=Decimal(match.group(2))
        if len(n.as_tuple().digits)>30:return {"kind":"text","value":raw}
        return {"kind":"quantity","comparator":{"≤":"<=","≥":">="}.get(match.group(1),match.group(1) or "="),"value":str(n)}
    match=re.fullmatch(r"(\d+(?:\.\d+)?)\s*[-~～—–]\s*(\d+(?:\.\d+)?)",value)
    if match:return {"kind":"range","low":match.group(1),"high":match.group(2)}
    match=re.fullmatch(r"(\d{2,3})/(\d{2,3})",value)
    if match:return {"kind":"blood_pressure","systolic":match.group(1),"diastolic":match.group(2)}
    return {"kind":"text","value":raw}

def normalize(name,raw,unit,specimen):
    code=resolve(name,specimen)
    value=parse_value(raw)
    issues=[]
    normalized=None
    if not code:issues.append("unknown_or_ambiguous_concept")
    if value["kind"]=="quantity":
        number=Decimal(value["value"])
        if number<0:issues.append("negative_lab_value")
        if code:
            target=CONCEPTS[code][2]
            factor=Decimal(1) if target and key(unit)==key(target) else FACTORS.get((code,key(unit)))
            if factor is not None:
                normalized={"kind":"quantity","value":str(number*factor),"comparator":value["comparator"],"unit":target}
            else:issues.append("unknown_or_incompatible_unit")
    elif value["kind"] in ("qualitative","semiquantitative","missing"):
        normalized=value.copy()
        if code and CONCEPTS[code][2] and value["kind"]!="missing":issues.append("unexpected_result_type")
    else:
        issues.append("manual_value_review")
        if value["kind"]=="range" and Decimal(value["low"])>Decimal(value["high"]):issues.append("reversed_range")
        if value["kind"]=="blood_pressure" and int(value["systolic"])<=int(value["diastolic"]):issues.append("blood_pressure_order")
    return {"conceptCode":code,"parsed":value,"normalized":normalized,"issues":issues,"ruleVersion":VERSION}

def classify(blocks):
    text="\n".join(b["text"] for b in blocks)
    patterns={"laboratory":r"检验报告|血常规|生化检验|尿常规|LAB REPORT",
      "discharge":r"出院小结|出院记录","admission":r"入院记录",
      "imaging":r"影像报告|超声报告|CT报告","pathology":r"病理报告",
      "dialysis":r"透析记录|血液透析","surgery":r"手术记录"}
    matches=[k for k,p in patterns.items() if re.search(p,text,re.I)]
    return matches[0] if len(matches)==1 else ("mixed" if matches else "unknown")

def metadata(blocks):
    # Exact repeated headers only; ambiguity is never silently resolved.
    fields={"subjectCode":r"^(?:Subject|受试者编号)\s*[:：]\s*(.+)$",
        "reportCode":r"^(?:Report|报告编号)\s*[:：]\s*(.+)$",
        "observedAt":r"^(?:Collected|采样时间|检验时间)\s*[:：]\s*(.+)$",
        "specimen":r"^(?:Specimen|标本)\s*[:：]\s*(.+)$"}
    result={}
    for k,pattern in fields.items():
        found=[]
        for b in blocks:
            for line in b["text"].splitlines():
                m=re.fullmatch(pattern,line.strip(),re.I)
                if m:found.append((m.group(1).strip(),b["id"]))
        values=list(dict.fromkeys(v for v,_ in found))
        result[k]={"value":values[0] if len(values)==1 else None,"candidates":values,"evidenceBlockIds":[i for _,i in found]}
    return result

def parse_rows(blocks):
    rows=[]
    for b in blocks:
        # Deterministic fixture format: item | result | unit | reference | flag | specimen
        # Header and free text never interpreted as a numeric observation.
        for i,line in enumerate(b["text"].splitlines()):
            p=[x.strip() for x in line.split("|")]
            if len(p)!=6 or p[0] in ("项目","Item") or not p[0] or p[5] not in ("serum","plasma","urine","whole_blood","unknown"):continue
            rows.append({"name":p[0],"rawValue":p[1],"rawUnit":p[2],"reference":p[3],"flag":p[4],"specimen":p[5],"evidenceBlockIds":[b["id"]]})
    return rows

def model_rows(blocks):
    fields=["name","rawValue","rawUnit","reference","flag","specimen","evidenceBlockIds"]
    item={"type":"object","additionalProperties":False,"required":fields,"properties":{
        **{k:{"type":"string","maxLength":500} for k in fields[:-1]},
        "specimen":{"enum":["serum","plasma","urine","whole_blood","unknown"]},
        "evidenceBlockIds":{"type":"array","items":{"type":"string"},"minItems":1,"maxItems":10,"uniqueItems":True}}}
    schema={"type":"object","required":["rows"],"additionalProperties":False,"properties":{"rows":{"type":"array","maxItems":300,"items":item}}}
    context=canonical({"profile":LAB_PROFILE,"schema":schema,"documentEvidence":blocks})
    if len(context)>160000:raise ValueError("Medical context too large")
    result=GlmGateway().extract([{"role":"system","content":LAB_SYSTEM},{"role":"user","content":context}],max_tokens=8192)
    Draft202012Validator(schema).validate(result)
    return result["rows"]

def analyze(blocks,subject_code,mode="mock"):
    category=classify(blocks)
    meta=metadata(blocks)
    issues=[]
    if category!="laboratory":issues.append("unsupported_or_mixed_document")
    subject=meta["subjectCode"]["value"]
    if not subject or subject!=subject_code:issues.append("subject_unverified_or_mismatch")
    if not meta["reportCode"]["value"]:issues.append("report_identity_missing_or_ambiguous")
    observed=meta["observedAt"]["value"]
    try:
        if not observed:raise ValueError()
        datetime.fromisoformat(observed)
        if not re.fullmatch(r"\d{4}-\d{2}-\d{2}(?:[T ].+)?",observed):raise ValueError()
    except ValueError:issues.append("observation_time_missing_or_invalid")
    from .medical_layout import reconstruct,reconstruct_html,page_groups
    structured,layout_issues=reconstruct(blocks,meta["specimen"]["value"])
    html_rows,html_issues=reconstruct_html(blocks,meta["specimen"]["value"])
    structured.extend(html_rows);layout_issues.extend(html_issues)
    # Live model remains primary: structured rows are supplemental evidence, never silently replace uncovered tables.
    rows=(model_rows(blocks) if mode=="live" else (structured or parse_rows(blocks))) if category=="laboratory" else []
    if layout_issues:issues.extend(layout_issues)
    by_id={b["id"]:b["text"] for b in blocks}
    output=[]
    for i,row in enumerate(rows[:300]):
        quality=normalize(row["name"],row["rawValue"],row["rawUnit"],row["specimen"])
        ids=row["evidenceBlockIds"]
        if not ids or any(k not in by_id for k in ids):quality["issues"].append("invalid_evidence")
        elif not any(key(row["name"]) in key(by_id[k]) and row["rawValue"] and row["rawValue"] in by_id[k] for k in ids):
            quality["issues"].append("evidence_mismatch")
        # Even same-block presence cannot prove the value belongs to the item in real OCR.
        if mode=="live":
            matches=[r for r in structured if all(row.get(k)==r.get(k) for k in ("name","rawValue","rawUnit","reference","flag","specimen")) and set(row["evidenceBlockIds"])&set(r["evidenceBlockIds"])]
            if len(matches)==1:row["tableRow"]=matches[0]["tableRow"]
            quality["issues"].append("verify_table_cell_association")
        if row["specimen"]=="unknown":quality["issues"].append("specimen_unverified")
        report_specimen=meta["specimen"]["value"]
        if report_specimen and report_specimen in ("serum","plasma","urine","whole_blood") and report_specimen!=row["specimen"]:
            quality["issues"].append("specimen_conflict")
        output.append({"rowId":f"r{i+1:04}",**row,**quality})
    if not output:issues.append("no_lab_rows")
    seen=set()
    for row in output:
        identity=(row["conceptCode"],row["specimen"])
        if row["conceptCode"] and identity in seen:row["issues"].append("duplicate_concept_in_report")
        seen.add(identity)
    if len(rows)>300:issues.append("row_limit_exceeded")
    return {"documentType":category,"metadata":meta,"issues":issues,"observations":output,"evidence":blocks,
        "ruleVersion":VERSION,"profileVersion":LAB_PROFILE_VERSION,"layoutRows":structured,"pageGroups":page_groups(blocks),"mode":mode,"requiresHumanReview":True}
