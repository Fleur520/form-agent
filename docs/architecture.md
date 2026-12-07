# FormAgent 全 GLM 架构（初始化版）

```mermaid
flowchart TD
  W[Vue3 Web] --> J[Java API]
  J --> P[Python FastAPI]
  P --> G[LangGraph]
  G --> O[GLM-OCR adapter]
  G --> C[Dynamic Prompt compiler]
  O --> I[Document IR]
  I --> C
  C --> L[GLM Text Gateway]
  L --> V[Schema and evidence validation]
  V --> D[Review draft]
  J -. future .-> PG[(PostgreSQL JSONB)]
  G -. future .-> R[GLM Vision review]
```

## 决策
1. 默认 OCR 与文本结构化分离；简单视觉直出、复杂视觉复核通过同一 GLM Gateway 后续接入。
2. 文档中间格式 blockId/page/text/bbox；证据坐标保留供应商原始值，待校准。当前示例为行级文本，OCR API 适配为初版，不能保证表格单元格归属。
3. 表单定义字段 code/label/type/aliases/description/unit/required。确定性生成字段指令与 JSON Schema；固定系统指令、JSON 化不可信字段配置、OCR 证据分离。
4. 模型返回 found/missing/uncertain，rawValue/rawUnit/evidenceBlockIds。JSON object 模式不是严格 Schema，后端必须独立验证。基础证据检查不等于语义验证；所有结果均为待审核草稿。
5. 一期目标 PostgreSQL 版本与 JSONB、任务表 lease/fencing、幂等键、LangGraph PostgreSQL checkpoint、文件哈希缓存。当前演示同步执行且无正式入库。
6. 生产前完成租户授权、认证、上传检测、审计、限流、成本配额、数据保留策略、敏感字段脱敏、可靠任务恢复。
7. 模型 API 通过标准 API 计费；Coding Plan 用于允许的编程工具，不作为应用额度。

## v0.2 主流程
业务持久化已接入 JDBC；Java 使用 PostgreSQL 保存表单发布版本、提取任务和审核结果。旧的初始化说明仅代表 v0.1，当前范围和接口以 [main-flow.md](main-flow.md) 为准。
