package com.juanpablo.evermail.config;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ImageSettingsTest {
    @TempDir Path directory;

    @Test void defaultsToAutomaticAndRemembersBothChoicesAcrossRestarts() throws Exception {
        Path file = directory.resolve("preferences/images.properties");
        ImageSettings settings = new ImageSettings(file);
        assertTrue(settings.automatic());
        assertFalse(Files.exists(file));
        settings.save(false);
        assertFalse(new ImageSettings(file).automatic());
        settings.save(true);
        assertTrue(new ImageSettings(file).automatic());
    }

    @Test void invalidPreferenceDoesNotAuthorizeDownloadsAndFailedSavePreservesChoice() throws Exception {
        Path file = directory.resolve("images.properties");
        Files.writeString(file, "automaticImages=true" + "x".repeat(500));
        ImageSettings settings = new ImageSettings(file);
        assertFalse(settings.automatic());
        Files.delete(file);
        Files.createDirectory(file);
        Files.writeString(file.resolve("occupied"), "test");
        assertThrows(java.io.IOException.class, () -> settings.save(true));
        assertFalse(settings.automatic());
    }
}
