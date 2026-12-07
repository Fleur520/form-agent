import base64
import binascii
from typing import Literal
import httpx
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field
from jsonschema import ValidationError
from .document import from_text, from_glm_ocr
from .gateway import GlmGateway
from .graph import graph

app = FastAPI(title="FormAgent AI", version="0.1.0")

class FieldConfig(BaseModel):
    code: str = Field(pattern=r"^[A-Za-z][A-Za-z0-9_]{0,63}$")
    label: str = Field(min_length=1, max_length=200)
    type: Literal["string", "decimal", "integer", "date", "enum"] = "string"
    aliases: list[str] = Field(default_factory=list, max_length=30)
    options: list[str] = Field(default_factory=list, max_length=100)
    description: str = Field(default="", max_length=1000)
    unit: str | None = Field(default=None, max_length=100)
    required: bool = False

class ExtractionRequest(BaseModel):
    fields: list[FieldConfig] = Field(min_length=1, max_length=100)
    document_text: str = Field(default="", max_length=80000)
    image_data_uri: str | None = Field(default=None, max_length=14_000_000)

@app.get("/health")
def health():
    return {"status": "UP", "mode": GlmGateway().mode}

@app.post("/v1/extract")
def extract(request: ExtractionRequest):
    try:
        if request.image_data_uri:
            if request.document_text.strip():
                raise ValueError("Provide either text or image, not both")
            header, sep, encoded = request.image_data_uri.partition(",")
            if not sep or header not in ("data:image/png;base64", "data:image/jpeg;base64", "data:application/pdf;base64"):
                raise ValueError("Only PNG/JPEG/PDF data URI supported")
            try:
                data = base64.b64decode(encoded, validate=True)
            except binascii.Error as exc:
                raise ValueError("Invalid base64") from exc
            if len(data) > 10_000_000 or not data:
                raise ValueError("Invalid image size")
            if header.startswith("data:image/png") and not data.startswith(b"\x89PNG\r\n\x1a\n"):
                raise ValueError("Invalid PNG signature")
            if header.startswith("data:image/jpeg") and not data.startswith(b"\xff\xd8\xff"):
                raise ValueError("Invalid JPEG signature")
            if header.startswith("data:application/pdf") and not data.startswith(b"%PDF-"):
                raise ValueError("Invalid PDF signature")
            if GlmGateway().mode != "live":
                raise ValueError("Image OCR requires live mode; use demo text in mock mode")
            blocks = from_glm_ocr(GlmGateway().ocr(request.image_data_uri))
        else:
            blocks = from_text(request.document_text)
        if not blocks:
            raise ValueError("Empty document evidence")
        state = graph.invoke({"fields": [f.model_dump() for f in request.fields], "blocks": blocks})
        return {"mode": GlmGateway().mode, "draft": state["draft"], "evidence": blocks}
    except (ValueError, ValidationError):
        raise HTTPException(422, "Invalid input or extraction result; manual review required") from None
    except (httpx.HTTPError, KeyError, IndexError):
        raise HTTPException(502, "GLM upstream request failed") from None
