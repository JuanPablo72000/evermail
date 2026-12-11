package com.juanpablo.evermail.model;

/** Artwork associated with one message after checking its receiving provider's authentication result. */
public sealed interface SenderLogo permits BimiLogo, SenderLogo.Published {
    String key();

    /** An authenticated From domain whose default BIMI record can be checked by the proxy. */
    record Published(String domain) implements SenderLogo {
        @Override public String key() { return domain; }
    }
}
