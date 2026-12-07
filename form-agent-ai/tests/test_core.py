import pytest
from jsonschema import ValidationError
from form_agent.compiler import compile_form, messages_for
from form_agent.document import from_text, from_glm_ocr, mock_extract
from form_agent.validation import validate_draft
from form_agent.graph import graph

FIELDS = [{"code": "wbc", "label": "白细胞", "type": "decimal", "aliases": ["WBC"], "unit": "10^9/L"}]
BLOCKS = from_text("WBC: 6.25 10^9/L")

def test_compiler():
    a = compile_form(FIELDS)
    assert a["schema"]["required"] == ["wbc"]
    assert messages_for(a, BLOCKS) == messages_for(a, BLOCKS)

def test_duplicate_rejected():
    with pytest.raises(ValueError):
        compile_form(FIELDS * 2)

def test_graph_mock(monkeypatch):
    monkeypatch.setenv("GLM_MODE", "mock")
    d = graph.invoke({"fields": FIELDS, "blocks": BLOCKS})["draft"]["wbc"]
    assert d["rawValue"] == "6.25" and d["issues"] == [] and d["reviewStatus"] == "PENDING"

def test_extra_field_rejected():
    r = mock_extract(FIELDS, BLOCKS)
    r["extra"] = r["wbc"]
    with pytest.raises(ValidationError):
        validate_draft(compile_form(FIELDS), BLOCKS, r)

def test_bad_evidence():
    r = mock_extract(FIELDS, BLOCKS)
    r["wbc"]["rawValue"] = "62.5"
    assert "evidence_mismatch" in validate_draft(compile_form(FIELDS), BLOCKS, r)["wbc"]["issues"]

def test_missing():
    r = mock_extract(FIELDS, from_text("Other: 12"))
    assert r["wbc"]["rawValue"] is None
    assert validate_draft(compile_form(FIELDS), BLOCKS, r)["wbc"]["issues"]

def test_ocr_adapter():
    blocks = from_glm_ocr({"layout_details": [[{"content": "WBC 6.25", "bbox_2d": [1,2,3,4]}]]})
    assert blocks[0]["page"] == 1 and blocks[0]["bbox"] == [1,2,3,4]
