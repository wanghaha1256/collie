# Duomu 主聊天客户端

基于 TaoSama/duomu 9235c4da3e3eb5389b7d208a7ae139974acca1f0。上游 Web、原生伴侣 android/、iOS、扩展和调度保留。此目录独立构建 com.collie.client，最低 Android 26，编译 SDK 35。使用 JDK 17 和已有调试证书进行本地验证。候选 1.1.5-rc1 不能覆盖使用另一证书的正式包，勿卸载在用版本。

在项目根目录运行 sh scripts/check.sh。进入 android-chat 后运行以下命令。

```sh
./gradlew --offline --no-daemon --max-workers=2 :app:testReleaseUnitTest :app:assembleRelease :app:assembleReleaseAndroidTest
```

## 连接和接口

* 连接新建的隔离 Hub，用一次性配对码登录。现有 1.1.x 的主聊天、决策、历史、分页、断线增量和 SSE 在原有认证后适配。新客户端为 SSE 及历史标注 X-Collie-Client。伴侣的 entries=0 和 summary 保留上游响应。
* 默认直连。可选的 COLLIE_RELAY_URL 和 COLLIE_RELAY_SECRET 用于主动连接已有跳板机。使用有受信任证书的 HTTPS，明文仅限回环 IP 的开发测试。不要在仓库中存放凭证。连接通过旧版 collie-relay 升级和 yamux，所有请求再走原有 Hub 鉴权。未启用自签名跳板网络、网卡绑定或远程修改凭证接口。
* 主聊消息的回执区分收到、投递、送达、错误和关联回复。收到明确引用的回复时才显示回复完成。任务执行结果由具体回复说明。附件沿用本机路径并以 as=image 读取，旧版不把异机路径解析为本机文件。
* API 覆盖见 internal/collie/mobile_contract_test.go。TestMobileDeviceHub 仅在设置 PLUS_DEVICE_READY 为临时端口文件时启动。PLUS_DEVICE_RELAY=1 经回环跳板运行，模拟器反向映射设备端口 19887 后运行 PlusHubDeviceTest 并设 plusFixture=true。仅限全新测试设备。应答、失败和历史样例由测试驱动，配对、持久化、SSE、重连、上传及图片读取走 Go Hub 和客户端实现。

## 切换边界

保留旧协议不代表旧数据库已迁移。已有库中的字符串附件、新旧去重字段、待确认状态、配对、反向隧道与通知都需在受控副本上单独核对。请勿对在用的数据目录启动候选服务。上游不包含本地主机的个性化 Router 回退方案。
