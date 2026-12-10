# LaRoom

LaServer 的 Java 实时房间服务。LaServer 下发房间地址，LaRoom 将通过 SkyENet 处理连接、会话和实时状态同步。

当前提交提供 Java 21 / Maven 骨架。启动入口打印骨架信息后退出。UDP 传输将在迁移计划的第 2 阶段接入。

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

## 迁移文档

- [迁移设计](docs/superpowers/specs/2026-12-10-laroom-design.md)
- [迁移计划与验收步骤](docs/superpowers/plans/2026-12-10-room-service-migration.md)
