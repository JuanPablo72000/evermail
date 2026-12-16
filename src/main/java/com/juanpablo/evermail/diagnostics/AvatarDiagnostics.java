package com.juanpablo.evermail.diagnostics;

import com.juanpablo.evermail.config.Deadline;
import com.juanpablo.evermail.config.AppConstants;
import com.juanpablo.evermail.config.EnvConfig;
import com.juanpablo.evermail.config.StorageConfig;
import com.juanpablo.evermail.model.AvatarPhoto;
import com.juanpablo.evermail.model.CryptoContext;
import com.juanpablo.evermail.model.OAuthCredentials;
import com.juanpablo.evermail.model.OAuthProvider;
import com.juanpablo.evermail.model.SenderLogo;
import com.juanpablo.evermail.service.BimiIndicator;
import com.juanpablo.evermail.service.GooglePeopleClient;
import com.juanpablo.evermail.service.MailSessionProvider;
import com.juanpablo.evermail.service.OAuthClient;
import com.juanpablo.evermail.service.OsKeyStoreService;
import com.juanpablo.evermail.util.SecurityUtil;
import jakarta.mail.Address;
import jakarta.mail.FetchProfile;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.InternetAddress;
import org.sqlite.SQLiteConfig;
import org.eclipse.angus.mail.imap.IMAPFolder;

import java.nio.file.Files;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Checks Google contacts, sender photos and optional Gmail BIMI information.
 * <p>The diagnostic reads an active Google account from the current schema and closes SQLite before network requests. Renewed credentials stay in memory.
 * @see com.juanpablo.evermail.service.GooglePeopleClient
 */
public final class AvatarDiagnostics {
    // The IDE may resolve account against the pre-migration database. Tested against the current schema.
    @SuppressWarnings("SqlResolve")
    static final String ACTIVE_GOOGLE_ACCOUNT = """
            SELECT id_account,key_ref,access_token_cipher,refresh_token_cipher,token_expires_at,email
            FROM account WHERE provider='GOOGLE' AND status='ACTIVE' LIMIT 1
            """;

    private AvatarDiagnostics() {
    }

    public static void main(String[] args) {
        try {
            var flags = Arrays.asList(args);
            run(flags.contains("--inbox"), flags.contains("--bimi"));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            System.out.println("AVATAR_DIAGNOSTIC_FAILED=InterruptedException");
        } catch (Exception failure) {
            System.out.println("AVATAR_DIAGNOSTIC_FAILED=" + failure.getClass().getSimpleName());
        }
    }

    private static void run(boolean inspectInbox, boolean inspectBimi) throws Exception {
        var path = StorageConfig.databasePath();
        if (!Files.isRegularFile(path)) {
            System.out.println("NO_SAVED_DATABASE");
            return;
        }
        var security = new SecurityUtil();
        var config = new SQLiteConfig();
        config.setReadOnly(true);
        OAuthCredentials credentials;
        String accountEmail;
        try (var database = DriverManager.getConnection("jdbc:sqlite:" + path, config.toProperties());
             var keys = new OsKeyStoreService(security);
             var statement = database.prepareStatement(ACTIVE_GOOGLE_ACCOUNT);
             var row = statement.executeQuery()) {
            if (!row.next()) {
                System.out.println("NO_ACTIVE_GOOGLE_ACCOUNT");
                return;
            }
            UUID id = UUID.fromString(row.getString(1));
            var key = keys.read(row.getString(2));
            credentials = new OAuthCredentials(
                    security.decrypt(row.getString(3), key, new CryptoContext(id, id, "access")),
                    security.decrypt(row.getString(4), key, new CryptoContext(id, id, "refresh")),
                    Instant.ofEpochMilli(row.getLong(5)));
            accountEmail = row.getString(6);
        }
        // Release SQLite's read lock before network I/O so diagnostics do not stall the running app.
        if (inspectBimi) {
            if (credentials.getExpiresAt().isBefore(Instant.now().plusSeconds(10))) {
                System.out.println("BIMI_DIAGNOSTIC=TOKEN_EXPIRED");
                return;
            }
            inspectBimi(accountEmail, credentials.getAccessToken());
            return;
        }
        if (credentials.getExpiresAt().isBefore(Instant.now().plusSeconds(30))) {
            credentials = new OAuthClient().refresh(new EnvConfig().loadProvider(OAuthProvider.GOOGLE), credentials,
                    Deadline.after(Duration.ofSeconds(20)));
            // Use the renewed token only in memory; the running app owns credential persistence.
        }
        var client = new GooglePeopleClient();
        for (var report : client.diagnose(credentials.getAccessToken(), Deadline.after(Duration.ofSeconds(45)))) {
            System.out.println(report);
        }
        System.out.println("PHOTO_SAMPLE=" + client.diagnoseSample(
                credentials.getAccessToken(), Deadline.after(Duration.ofSeconds(15))));
        if (inspectInbox) {
            inspectInbox(accountEmail, credentials.getAccessToken(), client);
        }
    }

