# 历史关键帧图文向量升级

本模块复用已经保存到私有 OSS 的 JPEG，只补图文向量，不重新投喂、解析、转写、OCR、抽帧或上传。
默认不启用工作线程、不创建历史任务。CPU Chinese CLIP 与当前媒体服务模型摘要/版本保持一致。

## 配置

- 媒体服务按 MediaWorker/README.md 配置并验证 MEDIA_CLIP_DIR。
- Java 开启 VISUAL_CLIENT_ENABLED、VISUAL_SEMANTIC_ENABLED、OSS_ENABLED。
- 显式设置 VISUAL_EMBEDDING_WORKER_ENABLED=true 后重启后端。
- V57 增量迁移只建任务表，不改旧资料、不自动发起升级。

## 用户确认后的接口

所有接口使用当前登录账号，不接收模型指定的 userId。修改操作不注册为 AI 工具。
客户端必须先展示所选视频及升级说明，再提交 confirmed=true；Android 专用界面另行接入。

```http
POST /api/v1/backfills/frame-embeddings
Authorization: Bearer TOKEN
Idempotency-Key: 00000000-0000-4000-8000-000000000001
Content-Type: application/json

{"fragmentId":1,"confirmed":true}
```

返回 202、no-store；正文只包含 id、fragmentId、modelVersion、state、revision、
completedFrames、totalFrames、errorCode，不返回租约、图片地址或内部快照。
重复相同幂等键返回同一任务；相同键换视频返回 409；同视频已有活动升级也返回 409。
开始时必须拥有 READY 视频和 1～60 张已保存关键帧；先冻结时间点和文件 SHA256。

- GET `/api/v1/backfills/frame-embeddings?after=0&limit=20`：归属分页。
- GET `/api/v1/backfills/frame-embeddings/{id}`：进度。
- POST `/{id}/pause`、`resume`、`retry`、`cancel`：正文 `{"expectedRevision":1}`。
- revision 变化时刷新后重新操作；不要忽略 409 覆盖其他设备的修改。
- pause 支持待处理/处理中；resume 支持已暂停；retry 支持失败；cancel 支持活动或失败任务。
- 恢复/重试仍要求本地语义能力启用。取消不删除已完成向量和原始资料。

## 持久化与恢复

状态：PENDING、RUNNING、PAUSED、SUCCEEDED、FAILED、CANCELLED。
独立单线程执行器每次处理一帧，不占用转写或日总结调度线程；媒体编码器保持 CPU 单推理。
每帧租约 180 秒，失联后可重新领取；单帧最多三次自动尝试，暂时性失败按尝试次数延迟。
手动重试保留已完成位置，重置当前帧尝试次数；不把等待超时当作失败并重复提交新视频。

读取前验证所有者、私有 OSS 桶/对象前缀、字节大小和 SHA256；输入只有已校验 JPEG。
同版本的有效单位向量直接复用；损坏或缺失向量才编码。完成前再次检查冻结帧 SHA256。
向量写入和游标推进在同一事务中，失效租约、暂停/取消后的迟到结果不写入。
删除视频/账号后，任务随外键级联清理；不产生新的 OSS 对象。

completedFrames 是已处理/复用的帧数，不是新增知识量、用户学习量或视觉理解准确率。
部分完成时图片检索只能覆盖已索引帧。模型不匹配或资料变化不伪装成升级成功。
正式多模态召回率仍需独立人工评测，单视频功能验收不能替代。

## 测试

FrameEmbeddingIntegrationTest 在 DB_TEST_URL 明确为 127.0.0.1 的独立 MySQL 上，
创建随机隔离数据库、运行 V1～V57 迁移，测试完成后只清理该测试库。
覆盖确认/幂等/归属、暂停恢复、迟到结果、租约恢复、重试上限、来源变化、删除、
并发提交、事务回滚、向量复用与已认证 HTTP API。
测试中的 OSS/编码器夹具与真实供应商联调分别记录，不相互替代。

```powershell
# 已设置隔离 DB_TEST_URL/DB_TEST_USERNAME/DB_TEST_PASSWORD/JWT_SIGNING_KEY：
.\Server\mvnw.cmd -o -f Server/pom.xml -Dtest=FrameEmbeddingIntegrationTest,VisualClientTest test
```

代码回滚不执行数据库回退或删除已补齐向量；运行环境回退应保留已执行的 V57 迁移文件与校验记录，并单独验证旧应用启动；源码副本回滚不代表运行环境回退验收。需要暂停工作时关闭新工作线程，
原有图片搜索和已有向量仍保留。发布前保留数据库备份；不要修改已经执行的迁移历史。

## V58 用户控制版本

V58 添加 control_revision，默认 1。API 任务视图同时返回 revision 与 controlRevision。
revision 仍在每次后台租约/进度/状态改变时增加，用于排序合并响应；controlRevision
只在用户控制操作成功时增加。新客户端控制正文同时携带 expectedRevision 与
expectedControlRevision，后者存在时校验控制版本，避免处理下一帧使确认对话框立即过期。
其他设备的暂停/恢复/重试/取消仍使旧控制版本失效，409 必须刷新后重新确认。
后台完成/失败等状态仍通过操作状态机校验，版本匹配不代表允许对终态执行暂停。
旧客户端不传 expectedControlRevision 时继续严格校验原 expectedRevision，不放松旧契约。
确认、租约失效、冻结帧检查和写入事务语义不变。V58 也是增量迁移，不重置已有任务进度。
