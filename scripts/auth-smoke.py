"""Run only against an isolated auth-enabled mock deployment."""
import os,base64,json,urllib.request,urllib.error,uuid
BASE="http://localhost:8081/api"
def request(path,role=None,body=None,expected=200):
    headers={"Content-Type":"application/json"}
    if role:
        password=os.environ["FORMAGENT_"+role.upper()+"_PASSWORD"]
        headers["Authorization"]="Basic "+base64.b64encode((role+":"+password).encode()).decode()
    req=urllib.request.Request(BASE+path,data=json.dumps(body).encode() if body is not None else None,headers=headers)
    try:
        with urllib.request.urlopen(req,timeout=15) as res:code,data=res.status,res.read()
    except urllib.error.HTTPError as exc:code,data=exc.code,exc.read()
    assert code==expected,(path,role,code)
    return data
request("/forms",expected=401)
request("/forms","viewer")
schema={"formKey":"auth_"+uuid.uuid4().hex,"name":"Auth smoke","fields":[{"code":"test","label":"Test","type":"string"}]}
request("/forms/publish","viewer",schema,403)
request("/forms/publish","collector",schema,403)
request("/forms/publish","designer",schema)
request("/admin/audit","reviewer",expected=403)
audit=json.loads(request("/admin/audit","admin"))
assert any(a["actor"]=="designer" and a["route"]=="/api/forms/publish" and a["status"]==200 for a in audit)
print("PASS: HTTP authentication, role boundaries and audit")