    private static void inspectBimi(String accountEmail, String accessToken) throws Exception {
        try (var store = Session.getInstance(MailSessionProvider.imapProperties(8000)).getStore("imaps")) {
            store.connect(OAuthProvider.GOOGLE.getImapHost(), OAuthProvider.GOOGLE.getImapPort(), accountEmail, accessToken);
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            try {
                int end = inbox.getMessageCount();
                int sampled = 0, embedded = 0, stamped = 0;
                Map<String, Integer> diagnostics = new java.util.TreeMap<>();
                if (end > 0 && inbox instanceof IMAPFolder imap) {
                    Message[] messages = inbox.getMessages(Math.max(1, end - 23), end);
                    var profile = new FetchProfile();
                    profile.add("BIMI-Indicator");
                    profile.add("Authentication-Results");
                    profile.add(FetchProfile.Item.ENVELOPE);
                    profile.add(UIDFolder.FetchProfileItem.UID);
                    inbox.fetch(messages, profile);
                    var deadline = Deadline.after(Duration.ofSeconds(30));
                    Map<Long, String> senders = new java.util.LinkedHashMap<>();
                    for (Message message : messages) {
                        deadline.check();
                        sampled++;
                        if (message.getHeader("BIMI-Indicator") != null) embedded++;
                        String[] auth = message.getHeader("Authentication-Results");
                        if (auth != null && Arrays.stream(auth).anyMatch(
                                value -> value.toLowerCase(java.util.Locale.ROOT).contains("bimi=pass"))) stamped++;
                        Address[] from = message.getFrom();
                        if (from != null && from.length == 1 && from[0] instanceof InternetAddress sender) {
                            String address = sender.getAddress();
                            int at = address == null ? -1 : address.lastIndexOf('@');
                            if (at > 0) {
                                long uid = imap.getUID(message);
                                senders.put(uid, address);
                            }
                        }
                    }
                    Map<Long, SenderLogo> sequential = new HashMap<>();
                    long started = System.nanoTime();
                    for (var entry : senders.entrySet()) {
                        SenderLogo logo = BimiIndicator.readGmail(imap, entry.getKey(), accountEmail, entry.getValue(), deadline,
                                label -> diagnostics.merge(label, 1, Integer::sum));
                        if (logo != null) sequential.put(entry.getKey(), logo);
                    }
                    System.out.println("SEQUENTIAL_SCAN_MS=" + java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
                    System.out.println("SEQUENTIAL_FETCHES=" + senders.size());
                    Map<Long, SenderLogo> batched = new HashMap<>();
                    Map<Long, String> batch = new java.util.LinkedHashMap<>();
                    int fetches = 0;
                    started = System.nanoTime();
                    for (var entry : senders.entrySet()) {
                        batch.put(entry.getKey(), entry.getValue());
                        if (batch.size() == AppConstants.BIMI_BATCH_SIZE) {
                            batched.putAll(BimiIndicator.readGmail(imap, batch, accountEmail, deadline));
                            batch.clear();
                            fetches++;
                        }
                    }
                    if (!batch.isEmpty()) {
                        batched.putAll(BimiIndicator.readGmail(imap, batch, accountEmail, deadline));
                        fetches++;
                    }
                    System.out.println("BATCH_SCAN_MS=" + java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
                    System.out.println("BATCH_FETCHES=" + fetches);
                    System.out.println("SAME_RESULTS=" + batched.equals(sequential));
                    System.out.println("DNS_LOOKUPS_ELIGIBLE=" + batched.values().stream()
                            .filter(SenderLogo.Published.class::isInstance).count());
                }
                System.out.println("BIMI_SAMPLE=" + sampled);
                System.out.println("BIMI_EMBEDDED=" + embedded);
                System.out.println("BIMI_PASS_STAMP=" + stamped);
                diagnostics.forEach((label, count) -> System.out.println(label + "=" + count));
            } finally {
                inbox.close(false);
            }
        }
    }

    private static void inspectInbox(String accountEmail, String token, GooglePeopleClient client) throws Exception {
        // Fetch ENVELOPE only in READ_ONLY/PEEK mode. No bodies, marks, sends or local persistence.
        try (var store = Session.getInstance(MailSessionProvider.imapProperties(8000)).getStore("imaps")) {
            store.connect(OAuthProvider.GOOGLE.getImapHost(), OAuthProvider.GOOGLE.getImapPort(), accountEmail, token);
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            try {
                int count = inbox.getMessageCount();
                if (count == 0) {
                    System.out.println("INBOX_SAMPLE=0");
                    return;
                }
                Message[] messages = inbox.getMessages(Math.max(1, count - 49), count);
                FetchProfile profile = new FetchProfile();
                profile.add(FetchProfile.Item.ENVELOPE);
                inbox.fetch(messages, profile);
                Map<String, AvatarPhoto.Status> senders = new HashMap<>();
                Map<AvatarPhoto.Status, Integer> totals = new EnumMap<>(AvatarPhoto.Status.class);
                var deadline = Deadline.after(Duration.ofSeconds(30));
                for (Message message : messages) {
                    deadline.check();
                    Address[] from = message.getFrom();
                    if (from == null || from.length == 0 || !(from[0] instanceof InternetAddress address)) {
                        continue;
                    }
                    String email = AvatarPhoto.address(address.getAddress());
                    if (email.isEmpty()) {
                        continue;
                    }
                    if (!senders.containsKey(email)) {
                        senders.put(email, client.lookup(token, email, deadline).status());
                    }
                    totals.merge(senders.get(email), 1, Integer::sum);
                }
                System.out.println("INBOX_SAMPLE=" + messages.length + " UNIQUE_SENDERS=" + senders.size()
                        + " PHOTO_RESULTS=" + totals);
            } finally {
                inbox.close(false);
            }
        }
    }
}
