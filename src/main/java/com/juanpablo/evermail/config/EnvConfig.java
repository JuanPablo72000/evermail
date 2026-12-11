package com.juanpablo.evermail.config;

import com.juanpablo.evermail.exception.ConfigurationException;
import com.juanpablo.evermail.exception.ErrorCode;
import com.juanpablo.evermail.model.OAuthProvider;
import io.github.cdimascio.dotenv.Dotenv;
import java.util.function.Function;

/** Resolves OAuth settings for the requested provider and the optional external-image proxy. */
public class EnvConfig {
    private final Function<String, String> values;

    public EnvConfig() {
        this(readSettings(false));
    }

    public EnvConfig(Function<String, String> values) {
        this.values = values;
    }

    public static EnvConfig forBackend() throws ConfigurationException {
        try {
            return new EnvConfig(readSettings(true));
        } catch (IllegalStateException unavailable) {
            throw new ConfigurationException(ErrorCode.CONFIG_INVALID, "Cannot open the installed provider settings");
        }
    }

    private static Function<String, String> readSettings(boolean initialize) {
        var installation = StorageConfig.packagedDirectory();
        if (installation == null) return Dotenv.configure().ignoreIfMissing().load()::get;
        try {
            return InstalledConfiguration.load(installation, StorageConfig.dataDirectory(), initialize);
        } catch (Exception unavailable) {
            if (initialize) throw new IllegalStateException("Cannot open the installed provider settings");
            // The backend will report the problem. The reader can start with external images off.
            return name -> null;
        }
    }

    public String imageProxyUrl() { return values.apply("IMAGE_PROXY_URL"); }
    public String imageProxyKey() { return values.apply("IMAGE_PROXY_KEY"); }

    public ProviderConfig loadProvider(OAuthProvider provider) throws ConfigurationException {
        String id = values.apply(provider.name() + "_CLIENT_ID");
        String secret = provider.requiresClientSecret() ? values.apply(provider.name() + "_CLIENT_SECRET") : null;
        if (id == null || id.isBlank() || (provider.requiresClientSecret() && (secret == null || secret.isBlank()))) {
            throw new ConfigurationException(ErrorCode.CONFIG_INVALID, "Missing configuration for " + provider.name());
        }
        int port = provider == OAuthProvider.MICROSOFT ? 53682 : 0;
        String configured = values.apply(provider.name() + "_REDIRECT_PORT");
        if (configured != null && !configured.isBlank()) {
            try {
                port = Integer.parseInt(configured);
                if (port < 1024 || port > 65535) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                throw new ConfigurationException(ErrorCode.CONFIG_INVALID, "Invalid local redirect port");
            }
        }
        return new ProviderConfig(provider, id, secret, port);
    }
}
