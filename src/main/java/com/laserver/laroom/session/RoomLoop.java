package com.laserver.laroom.session;

import com.laserver.laroom.protocol.Packet;
import com.laserver.laroom.protocol.Packet.*;
import com.laserver.laroom.protocol.PacketCodec;
import com.laserver.laroom.protocol.ProtocolException;
import com.laserver.laroom.protocol.VersionProfile;
import com.laserver.laroom.transport.SkyEnetTransport.*;
import com.laserver.laroom.protocol.snapshot.SnapshotChannel;
import static com.laserver.laroom.protocol.Packet.GameMessage.*;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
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

        default void sendReliable(int peerId, byte[] frame) throws IOException {
            send(peerId, frame);
        }
    }

    private static final System.Logger LOG = System.getLogger(RoomLoop.class.getName());
    private static final long JOIN_TIMEOUT_NANOS = 6_000_000_000L;
    private static final int BAD_PACKET_LIMIT = 8;
    private static final long MOVE_TIMEOUT_NANOS = 10_000_000_000L;
    private static final int MOVE_FAILED = 1;
    private static final int MAX_GAME_MSG_TYPE = 16;
    private final Map<Integer, Session> sessions = new LinkedHashMap<>();
    private final Map<Integer, Player> players = new LinkedHashMap<>();
    private final Map<Long, Level> levels = new LinkedHashMap<>();
    private long moveNonce;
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
        sessions.forEach((peer, session) -> {
            if (session.moving && now - session.moveStartedAt >= MOVE_TIMEOUT_NANOS) {
                cancelMove(peer, session, MOVE_FAILED);
            }
        });
    }

    public int playerCount() {
        return players.size();
    }

    /** Request a handoff without dropping the current connection before the client leaves. */
    public boolean requestMove(int netId, InetSocketAddress target) {
        if (target == null || !(target.getAddress() instanceof Inet4Address address)
                || address.isAnyLocalAddress() || address.isMulticastAddress() || target.getPort() == 0) {
            return false;
        }
        for (var entry : sessions.entrySet()) {
            Session session = entry.getValue();
            if (session.player == null || session.player.netId() != netId || session.moving) {
                continue;
            }
            byte[] frame = encode(new MoveGame(target, ++moveNonce));
            try {
                output.sendReliable(entry.getKey(), frame);
            } catch (IOException failure) {
                LOG.log(System.Logger.Level.WARNING, "Could not send MoveGame", failure);
                return false;
            }
            session.moving = true;
            session.moveStartedAt = clock.getAsLong();
            LOG.log(System.Logger.Level.INFO, "Move requested for player {0} to {1}", netId, target);
            return true;
        }
        return false;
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
            case LevelUpdate level -> {
                if (session.player != null) changeLevel(peer, session, level);
            }
            case GameMessage message -> {
                if (session.player != null) gameMessage(peer, session, message);
            }
            case MoveResult result -> {
                if (result.result() != 0) cancelMove(peer, session, result.result());
            }
            case CancelMove cancel -> cancelMove(peer, session, cancel.reason());
            default -> { /* Deferred packet. */ }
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
        levelState(player.levelId()).setAuthorityIfAbsent(peer);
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
            forgetCachedState(session.player.levelId(), netId);
            rebalance(session.player.levelId());
            byte[] frame = codec.encode(new PlayerLeft(netId), VersionProfile.SKY_0134_170388);
            sessions.forEach((otherPeer, other) -> {
                if (other.player != null) {
                    sendFrame(otherPeer, frame);
                }
            });
        }
    }

    private void changeLevel(int peer, Session session, LevelUpdate update) {
        Player previous = session.player;
        boolean changed = previous.levelId() != update.levelId();
        if (changed || session.generation != update.generation()) {
            session.playerSnapshots.resetWriter();
            session.levelSnapshots.resetWriter();
        }
        session.levelHash = update.levelHash();
        session.generation = update.generation();
        if (changed) {
            session.player = new Player(previous.netId(), previous.uuid(), update.levelId());
            players.put(previous.netId(), session.player);
            forgetCachedState(previous.levelId(), previous.netId());
            rebalance(previous.levelId());
        }
        if (!rebalance(update.levelId())) {
            var state = levelState(update.levelId());
            sendElect(peer, session, state, ELECT);
        }
        byte[] levelChanged = encode(new PlayerChangedLevel(previous.netId(), update.levelId()));
        sessions.forEach((other, member) -> {
            if (other != peer && member.player != null) {
                sendFrame(other, levelChanged);
            }
        });
        if (changed) {
            List<Player> roster = players.values().stream().filter(p -> p.levelId() == update.levelId()).toList();
            byte[] frame = encode(new EnterGame(roster));
            sessions.forEach((other, member) -> {
                if (inLevel(member, update.levelId())) {
                    sendFrame(other, frame);
                }
            });
        }
        LOG.log(System.Logger.Level.INFO, "Player {0} level {1} -> {2}", previous.netId(), previous.levelId(), update.levelId());
    }

    // Returns true if changing the authority already sent an Elect to everyone in this level.
    private boolean rebalance(long levelId) {
        Level level = levelState(levelId);
        Session current = sessions.get(level.authority);
        if (inLevel(current, levelId)) {
            return false;
        }
        level.authority = sessions.entrySet().stream().filter(entry -> inLevel(entry.getValue(), levelId))
                .map(Map.Entry::getKey).findFirst().orElse(null);
        if (level.authority == null) {
            levels.remove(levelId);
        } else {
            electLevel(levelId, level);
        }
        return true;
    }

    private void electLevel(long levelId, Level level) {
        sessions.forEach((peer, session) -> {
            if (inLevel(session, levelId)) {
                sendElect(peer, session, level, ELECT);
            }
        });
    }

    private void gameMessage(int peer, Session session, GameMessage message) {
        if (message.generation() != session.generation) {
            return;
        }
        byte[] body = message.body();
        Level level = levelState(session.player.levelId());
        switch (message.type()) {
            case PLAYER_STATE, LEVEL_STATE -> relaySnapshot(peer, session, message.type(), body, level);
            case ACK -> {
                session.playerSnapshots.ack(unsigned(body[0]));
                session.levelSnapshots.ack(unsigned(body[1]));
            }
            case HEARTBEAT -> {
                long requestedLevel = Integer.toUnsignedLong(ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).getInt(2));
                if (requestedLevel == session.player.levelId() && level.authority == null) {
                    level.authority = peer;
                }
            }
            case REVOKE -> revoke(peer, session, level, body);
            case REVOKE_ACK, METRICS -> { }
            default -> {
                if (message.type() <= MAX_GAME_MSG_TYPE) {
                    relay(peer, session, message.type(), body);
                }
            }
        }
    }

    private void relay(int peer, Session session, int type, byte[] body) {
        sessions.forEach((other, member) -> {
            if (other != peer && inLevel(member, session.player.levelId())) {
                send(other, new GameMessage(type, member.generation, session.player.netId(), body));
            }
        });
    }

    private void relaySnapshot(int peer, Session session, int type, byte[] body, Level level) {
        boolean playerState = type == PLAYER_STATE;
        if (!playerState && !java.util.Objects.equals(level.authority, peer)) {
            return;
        }
        SnapshotChannel channel = playerState ? session.playerSnapshots : session.levelSnapshots;
        byte[] decoded = channel.read(unsigned(body[0]), unsigned(body[1]), unsigned(body[2]),
                Arrays.copyOfRange(body, 3, body.length));
        if (decoded == null) {
            return;
        }
        if (body[0] != 0) {
            send(peer, new GameMessage(ACK, session.generation, 0,
                    new byte[]{(byte) session.playerSnapshots.latestSequence(), (byte) session.levelSnapshots.latestSequence()}));
        }

        byte[] data;
        if (playerState) {
            data = littleEndian(5 + decoded.length).put((byte) session.player.netId()).putInt(decoded.length).put(decoded).array();
        } else {
            level.cached = decoded;
            level.cacheSource = session.player.netId();
            level.cachedHash = session.levelHash;
            data = decoded;
        }
        sessions.forEach((other, member) -> {
            if (other != peer && inLevel(member, session.player.levelId())) {
                sendSnapshot(other, member, type, session.player.netId(), data);
            }
        });
    }

    private void revoke(int peer, Session session, Level level, byte[] body) {
        long levelId = session.player.levelId();
        if (level.authority == null || level.authority == peer) {
            level.authority = sessions.entrySet().stream()
                    .filter(entry -> entry.getKey() != peer && inLevel(entry.getValue(), levelId))
                    .map(Map.Entry::getKey).findFirst().orElse(null);
            if (level.authority != null) {
                electLevel(levelId, level);
            } else {
                level.cached = null;
            }
            int reason = body.length >= 3 ? Short.toUnsignedInt(ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).getShort(1)) : 0;
            relay(peer, session, REVOKE, littleEndian(3).put((byte) session.player.netId()).putShort((short) reason).array());
        }
        sendElect(peer, session, level, REVOKE_ACK);
    }

    private void sendElect(int peer, Session target, Level level, int type) {
        Session authority = sessions.get(level.authority);
        int elected = authority == null ? target.player.netId() : authority.player.netId();
        byte[] data = littleEndian(38).put((byte) elected).putInt((int) target.player.levelId())
                .putInt(11, level.cached == null ? 0 : level.cachedHash).array();
        sendSnapshot(peer, target, type, type == ELECT ? 0 : elected, data);
        if (type == ELECT && level.cached != null && level.cached.length > 0 && level.cacheSource != target.player.netId()) {
            sendSnapshot(peer, target, LEVEL_STATE, level.cacheSource, level.cached);
        }
    }

    private void sendSnapshot(int peer, Session target, int type, int source, byte[] data) {
        SnapshotChannel stream = type == PLAYER_STATE ? target.playerSnapshots : target.levelSnapshots;
        SnapshotChannel.Frame frame = stream.write(data);
        if (frame == null || (type == REVOKE_ACK && frame.sequence() == 0 && frame.base() == 0)) {
            return;
        }
        byte[] body = littleEndian(3 + frame.payload().length).put((byte) frame.sequence())
                .put((byte) frame.base()).put((byte) frame.checksum()).put(frame.payload()).array();
        send(peer, new GameMessage(type, target.generation, source, body));
    }

    private void cancelMove(int peer, Session session, int reason) {
        if (session.moving) {
            session.moving = false;
            send(peer, new CancelMove(reason));
        }
    }

    private void forgetCachedState(long levelId, int netId) {
        Level level = levels.get(levelId);
        if (level != null && level.cacheSource == netId) {
            level.cached = null;
        }
    }

    private Level levelState(long levelId) {
        return levels.computeIfAbsent(levelId, ignored -> new Level());
    }

    private static boolean inLevel(Session session, long levelId) {
        return session != null && session.player != null && session.player.levelId() == levelId;
    }

    private static int unsigned(byte value) {
        return Byte.toUnsignedInt(value);
    }

    private static ByteBuffer littleEndian(int length) {
        return ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
    }

    private byte[] encode(Packet packet) {
        return codec.encode(packet, VersionProfile.SKY_0134_170388);
    }

    private void send(int peer, Packet packet) {
        sendFrame(peer, encode(packet));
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
        private int generation = 1;
        private int levelHash;
        private final SnapshotChannel playerSnapshots = new SnapshotChannel();
        private final SnapshotChannel levelSnapshots = new SnapshotChannel();
        private boolean moving;
        private long moveStartedAt;

        private Session(long connectedAt) {
            this.connectedAt = connectedAt;
        }
    }

    private static final class Level {
        private Integer authority;
        private byte[] cached;
        private int cacheSource;
        private int cachedHash;

        private void setAuthorityIfAbsent(int peer) {
            if (authority == null) {
                authority = peer;
            }
        }
    }
}
