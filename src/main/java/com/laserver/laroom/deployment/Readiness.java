package com.laserver.laroom.deployment;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicBoolean;

/** Container-local probe for the UDP room loop. */
public final class Readiness implements AutoCloseable {
    private final HttpServer server;
    private final AtomicBoolean ready = new AtomicBoolean();

    public Readiness(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 8);
        server.createContext("/readyz", exchange -> {
            try (exchange) {
                int status;
                if (!exchange.getRequestURI().getPath().equals("/readyz")) {
                    status = 404;
                } else if (!exchange.getRequestMethod().equals("GET")) {
                    exchange.getResponseHeaders().set("Allow", "GET");
                    status = 405;
                } else {
                    status = ready.get() ? 204 : 503;
                }
                exchange.sendResponseHeaders(status, -1);
            }
        });
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public void setReady(boolean value) {
        ready.set(value);
    }

    @Override
    public void close() {
        setReady(false);
        server.stop(0);
    }
}
