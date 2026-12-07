# FormAgent V1.6 Storage Engine RC

全 GLM 智能文档结构化与动态表单平台：Vue3 / Spring Boot / FastAPI / LangGraph / PostgreSQL。

## 架构与设计文档

- [V1.6 MinIO 存储架构与迁移](docs/storage-v1.6.md)
- [中间件和技术版本清单](docs/middleware-versions.md)

![FormAgent V1.5 整体技术架构](docs/diagrams/FormAgent-V1.5-architecture.svg)

- [V1.5 整体技术设计（中文）](docs/architecture-v1.5.md)
- [高清矢量架构图（SVG）](docs/diagrams/FormAgent-V1.5-architecture.svg)
- [医疗治理及发布验收](docs/v1.5-medical-readiness.md)
- [历次版本演进](docs/roadmap.md)

## Upgrade / start
```bash
git pull origin main
docker compose up -d --build
```
First clone: copy .env.example to .env (PowerShell: Copy-Item .env.example .env). Keep existing .env and PostgreSQL volume; back up database before upgrade. Never use down -v against real data. Visit http://localhost:8080. Default mock uses synthetic input, no model charges.

Before live mode configure GLM_MODE=live, a standard GLM_API_KEY, available model IDs and FORMAGENT_AUTH_ENABLED=true plus five distinct >=16-character role passwords. Browser Basic Auth role usernames: admin/designer/collector/reviewer/viewer. Do not expose the app publicly; TLS, security validation and proper user management are required for network deployment. No real patient data.

## Features
Dynamic forms and repeated tables, Copilot suggestion review, persistent drafts, versioned Prompt compiler, GLM-OCR and extraction, PostgreSQL worker, SSE/status, manual retry, source deduplication and persistent OCR cache, human review and JSON/Excel export, workspace role authorization and audit, synthetic regression and CI. See [V1.0 RC scope](docs/v1.0.md).

## Tests
```bash
cd form-agent-ai
pip install -r requirements-dev.txt
python -m pytest -q
cd ..
python evals/regression.py
docker compose exec ai python -c "import os; assert os.environ['GLM_MODE']=='mock'"
python scripts/smoke-test.py --confirm-mock
```
Smoke script assumes auth disabled in local mock mode; it creates synthetic records. Java mvn test; Web npm install && npm run build. Check Actions for actual results.

## Boundaries
Release candidate, not production-ready. Named medical accounts and application-layer project ACL, PDF preview and crop review, synthetic regression and mock load tests are implemented. Shared-database RLS, native LangGraph checkpoint resume, real-model accuracy and performance, complex cross-page table extraction, proven medical de-identification and production security remain outstanding. Refer to [current release gates](docs/v1.5-medical-readiness.md).

## Medical Core P0 increment
See [medical scope and limitations](docs/v1.1-medical.md). Medical workspace accepts only synthetic data; default cloud access is disabled. Mock medical smoke: `python scripts/medical-smoke.py` after local mock startup.

## Medical P0 integration
[Visit and CRF mapping, batch collection and research Excel export](docs/v1.2-medical-p0.md). The synthetic-only end-to-end check is `python scripts/medical-crf-smoke.py` in local mock mode. No real patient data or production use.

## Medical Quality Engine
[Quality scope and remaining gates](docs/v1.3-medical-quality.md): local PDF/image preview, manual ROI crop, independent GLM visual suggestion, table reconstruction and audited corrections. Mock quality test: `python scripts/medical-quality-smoke.py`. Synthetic only.

## V1.4 medical security and intelligence
[Scope, setup and limitations](docs/v1.4-medical.md). Named medical accounts and project grants (admin API), OCR candidate localization, flat HTML tables, confirmed PDF split and synthetic regression. No real patient data.

## V1.5 readiness
[Medical governance, evaluation and release gates](docs/v1.5-medical-readiness.md). Auth-enabled admin UI, project synthetic cloud policy, temporary batch copy cleanup, provider usage telemetry, independent manifest evaluator and bounded mock load test. Synthetic-only; real patient data and production use prohibited.
