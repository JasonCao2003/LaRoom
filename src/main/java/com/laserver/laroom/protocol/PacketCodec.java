package com.laserver.laroom.protocol;

import com.laserver.laroom.protocol.Packet.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Codec for the two-byte client header used by the baseline Sky build. */
public final class PacketCodec {
    private static final int CLIENT_HEADER_BYTES = 2;
    private static final int SERVER_HEADER_BYTES = 3;
    private static final int JOIN_MINIMUM_BODY_BYTES = 180;
    private static final int MOVE_PLAYER_COUNT_OFFSET = CLIENT_HEADER_BYTES + 62;
    private static final int JOIN_FINGERPRINT_OFFSET = CLIENT_HEADER_BYTES + 82;
    private static final int LEVEL_FROM_FINGERPRINT = 21;
    private static final int PLAYER_RECORD_BYTES = 37;
    private static final int MAX_TRAILING_BYTES = 8;
    private static final int LAST_KNOWN_PACKET_ID = 17;
    private final int maxPacketBytes;

    public PacketCodec(int maxPacketBytes) {
        if (maxPacketBytes < CLIENT_HEADER_BYTES) {
            throw new IllegalArgumentException("maxPacketBytes is smaller than a client header");
        }
        this.maxPacketBytes = maxPacketBytes;
    }

    public Packet decode(byte[] frame) {
        if (frame.length < CLIENT_HEADER_BYTES || frame.length > maxPacketBytes) {
            throw malformed("Invalid client frame length");
        }
        ByteBuffer bytes = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        int id = Byte.toUnsignedInt(bytes.get(0));
        return switch (id) {
            case 1 -> {
                requireBodyLength(bytes, 0);
                yield new Deferred();  // ENet reports when the connection actually closes.
            }
            case 3 -> decodeJoin(bytes);
            case 12 -> {
                requireBodyLength(bytes, Short.BYTES);
                yield new TimePing(Short.toUnsignedInt(bytes.getShort(CLIENT_HEADER_BYTES)));
            }
            default -> {
                if (id > LAST_KNOWN_PACKET_ID) {
                    throw malformed("Unknown packet ID");
                }
                yield new Deferred();
            }
        };
    }

    private static void requireBodyLength(ByteBuffer bytes, int expected) {
        int actual = bytes.remaining() - CLIENT_HEADER_BYTES;
        if (actual < expected || actual > expected + MAX_TRAILING_BYTES) {
            throw malformed("Invalid client packet body length");
        }
    }

    private static JoinGame decodeJoin(ByteBuffer bytes) {
        if (bytes.remaining() < CLIENT_HEADER_BYTES + JOIN_MINIMUM_BODY_BYTES) {
            throw malformed("Truncated JoinGame");
        }
        int movePlayers = bytes.getInt(MOVE_PLAYER_COUNT_OFFSET);
        int fingerprint = JOIN_FINGERPRINT_OFFSET;
        if (movePlayers > 0 && movePlayers <= 8) {
            int shifted = fingerprint + 16 * movePlayers;
            if (hasBaselineFingerprint(bytes, shifted)) {
                fingerprint = shifted;
            }
        }
        if (!hasBaselineFingerprint(bytes, fingerprint)) {
            throw new ProtocolException(ProtocolException.Reason.UNSUPPORTED_VERSION, "Unsupported JoinGame fingerprint");
        }
        int levelOffset = fingerprint + LEVEL_FROM_FINGERPRINT;
        if (levelOffset + Integer.BYTES > bytes.limit()) {
            throw malformed("Truncated JoinGame level");
        }
        long levelId = Integer.toUnsignedLong(bytes.getInt(levelOffset));
        if (levelId == 0 || levelId == 0xffff_ffffL) {
            throw malformed("Invalid JoinGame level");
        }
        ByteBuffer uuidBytes = bytes.duplicate().order(ByteOrder.BIG_ENDIAN);
        return new JoinGame(new UUID(uuidBytes.getLong(2), uuidBytes.getLong(10)), levelId, VersionProfile.SKY_0134_170388);
    }

    private static boolean hasBaselineFingerprint(ByteBuffer bytes, int offset) {
        return offset + 8 <= bytes.limit() && VersionProfile.SKY_0134_170388.matches(
                Short.toUnsignedInt(bytes.getShort(offset)), Short.toUnsignedInt(bytes.getShort(offset + 2)),
                bytes.getInt(offset + 4));
    }

    public byte[] encode(Packet packet, VersionProfile profile) {
        Objects.requireNonNull(profile, "profile");
        return switch (packet) {
            case EnterGame roster -> encodeRoster(roster.players(), profile);
            case TimePong pong -> serverFrame(13, 18).putShort((short) pong.requestId())
                    .putDouble(pong.receivedAt()).putDouble(pong.sentAt()).array();
            case PlayerLeft left -> serverFrame(7, 2).put((byte) left.netId()).put((byte) 0).array();
            default -> throw new IllegalArgumentException("Packet has no server encoder");
        };
    }

    private byte[] encodeRoster(List<Player> players, VersionProfile profile) {
        if (players.size() > 255) {
            throw new IllegalArgumentException("Roster exceeds the one-byte player count");
        }
        ByteBuffer frame = serverFrame(profile.enterGameId(), 1 + PLAYER_RECORD_BYTES * players.size());
        frame.put((byte) players.size());
        for (Player player : players) {
            frame.put((byte) player.netId());
            frame.order(ByteOrder.BIG_ENDIAN).putLong(player.uuid().getMostSignificantBits())
                    .putLong(player.uuid().getLeastSignificantBits()).order(ByteOrder.LITTLE_ENDIAN);
            frame.position(frame.position() + 16);  // Empty fixed-size name.
            frame.putInt((int) player.levelId());
        }
        return frame.array();
    }

    private ByteBuffer serverFrame(int id, int bodyBytes) {
        if (bodyBytes + SERVER_HEADER_BYTES > maxPacketBytes) {
            throw new IllegalArgumentException("Server frame exceeds maxPacketBytes");
        }
        return ByteBuffer.allocate(SERVER_HEADER_BYTES + bodyBytes).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) id).putShort((short) bodyBytes);
    }

    private static ProtocolException malformed(String message) {
        return new ProtocolException(ProtocolException.Reason.MALFORMED, message);
    }
}
