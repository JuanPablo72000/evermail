package com.juanpablo.evermail.model;

import lombok.Value;
import lombok.With;
import lombok.ToString;
import java.time.Instant;
import lombok.AllArgsConstructor;

/**
 * Holds the access token, refresh token, expiration time and optional identity proof.
 * <p>The repository encrypts the access and refresh tokens. The identity proof used to request a proxy session stays in memory.
 * @see com.juanpablo.evermail.service.ImageProxySessions
 */
@Value
@With
@AllArgsConstructor
@ToString(onlyExplicitlyIncluded = true)
public class OAuthCredentials {
    String accessToken;
    String refreshToken;
    Instant expiresAt;
    // Only in memory. AccountRepository persists the access/refresh pair independently.
    String identityProof;

    public OAuthCredentials(String access, String refresh, Instant expires) {
        this(access, refresh, expires, null);
    }
}
