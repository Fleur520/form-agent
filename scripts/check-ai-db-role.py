"""Verify provisioned AI credentials in isolated deployment; never prints credentials."""
import os,subprocess
role=os.environ["AI_DB_USER"]
if not role.startswith("formagent_ai_"):raise SystemExit("Dedicated AI role required")
# Run psql inside postgres service over TCP with inherited environment.
cmd=["docker","compose","exec","-T","-e","AI_DB_USER","-e","AI_DB_PASSWORD","postgres","sh","-c",
     'export PGPASSWORD="$AI_DB_PASSWORD"; exec psql -X -v ON_ERROR_STOP=1 -h 127.0.0.1 -U "$AI_DB_USER" -d "$POSTGRES_DB" -Atc "$1"',"sh"]
def sql(q,ok=True):
    r=subprocess.run(cmd+[q],capture_output=True,text=True)
    assert (r.returncode==0)==ok,"Unexpected database permission result"
    return r.stdout.strip()
assert sql("SELECT current_user")==role
assert sql("SELECT rolsuper OR rolbypassrls OR rolcreaterole FROM pg_roles WHERE rolname=current_user")=="f"
sql("SELECT count(*) FROM public.ocr_checkpoint")
sql("BEGIN; INSERT INTO public.model_usage_event(id,endpoint,model,success,duration_ms) VALUES(gen_random_uuid(),'test','mock',true,0); ROLLBACK;")
for table in ("medical_report","medical_subject","medical_project","document_blob","medical_account","model_usage_event"):
    sql("SELECT count(*) FROM public."+table,False)
print("PASS: AI database role has bounded cache/telemetry privileges and no medical table read access")
