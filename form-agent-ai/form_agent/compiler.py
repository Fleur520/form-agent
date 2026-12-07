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
    schema = {"type":"object","properties":{c:{"$ref":"#/$defs/field"} for c in codes},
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
