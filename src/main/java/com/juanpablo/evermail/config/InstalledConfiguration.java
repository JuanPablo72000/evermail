package com.juanpablo.evermail.config;

import com.sun.jna.platform.win32.Crypt32Util;
import com.sun.jna.platform.win32.WinCrypt;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Arrays;
import java.util.Set;
import java.util.Properties;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Reads desktop OAuth registrations and the proxy endpoint from the installed application.
 * <p>The OIDC distribution uses packaged client identifiers, redirect ports and the proxy URL. Each user signs in with their own account without creating a .env file.
 * <p>Older installations can read settings protected with Windows DPAPI for the current user.
 * @see com.juanpablo.evermail.service.ImageProxySessions
 */
public final class InstalledConfiguration {
    public static final String FILE_NAME = "provider-settings.dat";
    private static final String DEFAULTS_NAME = "desktop-oauth.properties";
    private static final int MAX_SOURCE_BYTES = 16 * 1024;
    private static final int MAX_PROTECTED_BYTES = MAX_SOURCE_BYTES + 4096;
    private static final byte[] DOTENV_FORMAT = "Evermail dotenv 2\n".getBytes(StandardCharsets.US_ASCII);
    private static final Pattern ENTRY = Pattern.compile(
            "[ \\t]*(?:export[ \\t]+)?([A-Za-z_][A-Za-z0-9_]*)[ \\t]*=[ \\t]*(?:\"([^\"]*)\"|'([^']*)'|([^#'\"]*?))[ \\t]*(?:#.*)?");
    private static final Set<String> NAMES = Set.of("GOOGLE_CLIENT_ID", "GOOGLE_CLIENT_SECRET", "GOOGLE_REDIRECT_PORT",
            "MICROSOFT_CLIENT_ID", "MICROSOFT_REDIRECT_PORT", "IMAGE_PROXY_URL", "IMAGE_PROXY_KEY");

    private InstalledConfiguration() { }

    static Function<String, String> load(Path installation, Path profile, boolean initialize) throws IOException {
        Properties defaults = new Properties();
        try (var stream = Files.newInputStream(installation.resolve("app").resolve(DEFAULTS_NAME))) {
            defaults.load(stream);
        } catch (NoSuchFileException previousVersion) {
            // An older app image may only have settings supplied by its operator.
        }

        // Only the matching Google desktop credential may come from the protected profile.
        if ("oidc".equals(defaults.getProperty("PROXY_AUTH"))) {
            String googleSecret = matchingGoogleSecret(profile.resolve(FILE_NAME), defaults.getProperty("GOOGLE_CLIENT_ID"));
            return name -> switch (name) {
                case "GOOGLE_CLIENT_SECRET" -> googleSecret;
                case "GOOGLE_CLIENT_ID", "GOOGLE_REDIRECT_PORT", "MICROSOFT_CLIENT_ID",
                        "MICROSOFT_REDIRECT_PORT", "IMAGE_PROXY_URL" -> defaults.getProperty(name);
                default -> null;
            };
        }
        Path file = profile.resolve(FILE_NAME);
        Properties overrides;
        try {
            overrides = readProtected(file);
        } catch (NoSuchFileException firstRun) {
            byte[] source = readSource(profile.resolve(".env"), true);
            try {
                overrides = parseDotenv(source, 0);
                if (initialize) writeProtected(file, source);
            } finally {
                Arrays.fill(source, (byte) 0);
            }
        }
        Properties userSettings = overrides;
        return name -> {
            String environment = System.getenv(name);
            return environment == null ? userSettings.getProperty(name, defaults.getProperty(name)) : environment;
        };
    }

    private static String matchingGoogleSecret(Path file, String clientId) {
        if (clientId == null || clientId.isBlank() || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            Properties settings = readProtected(file);
            return clientId.equals(settings.getProperty("GOOGLE_CLIENT_ID"))
                    ? settings.getProperty("GOOGLE_CLIENT_SECRET") : null;
        } catch (IOException | RuntimeException unavailable) {
            // A missing or foreign DPAPI profile must not prevent Microsoft sign-in.
            return null;
        }
    }

    /** Protects an exact copy of the supplied dotenv file using the current Windows user. */
    public static void importFrom(Path dotenv, Path profile) throws IOException {
        byte[] source = readSource(dotenv, false);
        try {
            if (parseDotenv(source, 0).isEmpty()) throw new IOException("No complete settings in source file");
            writeProtected(profile.resolve(FILE_NAME), source);
        } finally {
            Arrays.fill(source, (byte) 0);
        }
    }

    private static byte[] readSource(Path file, boolean optional) throws IOException {
        try (var input = Files.newInputStream(file)) {
            byte[] source = input.readNBytes(MAX_SOURCE_BYTES + 1);
            if (source.length <= MAX_SOURCE_BYTES) return source;
            Arrays.fill(source, (byte) 0);
            throw new IOException("Configuration exceeds size limit");
        } catch (NoSuchFileException missing) {
            if (optional) return new byte[0];
            throw missing;
        }
    }

    private static Properties parseDotenv(byte[] source, int offset) {
        var result = new Properties();
        String text = new String(source, offset, source.length - offset, StandardCharsets.UTF_8);
        if (text.startsWith("\ufeff")) text = text.substring(1);
        for (String line : text.lines().toList()) {
            var entry = ENTRY.matcher(line);
            if (!entry.matches() || !NAMES.contains(entry.group(1))) continue;
            String value = entry.group(2) != null ? entry.group(2) : entry.group(3);
            if (value == null) value = entry.group(4).strip();
            if (value.isBlank()) result.remove(entry.group(1));
            else result.setProperty(entry.group(1), value);
        }
        keepCompletePair(result, "GOOGLE_CLIENT_ID", "GOOGLE_CLIENT_SECRET");
        keepCompletePair(result, "IMAGE_PROXY_URL", "IMAGE_PROXY_KEY");
        return result;
    }

    private static void keepCompletePair(Properties properties, String first, String second) {
        if (!properties.containsKey(first) || !properties.containsKey(second)) {
            properties.remove(first);
            properties.remove(second);
        }
    }

    private static Properties readProtected(Path file) throws IOException {
        byte[] encrypted;
        try (var input = Files.newInputStream(file)) {
            encrypted = input.readNBytes(MAX_PROTECTED_BYTES + 1);
        }
        if (encrypted.length > MAX_PROTECTED_BYTES) throw new IOException("Configuration exceeds size limit");
        byte[] plaintext = Crypt32Util.cryptUnprotectData(encrypted, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN);
        try {
            if (plaintext.length >= DOTENV_FORMAT.length && Arrays.equals(plaintext, 0, DOTENV_FORMAT.length,
                    DOTENV_FORMAT, 0, DOTENV_FORMAT.length)) {
                return parseDotenv(plaintext, DOTENV_FORMAT.length);
            }
            // Evermail 1.0.1 stored the recognized values as Java properties.
            var values = new Properties();
            values.load(new ByteArrayInputStream(plaintext));
            return values;
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    private static void writeProtected(Path file, byte[] source) throws IOException {
        byte[] plaintext = Arrays.copyOf(DOTENV_FORMAT, DOTENV_FORMAT.length + source.length);
        System.arraycopy(source, 0, plaintext, DOTENV_FORMAT.length, source.length);
        byte[] encrypted;
        try {
            encrypted = Crypt32Util.cryptProtectData(plaintext, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
        if (encrypted.length > MAX_PROTECTED_BYTES) throw new IOException("Configuration exceeds size limit");
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "provider-settings-", ".tmp");
        try {
            Files.write(temporary, encrypted);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
