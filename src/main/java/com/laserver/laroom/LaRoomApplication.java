package com.laserver.laroom;

import com.laserver.laroom.protocol.PacketCodec;
import com.laserver.laroom.session.RoomLoop;
import com.laserver.laroom.transport.SkyEnetTransport;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class LaRoomApplication {
    private static final int MAX_PACKET_BYTES = 16384;

    private LaRoomApplication() {
    }

    public static void main(String[] args) throws IOException {
        String host = System.getenv().getOrDefault("ROOM_HOST", "0.0.0.0");
        int port = Integer.parseInt(System.getenv().getOrDefault("ROOM_PORT", "25565"));
        if (!(InetAddress.getByName(host) instanceof Inet4Address address)) {
            throw new IllegalArgumentException("ROOM_HOST must resolve to an IPv4 address");
        }

        AtomicBoolean stopping = new AtomicBoolean();
        CountDownLatch stopped = new CountDownLatch(1);
        try (var transport = SkyEnetTransport.open(address, port, 32, 2, MAX_PACKET_BYTES)) {
            Thread shutdown = new Thread(() -> {
                stopping.set(true);
                try {
                    stopped.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }, "laroom-shutdown");
            Runtime.getRuntime().addShutdownHook(shutdown);

            RoomLoop.Output output = new RoomLoop.Output() {
                @Override
                public void send(int peerId, byte[] frame) throws IOException {
                    transport.send(peerId, 0, frame, false);
                }

                @Override
                public void disconnect(int peerId) {
                    transport.disconnect(peerId, 0);
                }
            };
            RoomLoop room = new RoomLoop(new PacketCodec(MAX_PACKET_BYTES), output, System::nanoTime, 8);
            System.out.printf("LaRoom listening on %s:%d/UDP%n", address.getHostAddress(), transport.localPort());
            while (!stopping.get()) {
                room.tick();
                var event = transport.poll(25);
                if (event != null) {
                    room.accept(event);
                }
            }
        } finally {
            stopped.countDown();
        }
    }
}
