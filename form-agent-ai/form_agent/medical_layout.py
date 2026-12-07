"""Conservative Markdown table reconstruction. A row inherits a block reference, never an invented cell bbox."""
import re
from html.parser import HTMLParser
from .medical import key

HEADERS={
 "name":{"项目","检验项目","项目名称","item","test","analyte"},
 "rawValue":{"结果","实测值","检验结果","result","value"},
 "rawUnit":{"单位","unit"},
 "reference":{"参考范围","参考区间","参考值","reference","reference range"},
 "flag":{"标记","异常标记","提示","flag"},
 "specimen":{"标本","标本类型","specimen"},
}
SPECIMENS={"血清":"serum","血浆":"plasma","全血":"whole_blood","尿液":"urine","尿":"urine","serum":"serum","plasma":"plasma","whole_blood":"whole_blood","urine":"urine","unknown":"unknown"}

def split(line):
    return [x.strip() for x in line.strip().strip("|").split("|")]

def header_map(cells):
    out={}
    for i,c in enumerate(cells):
        matches=[k for k,aliases in HEADERS.items() if key(c) in {key(a) for a in aliases}]
        if len(matches)!=1 or matches[0] in out:return None
        out[matches[0]]=i
    return out if {"name","rawValue","rawUnit"}<=out.keys() else None

def separator(cells):
    return bool(cells) and all(re.fullmatch(r":?-{3,}:?",c) for c in cells)

def reconstruct(blocks, report_specimen):
    rows=[]; issues=[]; active=None; pending=None; last_page=None; last_id=None
    for b in blocks:
        page=b.get("page")
        # Never inherit a column mapping across a page boundary without a repeated header.
        if page!=last_page:active=None;pending=None
        last_page=page
        lines=b["text"].splitlines()
        for index,line in enumerate(lines):
            if "|" not in line:
                if line.strip():active=None;pending=None
                continue
            cells=split(line)
            h=header_map(cells)
            if h:
                pending=(h,len(cells),b["id"]);active=None;continue
            if separator(cells):
                if pending and len(cells)==pending[1]:
                    active=pending[:2];last_id=pending[2]
                pending=None;continue
            pending=None
            if active is None:continue
            h,n=active
            if len(cells)!=n:
                issues.append("table_column_count_mismatch");active=None;continue
            data={k:cells[i] for k,i in h.items()}
            if not data["name"]:issues.append("empty_table_item");continue
            specimen=SPECIMENS.get(data.get("specimen",report_specimen or ""), "unknown")
            rows.append({"name":data["name"],"rawValue":data["rawValue"],"rawUnit":data["rawUnit"],
                         "reference":data.get("reference",""),"flag":data.get("flag",""),"specimen":specimen,
                         "evidenceBlockIds":list(dict.fromkeys([b["id"],last_id])),
                         "tableRow":{"blockId":b["id"],"lineIndex":index,"columns":h,"cells":cells}})
        # Only consecutive blocks on same page may inherit; free text resets.
    return rows,list(dict.fromkeys(issues))

def page_groups(blocks):
    """Suggest splits, not automatic clinical attribution. Missing page identity stays unresolved."""
    from .medical import classify,metadata
    pages={}
    for b in blocks:
        p=b.get("page")
        if not isinstance(p,int) or p<1:return []
        pages.setdefault(p,[]).append(b)
    groups=[]
    for p,bs in sorted(pages.items()):
        m=metadata(bs)
        identity=(classify(bs),m["subjectCode"]["value"],m["reportCode"]["value"],m["observedAt"]["value"])
        complete=identity[0] not in ("unknown","mixed") and all(identity[1:])
        if complete and groups and groups[-1]["identity"]==list(identity) and groups[-1]["pages"][-1]==p-1:
            groups[-1]["pages"].append(p)
        else:groups.append({"pages":[p],"identity":list(identity),"requiresReview":True,"identityComplete":bool(complete)})
    return groups


class StrictTable(HTMLParser):
    """Flat HTML table only; reject spans, nesting and malformed cells instead of guessing."""
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.tables=[];self.table=None;self.row=None;self.cell=None;self.invalid=False;self.span=1;self.grouped=False
    def handle_starttag(self,tag,attrs):
        if tag=="table":
            if self.table is not None:self.invalid=True;return
            self.table=[];self.grouped=False;return
        if self.table is None:return
        if tag=="tr":
            if self.row is not None:self.invalid=True
            self.row=[]
        elif tag in ("td","th"):
            if self.row is None or self.cell is not None:self.invalid=True;return
            attributes=dict(attrs);self.span=1
            if attributes.get("rowspan","1")!="1":self.invalid=True
            if attributes.get("colspan","1")!="1":
                try:self.span=int(attributes["colspan"])
                except (ValueError,TypeError):self.span=1;self.invalid=True
                # Only explicit grouped first-header cells; body merges remain ambiguous.
                if tag!="th" or self.table or not 2<=self.span<=12:self.invalid=True;self.span=1
                else:self.grouped=True
            self.cell=[]
        elif tag=="br" and self.cell is not None:self.cell.append(" ")
    def handle_data(self,data):
        if self.cell is not None:self.cell.append(data)
    def handle_endtag(self,tag):
        if tag in ("td","th") and self.cell is not None and self.row is not None:
            self.row.extend(["".join(self.cell).strip()]*self.span);self.cell=None;self.span=1
        elif tag=="tr" and self.row is not None and self.table is not None:
            if self.cell is not None:self.invalid=True
            self.table.append(self.row);self.row=None
        elif tag=="table" and self.table is not None:
            if self.row is not None or self.cell is not None:self.invalid=True
            self.tables.append((self.table,self.grouped));self.table=None

def reconstruct_html(blocks,report_specimen):
    rows=[];issues=[]
    for b in blocks:
        if not re.search(r"<table\b",b["text"],re.I):continue
        parser=StrictTable();parser.feed(b["text"]);parser.close()
        if parser.invalid or parser.table is not None:
            issues.append("unsupported_html_table_geometry");continue
        for table,grouped in parser.tables:
            if not table or len(table)>302:issues.append("html_table_size");continue
            header_index=1 if grouped else 0
            if grouped and (len(table)<2 or len(table[0])!=len(table[1])):issues.append("unsupported_html_header");continue
            h=header_map(table[header_index])
            if not h:issues.append("unsupported_html_header");continue
            for index,cells in enumerate(table[header_index+1:],header_index+1):
                if cells==table[header_index]:continue
                if len(cells)!=len(table[header_index]) or not cells[h["name"]]:
                    issues.append("table_column_count_mismatch");continue
                data={k:cells[i] for k,i in h.items()}
                rows.append({"name":data["name"],"rawValue":data["rawValue"],"rawUnit":data["rawUnit"],"reference":data.get("reference",""),"flag":data.get("flag",""),"specimen":SPECIMENS.get(data.get("specimen",report_specimen or ""),"unknown"),"evidenceBlockIds":[b["id"]],"tableRow":{"blockId":b["id"],"lineIndex":index,"columns":h,"cells":cells,"format":"html"}})
    return rows,list(dict.fromkeys(issues))
