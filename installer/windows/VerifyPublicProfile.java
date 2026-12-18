package com.juanpablo.evermail.config;

import com.juanpablo.evermail.model.OAuthProvider;
import com.juanpablo.evermail.install.WindowsInstallation;
import java.nio.file.*;
import java.util.List;

/** Run only against the staged image and an empty directory in the installer build. */
public final class VerifyPublicProfile {
    public static void main(String[] args) throws Exception {
        Path stage = Path.of(args[0]).toRealPath();
        Path app = stage.resolve("image/Evermail");
        Path profile = stage.resolve("test-profile");
        if (Files.exists(profile) || !Files.isRegularFile(app.resolve("app/desktop-oauth.properties")))
            throw new IllegalStateException("Unexpected installer test directory");
        var config = new EnvConfig(InstalledConfiguration.load(app, profile, true));
        for (var provider : OAuthProvider.values()) {
            var registration = config.loadProvider(provider);
            if (registration.getClientSecret() != null || registration.getClientId().isBlank())
                throw new IllegalStateException("Invalid desktop registration");
        }
        if (config.imageProxyKey() != null || !args[1].equals(config.imageProxyUrl()) || Files.exists(profile))
            throw new IllegalStateException("Unexpected private settings dependency");

        // Deliberately no real credentials, account, database or Windows uninstall registration.
        Path source = stage.resolve("synthetic-registration.txt");
        String id = config.loadProvider(OAuthProvider.GOOGLE).getClientId();
        Files.writeString(source, "GOOGLE_CLIENT_ID=" + id + "\nGOOGLE_CLIENT_SECRET=synthetic\n"
                + "IMAGE_PROXY_URL=https://ignored.invalid\nIMAGE_PROXY_KEY=ignored\n");
        InstalledConfiguration.importFrom(source, profile);
        Files.delete(source);
        var reopened = new EnvConfig(InstalledConfiguration.load(app, profile, true));
        if (!"synthetic".equals(reopened.loadProvider(OAuthProvider.GOOGLE).getClientSecret())
                || reopened.loadProvider(OAuthProvider.MICROSOFT).getClientSecret() != null
                || reopened.imageProxyKey() != null || !args[1].equals(reopened.imageProxyUrl()))
            throw new IllegalStateException("Protected Google registration not isolated");
        for (String file : List.of("image-settings.properties", "evermail.db-journal",
                "evermail.db-wal", "evermail.db-shm", "provider-settings-234.tmp", "image-settings-123.tmp"))
            Files.writeString(profile.resolve(file), "synthetic");
        var cleanup = WindowsInstallation.class.getDeclaredMethod("purge", Path.class);
        cleanup.setAccessible(true);
        cleanup.invoke(null, profile.resolve("evermail.db"));
        if (Files.exists(profile)) throw new IllegalStateException("Incomplete profile cleanup");
        System.out.println("Public OAuth, empty profile and isolated cleanup OK");
    }
}
