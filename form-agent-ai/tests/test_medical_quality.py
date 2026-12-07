import base64,io,pytest
from PIL import Image
from form_agent.document import from_text
from form_agent.medical import analyze
from form_agent.medical_layout import reconstruct,page_groups
from form_agent.medical_review import render,crop,review,CropRequest
from fastapi import HTTPException

def fixture():
    im=Image.new("RGB",(100,80),"white")
    b=io.BytesIO();im.save(b,format="PNG")
    return "data:image/png;base64,"+base64.b64encode(b.getvalue()).decode()

def test_crop_and_pdf_render():
    image,count=render(fixture(),1)
    assert count==1 and crop(image,[.1,.25,.6,.75]).size==(50,40)
    with pytest.raises(ValueError):crop(image,[.9,.1,.2,.8])
    with pytest.raises(ValueError):crop(image,[0,0,2,1])
    with pytest.raises(ValueError):render(fixture(),2)
    b=io.BytesIO();Image.new("RGB",(100,100)).save(b,format="PDF")
    page,count=render("data:application/pdf;base64,"+base64.b64encode(b.getvalue()).decode(),1)
    assert count==1 and page.width>0

def test_table_headers_and_page_boundary():
    blocks=[{"id":"b1","page":1,"text":"| 项目 | 参考范围 | 结果 | 单位 |\n| --- | --- | --- | --- |\n| CREA | 0.6-1.2 | 1.3 | mg/dL |"},
            {"id":"b2","page":2,"text":"| CREA | 0.6-1.2 | 1.4 | mg/dL |"}]
    rows,issues=reconstruct(blocks,"serum")
    assert not issues and len(rows)==1 and rows[0]["rawValue"]=="1.3"
    assert rows[0]["tableRow"]["columns"]["rawValue"]==2

def test_page_split_unverified():
    groups=page_groups([{"id":"x","page":1,"text":"检验报告\nSubject: S01\nReport: R01\nCollected: 2026-12-01T08:30:00"},
                        {"id":"y","page":2,"text":"出院记录"}])
    assert len(groups)==2 and groups[1]["requiresReview"] and not groups[1]["identityComplete"]

def test_cloud_gate(monkeypatch):
    monkeypatch.setenv("GLM_MODE","mock")
    with pytest.raises(HTTPException) as ex:review(CropRequest(source=fixture(),page=1,roi=[0,0,1,1],fieldName="CREA",confirmed=True))
    assert ex.value.status_code==403


def test_markdown_text_blocks():
    blocks=from_text("检验报告\nSubject: S01\nReport: R001\nCollected: 2026-12-01T08:30:00\nSpecimen: serum\n| 项目 | 参考范围 | 结果 | 单位 |\n| --- | --- | --- | --- |\n| CREA | 0.6-1.2 | 1.2 | mg/dL |")
    report=analyze(blocks,"S01")
    assert report["observations"][0]["rawValue"]=="1.2"
    assert report["observations"][0]["normalized"]["value"]=="106.08"


def test_flat_html_and_spans():
    from form_agent.medical_layout import reconstruct_html
    text="<table><tr><th>项目</th><th>结果</th><th>单位</th></tr><tr><td>CREA</td><td>1.2</td><td>mg/dL</td></tr></table>"
    rows,issues=reconstruct_html([{"id":"b1","text":text}],"serum")
    assert not issues and rows[0]["rawValue"]=="1.2"
    rows,issues=reconstruct_html([{"id":"b1","text":text.replace("<td>CREA","<td rowspan='2'>CREA")}],"serum")
    assert not rows and issues

def test_pdf_split():
    from form_agent.medical_review import split_pdf
    b=io.BytesIO();im=Image.new("RGB",(100,100));im.save(b,format="PDF",save_all=True,append_images=[im])
    source="data:application/pdf;base64,"+base64.b64encode(b.getvalue()).decode()
    parts=split_pdf(source,[[1],[2]])
    assert len(parts)==2 and all(render(p["imageDataUri"],1)[1]==1 for p in parts)
    with pytest.raises(ValueError):split_pdf(source,[[1],[1]])


def test_maas_bbox_candidate():
    from form_agent.document import from_glm_ocr
    payload={"data_info":{"pages":[{"width":2000,"height":3000}]},"layout_details":[[{"content":"CREA","bbox_2d":[200,300,1000,600]}]]}
    assert from_glm_ocr(payload)[0]["bboxHint"]["roi"]==[.1,.1,.5,.2]
    payload["data_info"]={}
    assert from_glm_ocr(payload)[0]["bboxHint"] is None


def test_explicit_grouped_header_only():
    from form_agent.medical_layout import reconstruct_html
    text="<table><tr><th colspan='3'>检验结果</th></tr><tr><th>项目</th><th>结果</th><th>单位</th></tr><tr><td>CREA</td><td>1.2</td><td>mg/dL</td></tr></table>"
    rows,issues=reconstruct_html([{"id":"b","text":text}],"serum")
    assert not issues and rows[0]["rawValue"]=="1.2"
    rows,issues=reconstruct_html([{"id":"b","text":text.replace("<td>CREA","<td colspan='2'>CREA")}],"serum")
    assert not rows and issues
