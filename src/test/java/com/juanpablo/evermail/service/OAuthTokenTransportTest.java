package com.juanpablo.evermail.service;

import com.juanpablo.evermail.config.*;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OAuthTokenTransportTest {
    @Test void googleCallbackExchangesCodeWithProtectedCredentialAndClassifiesRejections() throws Exception {
        for (String secret : new String[]{null, "protected-test"}) {
            var transport = new RecordingClient("Bearer");
            transport.error = secret == null
                    ? "{\"error\":\"invalid_request\",\"error_description\":\"client_secret is missing.\"}"
                    : "{\"error\":\"invalid_client\"}";
            var client = new OAuthClient(transport, uri -> {
                var auth = OAuthClient.parseQuery(uri.getRawQuery());
                assertFalse(auth.containsKey("client_secret"));
                var callback = URI.create(auth.get("redirect_uri") + "?state=" + auth.get("state") + "&code=test");
                HttpClient.newHttpClient().send(HttpRequest.newBuilder(callback).GET().build(), HttpResponse.BodyHandlers.discarding());
            }, Clock.systemUTC());
            var failure = assertThrows(OAuthAuthenticationException.class, () -> client.authorize(
                    new ProviderConfig(OAuthProvider.GOOGLE, "client", secret), new CancellationToken()));
            assertEquals(secret == null ? ErrorCode.GOOGLE_CONFIGURATION_MISSING : ErrorCode.OAUTH_CLIENT_REJECTED,
                    failure.getErrorCode());
            assertEquals("https://oauth2.googleapis.com/token", transport.request.uri().toString());
            var form = OAuthClient.parseQuery(transport.body);
            assertEquals(secret, form.get("client_secret"));
            assertEquals("authorization_code", form.get("grant_type"));
            assertNotNull(form.get("code_verifier"));
        }
    }
    @Test void publicRegistrationsRefreshWithoutAnySharedSecret() throws Exception {
        for (var provider : OAuthProvider.values()) {
            var transport = new RecordingClient("Bearer");
            var client = new OAuthClient(transport, uri -> fail(), Clock.systemUTC());
            client.refresh(new ProviderConfig(provider, "public-id", null),
                    new OAuthCredentials("before", "refresh", Instant.EPOCH), Deadline.after(Duration.ofSeconds(2)));
            var parameters = OAuthClient.parseQuery(transport.body);
            assertFalse(parameters.containsKey("client_secret"));
            assertEquals("public-id", parameters.get("client_id"));
            assertEquals("refresh", parameters.get("refresh_token"));
        }
    }

    @Test void refreshCredentialsAreSentOnlyInAnHttpsPostBody() throws Exception {
        RecordingClient transport = new RecordingClient("Bearer");
        OAuthClient client = new OAuthClient(transport,uri -> fail("Refresh must not open a browser"),Clock.systemUTC());
        OAuthCredentials tokens = client.refresh(new ProviderConfig(OAuthProvider.GOOGLE,"client","PRIVATE_CLIENT_SECRET"),
                new OAuthCredentials("old","PRIVATE_REFRESH",Instant.EPOCH),Deadline.after(Duration.ofSeconds(2)));
        assertEquals("https",transport.request.uri().getScheme());
        assertEquals("oauth2.googleapis.com",transport.request.uri().getHost());
        assertNull(transport.request.uri().getRawQuery()); assertEquals("POST",transport.request.method());
        assertFalse(transport.request.headers().toString().contains("PRIVATE"));
        assertEquals("PRIVATE_REFRESH",OAuthClient.parseQuery(transport.body).get("refresh_token"));
        assertEquals("PRIVATE_CLIENT_SECRET",OAuthClient.parseQuery(transport.body).get("client_secret"));
        assertFalse(tokens.toString().contains("PRIVATE"));
        assertEquals("PRIVATE_REFRESH",tokens.getRefreshToken());
    }
    @Test void unsupportedTokenTypeIsRejectedWithoutEchoingResponse() {
        OAuthClient client = new OAuthClient(new RecordingClient("unsupported"),uri -> {},Clock.systemUTC());
        OAuthAuthenticationException failure = assertThrows(OAuthAuthenticationException.class,
                () -> client.refresh(new ProviderConfig(OAuthProvider.MICROSOFT,"client",null),
                        new OAuthCredentials("old","PRIVATE_REFRESH",Instant.EPOCH),Deadline.after(Duration.ofSeconds(2))));
        assertEquals(ErrorCode.OAUTH_TOKEN_INVALID,failure.getErrorCode()); assertFalse(failure.toString().contains("PRIVATE"));
    }
    /** No sockets are opened. Captures the actual request built by OAuthClient. */
    private static final class RecordingClient extends HttpClient {
        private final String type;
        HttpRequest request; String body; String error;
        RecordingClient(String type) { this.type=type; }
        @Override public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            this.request=request;
            StringBuilder encoded = new StringBuilder();
            request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
                public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
                public void onNext(ByteBuffer buffer) { encoded.append(StandardCharsets.UTF_8.decode(buffer)); }
                public void onError(Throwable failure) { throw new AssertionError(failure); }
                public void onComplete() { body=encoded.toString(); }
            });
            @SuppressWarnings("unchecked") T json = (T)("{\"access_token\":\"PRIVATE_ACCESS\",\"token_type\":\""+type+"\",\"expires_in\":3600}");
            return new HttpResponse<>() {
                public int statusCode() { return error == null ? 200 : 400; }
                public HttpRequest request() { return request; }
                public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
                public HttpHeaders headers() { return HttpHeaders.of(Map.of(),(a,b)->true); }
                @SuppressWarnings("unchecked") public T body() { return error == null ? json : (T)error; }
                public Optional<SSLSession> sslSession() { return Optional.empty(); }
                public URI uri() { return request.uri(); }
                public Version version() { return Version.HTTP_2; }
            };
        }
        public Optional<CookieHandler> cookieHandler() { return Optional.empty(); }
        public Optional<Duration> connectTimeout() { return Optional.empty(); }
        public Redirect followRedirects() { return Redirect.NEVER; }
        public Optional<ProxySelector> proxy() { return Optional.empty(); }
        public SSLContext sslContext() { try { return SSLContext.getDefault(); } catch (Exception e) { throw new AssertionError(e); } }
        public SSLParameters sslParameters() { return new SSLParameters(); }
        public Optional<Authenticator> authenticator() { return Optional.empty(); }
        public Version version() { return Version.HTTP_2; }
        public Optional<Executor> executor() { return Optional.empty(); }
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest r,HttpResponse.BodyHandler<T> h) { throw new UnsupportedOperationException(); }
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest r,HttpResponse.BodyHandler<T> h,HttpResponse.PushPromiseHandler<T> p) { throw new UnsupportedOperationException(); }
    }
}
