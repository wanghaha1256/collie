# Plus 聊天版与 TaoSama 首次合并记录

2026-12-12，本次交付范围为维护源码、离线构建、隔离协议回归和模拟器。手机继续使用 **com.collie.client**，代码在 [android-chat](../android-chat/app/build.gradle.kts)。保留原数据和配对，切勿卸载。验证包用调试证书签名，不能覆盖旧正式包。未来升级仍需原证书和更高 versionCode。未部署 Hub、CLI、Router 或手机包。

## 来源、选择与回滚

[用户仓库](https://github.com/wanghaha1256/collie) 于 12 月 1 日已经是直接 fork，ID 1478991616。请求中的 TaoSama/collie 重定向到 [TaoSama/duomu](https://github.com/TaoSama/duomu)，ID 1468822506，GitHub 的 parent 和 source 均指向此仓库。保留双方 MIT 署名和 [LICENSE](../LICENSE)。fork 管理归属，merge 用于同步。原 fork 的 main 停在 429ccc553b6062eb46e2e6aa561184e999635af5，与此次固定的上游 main 838d8afc6dc49c4f97adde133a6826f5c66a3e21 分别有 763 和 1970 个独有提交。双方 main 都不改动。只维护 [plus/maint](https://github.com/wanghaha1256/collie/tree/plus/maint)。

本机原项目无 Git 提交、无 remote。实取 lihuanyu0w0/collie 的 v0.3.18，指向 61e52cf7f39b47c6746749bb2a5f9329ce3b0d67。两份 README、CHANGELOG、go.mod、go.sum、main.go 逐字节相同。internal 和 web 的 216 个基线文件中 198 个相同、18 个有改动，另增 17 个文件及 Android 客户端。由此判断原项目基于这一版本改造，无法证明当时的下载方式。

两条主线没有 Git merge-base，根为 a94fd5cf 与 e9874dae。2026-11-24 同时同题的 0608808d1d6c66c676ae195beb02ff9d81b1e673 和 f7fde13b415b3e457c2a59089f5699854faa92df 仅 6 个文件有 36 行替换。后者为这次迁入聊天补丁的 Tao 基点。没有把两棵不同的树伪装成同一提交。

本地先在 li 标签上保留受控源码快照 archive/source，剔除私钥、签名配置值、构建产物、日志、私人目录和机器配置。该分支包含停用的实验源码，只供追溯，不可发布、安装或运行。以 Tao 对应点导入聊天端和移动接口，再合入后续 1815 个提交。首次本地合并 dc06701f 的第一父包含原示例地址，已从发布祖先中排除。用示例域名重建本地安全第一父 c7e70a9484076bf1664da304376b41b5933c6895，重新执行 git merge，得到 1c6c39b514307b9a4edcc8604ac6d7b321fd50b3，两次合并树都为 030a771574ad51477328c2bb621abae37e98b0f5。安全导入树为 d58275637a4f79a20556e10a618d841e7917683c。首次发布计划用 GitHub Git 数据接口依次建立安全导入提交、双父合并提交、收尾提交。合并提交的父序为安全导入提交、Tao 838d8afc。收尾阶段将本地合并后的多个提交归并为一个远端提交，父为远端合并提交，最终树必须与已审本地树完全相同。提交元数据、SHA 和收尾阶段的父链会不同。冻结本地首次合并和安全版本作为回退点。实际发布状态以远端 ref 和本地发布回执为准。

两个冲突均在 [server.go](../internal/collie/server.go)。保留移动路由与上游扩展、工作台、知识库、推送路由。窗格写入沿用上游 638a4fd1 的 Leader 保护和路由鉴权，文件走新 routeFile。上游 Web、iOS、android 原样保留，采用上游调度、扩展和工作台实现。旧版 Web、默认模型、个人通知和隧道配置没有覆盖上游。

## Android 和接口证据

[README](../README.zh-CN.md) 的 Android 伴侣说明与源码吻合。[HubApi](../android/app/src/main/kotlin/io/github/taosama/collie/data/HubApi.kt) 第 176、220–222 行能作答决策并订阅 SSE，[HubSnapshotSync](../android/app/src/main/kotlin/io/github/taosama/collie/sync/HubSnapshotSync.kt) 第 66 行和 SSE 都指定 entries=0。上游 Hub 支持主聊，伴侣中未找到主聊编辑器调用 super/say。伴侣默认包 io.github.taosama.collie，最低 API 36。它与 Plus 是两个安装包。

| 操作 | 保留方式和边界 |
|---|---|
| 旧聊天端 | [CollieApiClient](../android-chat/app/src/main/java/com/collie/client/data/CollieApiClient.kt)、Repository、Compose 及 SQLite 保留。1.1.4/code 6，最低 API 26。LocalCacheDb 与源快照 blob 同为 866c97a03d724afde6fba5bbc8acc88092db0987，升序查询无 600 条截断。 |
| 配对和权限 | POST /api/pair 使用 browser、want_token，设备记录沿用 kv.devices 和 SHA-256。模拟重载后复用配对，缺失或无效认证返回 401。未读取线上设备密钥。 |
| 主聊 | POST /api/super/say 的 client_msg_id 对接 client_id，返回 entry，重复请求复用持久化应答。普通、引用、自定义、选项、取消待确认、置顶、已读和前台心跳保留。选项在手机原卡片上显示，服务端保留触发记录。 |
| 快照、增量、历史 | [mobile_api.go](../internal/collie/mobile_api.go) 提供 bootstrap、sync、threads、thread、pane 快照和作答。增量读 SQLite 补齐断线段；用 after_n，不把 400 条空档上限当完成。超长离线段仍会放大单次查询与内存开销。恢复 external snapshot，保留 history、transcript、super/earlier。 |
| 实时与图片 | [mobile_wire.go](../internal/collie/mobile_wire.go) 只对已鉴权的普通 Bearer OkHttp 聊天流或显式客户端头适配历史及 SSE，跳过 summary 与 entries=0。上游附件对象投影为旧客户端的本机路径数组。POST /api/uploads 和 GET /api/file?as=image 经配对鉴权，已比对字节。不同机器的路径不能假作本机路径，旧客户端未获得跨节点附件能力。 |
| 决策 | 从上游 decisionLocked 推导 pick 和 dismissed，已读映射到主聊游标，拍手计数另存 kv。支持旧客户端对旧卡片更新。未承诺上游特有的强制选择和自动选择均有原生 UI。 |

**生产切换仍有阻塞。** 未迁移现网数据库，不能直接拿旧 herd.db 启动新 Hub。旧库 files 为字符串数组，新库使用对象，旧版 reply 请求 files 字段也与新版 file_paths 不同。旧 pick、claps、客户端去重字段和超出工作集的决策历史需要副本迁移演练。旧版自签 TLS 模式和依赖 OkHttp 用户代理的识别也要单独评审。原反向隧道、ntfy 路由、本机附件暂存 CLI、旧版 dismiss CLI、自定义 Router 自动回退没有接管上游。未启用曾回滚的图片缓存、出口绑定和 relay_dial，旧受保护目录链接仍待验证。

探针补丁 SHA-256 为 72b3881e0269d99d2270ad05ff9c229afc60b4e47afb28c0d325e32eca4f1869。Tao 没有原 router_fallback.go 和对应状态机。原快照上保留 active 快照、30 分钟和空闲恢复逻辑，另在 Tao 树适配独立 [启动错误归因](../internal/collie/router_fallback.go)，不接定时器或在线路由。专用 pane 在关闭前限时一秒检查，命中只留固定错误，读失败保留原错。未调用真实探活，不能据此断言 Gemini 恢复。

## 验证与限制

* Go 1.25，构建、vet、22 个检查脚本测试通过。最初 go test ./... 遇到 macOS 临时目录符号链接、异步清理、微信取消用例以及 10 分钟总超时。改用 /private/tmp 和上游四分片，共选中 2577 个 internal/collie 顶层测试。修正测试中模拟 CLI 可用性、定时器写文件后的清理顺序。分片曾触发上游复跑，包括一次模拟 lsof 进程未在一秒内返回。日更对复跑告警停下，不能据复跑通过自动发布。
* 微信 15ms 测试在干净 838d8afc 上复现 34/40 次发送阶段失败。改为进入模拟下载或发送操作后才触发 15ms 取消，保留总超时和 InFlight 断言，40 次通过，完整微信包复验通过。未修改微信生产代码。
* 定向 race 测试通过 13 项，设备驱动项在主机跳过并另跑。含 1101 条断线补齐、去重、图片、鉴权、已读、拍手、待确认、主聊天历史和探针错误。旧版探针单独 race 14 过、真实探活 1 跳过。
* Web 语法、设计检查及 Node 测试通过 1941 项，跳过 56 项。测试进程单独指定 Git 初始分支 master，避免上游临时 Git 测试仓拒绝向已检出的 main 写入。未改全局配置。
* android-chat 离线 Gradle 构建与 43 项单测通过。独立 API 35 模拟器用 MockWebServer 验证 601、翻历史后 1002 和两项图片缩放。另用 [PlusHubDeviceTest](../android-chat/app/src/androidTest/java/com/collie/client/PlusHubDeviceTest.kt) 连接 [临时 Go Hub](../internal/collie/mobile_device_test.go)，真实输入、点击发送、可见回复、切断 SSE、补收、第二次发送和回复均通过。键盘压缩视口时使用原有回到底部按钮。两条发送、两次鉴权 SSE、五次 sync，配对不变，缓存无重复。模型为确定性应答，未访问生产数据，未验真机、真实中继和上游 API 36 伴侣构建。

## 每天 09:00 本机时间

由本机调度任务在维护仓运行。使用 [日更入口](../scripts/plus-daily.sh) 准备 Go、JDK、Android SDK 和 Node 环境，默认工具目录为 ~/.local/toolchains，可通过 PLUS_JDK 和 PLUS_ANDROID_SDK 覆盖。需要已有 Android 35 SDK 与离线 Gradle 缓存。只允许当前分支 plus/maint，远端分别为 origin 指向用户 fork，upstream 指向 TaoSama/duomu。手工核对命令如下。

```sh
./scripts/plus-daily.sh --dry-run
./scripts/plus-daily.sh --prepare
```

1. 先检查本地 .git/plus-sync/READY.json 的首次验收回执。该回执只能由独立首次发布验收流程在远端树、父链、分支和本地跟踪状态核实后写入。脚本对 --prepare、--push、--accept 强制核对 ready、fork、branch、首次 sha 和 tree，并要求当前 HEAD 是首次 sha 或其后代。缺少或不匹配时停止，--dry-run 只报告 NOT_READY。后续快进无需更换初始回执。脚本检查分支、干净目录、远端 URL、并发锁与 SHA。UNCHANGED 时不建提交。冲突、测试失败、疑似凭据、远端移动或未知自动化变更时停止并保留 trial 及日志。
2. TESTED 后读 .git/plus-sync/旧SHA/approved.json、plus.patch 和各项日志。对照 trees、base、upstream、候选和差异路径。只在测试全部通过后，由 GitHub 连接器基于上游树写入审核过的差异对象。检查树哈希完全相同，以 base、upstream 顺序创建双父提交，再以 expected_sha=base、force=false 更新用户 fork 的 plus/maint。远端退出不明时先读实际 ref，禁止盲目重发。若机器已具备 Git 推送授权，可用 --push 单步完成同一流程。
3. 插件成功后运行 `./scripts/plus-daily.sh --accept 远端完整SHA`，核对远端树和两个父后本地快进。保留 refs/plus/success 和 refs/plus/review 作为回退依据。回滚时先从成功 SHA 建独立修复分支再审查 revert，禁止重置、强推、推上游或自动部署。失败工作树由人工处理，勿清空证据。
4. 脚本测试用 `python3 -B scripts/test_plus_sync.py`。临时 Git 仓覆盖无更新、dry-run、正常推送、冲突、失败、密钥文件拦截和连接器等树核验。测试中的 Git 网络全部使用本机测试目录。
