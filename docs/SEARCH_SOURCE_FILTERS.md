# 全局搜索：平台与专题筛选（后端）

本模块向既有搜索请求增量加入 `platform` 和 `topicId`。Android 筛选控件接入说明见 [客户端文档](ANDROID_SEARCH_SOURCE_FILTERS.md)；本后端模块本身不代表完整搜索需求已验收。

## 请求及兼容性

```http
POST /api/v1/search/unified
Authorization: Bearer <当前登录令牌>
Content-Type: application/json

{"query":"检索知识","platform":"DOUYIN","topicId":12,"limit":5}
```

- 两字段均可省略或为 `null`，原请求行为、Java 旧构造器及响应形状不变。
- `platform` 接受目录中的代码（忽略大小写、裁去外围普通空白），空白、控制字符及未知代码返回 400。
- `topicId` 必须是正的 JSON 整数，最大为 Java `Long.MAX_VALUE`；小数（包括 `1.0`）、指数、字符串和布尔值不被隐式转换。超界或非正值返回 400。
- 专题始终限制为当前登录用户的未删除专题；不存在、已删除、其他用户的专题均返回空结果，不泄漏其存在状态。模型或请求体中的 `userId` 不改变认证身份。
- 可与日期、作者、分类、精确关键词和收藏意图组合。专题关系使用 `EXISTS`，同视频加入多个专题不会重复候选。

## 平台目录

`GET /api/v1/search/platforms` 需要登录，返回 `[{"code":"BILIBILI","label":"哔哩哔哩"}, ...]`，响应 `Cache-Control: no-store`。当前 25 个选项覆盖默认投喂白名单的 39 个精确主机，以及 `OTHER`。

平台是**原始投喂链接主机分组**，不是对视频作者、媒体版权或解析后的最终地址进行识别。历史 `b23.tv` 等短链接可直接筛选，无需重跑转写或付费模型。固定精确主机匹配不接受伪装后缀；`OTHER` 是已知主机集合之外的来源，适配自定义允许来源，不扩大投喂白名单。

`h5.pipix.com`、`h5.pipigx.com`、`share.xiaochuankeji.cn` 分别独立分组，不能混为同一平台。未核实品牌的 `xspshare.baidu.com` 使用中性标签“百度短视频分享”。平台命名参考公开项目的[平台列表](https://github.com/CharlesPikachu/videodl/blob/master/README.md)，具体主机集合以本项目 `SearchPlatform` 和默认投喂配置一致性测试为准；未引入其解析代码，也不表示全部平台真实投喂已通过。

## 同一筛选范围覆盖的接口

| 接口 | 说明 |
| --- | --- |
| `/api/v1/fragments/search` | 兼容按视频检索 |
| `/api/v1/search/segments?mode=BASELINE` | 片段扫描基线 |
| `/api/v1/search/segments?mode=HYBRID` | Lucene 混合检索 |
| `/api/v1/search/notes` | 用户时间笔记 |
| `/api/v1/search/visual` | OCR 原文 |
| `/api/v1/search/images` | 画面语义向量 |
| `/api/v1/search/unified` | 多路融合 |

`SearchMapper.SOURCE_FILTER` 在各候选查询的排序、分页和截断**之前**应用；索引 stamps、片段证据和最终视频卡片重新读取也使用同一范围。混合检索按已过滤候选的 stamps 构建版本；专题成员或软删除改变候选时，不继续返回旧成员。统一检索内部扩大候选池时显式传递两个字段，不丢失筛选。

## 验证范围

- 单元测试覆盖旧构造器、规范化、严格整数、错误入参不访问模型/数据库、MyBatis 实际绑定 SQL、平台主机分组及统一检索内部传参。
- 独立 MySQL + Spring Boot 实际 HTTP 测试覆盖七条路径、多平台/多专题、先筛选后 limit、重复成员、跨账号、组合条件、空专题、删除与热索引切换、非法 JSON。
- 新筛选集成测试使用固定向量，只证明筛选和隔离，不证明语义检索质量、模型精度或外部服务互通。原检索回归另行保留。
- 不改数据库迁移、不重写旧数据、不批量调用新增付费服务。

## Android 接入状态

Android 客户端模块从目录加载平台、从用户专题接口加载专题，所有检索模式提交同一字段，并单独记录清除、加载/失败/空状态、账号切换及真实设备验证。验收范围与未完成项以客户端文档及 `COMPETITION_PROGRESS.md` 为准，不把后端测试或单个真实样例扩展为全量质量验收。
