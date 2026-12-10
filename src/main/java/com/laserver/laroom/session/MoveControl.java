package com.laserver.laroom.session;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;

/** Optional loopback trigger for moving a player to one configured room. */
public final class MoveControl implements AutoCloseable {
    private final HttpServer server;
    private final InetSocketAddress target;
    private final ArrayBlockingQueue<Integer> requests = new ArrayBlockingQueue<>(8);

    public MoveControl(int port, InetSocketAddress target) throws IOException {
        if (!(target.getAddress() instanceof Inet4Address address)
                || address.isAnyLocalAddress() || address.isMulticastAddress() || target.getPort() == 0) {
            throw new IllegalArgumentException("Move target must be a concrete IPv4 UDP address and port");
        }
        this.target = target;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 8);
        server.createContext("/move", this::handle);
        server.start();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!exchange.getRequestURI().getPath().equals("/move")) {
                reply(exchange, 404, "Not found");
                return;
            }
            if (!exchange.getRequestMethod().equals("POST")) {
                exchange.getResponseHeaders().set("Allow", "POST");
                reply(exchange, 405, "Use POST");
                return;
            }
            if (exchange.getRequestHeaders().containsKey("Origin")
                    || !"move".equals(exchange.getRequestHeaders().getFirst("X-LaRoom-Control"))) {
                reply(exchange, 403, "Move control requires a local operator request");
                return;
            }
            String query = exchange.getRequestURI().getRawQuery();
            if (query == null || !query.matches("playerId=[1-8]")) {
                reply(exchange, 400, "Expected ?playerId=1 through 8");
                return;
            }
            int netId = query.charAt(query.length() - 1) - '0';
            if (requests.offer(netId)) {
                reply(exchange, 202, "Move request queued");
            } else {
                reply(exchange, 503, "Move queue is full");
            }
        }
    }

    public void drain(RoomLoop room) {
        for (int i = 0; i < 8; i++) {
            Integer player = requests.poll();
            if (player == null) {
                return;
            }
            if (!room.requestMove(player, target)) {
                System.getLogger(MoveControl.class.getName()).log(System.Logger.Level.WARNING,
                        "Move request rejected for player {0}", player);
            }
        }
    }

    private static void reply(HttpExchange exchange, int status, String message) throws IOException {
        byte[] body = (message + "\n").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
