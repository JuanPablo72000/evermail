package com.juanpablo.evermail.service;

import com.google.gson.JsonObject;
import com.juanpablo.evermail.config.*;
import com.juanpablo.evermail.model.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class ImageProxySessionsTest {
    private final Account account = new Account(UUID.randomUUID(), OAuthProvider.GOOGLE,
            "https://accounts.google.com|user", "user@example.com", "User", "ref", AccountStatus.ACTIVE);
    private final AtomicInteger proofs = new AtomicInteger();
    private final AuthService auth = new AuthService(null,null,null,null,null,Clock.systemUTC()) {
        @Override String proxyProof(UUID id, Deadline deadline) {
            proofs.incrementAndGet();
            return "header.claims.signature";
        }
    };
    private EnvConfig config(String url) {
        return new EnvConfig(name -> name.equals("IMAGE_PROXY_URL") ? url : null);
    }
    private Deadline budget() { return Deadline.after(Duration.ofSeconds(4)); }

    @Test void cachesOnlyTheValidatedAccountAndClearsAtSessionBoundary() throws Exception {
        var user = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(account.getProviderSubject().getBytes(StandardCharsets.UTF_8)));
        var sessions = new ImageProxySessions(config(ImageProxySessions.TRUSTED), auth, Clock.systemUTC(), request -> {
            assertEquals(ImageProxySessions.TRUSTED + "/session", request.uri().toString());
            assertFalse(request.headers().firstValue("x-functions-key").isPresent());
            assertFalse(request.headers().firstValue("Authorization").isPresent());
            var response = new JsonObject();
            response.addProperty("user", user);
            response.addProperty("expiresIn", 900);
            response.addProperty("session", "payload." + "s".repeat(43));
            return response;
        });
        var client = sessions.forAccount(account, budget());
        assertTrue(client.configured());
        assertSame(client, sessions.forAccount(account, budget()));
        assertEquals(1, proofs.get());
        sessions.clear();
        assertNotSame(client, sessions.forAccount(account, budget()));
        var other = account.withId(UUID.randomUUID()).withProviderSubject("another");
        assertFalse(sessions.forAccount(other, budget()).configured());
        assertEquals(3, proofs.get());
    }

    @Test void noDisclosureToAlternateHostQueryOrPath() {
        for (String url : List.of("https://proxy.invalid/api/image", ImageProxySessions.TRUSTED + "?code=secret",
                ImageProxySessions.TRUSTED + "/other", ImageProxySessions.TRUSTED.replace("https:", "http:"))) {
            var sessions = new ImageProxySessions(config(url), auth, Clock.systemUTC(), request -> fail());
            assertFalse(sessions.forAccount(account, budget()).configured());
        }
        assertEquals(0, proofs.get());
    }

    @Test void onlyProxyBearerGoesToBothImageRoutes() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var valid = new AtomicInteger();
        server.createContext("/image/authorized", exchange -> {
            try {
                var headers = exchange.getRequestHeaders();
                if ("Bearer synthetic".equals(headers.getFirst("Authorization")) && !headers.containsKey("x-functions-key"))
                    valid.incrementAndGet();
                exchange.sendResponseHeaders(403, -1);
            } finally { exchange.close(); }
        });
        server.start();
        try {
            var client = ImageProxyClient.session(URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/image/authorized"), "synthetic");
            assertTrue(client.fetch("https://example.com/photo.jpg", budget()).denied());
            assertEquals(403, client.requestBimi("example.com", 3000).get().statusCode());
            assertEquals(2, valid.get());
        } finally { server.stop(0); }
    }
}
