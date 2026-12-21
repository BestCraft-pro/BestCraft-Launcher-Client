package ru.minelab.launcher.auth;

import java.util.UUID;

public final class AuthSession {
    public String username;
    public String uuid;
    public String accessToken;
    public String refreshToken;
    public String userType;
    public long expiresAtEpochMillis;
    public boolean online;

    public static AuthSession offline(String username) {
        AuthSession session = new AuthSession();
        session.username = username;
        session.uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + username).getBytes()).toString().replace("-", "");
        session.accessToken = "0";
        session.refreshToken = "";
        session.userType = "legacy";
        session.expiresAtEpochMillis = Long.MAX_VALUE;
        session.online = false;
        return session;
    }

    public boolean isExpiredSoon() {
        return expiresAtEpochMillis - System.currentTimeMillis() < 120_000L;
    }
}
