# MVP 主流程规格 v0.2

## 范围
表单字段配置（文本、数值、整数、日期、枚举）→ 发布不可变版本 → 文档输入（模拟 OCR 文本 / GLM-OCR PNG、JPEG、PDF，开发版最大 10MB）→ 动态 Prompt/JSON Schema → GLM 文本模型 → 证据校验 → 人工审核 → JSONB 正式记录 → 查询、单条 JSON 导出。

Java 管理表单版本、任务和审核。Python 只处理 OCR、提取及草稿校验。浏览器不直接调用模型。原始输入、OCR 证据、AI 草稿和人工修订分开保留。所有字段须显式审核；异常、缺失、人工更改必须附说明；必填字段不可为空。

## 接口
- POST /api/forms/publish: {formKey,name,fields:[{code,label,type,aliases,description,unit,required,options}]}
- GET /api/forms; GET /api/forms/{id}
- POST /api/tasks: {taskId,formVersionId,documentText,imageDataUri,filename}；客户端 UUID 去重，同 ID 不同内容冲突。
- GET /api/tasks?status=REVIEW; GET /api/tasks/{id}
- POST /api/tasks/{id}/review: {confirmed:true,values:{code:"value"},notes:{code:"reason"}}；行锁保护提交，完全相同的重复提交返回原记录，不同内容拒绝。
- GET /api/tasks/{id}/export: 仅 COMPLETED，返回标准类型 JSON。

## 状态
RUNNING -> REVIEW -> COMPLETED；RUNNING -> FAILED。模型失败不自动付费重试。同步模型执行不持有数据库事务。崩溃可能留下 RUNNING；恢复和任务租约属于下一阶段，不能宣称已可靠执行。原始文件暂以大小受限的 data URI 保存在 JSONB，下一阶段迁移 MinIO。列表最多 200 条，分页、批量导出暂缓。

## 验收
1. Mock 模式发布示例，输入 WBC: 6.25 10^9/L、HGB: 112 g/L、Date: 2026-12-07，返回草稿。
2. 审核原始块，修改值时必须填写说明；提交后刷新和重启服务仍可读取记录。
3. 重复发布同一表单编码版本递增；旧任务仍引用旧版本。
4. 重复任务 UUID 不产生第二次模型调用；异输入冲突。
5. 缺失必填、非法数值、非法日期/枚举、未确认审核不能提交。
6. 审核完成后相同提交幂等，不同提交拒绝；未审核不得导出。
7. live 模式上传脱敏图片/PDF，调用 GLM-OCR 与文本模型，核对证据坐标和表格对应关系。

## 边界
本地单用户开发 MVP，无认证、无多租户，禁止公网暴露与真实患者数据。仅实现标量字段，动态子表、单位自动换算、原图 bbox 覆盖、视觉模型复核、异步 Worker、Checkpoint、SSE、完整评测和生产级权限未完成。模型 ID 及 API 账户权限需实际验证。日期和枚举在审核提交时由 Java 校验；Python 暂仅做数值与基础证据验证。
