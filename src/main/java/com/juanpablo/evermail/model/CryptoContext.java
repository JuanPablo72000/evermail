package com.juanpablo.evermail.model;

import lombok.Value;
import lombok.With;
import lombok.ToString;
import java.time.Instant;
import java.util.UUID;

/** Account, record and field identity authenticated with a local encrypted value. */
@Value
@With
@ToString(onlyExplicitlyIncluded = true)
public class CryptoContext {
    UUID accountId;
    UUID recordId;
    String fieldName;
}
