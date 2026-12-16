package com.juanpablo.evermail.config;

import java.time.Duration;

public final class AppConstants {
    public static final int MAX_EMAILS_DISPLAYED = 50;
    public static final int BIMI_BATCH_SIZE = 8;
    public static final int AES_KEY_SIZE_BITS = 256;
    public static final int MAX_BODY_BYTES = 1_048_576;
    public static final int MAX_INLINE_IMAGE_BYTES = 524_288;
    public static final int MAX_INLINE_TOTAL_BYTES = 2_097_152;
    // Up to 64 MiB of distinct RGBA image surfaces per message, apart from renderer overhead.
    public static final long MAX_INLINE_TOTAL_PIXELS = 16_777_216L;
    public static final int MAX_SUBJECT_CHARS = 4096;
    public static final int MAX_NAME_CHARS = 1024;
    public static final int MAX_RECIPIENTS = 500;
    public static final int MAX_OUTGOING_ATTACHMENTS = 20;
    public static final int MAX_OUTGOING_ATTACHMENT_BYTES = 15 * 1024 * 1024;
    public static final int MAX_MIME_PARTS = 256;
    public static final int MAX_HTML_NODES = 20_000;
    public static final Duration STARTUP_BUDGET = Duration.ofSeconds(5);
    public static final Duration RESTORE_SESSION_BUDGET = Duration.ofSeconds(20);
    public static final Duration INBOX_BUDGET = Duration.ofSeconds(30);
    public static final int MAX_SEARCH_CHARS = 200;
    public static final Duration OPEN_HEADER_BUDGET = Duration.ofSeconds(2);
    public static final Duration CONTENT_BUDGET = Duration.ofSeconds(30);
    public static final Duration PREFETCH_BUDGET = Duration.ofSeconds(5);
    public static final Duration SEND_BUDGET = Duration.ofSeconds(60);
    public static final Duration OAUTH_AUTHORIZATION_TIMEOUT = Duration.ofMinutes(3);
    public static final Duration TOKEN_REFRESH_MARGIN = Duration.ofSeconds(60);

    private AppConstants() {
    }
}
