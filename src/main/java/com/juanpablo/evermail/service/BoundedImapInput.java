package com.juanpablo.evermail.service;

import java.io.*;

/** Bounds wire responses before Angus allocates literals or recursively parses BODYSTRUCTURE.
 * Quoted strings and literal payloads are opaque; counters span partial socket reads. */
final class BoundedImapInput extends FilterInputStream {
    static final int MAX_RESPONSE_BYTES = 1_048_576;
    private int bytes, depth, lists;
    private long literal, declared;
    private int marker; // 1 digits, 2 closing brace, 3 CR after brace
    private boolean digit, quoted, escaped, cr, failed;

    BoundedImapInput(InputStream input) { super(input); }

    @Override public int read() throws IOException {
        checkOpen();
        int value = in.read();
        if (value >= 0) accept(value);
        return value;
    }
    @Override public int read(byte[] buffer, int offset, int length) throws IOException {
        checkOpen();
        int count = in.read(buffer, offset, Math.min(length, 8192));
        for (int i = 0; i < count; i++) accept(buffer[offset + i] & 255);
        return count;
    }
    @Override public long skip(long amount) throws IOException {
        long skipped = 0;
        byte[] buffer = new byte[8192];
        while (skipped < amount) {
            int count = read(buffer, 0, (int) Math.min(buffer.length, amount - skipped));
            if (count < 0) break;
            skipped += count;
        }
        return skipped;
    }
    @Override public boolean markSupported() { return false; }
    @Override public void reset() throws IOException { throw new IOException("IMAP stream cannot rewind"); }

    private void checkOpen() throws IOException { if (failed) throw new IOException("IMAP response rejected"); }
    private void reject() throws IOException { failed = true; throw new IOException("IMAP response exceeds safety limits"); }
    private void accept(int value) throws IOException {
        if (++bytes > MAX_RESPONSE_BYTES) reject();
        if (literal > 0) { literal--; return; }
        if (quoted) {
            if (value == '\r' || value == '\n') reject();
            if (escaped) escaped = false;
            else if (value == '\\') escaped = true;
            else if (value == '"') quoted = false;
            return;
        }
        if (value == '\n' && cr) {
            if (marker == 3) {
                if (declared > MAX_RESPONSE_BYTES - bytes) reject();
                literal = declared;
            } else { bytes = 0; depth = 0; lists = 0; }
            marker = 0; cr = false;
            return;
        }
        cr = value == '\r';
        if (marker == 1 && value >= '0' && value <= '9') {
            digit = true;
            declared = declared * 10 + value - '0';
            if (declared > MAX_RESPONSE_BYTES) reject();
        } else if (marker == 1 && digit && value == '}') marker = 2;
        else if (marker == 2 && cr) marker = 3;
        else {
            marker = 0;
            if (value == '{') { marker = 1; declared = 0; digit = false; }
            else if (value == '"') quoted = true;
            else if (value == '(') { if (++depth > 64 || ++lists > 4096) reject(); }
            else if (value == ')') depth = Math.max(0, depth - 1);
        }
    }
}
