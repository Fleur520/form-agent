# FormAgent V1.5 整体技术架构设计

> 文档版本：V1.5 Readiness RC ｜ 日期：2026-12-07  
> 源码基线：`75bf269a29b77f687587158565bc0118506b390d`  
> 当前仅使用合成数据开发测试，不是正式医疗生产版本。

## 1. 产品定位与边界

FormAgent 面向医疗文档智能结构化和临床科研数据采集，以动态表单、医学标准化、证据审核、科研 CRF 自动填充和数据交付为核心。平台不进行自主诊断或治疗决策，不替代完整 EDC、HIS、LIS 或 EMR。

设计目标：低成本单机部署、业务与 AI 解耦、确定性规则优先、结果可追溯、人工审核闭环、逐步演进。现阶段保留通用动态表单与医疗专项处理两条链路，不把后者误称为已完全由 LangGraph 编排。

## 2. 整体技术架构

![整体技术架构](diagrams/FormAgent-V1.5-architecture.svg)

[打开原始 SVG 矢量图](diagrams/FormAgent-V1.5-architecture.svg)

| 层级 | 技术 | 职责 |
|---|---|---|
| 前端 | Vue 3、TypeScript、Element Plus、Nginx | 表单设计、Copilot、采集、原文审核、数据中心、医疗治理 |
| Java 业务 | Java 21、Spring Boot、JdbcTemplate | 表单版本、科研项目/中心/受试者/访视、报告、CRF、权限、任务和导出 |
| AI 服务 | Python、FastAPI、LangGraph、JSON Schema | 通用 Prompt 编译、分组提取、校验、Copilot 配置建议 |
| 医疗专项 | Python、PDFium、Pillow | 文档分类、表格重建、医学概念和单位、质控、PDF 渲染和裁剪 |
| 模型网关 | GLM 云端 API | OCR、文本提取、Copilot、视觉复核、并发和用量记录 |
| 持久化 | PostgreSQL 16、JSONB | 业务数据、原件、队列、OCR 缓存、审计、用量 |
| 工程治理 | Docker Compose、GitHub Actions | 部署、单元/集成测试、评测和 Mock 压测 |

不引入 Redis、RabbitMQ、Kubernetes 或向量数据库作为当前主流程的必需依赖。

## 3. 业务流程

```mermaid
flowchart TD
 A["手工设计 / AI Copilot"] --> B["草稿确认及表单版本发布"]
 C["科研项目 / 中心 / 受试者"] --> D["提交文档或批量采集"]
 D --> E["项目授权与合成数据门禁"]
 E --> F["GLM-OCR / 文本解析"]
 F --> G["医疗分类、检验提取及标准化"]
 G --> H{"质控及人工审核"}
 H -->|异常| I["查看原文 / 局部复核 / 人工修正"]
 I --> G
 H -->|通过| J["已审核报告"]
 B --> K["访视窗口与 CRF 映射"]
 J --> K
 K --> L["CRF 人工确认"]
 L --> M["科研 Excel 横表 / 长表 / 溯源"]
```

此图展示医疗主流程：通用表单的动态 Prompt 提取是另一条链路，医疗报告先经过独立的检验 Profile，再通过 Java 映射已审核结果至发布的 CRF。

## 4. AI 引擎详细设计

### 4.1 通用文档结构化

用户手工配置或通过 AI Copilot 提出字段与规则补丁；由用户确认后保存、发布。程序编译版本化字段定义、系统约束、文档证据和 JSON Schema。LangGraph 在 `form_agent/graph.py` 中执行 compile → extract → validate，live 模式由分组提取器调用模型，Mock 模式使用确定性模拟。模型 JSON 返回后仍需程序校验，不能将 JSON mode 等同于强制 Schema 合规。

### 4.2 医疗专项

```mermaid
flowchart LR
 A["Document IR"] --> B["分类及身份元数据"]
 B --> C["Markdown / HTML 表格"]
 C --> D["检验专用 Profile + GLM"]
 D --> E["医学术语 / 标本"]
 E --> F["Decimal 单位标准化"]
 F --> G["证据与质控"]
 G --> H["待人工审核"]
```

