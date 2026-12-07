# FormAgent

全 GLM 的 AI 文档结构化与动态表单平台。Vue3 + Java 21/Spring Boot + Python/FastAPI/LangGraph + PostgreSQL。

## 启动
```bash
cp .env.example .env
docker compose up -d --build
```
Windows PowerShell 使用 Copy-Item .env.example .env。浏览 http://localhost:8080。默认 mock，不消耗 GLM 额度。依次发布示例表单、执行示例文本提取、核对字段、确认入库、在数据中心查看和导出 JSON。保留 PostgreSQL volume 即保留记录；不要执行 down -v。

真实模型：在本地 .env 设置 GLM_MODE=live、GLM_API_KEY=智谱标准 API Key，按账户调整 GLM_OCR_MODEL/GLM_TEXT_MODEL；重新启动容器。上传 PNG/JPEG/PDF（本版最大 10MB），调用 GLM-OCR 后进行文本结构化。不得提交密钥或真实医疗数据。默认只绑定本机；开发版无身份认证，不可暴露公网。

## 文档
- docs/main-flow.md：主流程规格、API、状态与验收
- docs/architecture.md：架构决策
- docs/roadmap.md：后续路线
- AGENTS.md：研发约束

## 测试
```bash
cd form-agent-ai
pip install -r requirements-dev.txt
python -m pytest -q
```
Java: form-agent-server 下 mvn test。Web: form-agent-web 下 npm install && npm run build。完整 PostgreSQL 集成需 Docker Compose 后执行主流程验收。当前提交不代表真实模型、Docker 构建或端到端测试已通过。

## 当前范围
v0.2 主流程 MVP：可视化标量字段配置、表单不可变发布、同步提取任务、OCR 文本证据、人工审核、JSONB 持久化、单条 JSON 导出。暂不支持动态子表、自动单位转换、原图精确坐标高亮、视觉复核、持久化异步调度、身份认证、MinIO。详见规格。

### 主流程集成验收（仅 mock 模式）
启动服务后执行：
```bash
docker compose exec ai python -c "import os; assert os.environ['GLM_MODE']=='mock'"
python scripts/smoke-test.py --confirm-mock
```
脚本创建虚构表单和测试任务并保留记录，验证发布版本、提取、重复请求、审核门禁、入库和导出。重启服务后的持久化需另外核对。尚未在当前环境执行该脚本。
