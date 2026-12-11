package com.juanpablo.evermail.config;

import com.juanpablo.evermail.exception.ConfigurationException;
import com.juanpablo.evermail.exception.ErrorCode;
import java.nio.file.Path;

public final class StorageConfig {
    private StorageConfig() {
    }

    public static Path dataDirectory() throws ConfigurationException {
        String appData = System.getenv("APPDATA");
        if (appData == null || appData.isBlank()) {
            throw new ConfigurationException(ErrorCode.CONFIG_INVALID, "APPDATA is unavailable");
        }
        return Path.of(appData, "Evermail").toAbsolutePath().normalize();
    }

    public static Path databasePath() throws ConfigurationException {
        return dataDirectory().resolve("evermail.db");
    }

    public static Path packagedDirectory() {
        String executable = System.getProperty("jpackage.app-path");
        return executable == null || executable.isBlank() ? null : Path.of(executable).toAbsolutePath().getParent();
    }
}
