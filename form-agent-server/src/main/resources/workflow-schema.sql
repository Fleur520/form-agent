-- Additive, repeatable development schema. No data destruction.
CREATE TABLE IF NOT EXISTS form_version (
  id uuid PRIMARY KEY,
  form_key varchar(100) NOT NULL,
  version integer NOT NULL CHECK (version > 0),
  schema_json jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(form_key, version)
);
CREATE TABLE IF NOT EXISTS extraction_task (
  id uuid PRIMARY KEY,
  form_version_id uuid NOT NULL REFERENCES form_version(id),
  idempotency_key varchar(128) NOT NULL UNIQUE,
  status varchar(24) NOT NULL CHECK(status IN ('PENDING','RUNNING','REVIEW','FAILED','COMPLETED')),
  input_json jsonb NOT NULL,
  result_json jsonb,
  lease_until timestamptz,
  fence bigint NOT NULL DEFAULT 0,
  attempts integer NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE extraction_task ADD COLUMN IF NOT EXISTS review_json jsonb;
CREATE INDEX IF NOT EXISTS idx_task_status ON extraction_task(status, created_at);
