package com.laserver.laroom.session;

import com.laserver.laroom.protocol.Packet;
import com.laserver.laroom.protocol.Packet.*;
import com.laserver.laroom.protocol.PacketCodec;
import com.laserver.laroom.protocol.ProtocolException;
import com.laserver.laroom.protocol.VersionProfile;
import com.laserver.laroom.transport.SkyEnetTransport.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** Single-threaded session state driven by transport events and a monotonic clock. */
public final class RoomLoop {
    public interface Output {
        void send(int peerId, byte[] frame) throws IOException;
        void disconnect(int peerId);
    }

    private static final System.Logger LOG = System.getLogger(RoomLoop.class.getName());
    private static final long JOIN_TIMEOUT_NANOS = 6_000_000_000L;
    private static final int BAD_PACKET_LIMIT = 8;
    private final Map<Integer, Session> sessions = new LinkedHashMap<>();
    private final Map<Integer, Player> players = new LinkedHashMap<>();
    private final PacketCodec codec;
    private final Output output;
    private final LongSupplier clock;
    private final int maxPlayers;
    private final long startedAt;

    public RoomLoop(PacketCodec codec, Output output, LongSupplier clock, int maxPlayers) {
        if (maxPlayers < 1 || maxPlayers > 8) {
            throw new IllegalArgumentException("maxPlayers must be between 1 and 8");
        }
        this.codec = codec;
        this.output = output;
        this.clock = clock;
        this.maxPlayers = maxPlayers;
        this.startedAt = clock.getAsLong();
    }

    public void accept(Event event) {
        switch (event) {
            case Connected connect -> sessions.putIfAbsent(connect.peerId(), new Session(clock.getAsLong()));
            case Received received -> receive(received.peerId(), received.payload());
            case Disconnected disconnected -> leave(disconnected.peerId());
        }
    }

    public void tick() {
        long now = clock.getAsLong();
        var expired = new ArrayList<Integer>();
        sessions.forEach((peer, session) -> {
            if (session.player == null && now - session.connectedAt >= JOIN_TIMEOUT_NANOS) {
                expired.add(peer);
            }
        });
        expired.forEach(this::disconnect);
    }

    public int playerCount() {
        return players.size();
    }

    private void receive(int peer, byte[] frame) {
        Session session = sessions.get(peer);
        if (session == null) {
            return;
        }
        final Packet packet;
        try {
            packet = codec.decode(frame);
        } catch (ProtocolException invalid) {
            if (invalid.reason() == ProtocolException.Reason.UNSUPPORTED_VERSION || ++session.badPackets >= BAD_PACKET_LIMIT) {
                disconnect(peer);
            }
            return;
        }

        switch (packet) {
            case JoinGame join -> join(peer, session, join);
            case TimePing ping -> {
                double receivedAt = seconds();
                send(peer, new TimePong(ping.requestId(), receivedAt, seconds()));
            }
            default -> { /* Protocol messages owned by later migration stages. */ }
        }
    }

    private void join(int peer, Session session, JoinGame request) {
        if (session.player != null) {
            return;
        }
        boolean uuidInUse = players.values().stream().anyMatch(player -> player.uuid().equals(request.playerUuid()));
        if (uuidInUse || players.size() == maxPlayers) {
            disconnect(peer);
            return;
        }
        int netId = 1;
        while (players.containsKey(netId)) {
            netId++;
        }
        Player player = new Player(netId, request.playerUuid(), request.levelId());
        session.player = player;
        players.put(netId, player);
        EnterGame roster = new EnterGame(new ArrayList<>(players.values()));
        byte[] frame = codec.encode(roster, request.profile());
        sendFrame(peer, frame);
        sessions.forEach((otherPeer, other) -> {
            if (otherPeer != peer && other.player != null) {
                sendFrame(otherPeer, frame);
            }
        });
        LOG.log(System.Logger.Level.INFO, "Player {0} joined level {1}", netId, Long.toUnsignedString(player.levelId()));
    }

    private void disconnect(int peer) {
        leave(peer);
        output.disconnect(peer);
    }

    private void leave(int peer) {
        Session session = sessions.remove(peer);
        if (session != null && session.player != null) {
            int netId = session.player.netId();
            players.remove(netId);
            byte[] frame = codec.encode(new PlayerLeft(netId), VersionProfile.SKY_0134_170388);
            sessions.forEach((otherPeer, other) -> {
                if (other.player != null) {
                    sendFrame(otherPeer, frame);
                }
            });
        }
    }

    private void send(int peer, Packet packet) {
        sendFrame(peer, codec.encode(packet, VersionProfile.SKY_0134_170388));
    }

    private void sendFrame(int peer, byte[] frame) {
        try {
            output.send(peer, frame);
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.WARNING, "Send to peer " + peer + " failed", failure);
        }
    }

    private double seconds() {
        return (clock.getAsLong() - startedAt) / 1_000_000_000.0;
    }

    private static final class Session {
        private final long connectedAt;
        private int badPackets;
        private Player player;

        private Session(long connectedAt) {
            this.connectedAt = connectedAt;
        }
    }
}
