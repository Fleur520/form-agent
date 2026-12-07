from form_agent.medical import normalize,parse_value,analyze
from form_agent.document import from_text
from form_agent.medical_api import extract_medical,MedicalRequest
from fastapi import HTTPException
import pytest

SAMPLE="检验报告\nSubject: DEMO01\nReport: LAB001\nCollected: 2026-12-01T08:30:00\nSpecimen: serum\nCREA | 1.2 | mg/dL | 0.6-1.2 | H | serum\neGFR | >90 | mL/min/1.73m² | | | serum"

def test_comparator_and_conversion():
    x=normalize("CREA",">1.2","mg/dL","serum")
    assert x["normalized"]["value"]=="106.08"
    assert x["normalized"]["comparator"]==">"
    assert normalize("CREA","1.2","mg/dL","unknown")["conceptCode"] is None
    assert normalize("CREA","1.2","mg/dL","urine")["conceptCode"]=="CREATININE_URINE"

def test_medical_types():
    assert parse_value("<0.01")=={"kind":"quantity","comparator":"<","value":"0.01"}
    assert parse_value("阴性")["value"]=="negative"
    assert parse_value("未查")["reason"]=="not_performed"
    assert parse_value("++")["kind"]=="semiquantitative"
    assert parse_value("120/80")["kind"]=="blood_pressure"

def test_report_identity_and_evidence():
    result=analyze(from_text(SAMPLE),"DEMO01")
    assert result["issues"]==[]
    assert result["observations"][0]["normalized"]["value"]=="106.08"
    assert result["observations"][1]["normalized"]["comparator"]==">"
    assert result["observations"][0]["rowId"]!=result["observations"][1]["rowId"]
    assert "subject_unverified_or_mismatch" in analyze(from_text(SAMPLE),"OTHER")["issues"]
    assert "subject_unverified_or_mismatch" in analyze(from_text(SAMPLE+"\nSubject: OTHER"),"DEMO01")["issues"]

def test_privacy(monkeypatch):
    monkeypatch.setenv("GLM_MODE","mock")
    with pytest.raises(HTTPException) as ex:extract_medical(MedicalRequest(subjectCode="DEMO01",documentText=SAMPLE))
    assert ex.value.status_code==403
    with pytest.raises(HTTPException):extract_medical(MedicalRequest(subjectCode="DEMO01",documentText="姓名: Demo",syntheticConfirmed=True))
    monkeypatch.setenv("GLM_MODE","live")
    monkeypatch.delenv("MEDICAL_SYNTHETIC_CLOUD_ALLOWED",raising=False)
    with pytest.raises(HTTPException) as ex:extract_medical(MedicalRequest(subjectCode="DEMO01",documentText=SAMPLE,syntheticConfirmed=True))
    assert ex.value.status_code==403

def test_mixed_and_wrong_unit():
    assert analyze(from_text(SAMPLE+"\n出院记录"),"DEMO01")["documentType"]=="mixed"
    assert "unknown_or_incompatible_unit" in normalize("K","4","mg/dL","serum")["issues"]
