# FormAgent V1.6 技术及中间件版本

| 组件 | 版本/镜像标签 | 用途 |
|---|---|---|
| Java | Eclipse Temurin 21 LTS | Java 服务 |
| Maven | 3.9 / maven:3.9-eclipse-temurin-21 | 构建 |
| Spring Boot | 3.5.8 | 后端 |
| PostgreSQL | postgres:16-alpine | 业务、队列、缓存 |
| MinIO | RELEASE.2025-10-15T17-29-55Z | 私有对象存储 |
| MinIO SDK | 8.5.17 | Java 客户端 |
| Go | 1.24.8 | MinIO 镜像构建，不是业务运行依赖 |
| Nginx | nginx:1.27-alpine | Web 代理 |
| Python | python:3.11-slim | AI 服务 |
| FastAPI | 0.115.12 | AI API |
| Uvicorn | 0.34.2 | ASGI |
| LangGraph | 0.3.34 | 通用工作流 |
| HTTPX | 0.28.1 | GLM 网关 |
| JSON Schema | 4.23.0 | 结果校验 |
| Psycopg | 3.2.9 | PostgreSQL |
| Pillow | >=11.3,<13 | 图像 |
| pypdfium2 | >=4.30,<6 | PDF |
| Apache POI | 5.4.1 | Excel |
| Node | node:22-alpine | 前端构建 |
| Vue | 3.5.13 | 前端 |
| Element Plus | 2.9.7 | UI |
| TypeScript | 5.7.3 | 前端 |
| Vite | 6.2.2 | 构建 |
| Docker Engine / Compose | 28.x 建议 / V2 | 宿主机 |

上述容器标签部分为主/次版本浮动标签，并非完整 digest 锁定。实际运行 patch 版本以构建镜像为准。Redis、MQ、Nacos、Milvus、Langfuse 暂不引入。GLM 模型 ID 沿用 .env.example，需真实账户验证。

MinIO 社区仓库已归档；固定官方源码发布和 commit（9e49d5e7a648f00e26f2246f4dc28e6b07f8c84a），自建镜像仅供合成数据开发验收，不宣称仍有安全维护。来源：https://github.com/minio/minio/releases/tag/RELEASE.2025-10-15T17-29-55Z 。AGPLv3 合规和生产维护风险需独立评估。
