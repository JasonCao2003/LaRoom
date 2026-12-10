FROM maven:3.9-eclipse-temurin-21 AS build

RUN apt-get update \
    && apt-get install -y --no-install-recommends build-essential cmake curl \
    && rm -rf /var/lib/apt/lists/*

# Same SkyENet 0.1.5 archive and integrity as the original room service lockfile.
# Only the native sources and licensing metadata are needed.
RUN curl --fail --silent --show-error --location --retry 3 \
        https://registry.npmjs.org/sky-enet/-/sky-enet-0.1.5.tgz -o /tmp/sky-enet.tgz \
    && echo '849129614d2681b48a954b17448583271639ee75c93905a73753b85789719f1b65856c2a250979d5fd932087c63c5cdf2a0c5a145fe1a76217a88c9a4af81bdf  /tmp/sky-enet.tgz' | sha512sum --check \
    && mkdir /sky-enet \
    && tar -xzf /tmp/sky-enet.tgz -C /sky-enet --strip-components=1 \
        package/enet package/package.json package/LICENSE \
    && rm /tmp/sky-enet.tgz

WORKDIR /build
COPY pom.xml .
COPY src src
RUN mvn -B -ntp verify \
    && cmake -S src/main/native -B target/native -DCMAKE_BUILD_TYPE=Release -DSKY_ENET_MODULE=/sky-enet \
    && cmake --build target/native --parallel

FROM eclipse-temurin:21-jre-noble

WORKDIR /opt/laroom
COPY --from=build /build/target/laroom-0.1.0-SNAPSHOT.jar laroom.jar
COPY --from=build /build/target/native/liblaroom_skyenet.so lib/
COPY --from=build /sky-enet/LICENSE licenses/sky-enet.txt
COPY --from=build /sky-enet/enet/LICENSE licenses/enet.txt

ENV ROOM_HOST=0.0.0.0 ROOM_PORT=25565 ROOM_READY_PORT=8081
EXPOSE 25565/udp
USER 10001:10001

HEALTHCHECK --interval=10s --timeout=3s --start-period=5s \
    CMD curl --fail --silent --max-time 2 "http://127.0.0.1:${ROOM_READY_PORT}/readyz"
ENTRYPOINT ["java", "-Djava.library.path=/opt/laroom/lib", "-jar", "/opt/laroom/laroom.jar"]
