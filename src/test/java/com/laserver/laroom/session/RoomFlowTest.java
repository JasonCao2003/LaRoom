package com.laserver.laroom.session;

import com.laserver.laroom.protocol.PacketCodec;
import com.laserver.laroom.protocol.snapshot.SnapshotChannel;
import com.laserver.laroom.transport.SkyEnetTransport.*;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RoomFlowTest {
    record Sent(int peer, byte[] frame) {
        int id() { return Byte.toUnsignedInt(frame[0]); }
        int type() { return Byte.toUnsignedInt(frame[3]); }
    }

    private final List<Sent> sent = new ArrayList<>();
    private final List<Integer> disconnected = new ArrayList<>();
    private final AtomicLong clock = new AtomicLong();
    private final RoomLoop room = new RoomLoop(new PacketCodec(16384), new RoomLoop.Output() {
        public void send(int peer, byte[] frame) { sent.add(new Sent(peer, frame)); }
        public void disconnect(int peer) { disconnected.add(peer); }
    }, clock::get, 8);

    @Test
    void relaysStateAndRpcOnlyWithinCurrentLevelAndResendsRosterAfterChangingLevel() {
        join(4, 20);
        join(5, 20);
        join(6, 30);
        level(4, 1, 20);
        level(5, 1, 20);
        level(6, 1, 30);
        sent.clear();
        byte[] raw = {4, 7};
        receive(4, 14, 0, 3, 1, 99, 2, 0, SnapshotChannel.checksum(raw), 4, 7);
        assertEquals(List.of(4, 5), sent.stream().map(Sent::peer).toList());
        assertEquals(14, sent.get(0).type());
        assertEquals(3, sent.get(1).type());
        assertArrayEquals(new byte[]{1, 2, 0, 0, 0, 4, 7},
                java.util.Arrays.copyOfRange(sent.get(1).frame(), 9, 16));

        sent.clear();
        level(4, 2, 30);
        assertEquals(List.of(4, 6), sent.stream().filter(packet -> packet.id() == 17).map(Sent::peer).sorted().toList());
        assertTrue(sent.stream().anyMatch(packet -> packet.peer() == 4 && packet.id() == 14 && packet.type() == 8));
        sent.clear();
        receive(4, 14, 0, 2, 2, 99, 0, 250, 1);
        assertEquals(1, sent.size());
        assertEquals(6, sent.getFirst().peer());
        assertArrayEquals(new byte[]{14, 6, 0, 2, 1, 1, 0, (byte) 250, 1}, sent.getFirst().frame());
    }

    @Test
    void electsLevelAuthorityAndIgnoresLevelStateFromOtherPlayer() {
        join(4, 20);
        join(5, 20);
        level(4, 1, 20);
        level(5, 1, 20);
        sent.clear();
        int checksum = SnapshotChannel.checksum(new byte[]{9});
        receive(5, 14, 0, 11, 1, 0, 2, 0, checksum, 9);
        assertTrue(sent.isEmpty());
        receive(4, 14, 0, 11, 1, 0, 2, 0, checksum, 9);
        assertEquals(List.of(4, 5), sent.stream().map(Sent::peer).toList());
        sent.clear();
        room.accept(new Disconnected(4, 0));
        assertTrue(sent.stream().anyMatch(packet -> packet.peer() == 5 && packet.id() == 14 && packet.type() == 8));
        assertFalse(sent.stream().anyMatch(packet -> packet.id() == 14 && packet.type() == 11));
        join(6, 20);
        sent.clear();
        level(6, 1, 20);
        assertFalse(sent.stream().anyMatch(packet -> packet.id() == 14 && packet.type() == 11));
    }

    @Test
    void failedCancelledAndTimedOutMovesKeepTheSourceSession() throws Exception {
        join(4, 20);
        var target = new InetSocketAddress((Inet4Address) InetAddress.getByName("127.0.0.1"), 25568);
        sent.clear();
        assertTrue(room.requestMove(1, target));
        assertEquals(9, sent.getFirst().id());
        ByteBuffer move = ByteBuffer.wrap(sent.getFirst().frame()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(127, Byte.toUnsignedInt(move.get(35)));
        assertEquals(25568, Short.toUnsignedInt(move.getShort(39)));
        assertEquals(53, move.capacity());
        assertEquals(0, move.getInt(49));

        receive(4, 10, 0, 1);
        assertEquals(11, sent.getLast().id());
        assertTrue(room.requestMove(1, target));
        receive(4, 11, 0, 3);
        assertEquals(3, sent.getLast().type());
        assertTrue(room.requestMove(1, target));
        clock.set(10_000_000_000L);
        room.tick();
        assertEquals(11, sent.getLast().id());
        assertEquals(1, room.playerCount());
        assertTrue(disconnected.isEmpty());
    }

    private void join(int peer, int level) {
        room.accept(new Connected(peer));
        byte[] frame = ByteBuffer.allocate(1929).order(ByteOrder.LITTLE_ENDIAN)
                .put(0, (byte) 3).put(2, (byte) peer).putShort(84, (short) 284)
                .putShort(86, (short) 542).putInt(88, 170388).putInt(105, level).array();
        room.accept(new Received(peer, 0, true, frame));
    }

    private void level(int peer, int generation, int level) {
        byte[] frame = ByteBuffer.allocate(84).order(ByteOrder.LITTLE_ENDIAN)
                .put(0, (byte) 4).put(2, (byte) generation).putInt(16, level).array();
        room.accept(new Received(peer, 0, true, frame));
    }

    private void receive(int peer, int... bytes) {
        byte[] frame = new byte[bytes.length];
        for (int i = 0; i < bytes.length; i++) frame[i] = (byte) bytes[i];
        room.accept(new Received(peer, 0, true, frame));
    }
}
