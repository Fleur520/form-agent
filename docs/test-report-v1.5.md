# V1.5 测试验收记录

日期：2026-12-07。源码/文档基线：`825a807c41ceca6b06b1852ff9bdebc782d606`。

## 已执行结果

[CI run 47787872879](https://github.com/Fleur520/form-agent/actions/runs/47787872879) 四项 job 全部 success。

- Python：31 passed，2 warnings；Java：10 tests，0 failures/errors/skips；Web build success。
- Docker：通用提取、Copilot、草稿、重复表格、持久化、XLSX；医疗报告、CRF、批次、人工修正、项目 ACL、AI 数据库角色、项目策略全部 PASS。
- 合成回归 500 条：Concept F1、值/单位/比较符精确匹配、基础证据命中及身份门禁均 1.0；独立 manifest 示例仅 1 条、rowExactF1 1.0。不能推断真实医疗准确率。
- Mock 压测：10 批 / 20 份报告，20 成功、0 失败、0 未完成；10.26s，1.95 份/s，批次提交 P95 16ms。不是生产推理速度。

## 本轮补充覆盖

新增 `scripts/medical-governance-regression.py`：CI-only，真实 PostgreSQL 合成数据及 HTTP，验证非空保留清理、活动/新鲜/其他项目副本保护、已审核原件保护、清理幂等与批次 ID 复用阻断、已知费率费用精确计算、缺失用量/费率不计入。新增网关模拟供应商成功/失败用量和无隐式重试单测；清理 SQL 外层增加未清理条件，避免并发重复更新计数。本轮新增用例实际执行结果以对应新提交 Actions 为准。

## 尚未通过的发布门禁

真实 GLM OCR、文本及视觉 API、独立医学 Gold 数据集、浏览器交互自动化、生产性能、安全渗透、RLS、正式脱敏和完整数据生命周期均不能由本次 Mock 结果证明。仅允许合成数据。
