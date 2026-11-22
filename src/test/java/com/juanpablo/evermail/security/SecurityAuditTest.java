package com.juanpablo.evermail.security;

import com.juanpablo.evermail.config.*;
import com.juanpablo.evermail.dao.Sql;
import com.juanpablo.evermail.exception.*;
import com.juanpablo.evermail.model.*;
import com.juanpablo.evermail.service.ComposeService;
import com.juanpablo.evermail.support.BackendFixture;
import com.juanpablo.evermail.util.*;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import javax.imageio.*;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** Security regressions derived from the local audit.
 * Uses synthetic credentials, an ephemeral database and no real OS credential store/network. */
class SecurityAuditTest extends BackendFixture {
    @Test void sqlPayloadsRemainDataAndCannotSelectOrDropAccounts() throws Exception {
        String payload = "x'); DROP TABLE account; -- ' OR 1=1 --";
        var header = new RemoteMailHeader(new RemoteMailId(1, 1), payload, payload, payload, payload, Instant.now());
        mails.saveInboxPage(account.getId(), new RemoteInboxPage(1, 1, 1,
                List.of(new RemoteMessage(header, List.of())), false));
        assertEquals(1, count("account"));
        assertEquals(payload, mails.readInbox(account.getId(), null, 50).getItems().getFirst().getSubject());
        assertNull(accounts.findByIdentity(new Identity(OAuthProvider.GOOGLE, payload, payload, payload)));
    }

    @Test void tokensAreEncryptedAndSwappingAccessWithRefreshFailsAuthentication() throws Exception {
        String access = "AUDIT-ACCESS-" + UUID.randomUUID(), refresh = "AUDIT-REFRESH-" + UUID.randomUUID();
        accounts.activate(account, new OAuthCredentials(access, refresh, Instant.now().plusSeconds(3600)));
        String[] fields = transactions.read(c -> Sql.one(c,
                "SELECT access_token_cipher,refresh_token_cipher FROM account WHERE id_account=?",
                r -> new String[]{r.getString(1), r.getString(2)}, account.getId()));
        assertFalse(fields[0].contains(access));
        assertFalse(fields[1].contains(refresh));
        assertEquals(access, accounts.readCredentials(account.getId()).getAccessToken());
        assertFalse(Files.readString(directory.resolve("test.db"), StandardCharsets.ISO_8859_1).contains(access));
        transactions.write(c -> Sql.update(c, "UPDATE account SET access_token_cipher=? WHERE id_account=?", fields[1], account.getId()));
        assertThrows(CryptoException.class, () -> accounts.readCredentials(account.getId()));
    }

    @Test void ciphertextCannotBeMovedBetweenAccountsOrRecords() throws Exception {
        var key = keys.read(account.getKeyRef());
        UUID record = UUID.randomUUID();
        String cipher = security.encrypt("private", key, new CryptoContext(account.getId(), record, "body"));
        assertThrows(CryptoException.class, () -> security.decrypt(cipher, key, new CryptoContext(UUID.randomUUID(), record, "body")));
        assertThrows(CryptoException.class, () -> security.decrypt(cipher, key, new CryptoContext(account.getId(), UUID.randomUUID(), "body")));
        byte[] raw = Base64.getDecoder().decode(cipher.substring(3)); raw[raw.length - 1] ^= 1;
        assertThrows(CryptoException.class, () -> security.decrypt("v1:" + Base64.getEncoder().encodeToString(raw), key,
                new CryptoContext(account.getId(), record, "body")));
    }

    @Test void metadataAndBccAreEncryptedAndRoundTrip() throws Exception {
        var request = new ComposeRequest(UUID.randomUUID(), account.getId(), "AUDIT PRIVATE SUBJECT", "AUDIT PRIVATE BODY",
                List.of(recipient("hidden-audit@example.com", RecipientType.BCC)));
        outbox.prepare(request);
        String disk = Files.readString(directory.resolve("test.db"), StandardCharsets.ISO_8859_1);
        assertFalse(disk.contains("AUDIT PRIVATE SUBJECT"));
        assertFalse(disk.contains("hidden-audit@example.com"));
        assertFalse(disk.contains("AUDIT PRIVATE BODY"));
        assertEquals(request.getSubject(), outbox.find(account.getId(), request.getSubmissionId()).getSubject());
        assertEquals("hidden-audit@example.com", outbox.find(account.getId(), request.getSubmissionId()).getRecipients().getFirst().getEmail());
    }

