package com.laserver.laroom;

import com.laserver.laroom.deployment.Readiness;
import com.laserver.laroom.protocol.PacketCodec;
import com.laserver.laroom.session.MoveControl;
import com.laserver.laroom.session.RoomLoop;
import com.laserver.laroom.transport.SkyEnetTransport;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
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
        try (var readiness = startReadiness();
             var transport = SkyEnetTransport.open(address, port, 32, 2, MAX_PACKET_BYTES);
             var moves = startMoveControl()) {
            Thread shutdown = new Thread(() -> {
                stopping.set(true);
                if (readiness != null) {
                    readiness.setReady(false);
                }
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
                public void sendReliable(int peerId, byte[] frame) throws IOException {
                    transport.send(peerId, 0, frame, true);
                }

                @Override
                public void disconnect(int peerId) {
                    transport.disconnect(peerId, 0);
                }
            };
            RoomLoop room = new RoomLoop(new PacketCodec(MAX_PACKET_BYTES), output, System::nanoTime, 8);
            if (readiness != null) {
                room.tick();
                var firstEvent = transport.poll(0);
                if (firstEvent != null) {
                    room.accept(firstEvent);
                }
                readiness.setReady(!stopping.get());
            }
            System.out.printf("LaRoom listening on %s:%d/UDP%n", address.getHostAddress(), transport.localPort());
            while (!stopping.get()) {
                room.tick();
                if (moves != null) {
                    moves.drain(room);
                }
                var event = transport.poll(25);
                if (event != null) {
                    room.accept(event);
                }
            }
        } finally {
            stopped.countDown();
        }
    }

    private static Readiness startReadiness() throws IOException {
        String port = System.getenv("ROOM_READY_PORT");
        return port == null ? null : new Readiness(Integer.parseInt(port));
    }

    private static MoveControl startMoveControl() throws IOException {
        String controlPort = System.getenv("ROOM_MOVE_CONTROL_PORT");
        if (controlPort == null) {
            return null;
        }
        String target = System.getenv().getOrDefault("ROOM_MOVE_TARGET", "");
        String[] parts = target.split(":", -1);
        if (parts.length != 2) {
            throw new IllegalArgumentException("ROOM_MOVE_TARGET must be an IPv4 address and UDP port");
        }
        var address = new InetSocketAddress(InetAddress.getByName(parts[0]), Integer.parseInt(parts[1]));
        return new MoveControl(Integer.parseInt(controlPort), address);
    }
}
