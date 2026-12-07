import re

def from_text(text):
    return [{"id": f"b{i:04}", "page": 1, "text": line.strip(), "bbox": None}
            for i, line in enumerate(text.splitlines(), 1) if line.strip()]

def from_glm_ocr(payload):
    # Preserve layout blocks if supplied. Coordinates need provider-specific calibration.
    blocks = []
    for page_no, page in enumerate(payload.get("layout_details") or [], 1):
        entries = page if isinstance(page, list) else []
        for entry in entries:
            if not isinstance(entry, dict):
                continue
            content = entry.get("content")
            if isinstance(content, str) and content.strip():
                blocks.append({"id": f"p{page_no}b{len(blocks)+1}", "page": page_no,
                               "text": content, "bbox": entry.get("bbox_2d")})
    if blocks:
        return blocks
    markdown = payload.get("md_results")
    if isinstance(markdown, str) and markdown.strip():
        # No reliable page or coordinate mapping in fallback.
        return [{"id": "ocr_fallback", "page": None, "text": markdown, "bbox": None}]
    raise ValueError("No usable OCR evidence")

def mock_extract(fields, blocks):
    # Intentionally simple deterministic demo: only label/alias followed by colon.
    result = {}
    for field in fields:
        if field.get("type")=="table":
            rows=[]
            # Explicit synthetic row format: tableCode|columnCode=value|columnCode=value
            for block in blocks:
                parts=block["text"].split("|")
                if parts[0].strip()!=field["code"]: continue
                pairs=dict(p.split("=",1) for p in parts[1:] if "=" in p)
                row={}
                for child in field["children"]:
                    value=pairs.get(child["code"],"").strip()
                    row[child["code"]]={"status":"found" if value else "missing","rawValue":value or None,"rawUnit":child.get("unit") if value else None,"evidenceBlockIds":[block["id"]] if value else []}
                rows.append(row)
            result[field["code"]]=rows
            continue
        found = {"status": "missing", "rawValue": None, "rawUnit": None, "evidenceBlockIds": []}
        for block in blocks:
            for label in [field["label"], *field.get("aliases", [])]:
                match = re.match(r"^" + re.escape(label) + r"\s*[:：]\s*(\S+)(?:\s+(\S+))?$", block["text"], re.I)
                if match:
                    found = {"status": "found", "rawValue": match.group(1), "rawUnit": match.group(2),
                             "evidenceBlockIds": [block["id"]]}
                    break
            if found["status"] == "found":
                break
        result[field["code"]] = found
    return result
