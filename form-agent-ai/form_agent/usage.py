"""Best-effort content-free model call telemetry; never retries paid calls."""
import os,uuid
def counts(response):
    usage=response.get("usage") if isinstance(response,dict) else None
    if not isinstance(usage,dict):return (None,None,None)
    def count(*keys):
        for key in keys:
            v=usage.get(key)
            if type(v) is int and 0<=v<2**63:return v
        return None
    return (count("prompt_tokens","input_tokens"),count("completion_tokens","output_tokens"),count("total_tokens"))

def record(endpoint,model,ok,ms,response):
    if not os.getenv("OCR_DB_HOST"):return
    try:
        import psycopg
        with psycopg.connect(host=os.environ["OCR_DB_HOST"],dbname=os.environ["OCR_DB_NAME"],
             user=os.environ["OCR_DB_USER"],password=os.environ["OCR_DB_PASSWORD"],connect_timeout=2,
             options="-c statement_timeout=2000") as conn:
            conn.execute("INSERT INTO model_usage_event(id,endpoint,model,success,duration_ms,input_tokens,output_tokens,total_tokens) VALUES(%s,%s,%s,%s,%s,%s,%s,%s)",
              (uuid.uuid4(),endpoint[:64],str(model)[:128],ok,ms,*counts(response)))
    except Exception:
        # Do not mask a successful paid model response or log sensitive provider exceptions.
        pass
