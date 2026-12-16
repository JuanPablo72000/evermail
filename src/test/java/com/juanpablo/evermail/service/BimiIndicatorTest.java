package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.model.BimiLogo;
import com.juanpablo.evermail.model.SenderLogo;
import jakarta.mail.Header;
import jakarta.mail.internet.InternetHeaders;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BimiIndicatorTest {
    private static final String ACCOUNT = "reader@example.net";
    private static final String FROM = "news@brand.example";
    private static final String LOGO = """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 96 96" version="1.2" baseProfile="tiny-ps">
              <title>Brand</title><g fill="#8541ba"><path d="M 4 4 L 92 4 L 92 92 L 4 92 Z"/></g>
            </svg>
            """;

    @Test void acceptsOnlyTheEmbeddedArtworkMatchingTheReceiverDigest() throws Exception {
        var headers = evidence(LOGO);
        var raw = new StringBuilder();
        for (Header header : headers) raw.append(header.getName()).append(": ").append(header.getValue()).append("\r\n");
        raw.append("\r\n");
        var parsed = new InternetHeaders(new ByteArrayInputStream(raw.toString().getBytes(StandardCharsets.US_ASCII)));
        BimiLogo logo = assertInstanceOf(BimiLogo.class, BimiIndicator.gmail(parsed.getAllHeaders(), ACCOUNT, FROM, deadline()));
        assertEquals(96.0, logo.side());
        assertEquals(List.of(new BimiLogo.Path("M 4 4 L 92 4 L 92 92 L 4 92 Z", "#8541ba", false)), logo.paths());
        headers.set(3, new Header("BIMI-Indicator", encode(LOGO.replace("#8541ba", "white"))));
        assertEquals(new SenderLogo.Published("brand.example"), read(headers));
    }

    @Test void requiresMatchingDeliveryDomainAndAnUnambiguousReceiverPass() throws Exception {
        var headers = evidence(LOGO);
        assertNull(BimiIndicator.gmail(Collections.enumeration(headers), "other@example.net", FROM, deadline()));
        assertNull(BimiIndicator.gmail(Collections.enumeration(headers), ACCOUNT, "news@other.example", deadline()));

        Header pass = headers.get(2);
        headers.add(2, new Header("Authentication-Results", pass.getValue().replace("bimi=pass", "bimi=fail")));
        assertNull(read(headers));
        headers.remove(2);
        headers.set(2, new Header("Authentication-Results", pass.getValue().replace("dmarc=pass", "dmarc=fail")));
        assertNull(read(headers));
        headers.set(2, new Header("Authentication-Results", pass.getValue().replace("mx.google.com", "other.example")));
        assertNull(read(headers));
        headers.set(2, pass);
        headers.remove(1);
        assertNull(read(headers));
    }

    @Test void certifiedBytesStillHaveToPassTheLocalStaticArtworkLimits() throws Exception {
        for (String svg : List.of(
                "<!DOCTYPE svg>" + LOGO,
                LOGO.replace("</g>", "<image href=\"https://example.invalid/logo.png\"/></g>"),
                LOGO.replace("d=\"", "onload=\"unsupported\" d=\""),
                LOGO.replace("92 92", "1e90 92"),
                LOGO.replace("</svg>", " ".repeat(34_000) + "</svg>"))) {
            assertFalse(read(evidence(svg)) instanceof BimiLogo);
            assertNull(BimiIndicator.publishedArtwork(svg.getBytes(StandardCharsets.UTF_8), deadline()));
        }
    }

    @Test void discoversOnlyTheAuthenticatedDomainWhenReceiverOmitsTheIndicator() throws Exception {
        var headers = evidence(LOGO);
        headers.removeLast();
        headers.set(2, new Header("Authentication-Results", "mx.google.com; dmarc=pass header.from=uber.com"));
        assertEquals(new SenderLogo.Published("uber.com"),
                BimiIndicator.gmail(Collections.enumeration(headers), ACCOUNT, "receipts@uber.com", deadline()));
        assertNull(BimiIndicator.gmail(Collections.enumeration(headers), ACCOUNT, "receipts@uber.com.example", deadline()));
        headers.set(2, new Header("Authentication-Results", "mx.google.com; dmarc=fail header.from=uber.com"));
        assertNull(BimiIndicator.gmail(Collections.enumeration(headers), ACCOUNT, "receipts@uber.com", deadline()));
    }

    @Test void acceptsFlatGeometryFromCommonSvgExporters() throws Exception {
        String svg = """
                <svg xmlns="http://www.w3.org/2000/svg" xml:space="preserve" viewBox="0 0 96 96">
                  <circle id="background" cx="48" cy="48" r="40" fill="black"/>
                  <ellipse cx="48" cy="48" rx="10" ry="20" fill="white"/>
                  <polygon id="mark" points="38,48 58,48 48,68" fill="#8541ba"/>
                </svg>
                """;
        assertEquals(3, BimiIndicator.publishedArtwork(svg.getBytes(StandardCharsets.UTF_8), deadline()).paths().size());
        assertNull(BimiIndicator.publishedArtwork(svg.replace("38,48", "L38,48").getBytes(StandardCharsets.UTF_8), deadline()));
    }

    @Test void acceptsOnlyBoundedLocalLinearGradients() throws Exception {
        String gradient = """
                <linearGradient id="color" x1="25%" y1="1" x2="0.75" y2="0">
                  <stop offset="0" stop-color="#1378a8"/>
                  <stop offset="50%" stop-color="#153d70" stop-opacity="75%"/>
                  <stop offset="1" stop-color="#1a2432"/>
                </linearGradient>
                """;
        String svg = LOGO.replace("fill=\"#8541ba\"", "fill=\"url(#color)\"");
        for (String definitions : List.of(gradient, "<defs>" + gradient + "</defs>")) {
            BimiLogo artwork = BimiIndicator.publishedArtwork(svg.replace("<title>", definitions + "<title>")
                    .getBytes(StandardCharsets.UTF_8), deadline());
            assertNotNull(artwork);
            assertEquals(new BimiLogo.LinearGradient(0.25, 1, 0.75, 0, List.of(
                    new BimiLogo.Stop(0, "#1378a8", 1), new BimiLogo.Stop(0.5, "#153d70", 0.75),
                    new BimiLogo.Stop(1, "#1a2432", 1))), artwork.paths().getFirst().gradient());
        }
        for (String invalid : List.of(
                svg,
                svg.replace("url(#color)", "url(https://example.invalid/paint.svg#color)"),
                svg.replace("<title>", gradient.replace("id=\"color\"", "id=\"color\" href=\"#other\"") + "<title>"),
                svg.replace("<title>", gradient.replace("offset=\"50%\"", "offset=\"20\"") + "<title>"),
                svg.replace("<title>", gradient.replace("</linearGradient>", "<stop offset=\"1\"/>".repeat(16) + "</linearGradient>") + "<title>"))) {
            assertNull(BimiIndicator.publishedArtwork(invalid.getBytes(StandardCharsets.UTF_8), deadline()));
        }
    }
    @Test void receiptIgnoresNestedTlsCommentsAndRejectsFakeReceiverInsideAComment() throws Exception {
        var headers = evidence(LOGO);
        headers.set(1, new Header("Received", "from outbound.brand.example (valid (localized detail)) by mx.google.com"
                + " with UTF8SMTPS id delivery (TLS) for <" + ACCOUNT + ">; Thu, 10 Dec 2026 10:00:00 +0000"));
        assertNotNull(read(headers));
        headers.set(1, new Header("Received", "from outbound.brand.example (by mx.google.com with ESMTP) by relay.example"
                + " with ESMTP; Thu, 10 Dec 2026 10:00:00 +0000"));
        assertNull(read(headers));
    }

    private static List<Header> evidence(String svg) throws Exception {
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(svg.getBytes(StandardCharsets.UTF_8)));
        return new ArrayList<>(List.of(
                new Header("Delivered-To", ACCOUNT),
                new Header("Received", "from outbound.brand.example by mx.google.com with ESMTPS id delivery\r\n"
                        + " for <" + ACCOUNT + ">\r\n (version=TLS1_3 cipher=TLS_AES_256_GCM_SHA384 bits=256/256);"
                        + " Tue, 8 Dec 2026 10:00:00 +0000"),
                new Header("Authentication-Results", "mx.google.com; dmarc=pass header.from=brand.example;\r\n"
                        + " bimi=pass header.d=brand.example policy.authority=pass policy.indicator-hash=" + hash
                        + " policy.indicator-uri=\"https://logo.example/logo;v=1.svg\""),
                new Header("BIMI-Indicator", encode(svg))));
    }

    private static String encode(String svg) {
        return Base64.getMimeEncoder(76, "\r\n ".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(svg.getBytes(StandardCharsets.UTF_8));
    }

    private static Deadline deadline() { return Deadline.after(Duration.ofSeconds(3)); }

    private static SenderLogo read(List<Header> headers) throws Exception {
        return BimiIndicator.gmail(Collections.enumeration(headers), ACCOUNT, FROM, deadline());
    }
}
