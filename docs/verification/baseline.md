# Node.js 房间服务基线

2026-12-10，`LaServer_PY` 提交 `68243f1a02dc4ed1fc0448247435a3464e1e6360`，Node.js `22.23.1`、npm `10.9.8`、锁定 `sky-enet 0.1.5`。

| 验证项 | 结果 |
| --- | --- |
| `npm ci`、`npm test` | 安装成功，9 个用例通过，覆盖旧版 JoinGame 识别、帧格式和消息版本隔离 |
| Node.js 服务 | `192.168.1.99:25566/UDP` 已监听，`127.0.0.1:18081/health` 返回 `ok: true` |
| Java API 房间发现 | 使用临时测试账号请求 `POST /account/find_previous_or_empty`，HTTPS 返回 200，`uri` 为 `192.168.1.99:25566` |
| 本机 SkyENet 探针 | 校验和开启、两个频道，连接成功；服务端记录 peer connect，未发送 JoinGame 的探针随后按超时断开 |
| Android `0.13.4.170388` 实机 | ADB 在线一台小米 15，已安装列表未发现目标版本。实机入房、同图、移动、过图、离房和重连均待测 |
| 实机协议样本 | 等待目标版本入房，当前没有可纳入仓库的实机样本 |

房间服务使用用户级 transient unit `laroom-node-baseline.service`，HTTP 管理仅监听回环接口，原始包日志落盘已关闭。Java API 通过挂载目录里的本地 `room_config.json` 读取房间地址。测试配置沿用现有局域网 Java 测试容器，新增了一个房间发现探针账号。

## 复核步骤

1. 在 `LaServer_PY/services/room-service` 执行 `npm ci && npm test`。当前运行日志可用 `journalctl --user -u laroom-node-baseline` 查看。
2. 用两个目标客户端以不同测试账号连接 `https://192.168.1.99:8443`。从房间发现响应确认使用 `192.168.1.99:25566`。分别记录 ENet connect、JoinGame、入房以及连接收到的协议字段。
3. 两端进同一关卡，一端移动并由另一端观察，交换方向。分别验证自然过图、离房和重新入房，记录每一步的客户端现象和服务端事件。
4. 将实测协议版本、频道及可以确认的可靠标记写入本页。保存最小脱敏样本，保持字节偏移和长度。仅在已有记录支持时勾选迁移计划里的实机验收项。
