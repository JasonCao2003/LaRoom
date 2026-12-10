package com.laserver.laroom.transport;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class SkyEnetInteropIT {
    private static final Inet4Address LOOPBACK = (Inet4Address) InetAddress.getLoopbackAddress();

    @Test
    void bindsAndReleasesPortAndReportsBindFailure() throws IOException {
        int port;
        try (var server = open(0)) {
            port = server.localPort();
            assertTrue(port > 0);
            assertNull(server.poll(0));
            assertThrows(IllegalArgumentException.class, () -> server.poll(86_400_000));
            var failure = assertThrows(IOException.class, () -> open(port));
            assertTrue(failure.getMessage().contains("bind"));
            server.close();
            assertThrows(IllegalStateException.class, () -> server.poll(0));
        }

        try (var reopened = open(port)) {
            assertEquals(port, reopened.localPort());
        }
    }

    @Test
    void exchangesReliableAndUnreliablePacketsWithNodeAndReceivesDisconnect(@TempDir Path tempDir) throws Exception {
        String module = System.getProperty("laroom.skyEnetModule");
        assertNotNull(module, "Pass -Dlaroom.skyEnetModule=/absolute/path/to/node_modules/sky-enet");
        try (var server = open(0)) {
            Path probeLog = tempDir.resolve("sky-enet-client.log");
            Process client = new ProcessBuilder("node", "src/test/resources/transport/sky-enet-client.cjs",
                    Path.of(module).toAbsolutePath().toString(), Integer.toString(server.localPort()))
                    .redirectErrorStream(true).redirectOutput(probeLog.toFile()).start();
            try {
                var connected = assertInstanceOf(SkyEnetTransport.Connected.class, awaitEvent(server));
                Set<Integer> receivedChannels = new HashSet<>();
                for (int i = 0; i < 2; i++) {
                    var event = assertInstanceOf(SkyEnetTransport.Received.class, awaitEvent(server));
                    assertEquals(connected.peerId(), event.peerId());
                    assertTrue(receivedChannels.add(event.channelId()));
                    assertEquals(event.channelId() == 0, event.reliable());
                    byte[] expected = new byte[event.reliable() ? 1929 : 3];
                    Arrays.fill(expected, (byte) (event.channelId() + 1));
                    assertArrayEquals(expected, event.payload());
                    server.send(event.peerId(), event.channelId(), event.payload(), event.reliable());
                }
                assertEquals(Set.of(0, 1), receivedChannels);
                var disconnected = assertInstanceOf(SkyEnetTransport.Disconnected.class, awaitEvent(server));
                assertEquals(connected.peerId(), disconnected.peerId());
                assertEquals(17, disconnected.data());
                assertThrows(IOException.class, () -> server.send(connected.peerId(), 0, new byte[] {1}, true));
                assertTrue(client.waitFor(5, TimeUnit.SECONDS), "Node probe did not exit");
                assertEquals(0, client.exitValue());
            } catch (AssertionError failure) {
                failure.addSuppressed(new AssertionError(Files.readString(probeLog)));
                throw failure;
            } finally {
                client.destroyForcibly();
            }
        }
    }

    private static SkyEnetTransport open(int port) throws IOException {
        return SkyEnetTransport.open(LOOPBACK, port, 4, 2, 16384);
    }

    private static SkyEnetTransport.Event awaitEvent(SkyEnetTransport server) throws IOException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            var event = server.poll(20);
            if (event != null) {
                return event;
            }
        }
        return fail("Timed out waiting for SkyENet event");
    }
}
