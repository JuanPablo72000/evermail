package com.juanpablo.evermail.service;

import com.google.gson.*;
import com.juanpablo.evermail.config.*;
import com.juanpablo.evermail.model.Account;
import com.juanpablo.evermail.util.LimitedHttpBody;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Shares a short-lived Azure proxy session between external images and BIMI lookups for one account.
 * <p>In OIDC mode the trusted session endpoint receives the Google or Microsoft ID token. The client checks the returned account fingerprint and accepts sessions of at most fifteen minutes.
 * <p>Image requests use the session credential. If renewal fails, the message remains readable without remote images.
 * @see ImageProxyClient
 * @see BimiIndicator
 * @see com.juanpablo.evermail.config.InstalledConfiguration
 */
public final class ImageProxySessions {
    // Never forward an identity assertion to an arbitrary URL from a modified local profile.
    static final String TRUSTED = "https://evermail-images-juanp-hjeyfehagffreba3.mexicocentral-01.azurewebsites.net/api/image";
    private static final ImageProxyClient OFF = new ImageProxyClient((URI) null, "");
    private final ImageProxyClient operator;
    private final AuthService auth;
    private final boolean enabled;
    private final Exchange exchange;
    private final Clock clock;
    private final ReentrantLock lock = new ReentrantLock();
    private UUID owner;
    private ImageProxyClient client = OFF;
    private Instant renew = Instant.EPOCH;

    interface Exchange {
        JsonObject request(HttpRequest request) throws Exception;
    }

    ImageProxySessions(EnvConfig config, AuthService auth) {
        this(config, auth, Clock.systemUTC(), request -> {
            var response = ImageProxyClient.HTTP.send(request, LimitedHttpBody.text(4096));
            if (response.statusCode() != 200) return null;
            return JsonParser.parseString(response.body()).getAsJsonObject();
        });
    }

    ImageProxySessions(EnvConfig config, AuthService auth, Clock clock, Exchange exchange) {
        this.auth = auth;
        this.clock = clock;
        this.exchange = exchange;
        operator = new ImageProxyClient(config);
        enabled = TRUSTED.equals(config.imageProxyUrl()) && !operator.configured();
    }

    /**
     * Reuses the current session until thirty seconds before expiry or requests a new one for the selected account.
     * <p>Operator configurations without OIDC use the configured proxy client directly.
     */
    public ImageProxyClient forAccount(Account account, Deadline deadline) {
        if (!enabled) return operator;
        try {
            if (!lock.tryLock(deadline.remainingMillis(), TimeUnit.MILLISECONDS)) return OFF;
            try {
                deadline.check();
                Instant now = clock.instant();
                if (account.getId().equals(owner) && now.isBefore(renew)) return client;
                owner = account.getId();
                client = OFF;
                renew = now.plusSeconds(30);
                String proof = auth.proxyProof(owner, deadline);
                if (proof == null || proof.length() > 7900 || !proof.matches("[A-Za-z0-9_-]+[.][A-Za-z0-9_-]+[.][A-Za-z0-9_-]+")) return OFF;
                JsonObject payload = new JsonObject();
                payload.addProperty("provider", account.getProvider().name());
                payload.addProperty("idToken", proof);
                var request = HttpRequest.newBuilder(URI.create(TRUSTED + "/session"))
                        .timeout(Duration.ofMillis(Math.min(6000, deadline.remainingMillis())))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(payload.toString())).build();
                JsonObject response = exchange.request(request);
                deadline.check();
                if (response == null) return OFF;
                String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(account.getProviderSubject().getBytes(StandardCharsets.UTF_8)));
                if (!expected.equals(response.get("user").getAsString())) return OFF;
                String session = response.get("session").getAsString();
                int ttl = response.get("expiresIn").getAsInt();
                if (ttl <= 30 || ttl > 900 || !session.matches("[A-Za-z0-9_-]{1,512}[.][A-Za-z0-9_-]{43}")) return OFF;
                client = ImageProxyClient.session(URI.create(TRUSTED + "/authorized"), session);
                renew = now.plusSeconds(ttl - 30);
                return client;
            } finally {
                lock.unlock();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception unavailable) {
            // An unavailable proxy must not discard the readable message or expose tokens.
        }
        return OFF;
    }

    public void clear() {
        lock.lock();
        try {
            owner = null;
            client = OFF;
            renew = Instant.EPOCH;
            auth.clearProof();
        } finally { lock.unlock(); }
    }
}
