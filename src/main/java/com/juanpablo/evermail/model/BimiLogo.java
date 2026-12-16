package com.juanpablo.evermail.model;

import java.util.List;

/** Bounded, static artwork for a single message with receiver-validated BIMI. */
public record BimiLogo(String digest, double minX, double minY, double side, List<Path> paths) implements SenderLogo {
    public record Path(String data, String fill, boolean evenOdd, LinearGradient gradient) {
        public Path(String data, String fill, boolean evenOdd) { this(data, fill, evenOdd, null); }
    }

    public record LinearGradient(double x1, double y1, double x2, double y2, List<Stop> stops) {
        public LinearGradient { stops = List.copyOf(stops); }
    }

    public record Stop(double offset, String color, double opacity) { }

    public BimiLogo {
        paths = List.copyOf(paths);
    }

    @Override public String key() { return digest; }
}
