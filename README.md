# LaRoom

[LaServer](https://github.com/JasonCao2003/LaServer) 配套的纯 Java 实时联机房间服务。

## 简介

`LaRoom` 负责承接游戏客户端的实时联机流量（原 Node.js 房间服务的 Java 迁移版）。当客户端通过 [LaServer](https://github.com/JasonCao2003/LaServer) 登录并获取房间地址后，`LaRoom` 通过 SkyENet（UDP）处理连接握手、入房名册、时钟同步、玩家与关卡状态快照、同关卡消息广播、自然过图以及单玩家跨房间流转。

目前已实现 SkyENet IPv4 JNI 传输层与单房间会话循环，并在 **`0.13.4.170388`** 双端 Android 实机上验证通过入房、移动同步、自然过图会合与跨房迁移。

## 环境介绍

| 组件 | 说明 |
| --- | --- |
| 运行与构建 | Java 21、Maven 3.9+、JUnit 5 |
| 原生传输层 | JNI + CMake 3.20+ + C/C++ 构建工具 + `sky-enet@0.1.5`（生成 `liblaroom_skyenet.so`） |
| 容器化部署 | Docker（多阶段构建，内置编译 JNI，运行镜像基于 `eclipse-temurin:21-jre-noble`，无 Node.js 依赖） |
| 默认端口 | UDP `25565`（`ROOM_PORT`，实时游戏流量）、HTTP `8081`（`ROOM_READY_PORT`，`/readyz` 就绪探针） |

## 使用指南

`LaRoom` 需与主业务服务端 [LaServer](https://github.com/JasonCao2003/LaServer) 配合使用：由 `LaServer` 的 `data/config/room_config.json` 下发 `LaRoom` 所在主机的局域网/公网 IP（`ip_host`）与 UDP 端口（`realtime_port`，默认 `25565`）。

### 1. Docker 部署（推荐，纯 Java 无 Node.js）

多阶段 [Dockerfile](Dockerfile) 会在构建阶段自动拉取并校验 `sky-enet@0.1.5` C 源码（SHA-512），编译 `liblaroom_skyenet.so` 与 `laroom.jar`，最终运行镜像以非 root 用户 `10001:10001` 运行：

```bash
docker build -t laroom:0.1.0 .
docker run -d --name laroom -p 25565:25565/udp laroom:0.1.0
```

容器内 `ROOM_READY_PORT`（默认 `8081`）在回环地址提供 `/readyz` 就绪探针：UDP 绑定并进入房间循环前返回 `503`，就绪后返回 `204`。

若需与 `LaServer` 一并启停，可直接使用工作区统一脚本：

```bash
../scripts/start-docker.sh start    # 一键启动 MySQL、LaServer、Nginx 与 LaRoom
```

### 2. 本机构建与运行

1. **编译 Java 与运行测试**：

   ```bash
   mvn verify
   ```

2. **构建 SkyENet JNI 共享库**（需提前准备 `sky-enet@0.1.5` 源码目录，例如 `../LaServer_PY/services/room-service/node_modules/sky-enet`）：

   ```bash
   sky_enet_module="$(realpath ../LaServer_PY/services/room-service/node_modules/sky-enet)"
   cmake -S src/main/native -B target/native -DCMAKE_BUILD_TYPE=Release -DSKY_ENET_MODULE="$sky_enet_module"
   cmake --build target/native
   ```

   如需运行 JNI 互通测试：

   ```bash
   mvn -Dtest=SkyEnetInteropIT "-Dlaroom.skyEnetModule=$sky_enet_module" \
       "-DargLine=-Xcheck:jni -Djava.library.path='$PWD/target/native'" verify
   ```

3. **启动房间服务**：

   ```bash
   ROOM_HOST=0.0.0.0 ROOM_PORT=25565 \
     java --enable-native-access=ALL-UNNAMED "-Djava.library.path=$PWD/target/native" \
     -jar target/laroom-0.1.0-SNAPSHOT.jar
   ```

   也可使用工作区本地启动脚本一键拉起 `LaServer` 与 `LaRoom`：

   ```bash
   ../scripts/start-local.sh start
   ```

> 说明：`ROOM_HOST` 与 `ROOM_PORT` 默认分别为 `0.0.0.0` 和 `25565`。单房间最多接受 32 个连接和 8 个玩家，未成功入房的连接 6 秒后断开；同一玩家 UUID 的现有会话离开后才允许重新入房。

### 3. 单玩家跨房间流转

先启动目标 `LaRoom` 实例，源实例启动时配置 `ROOM_MOVE_TARGET=<目标IP>:<目标端口>` 和 `ROOM_MOVE_CONTROL_PORT=18085`，随后在源主机触发流转（仅监听回环地址）：

```bash
curl -X POST -H 'X-LaRoom-Control: move' 'http://127.0.0.1:18085/move?playerId=1'
```

返回 `HTTP 202` 表示已排队；若目标不可达、拒绝或 10 秒超时，将结束本次迁移并保留源房间连接。

### 相关仓库与文档

- 主业务服务端：[LaServer](https://github.com/JasonCao2003/LaServer)
- [迁移设计](docs/superpowers/specs/2026-12-10-laroom-design.md)
- [迁移计划与验收步骤](docs/superpowers/plans/2026-12-10-room-service-migration.md)
