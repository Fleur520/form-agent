from form_agent.compiler import compile_form
from form_agent.document import from_text,mock_extract
from form_agent.validation import validate_draft
from jsonschema import Draft202012Validator, ValidationError
import pytest

FIELDS=[{"code":"meds","label":"Medications","type":"table","children":[
    {"code":"drug","label":"Drug","type":"string"},
    {"code":"dose","label":"Dose","type":"decimal","unit":"mg"}]}]

def test_repeated_table_rows():
    a=compile_form(FIELDS)
    blocks=from_text("meds|drug=A|dose=5\nmeds|drug=B|dose=10")
    raw=mock_extract(FIELDS,blocks)
    draft=validate_draft(a,blocks,raw)
    assert len(draft["meds"]["rows"])==2
    assert draft["meds"]["rows"][1]["dose"]["rawValue"]=="10"
    assert draft["meds"]["rows"][0]["drug"]["evidenceBlockIds"]!=draft["meds"]["rows"][1]["drug"]["evidenceBlockIds"]

def test_table_invalid_shape():
    a=compile_form(FIELDS)
    with pytest.raises(ValidationError):
        Draft202012Validator(a["schema"]).validate({"meds":{}})
