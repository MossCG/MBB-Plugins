package org.moboxlab.mbb.web;

import com.sun.net.httpserver.HttpExchange;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Web 访问口令和内存会话。
 */
public class WebAuthService {
    private static final String COOKIE = "mbb_web_session";
    private static final int MAX_SESSIONS = 256;
    private static final int MAX_FAILURE_KEYS = 512;
    private final WebConfig config;
    private final Map<String,Session> sessions = new ConcurrentHashMap<>();
    private final Map<String,LoginFailure> failures = new ConcurrentHashMap<>();

    private static class Session {
        private long expireAt;
    }

    private static class LoginFailure {
        private int count;
        private long firstTime;
        private long lastTime;
    }

    public WebAuthService(WebConfig config) {
        this.config = config;
    }

    public String login(String token,String remote) {
        String key = remote == null ? "" : remote;
        long now = System.currentTimeMillis();
        if (blocked(key,now)) return null;
        if (!tokensEqual(config.accessToken,token)) {
            fail(key,now);
            return null;
        }
        failures.remove(key);
        cleanup(now);
        if (sessions.size() >= MAX_SESSIONS) sessions.clear();
        byte[] random = new byte[24];
        new SecureRandom().nextBytes(random);
        String sessionID = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        Session session = new Session();
        session.expireAt = now + config.sessionHours * 3600000L;
        sessions.put(sessionID,session);
        return sessionID;
    }

    public boolean authenticated(HttpExchange exchange) {
        String sessionID = cookie(exchange);
        if (sessionID.isEmpty()) return false;
        Session session = sessions.get(sessionID);
        long now = System.currentTimeMillis();
        if (session == null) return false;
        if (session.expireAt <= now) {
            sessions.remove(sessionID);
            return false;
        }
        return true;
    }

    public void logout(HttpExchange exchange) {
        String sessionID = cookie(exchange);
        if (!sessionID.isEmpty()) sessions.remove(sessionID);
    }

    public String cookieHeader(String sessionID) {
        StringBuilder builder = new StringBuilder();
        builder.append(COOKIE).append('=').append(sessionID)
                .append("; Path=/; HttpOnly; SameSite=Strict; Max-Age=")
                .append(config.sessionHours * 3600);
        if (config.secureCookie) builder.append("; Secure");
        return builder.toString();
    }

    public String expiredCookieHeader() {
        return COOKIE+"=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0";
    }

    static boolean tokensEqual(String expected,String actual) {
        if (expected == null || actual == null) return false;
        byte[] left = expected.getBytes(StandardCharsets.UTF_8);
        byte[] right = actual.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(left,right);
    }

    static String cookie(HttpExchange exchange) {
        if (exchange == null) return "";
        List<String> cookies = exchange.getRequestHeaders().get("Cookie");
        if (cookies == null) return "";
        for (String header : cookies) {
            if (header == null) continue;
            String[] parts = header.split(";");
            for (String part : parts) {
                int index = part.indexOf('=');
                if (index <= 0) continue;
                if (COOKIE.equals(part.substring(0,index).trim())) {
                    return part.substring(index + 1).trim();
                }
            }
        }
        return "";
    }

    private boolean blocked(String key,long now) {
        LoginFailure failure = failures.get(key);
        if (failure == null) return false;
        if (now - failure.firstTime > config.loginWindowSecond * 1000L) {
            failures.remove(key);
            return false;
        }
        return failure.count >= config.maxLoginFailures;
    }

    private void fail(String key,long now) {
        if (failures.size() >= MAX_FAILURE_KEYS && !failures.containsKey(key)) failures.clear();
        LoginFailure failure = failures.get(key);
        if (failure == null) {
            failure = new LoginFailure();
            failure.firstTime = now;
            failure.count = 0;
            failures.put(key,failure);
        }
        if (now - failure.firstTime > config.loginWindowSecond * 1000L) {
            failure.firstTime = now;
            failure.count = 0;
        }
        failure.count++;
        failure.lastTime = now;
    }

    private void cleanup(long now) {
        for (Map.Entry<String,Session> entry : sessions.entrySet()) {
            if (entry.getValue() == null || entry.getValue().expireAt <= now) {
                sessions.remove(entry.getKey());
            }
        }
        for (Map.Entry<String,LoginFailure> entry : failures.entrySet()) {
            LoginFailure failure = entry.getValue();
            if (failure == null || now - failure.lastTime > config.loginWindowSecond * 1000L) {
                failures.remove(entry.getKey());
            }
        }
    }
}
