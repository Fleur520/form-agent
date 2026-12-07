import pytest
from jsonschema import ValidationError, Draft202012Validator
from form_agent.compiler import compile_form, messages_for
from form_agent.planner import group_fields
from form_agent.ocr_cache import parse_cached
from form_agent.main import CopilotRequest, copilot, preview, PreviewRequest

FIELDS=[{"code":"wbc","label":"WBC","type":"decimal","aliases":[],"group":""}]
def test_artifact_deterministic_and_isolated():
    a=compile_form(FIELDS)
    b=compile_form(FIELDS)
    assert a["artifactHash"]==b["artifactHash"]
    a["fields"][0]["label"]="changed"
    assert compile_form(FIELDS)["fields"][0]["label"]=="WBC"
    assert compile_form(FIELDS,"medical")["artifactHash"]!=b["artifactHash"]
    assert "$defs" in b["schema"]

def test_status_constraints():
    a=compile_form(FIELDS)
    with pytest.raises(ValidationError):
        Draft202012Validator(a["schema"]).validate({"wbc":{"status":"found","rawValue":None,"rawUnit":None,"evidenceBlockIds":[]}})

def test_groups_preserve_dependency():
    fs=[{"code":str(i),"group":"same" if i in (0,12) else ""} for i in range(16)]
    g=group_fields(fs)
    assert [f["code"] for f in g[0]]==["0","12"]
    assert sum(map(len,g))==16

def test_group_too_large():
    with pytest.raises(ValueError):
        group_fields([{"code":str(i),"group":"same"} for i in range(13)])

def test_mock_copilot(monkeypatch):
    monkeypatch.setenv("GLM_MODE","mock")
    r=CopilotRequest(schema={"formKey":"lab","name":"Lab","fields":FIELDS},message="区分标本")
    out=copilot(r)
    assert out["mode"]=="mock" and "区分标本" in out["schema"]["extractionRules"]
    assert r.schema.extractionRules==""
    assert preview(PreviewRequest(schema=r.schema))["artifact"]["artifactHash"]

def test_ocr_cache_copy():
    class Gateway:
        base="https://unit.invalid/"
        calls=0
        def ocr(self, value):
            self.calls+=1
            return {"layout_details":[[{"content":"WBC 6","bbox_2d":[1,2,3,4]}]]}
    gateway=Gateway()
    blocks, hit=parse_cached(gateway,"fake-test-input")
    assert not hit
    blocks[0]["text"]="modified"
    blocks, hit=parse_cached(gateway,"fake-test-input")
    assert hit and gateway.calls==1 and blocks[0]["text"]=="WBC 6"
