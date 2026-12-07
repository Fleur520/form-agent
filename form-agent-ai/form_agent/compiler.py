import copy
import hashlib
import json
import re
from functools import lru_cache
from jsonschema import Draft202012Validator
from .templates import SYSTEM, PROMPT_VERSION

def canonical(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))

@lru_cache(maxsize=256)
def _compile(serialized, version):
    config = json.loads(serialized)
    fields = config["fields"]
    codes = [f["code"] for f in fields]
    if not codes or len(codes) != len(set(codes)):
        raise ValueError("Empty or duplicate field codes")
    if any(not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]{0,63}", c) for c in codes):
        raise ValueError("Invalid field code")
    item = {
        "type": "object", "additionalProperties": False,
        "required": ["status", "rawValue", "rawUnit", "evidenceBlockIds"],
        "properties": {
            "status": {"enum": ["found", "missing", "uncertain"]},
            "rawValue": {"type": ["string", "null"]},
            "rawUnit": {"type": ["string", "null"]},
            "evidenceBlockIds": {"type": "array", "items": {"type": "string"}, "uniqueItems": True}
        },
        "allOf": [
            {"if": {"properties": {"status": {"const": "found"}}},
             "then": {"properties": {"rawValue": {"type": "string", "minLength": 1}, "evidenceBlockIds": {"minItems": 1}}},
             "else": {"properties": {"rawValue": {"type": "null"}, "rawUnit": {"type": "null"}}}}
        ]
    }
    def field_schema(field):
        if field.get("type") != "table":
            return {"$ref":"#/$defs/field"}
        children=field.get("children") or []
        child_codes=[x["code"] for x in children]
        if not children or len(children)>12 or len(set(child_codes))!=len(children) or any(not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]{0,63}", k) for k in child_codes) or any(x.get("type")=="table" for x in children):
            raise ValueError("Invalid table columns")
        return {"type":"array","maxItems":100,"items":{"type":"object","required":child_codes,"additionalProperties":False,"properties":{k:{"$ref":"#/$defs/field"} for k in child_codes}}}
    schema = {"type":"object","properties":{field["code"]:field_schema(field) for field in fields},
              "required":codes,"additionalProperties":False,"$defs":{"field":item}}
    Draft202012Validator.check_schema(schema)
    return {**config,"schema":schema,"promptVersion":version,
            "artifactHash":hashlib.sha256((version+"\n"+serialized).encode()).hexdigest()}

def compile_form(fields, domain="", extraction_rules=""):
    return copy.deepcopy(_compile(canonical({"fields":fields,"domain":domain,"extractionRules":extraction_rules}), PROMPT_VERSION))

def messages_for(artifact, blocks):
    return [
        {"role":"system","content":SYSTEM},
        {"role":"user","content":canonical({
            "fieldDefinitions":artifact["fields"],"domain":artifact["domain"],
            "extractionRules":artifact["extractionRules"],"outputSchema":artifact["schema"],
            "documentEvidence":[{"id":b["id"],"page":b.get("page"),"text":b["text"]} for b in blocks]
        })}
    ]