- 医学概念采用内部字典编码；当前 24 个概念，不声称符合 LOINC/UCUM。
- 保留原始值、单位、比较符、参考范围、标记、标本、报告和证据 ID。
- 比较符不得被压平成普通等值；未知单位、归属冲突、重复概念等按规则阻断。
- 表格支持明确的 Markdown、普通 HTML 及有限分组表头；复杂正文合并或无表头跨页续表仍拒绝猜测。
- 原始 bbox 基于页面尺寸产生候选区域，需人工确认方向与内容；本地渲染、人工选区及局部 GLM 视觉建议不会自动修改结果。
- 修正仅限待审核报告，记录 before/after、原因、revision，重新标准化及质控；已审核报告不可直接覆盖。

### 4.3 模型配置

| 配置项 | 默认配置 | 用途 |
|---|---|---|
| GLM_OCR_MODEL | glm-ocr | PDF / 图片解析 |
| GLM_TEXT_MODEL | glm-5.3-flash | 文本结构化 |
| GLM_COPILOT_MODEL | glm-5.3-flash | 配置建议 |
| GLM_VISION_MODEL | glm-5.4 | 局部复核 |

以上来自当前 Compose 配置，实际模型 ID、API 可用性、价格和性能需按标准 API 账户联调确认。默认 GLM_MODE=mock；不依赖编码订阅额度。网关限制并发，不隐式重复付费调用；用量缺失保留未知。

## 5. 任务调度与一致性

通用提取任务和医疗批次使用 PostgreSQL 持久化队列。Worker 通过 FOR UPDATE SKIP LOCKED 抢占，Lease 标识执行有效期，Fencing Token 防止旧 Worker 提交过期状态。通用任务支持状态 SSE/轮询和人工重试；医疗批次采用轮询、单项隔离、明确重新提交，不自动付费重试。默认通用 Worker 并发配置为 2，医疗批次 Worker 为 2，GLM 网关进程内限制为 4（分组并发默认 2）；这不是跨实例全局配额。

通用提取结果及阶段收据原子持久化，OCR 结果可复用。外部模型成功但结果保存前崩溃仍可能导致人工重试产生费用；医疗批次过期 Worker 可能留下待审报告。当前不是任意 LangGraph 节点的原生 Checkpointer 断点续跑。

## 6. 数据与业务模型

```mermaid
erDiagram
 MEDICAL_PROJECT ||--o{ MEDICAL_CENTER : contains
 MEDICAL_CENTER ||--o{ MEDICAL_SUBJECT : contains
 MEDICAL_SUBJECT ||--o{ MEDICAL_REPORT : owns
 MEDICAL_SUBJECT ||--o{ MEDICAL_VISIT : attends
 MEDICAL_VISIT ||--o{ MEDICAL_CRF : materializes
 FORM_VERSION ||--o{ MEDICAL_CRF : defines
 MEDICAL_SUBJECT ||--o{ MEDICAL_BATCH : submits
 MEDICAL_BATCH ||--o{ MEDICAL_BATCH_ITEM : contains
 MEDICAL_REPORT ||--o{ MEDICAL_ROW_CORRECTION : records
 MEDICAL_REPORT ||--o{ MEDICAL_VISUAL_REVIEW : records
 MEDICAL_PROJECT ||--o{ MEDICAL_PROJECT_MEMBER : grants
 MEDICAL_ACCOUNT ||--o{ MEDICAL_PROJECT_MEMBER : belongs
```

| 数据资产 | 核心表/存储 |
|---|---|
| 通用表单及任务 | form_version、form_draft、extraction_task、task_result_checkpoint |
| 医疗科研对象 | medical_project、medical_center、medical_subject、medical_visit |
| 医疗报告与 CRF | medical_report、medical_crf |
| 批量与拆分 | medical_batch、medical_batch_item、medical_split_lineage |
| 文件及 OCR | document_blob、ocr_checkpoint |
| 审核溯源 | medical_row_correction、medical_visual_review |
| 权限及授权 | medical_account、medical_project_member、medical_project_policy |
| 模型监控 | model_usage_event、model_usage_rate |

数据库采用 JSONB 保存可变表单、分析结果和版本快照。报告原件按 SHA-256 去重。CRF 根据访视时间、窗口、医学概念和可选同报告约束选择已审核数据，保留来源报告和行证据；并列或无法表达的结果不得自动确认。Excel 导出只包含已审核记录，按表单版本生成横表，并附检验长表、字典和溯源，文本单元格保留精度和防止公式注入。

