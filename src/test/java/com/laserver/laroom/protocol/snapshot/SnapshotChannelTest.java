package com.laserver.laroom.protocol.snapshot;

import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SnapshotChannelTest {
    private static final HexFormat HEX = HexFormat.of();

    @Test
    void reconstructsDeltaAndKeepsIncomingBaseWhenResettingWriter() {
        SnapshotChannel channel = new SnapshotChannel();
        byte[] data = HEX.parseHex("010203040506");
        assertArrayEquals(data, channel.read(2, 0, SnapshotChannel.checksum(data), data));
        assertEquals(2, channel.latestSequence());
        channel.resetWriter();
        byte[] delta = HEX.parseHex("0003030002");
        assertArrayEquals(HEX.parseHex("010203070506"),
                channel.read(3, 2, SnapshotChannel.checksum(delta), delta));
        assertEquals(3, channel.latestSequence());
        assertNull(channel.read(4, 2, 0, delta));
        assertEquals(3, channel.latestSequence());
    }

    @Test
    void expandedDeltaIsBoundedBeforeItCanEnterHistory() {
        SnapshotChannel channel = new SnapshotChannel();
        byte[] delta = new byte[60];
        for (int i = 1; i < delta.length; i += 2) {
            delta[i] = (byte) 255;
        }
        assertNull(channel.read(2, 1, SnapshotChannel.checksum(delta), delta));
        assertEquals(0, channel.latestSequence());
    }

    @Test
    void writesNodeCompatibleDeltasAfterAckAndUsesRawFrameForLengthChanges() {
        SnapshotChannel channel = new SnapshotChannel();
        byte[] original = new byte[10];
        byte[] modified = new byte[10];
        modified[5] = 7;
        var full = channel.write(original);
        assertEquals(2, full.sequence());
        assertEquals(0, full.base());
        channel.ack(2);
        var delta = channel.write(modified);
        assertEquals(2, delta.base());
        assertArrayEquals(HEX.parseHex("0005070004"), delta.payload());
        assertEquals(0, channel.write(new byte[11]).base());
        assertNull(channel.write(new byte[7501]));
    }
}
