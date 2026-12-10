package com.laserver.laroom.protocol;

import com.laserver.laroom.protocol.Packet.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PacketCodecTest {
    private final PacketCodec codec = new PacketCodec(16384);
    private static final VersionProfile PROFILE = VersionProfile.SKY_0134_170388;
    private static final HexFormat HEX = HexFormat.of();

    @Test
    void decodesBaselineJoinUsingTwoByteHeaderDespiteUuidCollision() throws Exception {
        byte[] bytes = baselineJoin();
        bytes[4] = 1;  // Would look like a Disconnect ID in a six-byte header.
        var join = assertInstanceOf(JoinGame.class, codec.decode(bytes));
        assertEquals(PROFILE, join.profile());
        assertEquals(3106577860L, join.levelId());
        assertEquals(UUID.fromString("00000100-0000-0000-0000-000000000000"), join.playerUuid());
    }

    @Test
    void decodesShiftedFingerprintWhenJoinHasMovePlayers() throws Exception {
        byte[] baseline = baselineJoin();
        byte[] shifted = new byte[baseline.length + 16];
        System.arraycopy(baseline, 0, shifted, 0, 84);
        System.arraycopy(baseline, 84, shifted, 100, baseline.length - 84);
        ByteBuffer.wrap(shifted).order(ByteOrder.LITTLE_ENDIAN).putInt(64, 1);
        assertEquals(3106577860L, assertInstanceOf(JoinGame.class, codec.decode(shifted)).levelId());
    }

    @Test
    void distinguishesUnknownVersionsAndRejectsTruncatedOrOversizedFrames() throws Exception {
        byte[] bytes = baselineJoin();
        assertThrows(ProtocolException.class, () -> codec.decode(Arrays.copyOf(bytes, 106)));
        assertThrows(ProtocolException.class, () -> codec.decode(new byte[16385]));
        assertThrows(ProtocolException.class, () -> codec.decode(HEX.parseHex("0c0034")));
        byte[] invalidDisconnect = new byte[11];
        invalidDisconnect[0] = 1;
        assertThrows(ProtocolException.class, () -> codec.decode(invalidDisconnect));
        bytes[86] = 0;
        assertEquals(ProtocolException.Reason.UNSUPPORTED_VERSION,
                assertThrows(ProtocolException.class, () -> codec.decode(bytes)).reason());
    }

    @Test
    void matchesNodeServerEncoderForRosterClockAndDeparture() {
        UUID uuid = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
        assertArrayEquals(HEX.parseHex("112600010100112233445566778899aabbccddeeff00000000000000000000000000000000c49d2ab9"),
                codec.encode(new EnterGame(List.of(new Player(1, uuid, 3106577860L))), PROFILE));
        assertEquals(4660, assertInstanceOf(TimePing.class, codec.decode(HEX.parseHex("0c00341200"))).requestId());
        assertArrayEquals(HEX.parseHex("0d12003412000000000000f43f000000000000f83f"),
                codec.encode(new TimePong(4660, 1.25, 1.5), PROFILE));
        assertArrayEquals(HEX.parseHex("0702000200"), codec.encode(new PlayerLeft(2), PROFILE));
    }

    private static byte[] baselineJoin() throws Exception {
        try (var input = PacketCodecTest.class.getResourceAsStream("/fixtures/sky0134/join-game-170388.json")) {
            assertNotNull(input);
            String fixture = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            var length = Pattern.compile("\"frameLength\": (\\d+)").matcher(fixture);
            assertTrue(length.find());
            byte[] frame = new byte[Integer.parseInt(length.group(1))];
            var ranges = Pattern.compile("\"offset\": (\\d+), \"hex\": \"([0-9a-f]+)\"").matcher(fixture);
            while (ranges.find()) {
                byte[] bytes = HEX.parseHex(ranges.group(2));
                System.arraycopy(bytes, 0, frame, Integer.parseInt(ranges.group(1)), bytes.length);
            }
            return frame;
        }
    }
}
