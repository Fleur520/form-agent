"""CI-only: real MinIO and legacy source migration; no paid model calls."""
import os,json,uuid,base64,hashlib,subprocess,urllib.request,urllib.error
if os.getenv("GITHUB_ACTIONS")!="true" or os.getenv("GLM_MODE")!="mock":raise SystemExit("Isolated mock CI only")
AUTH="Basic "+base64.b64encode(("admin:"+os.environ["FORMAGENT_ADMIN_PASSWORD"]).encode()).decode()
def api(path,body=None,expected=200):
    req=urllib.request.Request("http://localhost:8081/api"+path,data=json.dumps(body).encode() if body is not None else None,headers={"Authorization":AUTH,"Content-Type":"application/json"})
    try:
        with urllib.request.urlopen(req,timeout=60) as r:code,data=r.status,r.read()
    except urllib.error.HTTPError as e:code,data=e.code,e.read()
    assert code==expected,(path,code,data[:200])
    return json.loads(data)
def sql(q):
    p=subprocess.run(["docker","compose","exec","-T","postgres","sh","-c",'exec psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'],input=q,text=True,capture_output=True,check=True)
    return p.stdout.strip()
assert api("/admin/storage")["backend"]=="minio"
# Round trip a real PNG through general task source storage; mock extraction may reject the image.
png="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a/3sAAAAASUVORK5CYII="
h=hashlib.sha256(png.encode()).hexdigest()
schema={"formKey":"storage_"+uuid.uuid4().hex,"name":"Synthetic storage","fields":[{"code":"value","label":"Value","type":"string"}]}
form=api("/forms/publish",schema)
task=api("/tasks",{"taskId":str(uuid.uuid4()),"formVersionId":form["id"],"imageDataUri":png})
assert api("/tasks/"+task["id"])["input"]["imageDataUri"]==png
assert sql(f"SELECT count(*) FROM document_blob WHERE sha256='{h}' AND object_key IS NOT NULL AND content IS NULL AND media_type='image/png'")== "1"
# Confirm the private bucket cannot be read without credentials from internal network.
key="sha256/"+h[:2]+"/"+h
subprocess.run(["docker","compose","exec","-T","ai","python","-c",f"import urllib.request,urllib.error\ntry: urllib.request.urlopen('http://minio:9000/formagent-documents/{key}',timeout=5)\nexcept urllib.error.HTTPError as e: assert e.code in (403,401)\nelse: raise AssertionError('Public object')"],check=True)
legacy="Synthetic legacy "+uuid.uuid4().hex
lh=hashlib.sha256(legacy.encode()).hexdigest()
sql(f"INSERT INTO document_blob(sha256,content) VALUES('{lh}','{legacy}')")
api("/admin/storage/migrate",{"confirmed":False},400)
r=api("/admin/storage/migrate",{"confirmed":True,"limit":50})
assert r["migrated"]>=1
assert sql(f"SELECT count(*) FROM document_blob WHERE sha256='{lh}' AND object_key IS NOT NULL AND content IS NULL")== "1"
print("PASS: real MinIO binary round-trip, private bucket, explicit legacy migration")
