package com.laserver.laroom.protocol;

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

    record Player(int netId, UUID uuid, long levelId) {}
}
