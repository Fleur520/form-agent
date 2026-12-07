from decimal import Decimal, InvalidOperation
import re
from jsonschema import Draft202012Validator

def validate_draft(artifact, blocks, result):
    Draft202012Validator(artifact["schema"]).validate(result)
    by_id = {b["id"]: b["text"] for b in blocks}
    draft = {}
    for field in artifact["fields"]:
        code = field["code"]
        row = result[code]
        if field.get("type")=="table":
            from .compiler import compile_form
            child_artifact=compile_form(field["children"])
            checked=[]
            for record in row:
                cells=validate_draft(child_artifact,blocks,record)
                for child in field["children"]:
                    cell=cells[child["code"]]
                    if cell["status"]=="found":
                        # Table row association needs human verification; labels may be in a separate header.
                        cell["issues"].append("verify_table_row_association")
                checked.append(cells)
            draft[code]={"rows":checked,"issues":["verify_table_rows"],"reviewStatus":"PENDING"}
            continue
        issues = []
        raw = row["rawValue"]
        ids = row["evidenceBlockIds"]
        if row["status"] != "found":
            issues.append("missing_or_uncertain")
            if raw is not None or row["rawUnit"] is not None:
                issues.append("unexpected_value")
        else:
            if not raw or not ids or any(i not in by_id for i in ids):
                issues.append("missing_or_invalid_evidence")
            else:
                labels = [field["label"], *field.get("aliases", [])]
                # Basic same-block check only, not proof of row/column semantics.
                matches = [by_id[i] for i in ids if re.search(r"(?<![\w.])" + re.escape(raw) + r"(?![\w.])", by_id[i])]
                if not any(any(label.casefold() in t.casefold() for label in labels) for t in matches):
                    issues.append("evidence_mismatch")
            if field["type"] in ("decimal", "integer"):
                try:
                    n = Decimal(raw or "")
                    if not n.is_finite() or (field["type"] == "integer" and n != n.to_integral_value()):
                        issues.append("invalid_number")
                except InvalidOperation:
                    issues.append("invalid_number")
            if field.get("unit") and field["unit"] != row["rawUnit"]:
                issues.append("unit_mismatch")
        if row["status"] == "found" and any(term.casefold() in by_id.get(i,"").casefold() for term in field.get("excludeKeywords",[]) for i in ids):
            issues.append("excluded_keyword_in_evidence")
        draft[code] = {**row, "issues": issues, "reviewStatus": "PENDING"}
    return draft
