# LaRoom

LaServer 的 Java 实时房间服务。LaServer 下发房间地址，LaRoom 将通过 SkyENet 处理连接、会话和实时状态同步。

项目采用 Java 21 / Maven，已实现 SkyENet 的 IPv4 JNI 传输和 `0.13.4.170388` 的单房间会话。当前处理入房名册、时钟、玩家与关卡快照、同关卡消息、自然过图及单玩家房间流转。

## 构建和运行

使用 JDK 21 和 Maven 3.9，在仓库根目录执行 `mvn verify`。构建下文的 JNI 库后，在独立测试端口启动房间服务。

```bash
ROOM_HOST=127.0.0.1 ROOM_PORT=25567 \
  java "-Djava.library.path=$PWD/target/native" -jar target/laroom-0.1.0-SNAPSHOT.jar
```

`ROOM_HOST` 和 `ROOM_PORT` 默认分别为 `0.0.0.0` 和 `25565`。示例端口只对本机开放。局域网测试时需绑定可达的 IPv4 地址，并让测试 API 下发对应的 UDP 地址。服务最多接受 32 个连接和 8 个玩家，未成功入房的连接 6 秒后发起断开。同一玩家 UUID 的现有会话离开后才允许重新入房。

## 触发单玩家房间流转

先运行目标 LaRoom 实例。源实例启动时设置 `ROOM_MOVE_TARGET=192.168.1.99:25568` 和 `ROOM_MOVE_CONTROL_PORT=18085`，然后在源主机执行

```bash
curl -X POST -H 'X-LaRoom-Control: move' 'http://127.0.0.1:18085/move?playerId=1'
```

操作端口只监听回环地址，`playerId` 使用源实例日志中的房间玩家编号。HTTP 202 表示已排队。切换请求保留源连接供客户端建立目标连接，拒绝、取消或等待 10 秒超时会结束这次迁移尝试。

## 构建并验证 SkyENet JNI

需要 JDK 21、Maven、CMake 3.20 或以上，以及 C/C++ 构建工具。原生源码从 Node.js 房间服务的锁定依赖取得。在 `../LaServer_PY/services/room-service` 执行 `npm ci` 后，回到本仓库执行

```bash
sky_enet_module="$(realpath ../LaServer_PY/services/room-service/node_modules/sky-enet)"
cmake -S src/main/native -B target/native -DSKY_ENET_MODULE="$sky_enet_module"
cmake --build target/native
mvn -Dtest=SkyEnetInteropIT "-Dlaroom.skyEnetModule=$sky_enet_module" \
    "-DargLine=-Xcheck:jni -Djava.library.path='$PWD/target/native'" verify
```

CMake 检查依赖包是 `sky-enet@0.1.5`，并构建 `target/native/liblaroom_skyenet.so`。互通测试在本机回环地址开临时 UDP 端口，用 Node.js 客户端验证两个频道、可靠分片、非可靠收发、断开、端口占用和释放。常规 `mvn verify` 仍可独立构建 Java 模块。

房间循环应使用短超时持续调用 `poll`。它推进连接、取出接收事件并发送已入队的数据。peer ID 只在该次连接内有效，断开后对应的槽位可以重用。

## 迁移文档

- [迁移设计](docs/superpowers/specs/2026-12-10-laroom-design.md)
- [迁移计划与验收步骤](docs/superpowers/plans/2026-12-10-room-service-migration.md)

## Docker 部署（纯 Java，无 Node.js）

多阶段 [Dockerfile](Dockerfile) 在构建阶段拉取并校验 `sky-enet@0.1.5` C 源码（SHA-512），编译 `liblaroom_skyenet.so` 与 `laroom.jar`，运行阶段仅包含 `eclipse-temurin:21-jre-noble`、JAR 与 JNI 库（非 root 用户 `10001:10001`）。

```bash
docker build -t laroom:0.1.0 .
docker run -d --name laroom -p 25565:25565/udp laroom:0.1.0
```

容器通过 `ROOM_READY_PORT`（默认 `8081`）在回环地址提供 `/readyz` 就绪探针（未就绪返回 `503`，UDP 绑定并进入房间循环后返回 `204`）。
