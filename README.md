# FormAgent V0.4

全 GLM 智能文档结构化与动态表单平台。Vue3 + Java 21/Spring Boot + Python/FastAPI/LangGraph + PostgreSQL。

## 启动
首次下载：
```bash
git clone https://github.com/Fleur520/form-agent.git
cd form-agent
cp .env.example .env
docker compose up -d --build
```
已有仓库执行 git pull origin main，保留现有 .env 和 PostgreSQL volume。Windows PowerShell 首次配置使用 Copy-Item .env.example .env。
访问 http://localhost:8080 。默认 mock，不消耗模型额度。配置表单、Copilot 候选确认、Prompt 预览、发布、创建采集任务、等待异步提取、人工审核和导出。禁止 docker compose down -v，除非明确要删除数据。

真实模型：本地 .env 配置 GLM_MODE=live 和智谱标准 API Key，模型 ID 按账户权限调整。新增 GLM_COPILOT_MODEL、GLM_MAX_CONCURRENCY、GLM_GROUP_CONCURRENCY、WORKER_CONCURRENCY（有默认值）。重新 docker compose up -d --build。仅上传虚构或脱敏样本。图像视觉复核为明确确认后单字段调用原图，不自动回填；PDF 视觉复核及局部裁剪尚未支持。

## 测试
```bash
cd form-agent-ai
pip install -r requirements-dev.txt
python -m pytest -q
cd ..
python evals/regression.py
docker compose exec ai python -c "import os; assert os.environ['GLM_MODE']=='mock'"
python scripts/smoke-test.py --confirm-mock
```
Java: form-agent-server 下 mvn test；Web: form-agent-web 下 npm install && npm run build。
以上命令为待执行验收，不代表已通过。真实模型、Docker 与 PostgreSQL 端到端测试需实机验证。

## 范围
见 docs/v0.4.md。主流程升级、Copilot、Prompt 缓存、任务队列和视觉建议已编写；动态子表、持久化 LangGraph Checkpoint、SSE、身份认证及租户隔离、生产存储和大规模评测尚未实现。默认仅绑定本机，开发版不得公网暴露或处理真实患者数据。
