package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.model.BimiLogo;
import com.juanpablo.evermail.model.SenderLogo;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PublishedBimiLogosTest {
    @Test void downloadsThroughConfiguredProxyAndSharesOneVerifiedDomainResult() throws Exception {
        var requests = new AtomicInteger();
        var input = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/api/image", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                input.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] bytes = """
                        <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 96 96" baseProfile="tiny-ps">
                          <rect width="96" height="96" fill="#143240"/>
                          <path d="M10 10 L80 10 L48 90 Z" fill="white"/>
                        </svg>
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/vnd.evermail.bimi+svg");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/image");
            var service = new PublishedBimiLogos(() -> new ImageProxyClient(endpoint, "fixture"));
            UUID first = UUID.randomUUID(), second = UUID.randomUUID();
            var published = new SenderLogo.Published("brand.example");
            var results = service.resolve(Map.of(first, published, second, published), Deadline.after(Duration.ofSeconds(5)));
            var logo = assertInstanceOf(BimiLogo.class, results.get(first));
            assertEquals(2, logo.paths().size());
            assertSame(logo, results.get(second));
            assertSame(logo, service.resolve(Map.of(second, published), Deadline.after(Duration.ofSeconds(5))).get(second));
            assertEquals(1, requests.get());
            assertEquals("{\"bimiDomain\":\"brand.example\"}", input.get());
        } finally {
            server.stop(0);
        }
    }
}
