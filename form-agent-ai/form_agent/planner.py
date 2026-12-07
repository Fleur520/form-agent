"""Bounded field groups; preserve explicit dependent groups.
No evidence is dropped automatically: fail closed for oversized contexts."""
import os
from collections import OrderedDict
from concurrent.futures import ThreadPoolExecutor
from jsonschema import Draft202012Validator
from .compiler import compile_form, messages_for, canonical
from .gateway import GlmGateway

def group_fields(fields, limit=12):
    explicit=OrderedDict()
    singles=[]
    for f in fields:
        if f.get("type")=="table" and not f.get("group"):
            explicit["__table_"+f["code"]]=[f]
        elif f.get("group"):
            explicit.setdefault(f["group"],[]).append(f)
        else:
            singles.append(f)
    groups=list(explicit.values())
    if any(len(g)>limit for g in groups):
        raise ValueError("Dependent group exceeds field budget")
    groups.extend(singles[i:i+limit] for i in range(0,len(singles),limit))
    return groups

def extract_groups(artifact, blocks):
    groups=group_fields(artifact["fields"])
    if artifact["extractionRules"] and len(groups)>1:
        # Form-level constraints may require joint extraction; do not silently split.
        if len(artifact["fields"])>12:
            raise ValueError("Form-level joint rules exceed group budget; split form explicitly")
        groups=[artifact["fields"]]
    def run(fields):
        a=compile_form(fields,artifact["domain"],artifact["extractionRules"])
        messages=messages_for(a,blocks)
        # Conservative character ceiling, NOT a tokenizer or context-window guarantee.
        if len(canonical(messages))>180_000:
            raise ValueError("Document context too large; partition document before extraction")
        result=GlmGateway().extract(messages,max_tokens=min(8192,max(2048,sum(3000 if f.get("type")=="table" else 450 for f in fields))))
        Draft202012Validator(a["schema"]).validate(result)
        return result
    workers=max(1,min(4,int(os.getenv("GLM_GROUP_CONCURRENCY","2"))))
    with ThreadPoolExecutor(max_workers=workers) as executor:
        merged={}
        for result in executor.map(run,groups):
            merged.update(result)
    return merged
