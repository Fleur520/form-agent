# FormAgent

AI 智能文档结构化与动态表单平台。全 GLM 模型路线：GLM-OCR + GLM 文本提取 + GLM 视觉复核。

## 快速启动（本地开发演示）

需要 Docker 和 Docker Compose v2。默认 mock 模式，不需要 API Key，不会调用云模型。

```bash
cp .env.example .env
docker compose up --build
```

浏览 http://localhost:8080 ，点击「执行提取」。页面可编辑字段定义与 OCR 文本，也可在 live 模式上传单张测试图片。Java API http://localhost:8081/api/health ，Python 和 PostgreSQL 不对宿主机暴露端口。

真实模型模式：在本地 .env 设置 GLM_MODE=live、GLM_API_KEY（智谱标准 API 密钥）、可用的模型 ID，重新执行 docker compose up -d --build。不要提交 .env。使用模拟或脱敏文档；真实医疗数据不得未经授权上传。模型名称及 API 权限以账户和官方文档为准。

## 目录

- form-agent-web：Vue3/TypeScript 交互演示
- form-agent-server：Java 21 / Spring Boot 业务入口（当前为 AI 代理）
- form-agent-ai：FastAPI、LangGraph、动态 Prompt、GLM Gateway、证据校验
- docs：架构、实施路线
- deploy/db：PostgreSQL 初始 DDL（当前未接业务持久化）
- evals：模拟评测数据
- skills：AI 原生研发技能
- AGENTS.md：研发约束

## 测试

```bash
cd form-agent-ai
python -m venv .venv
# 激活虚拟环境后
pip install -r requirements-dev.txt
python -m pytest -q
```

Java: 在 form-agent-server 执行 mvn test；前端: 在 form-agent-web 执行 npm install && npm run build。

## 当前边界

初始化版本是同步演示骨架，支持动态标量字段、mock 提取、可配置 GLM 文本接口与 OCR 图片接口。证据校验仅为基础门禁，不代表医学语义准确。尚未实现表单发布及拖拽设计、动态子表、持久化任务队列、权限、审核提交、视觉复核、MinIO、Checkpoint、SSE 或生产部署。不要作为生产服务使用。真实 API、依赖构建及模型准确率需实际验证。