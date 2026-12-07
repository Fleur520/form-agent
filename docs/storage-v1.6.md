# V1.6 Storage Engine RC

```mermaid
flowchart LR
 U["Vue / Nginx"] --> J["Java 21 / Spring Boot"]
 J --> P[("PostgreSQL 16 / metadata + queue")]
 J --> M[("MinIO / private binary objects")]
 J --> A["Python / FastAPI / LangGraph"]
 A --> P
 A --> G["GLM API"]
```

五个容器。Java 是唯一对象存储访问方；Python 继续接收 Java 授权后的原文，不新增对象存储凭据或公开 URL。原件按既有 SHA-256 内容标识去重，文件对象为二进制、文本为 UTF-8。PG document_blob 保存 hash、object_key、media_type、byte_size 和迁移时间，原有 FK 保留。原有医疗项目 ACL 和通用角色权限不变；无直接浏览器访问 MinIO。临时批次 source_json 仍保留输入直到原有保留策略清理，未迁移为对象引用；PDF 子文件经既有批次处理后存储成功报告原件，渲染/crop 和导出未持久化为对象。

默认 Compose 使用 MinIO。源码构建固定上游版本；如果有可信的内部预构建镜像可通过 MINIO_IMAGE 指定并使用 --no-build 启动已构建服务。首次构建需要 Go 依赖网络。MinIO API 仅内部网络，Console 关闭，无主机端口。默认 mock 使用本地开发凭据，live 必须改为强随机凭据；根账号仅用于开发，正式部署另行配置受限账号和预建私有 bucket。服务会尝试创建不存在的 bucket。原件上传后读回并校验 SHA-256 才写元数据；无自动删除对象。对象写成功但 PG 写失败会产生孤儿，后续需要离线对账清理。不能通过切换回 postgres 读取已迁移的对象。

## 升级及迁移

备份原 PG 数据卷与 .env，执行 git pull 和 docker compose up -d --build。保留 pgdata 与新增 miniodata，两个数据卷应一致备份和恢复。不要使用 down -v。现有 inline 数据仍可读取，管理员可调用 GET /api/admin/storage 查看数量，POST /api/admin/storage/migrate 提交 {"confirmed":true,"limit":10}，每批 1–50。迁移验证读回内容哈希后才置空旧 content；不支持非规范 data URI 的历史条目将跳过，需人工处理。已经迁移的条目不会再次处理。首次迁移前备份，迁移后旧版本程序不再能读取清空的 inline 原件。新文件不再以 Base64 写入 document_blob，但上传和 AI 传输协议仍是 Base64，因此暂未实现流式上传、分片、预签名 URL、生命周期回收或完整生产安全。合成数据限定不变。

测试：scripts/storage-smoke.py 在独立 CI 实例验证对象原件往返、私有访问和迁移。CI 结果以 Actions 为准。架构历史图 V1.5 保留；本页反映 V1.6 新存储结构。版本见 [版本清单](middleware-versions.md)。
