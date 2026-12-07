import os
import base64
import binascii
from .ocr_cache import parse_cached
import re
from fastapi import APIRouter, HTTPException
from pydantic import BaseModel, Field
from .medical import analyze,dictionary,VERSION
from .document import from_text
from .gateway import GlmGateway
from jsonschema import ValidationError
import httpx

router=APIRouter(prefix="/v1/medical")
from .medical_review import router as review_router
router.include_router(review_router, prefix="")
class MedicalRequest(BaseModel):
    subjectCode: str=Field(pattern=r"^[A-Za-z0-9_-]{1,64}$")
    documentText: str=Field(default='',max_length=80000)
    imageDataUri: str=Field(default='',max_length=14_000_000)
    syntheticConfirmed: bool=False

@router.get("/dictionary")
def concepts():return {"version":VERSION,"concepts":dictionary()}

@router.post("/analyze")
def extract_medical(request:MedicalRequest):
    # Synthetic data only; no claim of automatic de-identification.
    if not request.syntheticConfirmed:raise HTTPException(403,"Synthetic data confirmation required")
    mode=GlmGateway().mode
    if mode=="live" and os.getenv("MEDICAL_SYNTHETIC_CLOUD_ALLOWED","false").lower()!="true":
        raise HTTPException(403,"Medical cloud calls disabled")
    # Conservative reject obvious identifiers; not a sufficient de-identification algorithm.
    if re.search(r"(?:身份证|身份证号|患者姓名|姓名|手机号|联系电话)\s*[:：]\s*\S+|\b\d{17}[\dXx]\b",request.documentText):
        raise HTTPException(403,"Potential identifying data; use synthetic samples only")
    try:
        if bool(request.documentText.strip())==bool(request.imageDataUri):
            raise ValueError("Exactly one source required")
        if request.imageDataUri:
            if mode!="live":raise ValueError("Image requires explicit live OCR")
            header,sep,encoded=request.imageDataUri.partition(",")
            signatures={"data:image/png;base64":b"\x89PNG\r\n\x1a\n","data:image/jpeg;base64":b"\xff\xd8\xff","data:application/pdf;base64":b"%PDF-"}
            if not sep or header not in signatures:raise ValueError("Unsupported file")
            data=base64.b64decode(encoded,validate=True)
            if len(data)>10_000_000 or not data.startswith(signatures[header]):raise ValueError("Invalid file")
            blocks,_=parse_cached(GlmGateway(),request.imageDataUri)
            # This happens AFTER OCR transmission; operator must confirm synthetic source before upload.
            if re.search(r"(?:身份证|患者姓名|姓名|手机号|联系电话)\s*[:：]\s*\S+|\b\d{17}[\dXx]\b","\n".join(b["text"] for b in blocks)):
                raise HTTPException(403,"Potential identifiers in OCR result")
        else:blocks=from_text(request.documentText)
        return analyze(blocks,request.subjectCode,mode)
    except (ValueError,ValidationError,binascii.Error):raise HTTPException(422,"Medical extraction requires review") from None
    except (httpx.HTTPError,KeyError,IndexError):raise HTTPException(502,"Medical model request failed") from None
