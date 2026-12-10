# LaRoom

[LaServer](https://github.com/JasonCao2003/LaServer) 配套的纯 Java 实时联机房间服务。

## 简介

`LaRoom` 负责承接游戏客户端的实时联机流量（原 Node.js 房间服务的 Java 迁移版）。当客户端通过 [LaServer](https://github.com/JasonCao2003/LaServer) 登录并获取房间地址后，`LaRoom` 通过 SkyENet（UDP）处理连接握手、入房名册、时钟同步、玩家与关卡状态快照、同关卡消息广播、自然过图以及单玩家跨房间流转。

目前已实现 SkyENet IPv4 JNI 传输层与单房间会话循环，并在 **`0.13.4.170388`** 双端 Android 实机上验证通过入房、移动同步、自然过图会合与跨房迁移。

## 环境介绍

| 组件 | 说明 |
| --- | --- |
| 运行与构建 | Java 21、Maven 3.9+、JUnit 5 |
| 原生传输层 | JNI + CMake 3.20+ + C/C++ 编译工具链 + `sky-enet@0.1.5`（编译生成 `liblaroom_skyenet.so`） |
| 默认端口 | UDP `25565`（`ROOM_PORT`，实时游戏流量）、HTTP `8081`（`ROOM_READY_PORT`，`/readyz` 就绪探针） |

## 使用指南（Linux 本机部署）

`LaRoom` 需与主业务服务端 [LaServer](https://github.com/JasonCao2003/LaServer) 配合使用：由 `LaServer` 的 `data/config/room_config.json` 下发 `LaRoom` 所在主机的局域网/公网 IP（`ip_host`）与 UDP 端口（`realtime_port`，默认 `25565`）。

> 提示：如果使用 [LaServer Releases](https://github.com/JasonCao2003/LaServer/releases) 提供的 `LaServer-AllInOne-linux-x64.tar.gz` 预编译整合包，里面已内置编译好的 `LaRoom` 与 `liblaroom_skyenet.so`，无需单独部署。

### 方式一：下载预编译包（免编译）

仅需安装 Java 21（Ubuntu：`sudo apt install -y openjdk-21-jre-headless`；Fedora：`sudo dnf install -y java-21-openjdk-headless`），从 [GitHub Releases](https://github.com/JasonCao2003/LaRoom/releases) 下载 `laroom-linux-x64.tar.gz` 并解压启动：

```bash
tar -xzf laroom-linux-x64.tar.gz
cd laroom
./start-laroom.sh
```

### 方式二：从源码编译部署

#### 1. 创建编译与运行环境（Ubuntu / Fedora）

#### Ubuntu / Debian

```bash
sudo apt update
sudo apt install -y openjdk-21-jdk maven cmake build-essential curl
```

#### Fedora

```bash
sudo dnf install -y java-21-openjdk-devel maven cmake gcc gcc-c++ make curl
```

### 2. 编译打包

1. **编译打包 Java 模块与运行单元测试**：

   ```bash
   mvn -B -ntp verify
   ```

   打包产物输出至 `target/laroom-0.1.0-SNAPSHOT.jar`。

2. **拉取 `sky-enet@0.1.5` 原生源码并编译 JNI 共享库**：

   ```bash
   curl --fail --silent --show-error --location --retry 3 \
     https://registry.npmjs.org/sky-enet/-/sky-enet-0.1.5.tgz -o /tmp/sky-enet.tgz
   echo '849129614d2681b48a954b17448583271639ee75c93905a73753b85789719f1b65856c2a250979d5fd932087c63c5cdf2a0c5a145fe1a76217a88c9a4af81bdf  /tmp/sky-enet.tgz' | sha512sum --check

   mkdir -p target/sky-enet
   tar -xzf /tmp/sky-enet.tgz -C target/sky-enet --strip-components=1 \
     package/enet package/package.json package/LICENSE
   rm -f /tmp/sky-enet.tgz

   cmake -S src/main/native -B target/native -DCMAKE_BUILD_TYPE=Release -DSKY_ENET_MODULE="$PWD/target/sky-enet"
   cmake --build target/native --parallel
   ```

   编译成功后将在 `target/native/` 下生成 `liblaroom_skyenet.so`。

   > 若需验证 JNI 互通测试，可执行：
   > ```bash
   > mvn -Dtest=SkyEnetInteropIT "-Dlaroom.skyEnetModule=$PWD/target/sky-enet" \
   >     "-DargLine=-Xcheck:jni -Djava.library.path='$PWD/target/native'" verify
   > ```

### 3. 启动服务

```bash
ROOM_HOST=0.0.0.0 ROOM_PORT=25565 ROOM_READY_PORT=8081 \
  java --enable-native-access=ALL-UNNAMED "-Djava.library.path=$PWD/target/native" \
  -jar target/laroom-0.1.0-SNAPSHOT.jar
```

如需后台运行：

```bash
ROOM_HOST=0.0.0.0 ROOM_PORT=25565 ROOM_READY_PORT=8081 \
  nohup java --enable-native-access=ALL-UNNAMED "-Djava.library.path=$PWD/target/native" \
  -jar target/laroom-0.1.0-SNAPSHOT.jar > laroom.log 2>&1 &
```

检查就绪探针（绑定 UDP 并进入房间循环前返回 `503`，就绪后返回 `204`）：

```bash
curl -i http://127.0.0.1:8081/readyz
```

> 说明：`ROOM_HOST` 与 `ROOM_PORT` 默认分别为 `0.0.0.0` 和 `25565`。单房间最多接受 32 个连接和 8 个玩家，未成功入房的连接 6 秒后断开；同一玩家 UUID 的现有会话离开后才允许重新入房。

### 4. 单玩家跨房间流转

先启动目标 `LaRoom` 实例，源实例启动时配置 `ROOM_MOVE_TARGET=<目标IP>:<目标端口>` 和 `ROOM_MOVE_CONTROL_PORT=18085`，随后在源主机触发流转（仅监听回环地址）：

```bash
curl -X POST -H 'X-LaRoom-Control: move' 'http://127.0.0.1:18085/move?playerId=1'
```

返回 `HTTP 202` 表示已排队；若目标不可达、拒绝或 10 秒超时，将结束本次迁移并保留源房间连接。

### 相关仓库与文档

- 主业务服务端：[LaServer](https://github.com/JasonCao2003/LaServer)
- [迁移设计](docs/superpowers/specs/2026-12-10-laroom-design.md)
- [迁移计划与验收步骤](docs/superpowers/plans/2026-12-10-room-service-migration.md)
