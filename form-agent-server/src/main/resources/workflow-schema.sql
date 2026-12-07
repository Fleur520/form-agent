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

-- v0.4 additive upgrade (works with existing volumes).
CREATE TABLE IF NOT EXISTS form_copilot_session (
    id uuid PRIMARY KEY,
    revision bigint NOT NULL DEFAULT 0,
    history_json jsonb NOT NULL DEFAULT '[]'::jsonb,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS form_copilot_proposal (
    id uuid PRIMARY KEY,
    session_id uuid NOT NULL REFERENCES form_copilot_session(id),
    base_json jsonb NOT NULL,
    proposed_json jsonb NOT NULL,
    status varchar(20) NOT NULL CHECK(status IN ('PENDING','APPLIED','REJECTED')),
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_task_lease ON extraction_task(status, lease_until);

CREATE TABLE IF NOT EXISTS vision_review (
  id uuid PRIMARY KEY,
  task_id uuid NOT NULL REFERENCES extraction_task(id),
  field_code varchar(64) NOT NULL,
  suggestion_json jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_vision_task ON vision_review(task_id,created_at);

-- V1.0 RC: additive workspace governance and source storage.
CREATE TABLE IF NOT EXISTS form_draft (
  id uuid PRIMARY KEY, revision bigint NOT NULL DEFAULT 1,
  schema_json jsonb NOT NULL, updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS document_blob (
  sha256 varchar(64) PRIMARY KEY, content text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS access_audit (
  id bigserial PRIMARY KEY, actor varchar(80) NOT NULL, method varchar(12) NOT NULL,
  route varchar(200) NOT NULL, status integer NOT NULL, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_audit_created ON access_audit(created_at DESC);
CREATE TABLE IF NOT EXISTS ocr_checkpoint (
  cache_key varchar(64) PRIMARY KEY, blocks_json jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS task_result_checkpoint (
  task_id uuid NOT NULL REFERENCES extraction_task(id),
  fence bigint NOT NULL,
  artifact_version varchar(80) NOT NULL,
  result_json jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(task_id,fence)
);

-- Medical Core: synthetic research workspace. All changes additive.
CREATE TABLE IF NOT EXISTS medical_project (
 id uuid PRIMARY KEY, code varchar(64) UNIQUE NOT NULL, name varchar(200) NOT NULL
);
CREATE TABLE IF NOT EXISTS medical_center (
 id uuid PRIMARY KEY, project_id uuid NOT NULL REFERENCES medical_project(id),
 code varchar(64) NOT NULL, UNIQUE(project_id,code)
);
CREATE TABLE IF NOT EXISTS medical_subject (
 id uuid PRIMARY KEY, center_id uuid NOT NULL REFERENCES medical_center(id),
 code varchar(64) NOT NULL, UNIQUE(center_id,code)
);
CREATE TABLE IF NOT EXISTS medical_report (
 id uuid PRIMARY KEY, subject_id uuid NOT NULL REFERENCES medical_subject(id),
 report_code varchar(128), observed_at varchar(80), source_hash varchar(64) NOT NULL,
 status varchar(16) NOT NULL CHECK(status IN ('REVIEW','APPROVED')),
 analysis_json jsonb NOT NULL, review_json jsonb,
 created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(subject_id,source_hash)
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_medical_approved_report ON medical_report(subject_id,report_code) WHERE status='APPROVED';
CREATE INDEX IF NOT EXISTS idx_medical_subject_timeline ON medical_report(subject_id,observed_at);

ALTER TABLE medical_report ADD COLUMN IF NOT EXISTS source_blob_sha varchar(64) REFERENCES document_blob(sha256);

-- Medical P0.2: explicit visits, immutable CRF materializations and durable batch queue.
CREATE TABLE IF NOT EXISTS medical_visit (
 id uuid PRIMARY KEY, subject_id uuid NOT NULL REFERENCES medical_subject(id),
 code varchar(64) NOT NULL, anchor_at timestamp NOT NULL,
 UNIQUE(subject_id,code)
);
CREATE TABLE IF NOT EXISTS medical_crf (
 id uuid PRIMARY KEY, visit_id uuid NOT NULL REFERENCES medical_visit(id),
 form_version_id uuid NOT NULL REFERENCES form_version(id),
 snapshot jsonb NOT NULL, status varchar(16) NOT NULL CHECK(status IN ('REVIEW','APPROVED')),
 created_at timestamptz NOT NULL DEFAULT now(), approved_at timestamptz,
 UNIQUE(visit_id,form_version_id)
);
CREATE TABLE IF NOT EXISTS medical_batch (
 id uuid PRIMARY KEY, subject_id uuid NOT NULL REFERENCES medical_subject(id),
 created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS medical_batch_item (
 id uuid PRIMARY KEY, batch_id uuid NOT NULL REFERENCES medical_batch(id),
 source_json jsonb NOT NULL, status varchar(16) NOT NULL CHECK(status IN ('PENDING','RUNNING','DONE','FAILED')),
 report_id uuid REFERENCES medical_report(id), lease_until timestamptz, fence bigint NOT NULL DEFAULT 0,
 error varchar(200), created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_med_batch_queue ON medical_batch_item(status,created_at);

ALTER TABLE medical_batch_item ADD COLUMN IF NOT EXISTS ordinal integer NOT NULL DEFAULT 0;

ALTER TABLE medical_report ADD COLUMN IF NOT EXISTS revision bigint NOT NULL DEFAULT 0;
CREATE TABLE IF NOT EXISTS medical_row_correction (
 id uuid PRIMARY KEY, report_id uuid NOT NULL REFERENCES medical_report(id),
 row_id varchar(64) NOT NULL, revision bigint NOT NULL,
 before_json jsonb NOT NULL, after_json jsonb NOT NULL,
 reason varchar(2000) NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(report_id,revision)
);
CREATE TABLE IF NOT EXISTS medical_visual_review (
 id uuid PRIMARY KEY, report_id uuid NOT NULL REFERENCES medical_report(id),
 row_id varchar(64) NOT NULL, result_json jsonb NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS medical_account (
 username varchar(64) PRIMARY KEY,
 role varchar(16) NOT NULL CHECK(role IN ('collector','reviewer','viewer')),
 password_hash varchar(200) NOT NULL, enabled boolean NOT NULL DEFAULT true,
 created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS medical_project_member (
 project_id uuid NOT NULL REFERENCES medical_project(id),
 username varchar(64) NOT NULL REFERENCES medical_account(username),
 PRIMARY KEY(project_id,username)
);
CREATE INDEX IF NOT EXISTS idx_medical_member_user ON medical_project_member(username);

CREATE TABLE IF NOT EXISTS medical_split_lineage (
 batch_id uuid PRIMARY KEY REFERENCES medical_batch(id),
 parent_report_id uuid NOT NULL REFERENCES medical_report(id),
 groups_json jsonb NOT NULL, created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS medical_project_policy (
 project_id uuid PRIMARY KEY REFERENCES medical_project(id),
 cloud_allowed boolean NOT NULL DEFAULT false,
 valid_until timestamptz,
 purpose varchar(200) NOT NULL,
 batch_retention_days integer NOT NULL CHECK(batch_retention_days BETWEEN 1 AND 365),
 updated_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE medical_batch_item ADD COLUMN IF NOT EXISTS source_purged_at timestamptz;
CREATE TABLE IF NOT EXISTS model_usage_event (
 id uuid PRIMARY KEY, endpoint varchar(64) NOT NULL, model varchar(128) NOT NULL,
 success boolean NOT NULL, duration_ms bigint NOT NULL,
 input_tokens bigint, output_tokens bigint, total_tokens bigint,
 created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_model_usage_created ON model_usage_event(created_at);

CREATE TABLE IF NOT EXISTS model_usage_rate (
 endpoint varchar(64) NOT NULL, model varchar(128) NOT NULL,
 input_cny_per_million numeric(18,6) NOT NULL CHECK(input_cny_per_million>=0),
 output_cny_per_million numeric(18,6) NOT NULL CHECK(output_cny_per_million>=0),
 updated_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(endpoint,model)
);

-- V1.6: content address remains stable; legacy inline rows retained until explicitly migrated.
ALTER TABLE document_blob ADD COLUMN IF NOT EXISTS object_key varchar(200);
ALTER TABLE document_blob ADD COLUMN IF NOT EXISTS media_type varchar(100);
ALTER TABLE document_blob ADD COLUMN IF NOT EXISTS byte_size bigint;
ALTER TABLE document_blob ADD COLUMN IF NOT EXISTS migrated_at timestamptz;
ALTER TABLE document_blob ALTER COLUMN content DROP NOT NULL;
