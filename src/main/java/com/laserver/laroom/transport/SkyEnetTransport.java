package com.laserver.laroom.transport;

import java.io.IOException;
import java.net.Inet4Address;
import java.util.Objects;

/**
 * IPv4 SkyENet server transport. The room loop must keep calling poll to
 * dispatch queued sends and advance connections. Peer IDs identify slots for
 * the lifetime of a connection and may be reused after disconnection. Use a
 * short poll timeout so the room loop can advance its tick and a concurrent
 * close can acquire the transport monitor.
 */
public final class SkyEnetTransport implements AutoCloseable {
    public sealed interface Event permits Connected, Received, Disconnected {
        int peerId();
    }

    public record Connected(int peerId) implements Event {
    }

    public record Received(int peerId, int channelId, boolean reliable, byte[] payload) implements Event {
    }

    public record Disconnected(int peerId, long data) implements Event {
    }

    // SkyENet's wrap-aware time comparison uses a one-day window.
    private static final int ENET_TIME_WINDOW_MILLIS = 86_400_000;

    private final int maxPeers;
    private final int channelLimit;
    private final int maxPacketBytes;
    private final int[] event = new int[5];
    private long handle;

    private SkyEnetTransport(long handle, int maxPeers, int channelLimit, int maxPacketBytes) {
        this.handle = handle;
        this.maxPeers = maxPeers;
        this.channelLimit = channelLimit;
        this.maxPacketBytes = maxPacketBytes;
    }

    /** Port zero asks the OS to select an ephemeral UDP port. */
    public static SkyEnetTransport open(Inet4Address address, int port,
                                        int maxPeers, int channelLimit, int maxPacketBytes) throws IOException {
        Objects.requireNonNull(address, "address");
        Objects.checkIndex(port, 65536);
        Objects.checkIndex(maxPeers - 1, 4095);
        Objects.checkIndex(channelLimit - 1, 255);
        if (maxPacketBytes <= 0) {
            throw new IllegalArgumentException("maxPacketBytes must be positive");
        }
        long handle = Native.open(address.getAddress(), port, maxPeers, channelLimit, maxPacketBytes);
        if (handle == 0) {
            throw new IOException("Could not bind SkyENet UDP host at " + address.getHostAddress() + ":" + port);
        }
        return new SkyEnetTransport(handle, maxPeers, channelLimit, maxPacketBytes);
    }

    public synchronized int localPort() {
        return Native.port(requireOpen());
    }

    /** Returns null when there is no event within the timeout. */
    public synchronized Event poll(int timeoutMillis) throws IOException {
        if (timeoutMillis < 0 || timeoutMillis >= ENET_TIME_WINDOW_MILLIS) {
            throw new IllegalArgumentException("timeoutMillis must be nonnegative and less than one day");
        }
        byte[] payload = Native.poll(requireOpen(), timeoutMillis, event);
        return switch (event[0]) {
            case 0 -> null;
            case 1 -> new Connected(event[1]);
            case 2 -> new Disconnected(event[1], Integer.toUnsignedLong(event[4]));
            case 3 -> new Received(event[1], event[2], event[3] != 0, payload);
            default -> throw new IOException("SkyENet poll failed (" + event[0] + ")");
        };
    }

    /**
     * Queues a packet with the requested reliability. SkyENet can use reliable
     * fragmentation for oversized packets even when reliable is false.
     */
    public synchronized void send(int peerId, int channelId, byte[] payload, boolean reliable) throws IOException {
        long host = requireOpen();
        Objects.checkIndex(peerId, maxPeers);
        Objects.checkIndex(channelId, channelLimit);
        Objects.requireNonNull(payload, "payload");
        if (payload.length > maxPacketBytes) {
            throw new IllegalArgumentException("payload exceeds maxPacketBytes");
        }
        if (!Native.send(host, peerId, channelId, payload, reliable)) {
            throw new IOException("SkyENet could not queue packet for peer " + peerId + " on channel " + channelId);
        }
    }

    public synchronized void disconnect(int peerId, long data) {
        long host = requireOpen();
        Objects.checkIndex(peerId, maxPeers);
        if (data < 0 || data > 0xffff_ffffL) {
            throw new IllegalArgumentException("disconnect data must fit in an unsigned 32-bit integer");
        }
        Native.disconnect(host, peerId, (int) data);
    }

    @Override
    public synchronized void close() {
        if (handle != 0) {
            Native.close(handle);
            handle = 0;
        }
    }

    private long requireOpen() {
        if (handle == 0) {
            throw new IllegalStateException("SkyENet transport is closed");
        }
        return handle;
    }

    private static final class Native {
        static {
            System.loadLibrary("laroom_skyenet");
        }

        private static native long open(byte[] address, int port, int maxPeers, int channels, int maxPacketBytes);
        private static native int port(long handle);
        private static native byte[] poll(long handle, int timeout, int[] event);
        private static native boolean send(long handle, int peerId, int channel, byte[] payload, boolean reliable);
        private static native void disconnect(long handle, int peerId, int data);
        private static native void close(long handle);
    }
}
