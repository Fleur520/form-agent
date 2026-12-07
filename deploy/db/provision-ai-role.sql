-- Execute once after application schema initialization, as database administrator.
-- AI_DB_USER and AI_DB_PASSWORD are supplied in environment; never commit credentials.
\set ON_ERROR_STOP on
\getenv ai_role AI_DB_USER
\getenv ai_password AI_DB_PASSWORD
BEGIN;
SELECT 1 / CASE WHEN :'ai_role' ~ '^formagent_ai_[a-z0-9_]{1,40}$' AND length(:'ai_password')>=24 THEN 1 ELSE 0 END AS validated;
-- CREATE (not ALTER) deliberately fails if the role already exists.
SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS PASSWORD %L', :'ai_role', :'ai_password') \gexec
SELECT format('GRANT CONNECT ON DATABASE %I TO %I',current_database(),:'ai_role') \gexec
SELECT format('GRANT USAGE ON SCHEMA public TO %I',:'ai_role') \gexec
SELECT format('GRANT SELECT,INSERT,UPDATE,DELETE ON TABLE public.ocr_checkpoint TO %I',:'ai_role') \gexec
SELECT format('GRANT INSERT ON TABLE public.model_usage_event TO %I',:'ai_role') \gexec
COMMIT;
