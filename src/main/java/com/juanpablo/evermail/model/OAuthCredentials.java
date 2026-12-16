package com.juanpablo.evermail.model;

import lombok.Value;
import lombok.With;
import lombok.ToString;
import java.time.Instant;
import lombok.AllArgsConstructor;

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
