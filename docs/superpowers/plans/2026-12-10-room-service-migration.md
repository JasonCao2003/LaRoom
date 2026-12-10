# LaRoom 房间服务迁移计划

**目标**是将现有 Node.js 房间服务迁至 Java，优先验证 `0.13.4.170388` 的真实联机，再补齐其余版本、运维接口和多房间行为。

**架构**采用独立 LaRoom 进程。Java 管理协议和房间状态，JNI 调用 SkyENet 原生传输，LaServer 下发客户端直连地址。

**技术栈**采用 Java 21、Maven、JUnit 5（在第一批协议测试引入）、JNI、CMake、SkyENet 0.1.5 和 Docker。

**设计**见 [LaRoom 迁移设计](../specs/2026-12-10-laroom-design.md)。

## 参考实现

| 来源 | 核对内容 |
| --- | --- |
| `../LaServer_PY/services/room-service/package-lock.json`、`src/transport/EnetServer.js`、`.env.example` | 传输版本、配置、校验和及发送参数 |
| `../LaServer_PY/services/room-service/src/protocol/` | 包头、字节序、版本指纹、快照格式和包编号 |
| `../LaServer_PY/services/room-service/src/session/`、`src/domain/`、`src/services/` | 会话、关卡、房间、消息和广播行为 |
| `../LaServer_PY/services/room-service/src/api/httpServer.js` | 管理面板使用的管理接口 |
| `../LaServer/src/main/java/com/laserver/api/service/impl/AccountRoomServiceImpl.java` | `room_config.json` 与客户端可达的 `uri` |
| `../LaServer-Go.zip` 中的 `services/room-server/internal/transport/native/` | C 桥接与 CMake 参考，使用前核对许可和与 Node.js 的传输差异 |

包名均以 `com.laserver.laroom` 为根。每项 Java 任务先加回归测试，再实现并执行 `mvn verify`。从本地测试账号生成的协议样本使用合成标识或脱敏后才入仓，保留准确字节长度和偏移。

## 1. 建立 Node.js 实机基线

[验证记录](../../verification/baseline.md)包含环境、双设备验收、传输协议证据和脱敏样本。

- [x] 运行现有服务的 `npm ci && npm test`，记录 Git SHA、依赖锁定版本和通过的用例。
- [x] 在隔离测试环境启动 Node.js UDP 服务。让 Java API 通过 `room_config.json` 的 `ip_host` 和 `realtime_port` 下发手机可达的地址，并检查 `/account/find_previous_or_empty` 的 `uri`。
- [x] 记录两个独立测试会话在 `0.13.4.170388` 上的握手、入房、同图移动、过图、离房与重新入房结果。用户确认移动同步及过图后会合均正常。
- [x] 对照 `0.3.11` 实机 JoinGame 与 UDP 传输记录，确认版本三元组 `284/542/170388`，以及 JoinGame 使用频道 `0` 的可靠分片。
- [x] 将复现步骤和观测边界放入 `docs/verification/baseline.md`，将最小脱敏 JoinGame 样本放入 `src/test/resources/fixtures/` 并用 Node.js 编解码器验证。

## 2. 封装 SkyENet 传输

- [x] 在 `transport/SkyEnetTransport.java` 定义 `poll(int timeoutMillis)`、`send(int peerId, int channelId, byte[] payload, boolean reliable)` 和 `close()`。事件类型覆盖连接、接收和断开，接收事件保留频道和原始字节。
- [x] 在 `src/main/native/` 用 CMake 构建 JNI 共享库，使用与锁文件相符的 SkyENet 源码，保存来源及版本。对照 Node.js 配置启用校验和，区分 UDP 绑定失败和原生库加载失败。
- [x] 在 `SkyEnetInteropIT` 用现有 JS 客户端工具或测试探针验证握手、可靠及不可靠发送、频道编号、断开回收。再覆盖端口占用和服务关闭后重新绑定。已在 Linux x86_64 的 JDK 21 容器加载实际构建的共享库，通过两个互通测试。构建和复验命令见 [README](../../../README.md)。

## 3. 迁移首期协议与单房间会话

- [x] 在 `protocol/PacketCodec.java` 定义 `decode(byte[] frame)` 和 `encode(Packet packet, VersionProfile profile)`。优先迁移基线实际命中的帧格式、JoinGame、EnterGame 和时钟消息，以 Node.js 样本断言编码字节和解码字段。
- [x] 在 `session/RoomLoop.java` 用单事件循环管理 peer、玩家、关卡和 tick。按基线迁移初始名册、加入／离开通知、超时和重连，并将收发与协议处理分开。
- [x] 在 `RoomLoopTest` 覆盖首位加入、第二位加入、重复 Join、离开、超时回收和重连。在 `PacketCodecTest` 覆盖截断包、超限包和未知版本，验证拒绝后其他会话仍能继续。

已在 Java 21 验证单元测试。另用两个 Node.js SkyENet 测试客户端连接独立的 Java JAR 实例，验证入房、名册刷新、时钟应答和离房通知。Android 实机状态同步和过图验收见阶段 4。

## 4. 迁移玩家同步、过图和房间流转

- [x] 将快照、ACK、关卡消息及状态广播放在 `protocol/snapshot/` 和 `session/`。用基线样本及两会话测试校验目标关卡收到的状态、离开关卡后的停止转发和自然过图后的名册刷新。
- [x] 逐项核对 Node.js 的 `GameMessageService` 和 `MoveService`，补齐 RPC、音乐、关卡权威等已确认使用的消息和跨房间流程。测试取消迁移、迁移超时和目标不可达后的原房间状态。
- [x] 双设备 Android 实机已通过对端移动同步和自然过图后会合。单台 Android 已通过跨房加入及目标未监听时的取消。

[Java 联机同步验收](../../verification/java-synchronization.md)记录了验证结果。

## 5. 扩展版本与管理面

- [ ] 依据现有 `VersionProfile`、`versionMatrix` 和 `versions/` 建立兼容矩阵，逐个标记抓包可用、样本通过、实机通过。每个新增版本先补 JoinGame 和首个服务端响应的样本测试。
- [ ] 对照 `httpServer.js` 与面板调用，实现健康、房间、玩家、关卡、移动状态、指标和面板所需调试路径。在管理端测试回环绑定、错误参数、空房间和退出后的探测结果。
- [ ] 保留按配置启用的抓包与轮换能力，覆盖磁盘记录关闭和写入异常。实时收发的验证记录仅使用测试环境样本。

## 6. Java-only Docker 部署

- [x] 构建多阶段镜像。用锁定版本和 SHA-512 校验直接获取 SkyENet C 源码，以同一架构编译 JNI，运行镜像只携带 JRE、JAR 和 JNI 库。
- [x] 通过容器探针检查就绪状态。UDP 绑定与房间循环完成首轮之前返回 503，开始处理事件后返回 204。验证错误配置、UDP 端口发布、停止释放和重新启动。
- [x] 让现有 LaServer API 下发 Java 容器的局域网 UDP 地址。用 `0.13.4.170388` Android 客户端验证使用该入口请求房间并成功入房。记录镜像构建和实际验证范围。
