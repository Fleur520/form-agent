"""Create explicitly synthetic ASCII PNG/PDF fixtures for paid OCR evaluation."""
import argparse,json
from pathlib import Path
from PIL import Image,ImageDraw,ImageFont
p=argparse.ArgumentParser();p.add_argument("directory",type=Path);a=p.parse_args()
a.directory.mkdir(parents=True,exist_ok=True)
rows=[]
for i,(value,ext) in enumerate([("1.2","png"),("1.5","pdf"),("0.8","png")],1):
    from decimal import Decimal
    subject=f"DEMO{i:02}"
    image=Image.new("RGB",(1240,900),"white");d=ImageDraw.Draw(image)
    font=ImageFont.load_default(size=30)
    lines=["LAB REPORT","SYNTHETIC SOFTWARE TEST - NOT A PATIENT RECORD",f"Subject: {subject}",f"Report: R{i:03}","Collected: 2026-12-01T08:30:00","Specimen: serum","","Item       Result       Unit       Reference","CREA       "+value+"         mg/dL      0.6-1.2"]
    for y,line in enumerate(lines):d.text((60,50+y*72),line,font=font,fill="black")
    name=f"synthetic-{i:02}.{ext}";image.save(a.directory/name)
    rows.append({"id":f"fixture-{i}","subjectCode":subject if i!=3 else "OTHER","file":name,"expected":[{"conceptCode":"CREATININE_SERUM","value":str(Decimal(value)*Decimal("88.4")),"unit":"μmol/L","comparator":"="}],"expectedIdentityBlock":i==3})
(a.directory/"manifest.jsonl").write_text("\n".join(json.dumps(r,ensure_ascii=False) for r in rows)+"\n",encoding="utf-8")
print("Created 3 synthetic fixtures and manifest; no model calls")
