"""Conservative synthetic-input screening. Not anonymization or clinical DLP."""
import re,unicodedata
PATTERNS=[
 r"(?:身份证(?:号)?|患者姓名|姓名|手机号|联系电话|住址|家庭地址|病案号|住院号|门诊号)\s*[:：]\s*\S+",
 r"\b\d{17}[\dXx]\b",
 r"(?<!\d)1[3-9]\d{9}(?!\d)",
 r"[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}",
 r"(?im)^\s*(?:patient name|full name|phone|address|national id|medical record number)\s*:\s*\S+",
]
def has_identifiers(text):
    text=unicodedata.normalize("NFKC",text or "")
    return any(re.search(p,text,re.I) for p in PATTERNS)