    @Test void largeSubjectsBodiesAndRecipientCollectionsAreRejected() throws Exception {
        String subject = "S".repeat(256 * 1024);
        List<Recipient> addresses = new ArrayList<>();
        for (int i = 0; i < 2000; i++) addresses.add(recipient("audit" + i + "@example.com", RecipientType.TO));
        var request = new ComposeRequest(UUID.randomUUID(), account.getId(), subject, "x".repeat(2 * AppConstants.MAX_BODY_BYTES), addresses);
        assertThrows(ValidationException.class, () -> new ComposeService().validate(request));
        assertThrows(ValidationException.class, () -> new ComposeService().validate(new ComposeRequest(UUID.randomUUID(), account.getId(),
                subject, "body", List.of(recipient("audit@example.com", RecipientType.TO)))));
        assertThrows(ValidationException.class, () -> new ComposeService().validate(new ComposeRequest(UUID.randomUUID(), account.getId(),
                "subject", "x".repeat(AppConstants.MAX_BODY_BYTES + 1), List.of(recipient("audit@example.com", RecipientType.TO)))));
        assertThrows(ValidationException.class, () -> new ComposeService().validate(new ComposeRequest(UUID.randomUUID(), account.getId(),
                "subject", "body", addresses)));
        var header = new RemoteMailHeader(new RemoteMailId(1, 1), "<audit@example.com>", "sender@example.com", "Sender", subject, Instant.now());
        assertThrows(MailFetchException.class, () -> mails.saveInboxPage(account.getId(), new RemoteInboxPage(1, 1, 1,
                List.of(new RemoteMessage(header, addresses)), false)));
    }

    @Test void headerInjectionIsRejected() {
        assertThrows(ValidationException.class, () -> EmailValidator.normalize("a@example.com\r\nBcc: attacker@example.com"));
        assertThrows(ValidationException.class, () -> new ComposeService().validate(
                new ComposeRequest(UUID.randomUUID(), account.getId(), "Hello\r\nBcc: attacker@example.com", "body",
                        List.of(recipient("audit@example.com", RecipientType.TO)))));
    }

    @Test void maliciousHtmlCannotRetainActiveElementsOrDirectResourceAttributes() throws Exception {
        String raw = "<base href='https://evil.invalid'><meta http-equiv='refresh' content='0;url=https://evil.invalid'>"
                + "<svg><a href='javascript:alert(1)'>x</a></svg><math><mtext><img src=x onerror=alert(1)></mtext></math>"
                + "<iframe srcdoc='<script>alert(1)</script>'></iframe><object data='file:///C:/secret'></object>"
                + "<img srcset='https://evil.invalid/a 2x' src='file:///C:/secret' onerror='alert(1)'>"
                + "<a href='javascript:alert(1)' ping='https://evil.invalid'>click</a>"
                + "<form action='https://evil.invalid'><input name='token'></form>";
        var safe = Jsoup.parse(HtmlMail.sanitize(raw, cid -> null, budget()).html());
        assertTrue(safe.select("script,iframe,object,svg,math,form,meta,base,[srcset],[onerror],[ping],[href]").isEmpty());
        assertTrue(safe.select("[src]").isEmpty());
    }

    @Test void mimeBodyLimitRejectsOversizedPlainText() throws Exception {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setText("x".repeat(AppConstants.MAX_BODY_BYTES + 1), "UTF-8");
        assertThrows(MailFetchException.class, () -> HybridMime.extract(message, budget()));
    }

