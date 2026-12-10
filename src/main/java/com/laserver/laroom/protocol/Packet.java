package com.laserver.laroom.protocol;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.UUID;

public sealed interface Packet {
    record JoinGame(UUID playerUuid, long levelId, VersionProfile profile) implements Packet {}
    record TimePing(int requestId) implements Packet {}
    record TimePong(int requestId, double receivedAt, double sentAt) implements Packet {}
    record EnterGame(List<Player> players) implements Packet {
        public EnterGame {
            players = List.copyOf(players);
        }
    }
    record PlayerLeft(int netId) implements Packet {}
    record Deferred() implements Packet {}
    record LevelUpdate(int generation, long levelId, int levelHash) implements Packet {}
    record PlayerChangedLevel(int netId, long levelId) implements Packet {}

    record GameMessage(int type, int generation, int source, byte[] body) implements Packet {
        public static final int RPC = 2;
        public static final int PLAYER_STATE = 3;
        public static final int ELECT = 8;
        public static final int REVOKE = 9;
        public static final int REVOKE_ACK = 10;
        public static final int LEVEL_STATE = 11;
        public static final int HEARTBEAT = 12;
        public static final int ACK = 14;
        public static final int METRICS = 16;
    }

    record MoveGame(InetSocketAddress target, long nonce) implements Packet {}
    record MoveResult(int result) implements Packet {}
    record CancelMove(int reason) implements Packet {}

    record Player(int netId, UUID uuid, long levelId) {}
}
