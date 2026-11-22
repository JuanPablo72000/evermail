package com.juanpablo.evermail.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/** Local application preference; independent of mail accounts and credentials. */
public final class ImageSettings {
    private final Path file;
    private boolean automatic = true;

    public ImageSettings(Path file) throws IOException {
        this.file = file.toAbsolutePath();
        try (var input = Files.newInputStream(this.file)) {
            String value = new String(input.readNBytes(257), StandardCharsets.UTF_8).strip();
            // Only a missing preference enables the default; invalid content never grants consent.
            automatic = value.equals("automaticImages=true");
        } catch (NoSuchFileException missing) {
            automatic = true;
        }
    }

    public boolean automatic() { return automatic; }

    public void save(boolean enabled) throws IOException {
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "image-settings-", ".tmp");
        try {
            Files.writeString(temporary, "automaticImages=" + enabled + "\n", StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            automatic = enabled;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
