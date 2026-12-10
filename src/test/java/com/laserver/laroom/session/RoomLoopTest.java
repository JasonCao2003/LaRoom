package com.laserver.laroom.session;

import com.laserver.laroom.protocol.PacketCodec;
import com.laserver.laroom.transport.SkyEnetTransport.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RoomLoopTest {
    record Send(int peer, int id, int firstPayloadByte) {}

    static class Sink implements RoomLoop.Output {
        final List<Send> sent = new ArrayList<>();
        final List<Integer> disconnected = new ArrayList<>();

        @Override
        public void send(int peerId, byte[] frame) {
            sent.add(new Send(peerId, Byte.toUnsignedInt(frame[0]), Byte.toUnsignedInt(frame[3])));
        }

        @Override
        public void disconnect(int peerId) {
            disconnected.add(peerId);
        }
    }

    private final AtomicLong time = new AtomicLong();
    private final Sink sink = new Sink();
    private final RoomLoop room = new RoomLoop(new PacketCodec(16384), sink, time::get, 8);

    @Test
    void publishesFullRosterOnJoinAndPlayerLeftOnDisconnect() {
        connectAndJoin(4, 1);
        assertEquals(List.of(new Send(4, 17, 1)), sink.sent);
        connectAndJoin(5, 2);
        assertEquals(List.of(new Send(5, 17, 2), new Send(4, 17, 2)), sink.sent.subList(1, 3));
        room.accept(new Received(5, 0, true, join(2)));
        assertEquals(3, sink.sent.size());
        room.accept(new Disconnected(5, 0));
        assertEquals(new Send(4, 7, 2), sink.sent.getLast());
        assertEquals(1, room.playerCount());
    }

    @Test
    void expiresPendingSessionAndAllowsPeerSlotReuse() {
        room.accept(new Connected(4));
        time.set(5_999_000_000L);
        room.tick();
        assertTrue(sink.disconnected.isEmpty());
        time.set(6_000_000_000L);
        room.tick();
        assertEquals(List.of(4), sink.disconnected);
        room.accept(new Received(4, 0, true, join(1)));
        assertEquals(0, room.playerCount());
        room.accept(new Disconnected(4, 0));
        connectAndJoin(4, 1);
        assertEquals(1, room.playerCount());
    }

    @Test
    void duplicateUuidCannotEvictTheCurrentPlayerAndCanRejoinAfterDeparture() {
        connectAndJoin(4, 1);
        connectAndJoin(5, 1);
        assertEquals(List.of(5), sink.disconnected);
        assertEquals(1, room.playerCount());
        room.accept(new Disconnected(5, 0));
        room.accept(new Received(4, 0, false, new byte[]{12, 0, 42, 0}));
        assertEquals(new Send(4, 13, 42), sink.sent.getLast());
        room.accept(new Disconnected(4, 0));
        connectAndJoin(5, 1);
        assertEquals(new Send(5, 17, 1), sink.sent.getLast());
    }

    @Test
    void rejectsUnsupportedVersionsWithoutInterruptingExistingPlayers() {
        connectAndJoin(4, 1);
        room.accept(new Connected(9));
        byte[] unknown = join(2);
        unknown[86] = 0;
        room.accept(new Received(9, 0, true, unknown));
        assertEquals(List.of(9), sink.disconnected);
        room.accept(new Received(4, 0, false, new byte[]{12, 0, 42, 0}));
        assertEquals(new Send(4, 13, 42), sink.sent.getLast());
        assertEquals(1, room.playerCount());
    }

    @Test
    void keepsPeerUntilTransportDisconnectAndIgnoresDeferredPackets() {
        connectAndJoin(4, 1);
        for (int i = 0; i < 9; i++) {
            room.accept(new Received(4, 0, false, new byte[]{16, 0}));
        }
        room.accept(new Received(4, 0, false, new byte[]{1, 0}));
        assertTrue(sink.disconnected.isEmpty());
        assertEquals(1, room.playerCount());
        room.accept(new Disconnected(4, 0));
        assertEquals(0, room.playerCount());
    }

    @Test
    void closesOnlyThePeerThatExceedsTheMalformedPacketLimit() {
        connectAndJoin(4, 1);
        connectAndJoin(5, 2);
        for (int i = 0; i < 7; i++) {
            room.accept(new Received(5, 0, false, new byte[]{12, 0, 42}));
        }
        assertEquals(2, room.playerCount());
        room.accept(new Received(5, 0, false, new byte[16385]));
        assertEquals(List.of(5), sink.disconnected);
        assertEquals(new Send(4, 7, 2), sink.sent.getLast());
        assertEquals(1, room.playerCount());
    }

    private void connectAndJoin(int peer, int uuid) {
        room.accept(new Connected(peer));
        room.accept(new Received(peer, 0, true, join(uuid)));
    }

    private static byte[] join(int uuid) {
        return ByteBuffer.allocate(1929).order(ByteOrder.LITTLE_ENDIAN)
                .put(0, (byte) 3).put(2, (byte) uuid)
                .putShort(84, (short) 284).putShort(86, (short) 542)
                .putInt(88, 170388).putInt(105, (int) 3106577860L).array();
    }
}