    @Test void gifRejectsOversizedLaterFrameAndLogicalCanvas() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(output); writer.prepareWriteSequence(null);
            writer.writeToSequence(new IIOImage(new BufferedImage(1, 1, BufferedImage.TYPE_BYTE_INDEXED), null, null), null);
            BufferedImage large = new BufferedImage(3000, 3000, BufferedImage.TYPE_BYTE_INDEXED);
            writer.writeToSequence(new IIOImage(large, null, null), null);
            large.flush(); writer.endWriteSequence();
        } finally { writer.dispose(); }
        assertTrue(bytes.size() < AppConstants.MAX_INLINE_IMAGE_BYTES);
        byte[] candidate = bytes.toByteArray();
        // Both frames fit a 3000x3000 logical screen; the first frame is still only 1x1.
        candidate[6] = (byte) 3000; candidate[7] = (byte) (3000 >>> 8);
        candidate[8] = (byte) 3000; candidate[9] = (byte) (3000 >>> 8);
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(candidate))) {
            ImageReader reader = ImageIO.getImageReaders(input).next();
            try {
                reader.setInput(input);
                assertEquals(1, reader.getWidth(0));
                assertEquals(2, reader.getNumImages(true));
                assertEquals(9_000_000L, (long) reader.getWidth(1) * reader.getHeight(1));
            } finally { reader.dispose(); }
        }
        assertNull(InlineImages.dataUri(candidate), "Oversized frames must never reach WebView");
    }

    @Test void compressedImagesRespectAggregateDecodedPixelBudget() throws Exception {
        BufferedImage pixels = new BufferedImage(2800, 2800, BufferedImage.TYPE_BYTE_BINARY);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(bytes)) { ImageIO.write(pixels, "png", output); }
        finally { pixels.flush(); }
        Map<String, String> images = new HashMap<>();
        StringBuilder raw = new StringBuilder();
        for (int i = 0; i < 24; i++) {
            String url = "https://images.invalid/" + i + ".png";
            // Distinct valid PNGs prevent this proof from relying on identical data-URI image reuse.
            images.put(url, InlineImages.dataUri(pngWithMarker(bytes.toByteArray(), i)));
            raw.append("<img src='").append(url).append("'>");
        }
        assertEquals(24, new HashSet<>(images.values()).size());
        assertFalse(images.containsValue(null));
        String safe = HtmlMail.sanitize(raw.toString(), cid -> null, images::get, false, budget()).html();
        int admitted = Jsoup.parse(safe).select("img[src]").size();
        assertEquals(2, admitted);
        long potentialRgba = (long) admitted * 2800 * 2800 * 4;
        assertTrue(potentialRgba <= AppConstants.MAX_INLINE_TOTAL_PIXELS * 4);
        System.out.println("SECURITY acceptedImages=" + admitted + " potentialRGBABytes=" + potentialRgba);
    }

    @Test void gifFrameMustFitWithinLogicalCanvas() {
        byte[] gif = Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw==");
        assertNotNull(InlineImages.dataUri(gif));
        for (int i = 13; i < gif.length - 9; i++) {
            if ((gif[i] & 255) == 0x2c) {
                gif[i + 1] = (byte) 255; gif[i + 2] = (byte) 255;
                assertNull(InlineImages.dataUri(gif));
                return;
            }
        }
        fail("Fixture must contain a GIF image descriptor");
    }

    @Test void imageValidationNeverCreatesDiskCacheEvenWhenGlobalCachingIsEnabled() throws Exception {
        byte[] gif = Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw==");
        boolean previous = ImageIO.getUseCache(); File oldDirectory = ImageIO.getCacheDirectory();
        Path cache = Files.createDirectory(directory.resolve("imageio-audit"));
        try (WatchService watch = FileSystems.getDefault().newWatchService()) {
            cache.register(watch, StandardWatchEventKinds.ENTRY_CREATE);
            ImageIO.setUseCache(true); ImageIO.setCacheDirectory(cache.toFile());
            assertNotNull(InlineImages.dataUri(gif));
            assertNull(watch.poll(150, TimeUnit.MILLISECONDS), "Validation must use only memory streams");
        } finally { ImageIO.setCacheDirectory(oldDirectory); ImageIO.setUseCache(previous); }
        try (var files = Files.list(cache)) { assertEquals(0, files.count(), "Normal close removes the temporary file"); }
    }

    @Test void deepHtmlSampleCompletesWithoutOverflow() throws Exception {
        String raw = "<div>".repeat(12000) + "audit" + "</div>".repeat(12000);
        long start = System.nanoTime();
        String text = MimeUtil.htmlToText(raw);
        assertTrue(text.contains("audit"));
        System.out.println("AUDIT deepHtml=completed millis=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
    }

    private static byte[] pngWithMarker(byte[] png, int number) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(png, 0, 33); // signature and IHDR
        byte[] type = "tEXt".getBytes(StandardCharsets.US_ASCII);
        byte[] payload = ("Audit\0" + number).getBytes(StandardCharsets.US_ASCII);
        var data = new DataOutputStream(output);
        data.writeInt(payload.length); data.write(type); data.write(payload);
        var crc = new java.util.zip.CRC32(); crc.update(type); crc.update(payload); data.writeInt((int) crc.getValue());
        output.write(png, 33, png.length - 33);
        return output.toByteArray();
    }

    @Test void inboxHeaderQueryDoesNotMaterializeEncryptedBodies() throws Exception {
        mails.saveInboxPage(account.getId(), page(1, 1, 3, false));
        for (var header : mails.readInbox(account.getId(), null, 50).getItems()) {
            mails.saveContent(account.getId(), header.getId(), new RemoteMailContent("x".repeat(AppConstants.MAX_BODY_BYTES), List.of()));
        }
        var rows = transactions.read(c -> new com.juanpablo.evermail.dao.MailDAO().page(c, account.getId(), 1, Long.MAX_VALUE, 1, 51));
        assertEquals(3, rows.size());
        long loadedChars = rows.stream().mapToLong(row -> row.getBodyCipher().length()).sum();
        assertEquals(0, loadedChars);
        System.out.println("AUDIT headerQueryRows=3 encryptedBodyCharsMaterialized=" + loadedChars);
    }

    @Test void unguardedDependencyStillRequiresTheBoundedWireInput() throws Exception {
        String response = nestedBodystructure(20_000);
        assertTrue(response.length() < AppConstants.MAX_BODY_BYTES);
        // This is the same Angus parser called by folder.fetch(CONTENT_INFO), before HybridMime.extract.
        assertThrows(StackOverflowError.class, () -> new org.eclipse.angus.mail.imap.protocol.FetchResponse(
                new org.eclipse.angus.mail.imap.protocol.IMAPResponse(response)));
    }

    @Test void parserErrorCompletesOperationAndCoordinatorCanContinue() throws Exception {
        var inbox = new com.juanpablo.evermail.service.InboxService(gateway, mails, coordinator);
        var backend = new com.juanpablo.evermail.application.BackendAccess() {
            public StartupResult start(Deadline deadline) { return new StartupResult(account, StartupStatus.READY); }
            public Account login(OAuthProvider provider, CancellationToken cancel) { return account; }
            public void logout(UUID id, Deadline deadline) { }
            public com.juanpablo.evermail.service.InboxService inbox() { return inbox; }
            public com.juanpablo.evermail.service.MailSendService sender() { return sender; }
            public void close() { }
        };
        var app = new com.juanpablo.evermail.application.ApplicationCoordinator(() -> backend, 4);
        var errorSeen = new java.util.concurrent.CountDownLatch(1);
        try {
            assertTrue(app.start().result().toCompletableFuture().get(3, TimeUnit.SECONDS).succeeded());
            var job = app.submit(Duration.ofSeconds(2), (b, a, d) -> {
                Thread.currentThread().setUncaughtExceptionHandler((t, e) -> {
                    if (e instanceof StackOverflowError) errorSeen.countDown();
                });
                return new org.eclipse.angus.mail.imap.protocol.FetchResponse(
                        new org.eclipse.angus.mail.imap.protocol.IMAPResponse(nestedBodystructure(20_000)));
            });
            assertFalse(job.result().toCompletableFuture().get(3, TimeUnit.SECONDS).succeeded());
            assertEquals(1, errorSeen.getCount());
            assertTrue(app.submit(Duration.ofSeconds(2), (b, a, d) -> true)
                    .result().toCompletableFuture().get(3, TimeUnit.SECONDS).succeeded());
            assertTrue(job.result().toCompletableFuture().isDone());
        } finally { app.closeAsync().toCompletableFuture().get(3, TimeUnit.SECONDS); }
    }

    private static String nestedBodystructure(int depth) {
        return "* 1 FETCH (BODYSTRUCTURE " + "(".repeat(depth)
                + "(\"TEXT\" \"PLAIN\" NIL NIL NIL \"7BIT\" 1 1)" + " \"MIXED\")".repeat(depth) + ")";
    }
}
