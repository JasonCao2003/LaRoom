package com.laserver.laroom.protocol;

public enum VersionProfile {
    SKY_0134_170388(284, 542, 170388, 17);

    private final int server;
    private final int client;
    private final int build;
    private final int enterGameId;

    VersionProfile(int server, int client, int build, int enterGameId) {
        this.server = server;
        this.client = client;
        this.build = build;
        this.enterGameId = enterGameId;
    }

    boolean matches(int server, int client, int build) {
        return this.server == server && this.client == client && this.build == build;
    }

    int enterGameId() {
        return enterGameId;
    }
}