## 7. 部署架构

```mermaid
flowchart LR
 Browser["本地浏览器"] -->|"127.0.0.1:8080"| Web["web: Nginx + Vue"]
 subgraph Compose["Docker Compose 网络"]
 Web -->|"HTTP /api"| Server["server: Spring Boot :8080"]
 Server -->|"内部 HTTP"| AI["ai: FastAPI :8000"]
 Server -->|"JDBC"| PG[("postgres:5432 / pgdata")]
 AI -->|"OCR 缓存 / 用量"| PG
 end
 AI -->|"HTTPS / 显式 live 授权"| GLM["GLM 云端 API"]
```

默认 Web 主机端口 8080，Java API 主机端口 8081，两者绑定 127.0.0.1；AI 和 PostgreSQL 不直接公开主机端口。生产网络访问须另行进行 TLS 和安全加固。

启动：复制 .env.example 为 .env（首次），执行 `docker compose up -d --build`。升级前备份数据库并保留现有配置与 pgdata；不要对有效数据执行 down -v。真实模型模式只允许合成文档，须配置标准 API Key、身份验证、全局开关及项目有效期授权。

## 8. 安全、隐私与 ModelOps

独立医疗账号采用 PBKDF2 加盐密码哈希，collector/reviewer/viewer 角色及项目成员 ACL；管理员管理授权。医疗读取、变更和关键配置留痕。项目授权在提交、批次执行和局部复核时校验；已发出的请求无法召回。文本敏感信息筛查不等于脱敏，图片筛查可能发生在云 OCR 后，因此禁止输入真实患者数据。

可选 AI 独立数据库角色仅访问 OCR 缓存和写入用量，不允许直接读取业务报告等表；默认部署尚未强制启用。应用层项目 ACL 不等于共享库 RLS。临时批次副本清理不覆盖原件、审核记录、缓存、备份等全部生命周期。

ModelOps 记录请求耗时、服务商返回 Token、调用失败等；按管理员配置的当前费率估算有完整用量的调用，非官方账单。缺少用量或单价时不估算。

## 9. 工程交付和验收

| 验收 | 入口 |
|---|---|
| 通用业务 | scripts/smoke-test.py |
| 医疗报告 | scripts/medical-smoke.py |
| 批量/CRF/导出 | scripts/medical-crf-smoke.py |
| 质量修正 | scripts/medical-quality-smoke.py |
| 账号隔离 | scripts/medical-access-smoke.py |
| 项目策略及费用 | scripts/medical-policy-smoke.py |
| AI 数据库角色 | scripts/check-ai-db-role.py |
| 合成回归 | evals/medical_benchmark.py |
| 独立标注集评测 | evals/medical_gold.py |
| Mock 压测 | scripts/medical-load.py |

CI 实际状态以 [GitHub Actions](https://github.com/Fleur520/form-agent/actions) 为准。500 条合成回归变体不是 500 份独立 Gold 文档，也不能证明真实 GLM 准确率。真实模型测试需显式确认付费和合成数据。

## 10. 正式发布门禁

- 真实 GLM-OCR、文本与视觉联调；独立标注集、坐标准确率和真实推理性能。
- 复杂跨页续表、合并单元格和非检验病历提取。
- 数据库 RLS / 独立部署隔离、TLS、限流、安全测试、备份恢复。
- 可靠医疗脱敏、完整数据生命周期与合规审查。
- 费用预算、实际账单核对和历史费率。

当前仍为 RC，未达到真实患者数据生产使用条件。

## 11. 相关文档

[历史架构](architecture.md) · [V1.0 主流程](v1.0.md) · [医疗基础](v1.1-medical.md) · [CRF 集成](v1.2-medical-p0.md) · [质量引擎](v1.3-medical-quality.md) · [智能与权限](v1.4-medical.md) · [发布准备](v1.5-medical-readiness.md) · [路线图](roadmap.md)

维护约定：架构改变时同步更新本文及 SVG，保留历史版本文档。图中须明确已实现能力、可选部署能力和待验收能力，不将设计目标当作实际交付。
