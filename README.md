# LaRoom

LaServer 的 Java 实时房间服务。LaServer 下发房间地址，LaRoom 将通过 SkyENet 处理连接、会话和实时状态同步。

项目采用 Java 21 / Maven，已实现 SkyENet 的 IPv4 JNI 传输层。启动入口仍只打印骨架信息后退出，房间会话会在后续阶段接入。

## 构建和检查入口

使用 JDK 21 和 Maven 3.9，在仓库根目录执行

```bash
mvn verify
java -jar target/laroom-0.1.0-SNAPSHOT.jar
```

也可以使用 Docker。容器以当前用户身份生成构建产物。

```bash
docker run --rm --user "$(id -u):$(id -g)" -v "$(pwd):/workspace" -w /workspace \
  --entrypoint mvn maven:3.9-eclipse-temurin-21 -B -Dmaven.repo.local=/tmp/maven-repo verify
java -jar target/laroom-0.1.0-SNAPSHOT.jar
```

预期输出为 `LaRoom scaffold (UDP service pending)`。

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
