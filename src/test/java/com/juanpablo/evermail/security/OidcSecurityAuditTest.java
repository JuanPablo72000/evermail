package com.juanpablo.evermail.security;

import com.google.gson.*;
import com.juanpablo.evermail.config.*;
import com.juanpablo.evermail.exception.OAuthAuthenticationException;
import com.juanpablo.evermail.model.OAuthProvider;
import com.juanpablo.evermail.service.OidcTokenValidator;
import org.junit.jupiter.api.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Forged identity inputs with a locally generated signing key. No provider requests. */
class OidcSecurityAuditTest {
    private static final Instant NOW = Instant.parse("2026-11-12T18:00:00Z");
    private KeyPair keys;
    private OidcTokenValidator validator;
    private final ProviderConfig config = new ProviderConfig(OAuthProvider.GOOGLE, "audit-client", "synthetic-secret");

    @BeforeEach void setup() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048); keys = generator.generateKeyPair();
        var publicKey = (RSAPublicKey) keys.getPublic();
        var key = new JsonObject(); key.addProperty("kid", "audit-key"); key.addProperty("kty", "RSA"); key.addProperty("use", "sig");
        key.addProperty("n", encode(publicKey.getModulus().toByteArray())); key.addProperty("e", encode(publicKey.getPublicExponent().toByteArray()));
        var list = new JsonArray(); list.add(key); var jwks = new JsonObject(); jwks.add("keys", list);
        validator = new OidcTokenValidator((provider, deadline) -> jwks, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private JsonObject claims() {
        return JsonParser.parseString("{\"iss\":\"https://accounts.google.com\",\"aud\":\"audit-client\","
                + "\"sub\":\"audit-user\",\"email\":\"audit@example.com\",\"email_verified\":true,\"nonce\":\"audit-nonce\","
                + "\"exp\":" + NOW.plusSeconds(60).getEpochSecond() + "}").getAsJsonObject();
    }
    private String token(String header, JsonObject claims) throws Exception {
        String data = encode(header.getBytes(StandardCharsets.UTF_8)) + "." + encode(claims.toString().getBytes(StandardCharsets.UTF_8));
        var signer = Signature.getInstance("SHA256withRSA"); signer.initSign(keys.getPrivate()); signer.update(data.getBytes(StandardCharsets.US_ASCII));
        return data + "." + encode(signer.sign());
    }
    private String token(JsonObject claims) throws Exception { return token("{\"alg\":\"RS256\",\"kid\":\"audit-key\"}", claims); }
    private static String encode(byte[] bytes) { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
    private void rejects(String token) {
        var error = assertThrows(OAuthAuthenticationException.class, () -> validator.validate(token, config, "audit-nonce", Deadline.after(Duration.ofSeconds(3))));
        assertFalse(error.toString().contains(token)); assertNull(error.getCause());
    }
    @Test void acceptsCorrectlySignedIdentityAsPositiveControl() throws Exception {
        assertEquals("audit@example.com", validator.validate(token(claims()), config, "audit-nonce",
                Deadline.after(Duration.ofSeconds(3))).getEmail());
    }
    @Test void rejectsNoneAndHmacAlgorithmConfusion() throws Exception {
        for (String alg : List.of("none", "HS256")) rejects(token("{\"alg\":\"" + alg + "\",\"kid\":\"audit-key\"}", claims()));
    }
    @Test void rejectsValidSignatureWithAttackerIssuer() throws Exception {
        var claims = claims(); claims.addProperty("iss", "https://attacker.invalid"); rejects(token(claims));
    }
    @Test void rejectsUnverifiedEmailAndFutureNotBefore() throws Exception {
        var claims = claims(); claims.addProperty("email_verified", false); rejects(token(claims));
        claims = claims(); claims.addProperty("nbf", NOW.plusSeconds(3600).getEpochSecond()); rejects(token(claims));
    }
    @Test void rejectsMultipleAudiencesWithoutAuthorizedPartyAndWrongParty() throws Exception {
        var claims = claims(); var audiences = new JsonArray(); audiences.add("audit-client"); audiences.add("attacker-client");
        claims.add("aud", audiences); rejects(token(claims));
        claims.addProperty("azp", "attacker-client"); rejects(token(claims));
    }
    @Test void rejectsUnknownKeyDespiteAttackerKeyUrl() throws Exception {
        rejects(token("{\"alg\":\"RS256\",\"kid\":\"attacker-key\",\"jku\":\"https://attacker.invalid/jwks\"}", claims()));
    }
    @Test void rejectsOversizedAndMalformedTokens() {
        for (String token : List.of("x".repeat(65_537), "a.b.c", "a.b", "...")) rejects(token);
    }
}
