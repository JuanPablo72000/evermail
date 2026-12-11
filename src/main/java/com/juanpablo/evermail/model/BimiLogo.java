package com.juanpablo.evermail.model;

import java.util.List;

/** Bounded, static artwork for a single message with receiver-validated BIMI. */
public record BimiLogo(String digest, double minX, double minY, double side, List<Path> paths) implements SenderLogo {
    public record Path(String data, String fill, boolean evenOdd) { }

    public BimiLogo {
        paths = List.copyOf(paths);
    }

    @Override public String key() { return digest; }
}
