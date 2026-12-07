# 实施路线

- T00 初始化三端、mock 提取闭环、模型适配、基础测试（本提交）。
- T01 GLM-OCR 真实接口与布局坐标校准；GLM 文本 JSON 模式验证；模拟/脱敏文档评测。
- T02 表单设计、发布不可变版本、动态子表、Schema 编译缓存、字段分组。
- T03 文件存储（MinIO）、OCR 缓存、PostgreSQL 异步 Worker、lease/fencing、Checkpoint、SSE。
- T04 原文定位、单位/枚举标准化、GLM 视觉局部复核、人工审核及幂等入库。
- T05 多租户认证、审计、限流、评测回归、并发压测和部署。

验收：同一批文档对比 OCR+文本与视觉直出，记录字段准确率、证据准确率、人工修正率、P95、费用；未通过关键字段门禁不得自动批准。

## v0.2 更新
本阶段交付主流程 MVP（见 main-flow.md），下一步优先真实模型联调、原文坐标校准、异常恢复与动态子表。

## V0.4
本次工程化增量范围及限制见 [v0.4.md](v0.4.md)。未实现的动态子表、持久化 checkpoint、SSE、认证与生产级存储列入后续开发，不能标记为已完成。

## V1.0 RC
Incremental development scope and remaining formal release gates: [v1.0.md](v1.0.md).

## V1.2 Medical P0 integration (RC)
See [scope, demo and remaining P0](v1.2-medical-p0.md). Includes visit-based mapping from approved reports to published CRFs, batch collection and project-level research export. Real-model and medical privacy release gates remain open.
