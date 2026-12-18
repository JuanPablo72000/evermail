package com.juanpablo.evermail.config;

import com.juanpablo.evermail.model.OAuthProvider;
import com.juanpablo.evermail.exception.ConfigurationException;
import com.juanpablo.evermail.service.ImageProxyClient;
import com.sun.jna.platform.win32.Crypt32Util;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class InstalledConfigurationTest {
    @TempDir Path temporary;

    @Test void publicInstallerNeedsNoFilesInProfileAndIgnoresPrivateOverrides() throws Exception {
        var installation = temporary.resolve("installation");
        var profile = temporary.resolve("clean");
        Files.writeString(Files.createDirectories(installation.resolve("app")).resolve("desktop-oauth.properties"), """
                PROXY_AUTH=oidc
                GOOGLE_CLIENT_ID=desktop.apps.googleusercontent.com
                MICROSOFT_CLIENT_ID=00000000-0000-0000-0000-000000000001
                IMAGE_PROXY_URL=https://proxy.invalid/api/image
                GOOGLE_CLIENT_SECRET=ignored
                IMAGE_PROXY_KEY=ignored
                """);
        var config = new EnvConfig(InstalledConfiguration.load(installation, profile, true));
        assertNull(config.loadProvider(OAuthProvider.GOOGLE).getClientSecret());
        assertNull(config.loadProvider(OAuthProvider.MICROSOFT).getClientSecret());
        assertNull(config.imageProxyKey());
        assertEquals("https://proxy.invalid/api/image", config.imageProxyUrl());
        assertFalse(Files.exists(profile));
        Files.createDirectories(profile);
        var protectedFile = profile.resolve(InstalledConfiguration.FILE_NAME);
        Files.writeString(protectedFile, "unreadable-previous-configuration");
        var reopened = new EnvConfig(InstalledConfiguration.load(installation, profile, true));
        assertNull(reopened.imageProxyKey());
        assertEquals("unreadable-previous-configuration", Files.readString(protectedFile));
        var source = temporary.resolve("registration.txt");
        for (String id : new String[]{"other", "desktop"}) {
            Files.writeString(source, "GOOGLE_CLIENT_ID=" + id + ".apps.googleusercontent.com\n"
                    + "GOOGLE_CLIENT_SECRET=protected-test\nIMAGE_PROXY_URL=https://ignored.invalid\nIMAGE_PROXY_KEY=ignored\n");
            InstalledConfiguration.importFrom(source, profile);
            var loaded = new EnvConfig(InstalledConfiguration.load(installation, profile, true));
            assertEquals(id.equals("desktop") ? "protected-test" : null,
                    loaded.loadProvider(OAuthProvider.GOOGLE).getClientSecret());
            assertNull(loaded.loadProvider(OAuthProvider.MICROSOFT).getClientSecret());
            assertNull(loaded.imageProxyKey());
            assertEquals("https://proxy.invalid/api/image", loaded.imageProxyUrl());
        }
    }

    @Test void readsThePreviousEncryptedSettingsWithoutReimport() throws Exception {
        Path settings = temporary.resolve(InstalledConfiguration.FILE_NAME);
        var legacy = "IMAGE_PROXY_URL=https\\://example.com/images\nIMAGE_PROXY_KEY=legacy-test-key\n";
        Files.write(settings, Crypt32Util.cryptProtectData(legacy.getBytes(StandardCharsets.ISO_8859_1)));
        var config = new EnvConfig(InstalledConfiguration.load(temporary.resolve("program"), temporary, true));
        assertEquals("legacy-test-key", config.imageProxyKey());
        assertTrue(new ImageProxyClient(config).configured());
    }

    @Test void cleanProfileGetsPublicRegistrationAndImportedPrivateSettingsStayProtected() throws Exception {
        Path installation = temporary.resolve("program");
        Path defaults = Files.createDirectories(installation.resolve("app")).resolve("desktop-oauth.properties");
        Path profile = temporary.resolve("profile");
        Files.writeString(defaults, """
                GOOGLE_CLIENT_ID=desktop-test.apps.googleusercontent.com
                MICROSOFT_CLIENT_ID=00000000-0000-0000-0000-000000000001
                """);

        var first = new EnvConfig(InstalledConfiguration.load(installation, profile, true));
        assertNull(first.loadProvider(OAuthProvider.GOOGLE).getClientSecret());
        assertNotNull(first.loadProvider(OAuthProvider.MICROSOFT));
        assertNull(first.imageProxyKey());
        assertFalse(Files.exists(profile.resolve(".env")));
        assertTrue(Files.isRegularFile(profile.resolve(InstalledConfiguration.FILE_NAME)));

        Path source = temporary.resolve("operator-config.txt");
        String privateValue = "private-test-proxy-parameter";
        String settings = "\ufeff" + """
                GOOGLE_CLIENT_ID=desktop-test.apps.googleusercontent.com
                GOOGLE_CLIENT_SECRET=desktop-test-parameter
                IMAGE_PROXY_URL="https://example.com/images" # comentario
                IMAGE_PROXY_KEY=""" + "'" + privateValue + "'\n# nota del archivo original\n";
        Files.writeString(source, settings);
        InstalledConfiguration.importFrom(source, profile);
        assertEquals(settings, Files.readString(source));
        assertFalse(Files.readString(profile.resolve(InstalledConfiguration.FILE_NAME), StandardCharsets.ISO_8859_1)
                .contains(privateValue));
        var decrypted = Crypt32Util.cryptUnprotectData(Files.readAllBytes(profile.resolve(InstalledConfiguration.FILE_NAME)));
        assertTrue(new String(decrypted, StandardCharsets.UTF_8).endsWith(settings));

        Files.writeString(defaults, Files.readString(defaults).replace("000000000001", "000000000002"));
        var reopened = new EnvConfig(InstalledConfiguration.load(installation, profile, false));
        assertEquals(privateValue, reopened.imageProxyKey());
        assertTrue(new ImageProxyClient(reopened).configured());
        assertEquals("desktop-test-parameter", reopened.loadProvider(OAuthProvider.GOOGLE).getClientSecret());
        assertEquals("00000000-0000-0000-0000-000000000002", reopened.loadProvider(OAuthProvider.MICROSOFT).getClientId());
    }
}
