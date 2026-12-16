package com.juanpablo.evermail.install;

import com.juanpablo.evermail.config.StorageConfig;
import com.juanpablo.evermail.config.InstalledConfiguration;
import com.juanpablo.evermail.service.OsKeyStoreService;
import com.juanpablo.evermail.util.SecurityUtil;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.Win32Exception;
import com.sun.jna.platform.win32.WinError;
import com.sun.jna.platform.win32.WinNT;
import org.sqlite.SQLiteConfig;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * Coordinates installation and optional removal of local Evermail data on Windows.
 * <p>Updates and the default uninstall preserve the profile. In Windows Settings, choose Installed apps, Evermail, then Uninstall to request removal of local data.
 * <p>Explicit removal checks the data lock before deleting managed database files, settings, temporary files and account keys. It leaves downloaded attachments, unrelated files and provider mail untouched.
 * @see com.juanpablo.evermail.config.InstalledConfiguration
 */
public final class WindowsInstallation {
    // Inno Setup checks this name before installing or uninstalling.
    private static final String APP_MUTEX = "Evermail.MailData.1c2d5207";

    private WindowsInstallation() { }

    public static boolean claimDataAccess() {
        if (!com.sun.jna.Platform.isWindows()) return true;
        var kernel = Kernel32.INSTANCE;
        var handle = kernel.CreateMutex(null, false, APP_MUTEX);
        int result = kernel.GetLastError();
        if (handle == null) throw new Win32Exception(result);
        if (result == WinError.ERROR_ALREADY_EXISTS) {
            kernel.CloseHandle(handle);
            return false;
        }
        // Windows releases the handle at process exit, after all writers have finished.
        return true;
    }

    /** Handles either the uninstaller's purge request or an operator's local settings import. */
    public static void main(String[] args) {
        boolean purge = Arrays.equals(args, new String[]{"--purge-local-data"});
        boolean imports = args.length == 2 && args[0].equals("--import-config");
        if (!com.sun.jna.Platform.isWindows() || StorageConfig.packagedDirectory() == null
                || (!purge && !imports)) {
            System.exit(2);
        }
        try {
            if (!claimDataAccess()) System.exit(3);
            if (purge) purge(StorageConfig.databasePath());
            else InstalledConfiguration.importFrom(Path.of(args[1]), StorageConfig.dataDirectory());
        } catch (Exception failure) {
            // The uninstaller reports failure without including paths or credential information.
            System.exit(1);
        }
    }

    private static void purge(Path database) throws Exception {
        Path directory = database.getParent();
        if (Files.notExists(directory, NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS) || isReparsePoint(directory)) {
            throw new IOException("Unexpected data directory");
        }

        Path lockFile = directory.resolve("evermail.db.lock");
        requireManagedFile(lockFile);
        try (var channel = FileChannel.open(lockFile, CREATE, WRITE, NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Database is in use");
            List<Path> files = new ArrayList<>(List.of(directory.resolve("evermail.db-journal"),
                    directory.resolve("evermail.db-wal"), directory.resolve("evermail.db-shm"),
                    directory.resolve("image-settings.properties"), directory.resolve(InstalledConfiguration.FILE_NAME),
                    directory.resolve(".env")));
            try (var leftovers = Files.newDirectoryStream(directory, "*-settings-*.tmp")) {
                for (Path file : leftovers) {
                    if (file.getFileName().toString().matches("(?:image|provider)-settings-[0-9]+\\.tmp")) files.add(file);
                }
            }
            requireManagedFile(database);
            for (Path file : files) requireManagedFile(file);
            Set<String> keyReferences = readKeyReferences(database);
            if (!keyReferences.isEmpty()) {
                try (var keys = new OsKeyStoreService(new SecurityUtil())) {
                    for (String keyRef : keyReferences) keys.delete(keyRef);
                }
            }
            for (Path file : files) Files.deleteIfExists(file);
            Files.deleteIfExists(database);
        }
        Files.deleteIfExists(lockFile);
        try {
            Files.delete(directory);
        } catch (DirectoryNotEmptyException containsOtherFiles) {
            // Keep files that Evermail does not manage.
        }
    }

    private static void requireManagedFile(Path path) throws IOException {
        if (!Files.notExists(path, NOFOLLOW_LINKS)
                && (!Files.isRegularFile(path, NOFOLLOW_LINKS) || isReparsePoint(path))) {
            throw new IOException("Unexpected local data file");
        }
    }

    private static boolean isReparsePoint(Path path) {
        return (Kernel32.INSTANCE.GetFileAttributes(path.toString()) & WinNT.FILE_ATTRIBUTE_REPARSE_POINT) != 0;
    }

    private static Set<String> readKeyReferences(Path database) throws SQLException {
        Set<String> references = new LinkedHashSet<>();
        if (Files.notExists(database, NOFOLLOW_LINKS)) return references;
        var settings = new SQLiteConfig();
        settings.setReadOnly(true);
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database, settings.toProperties())) {
            if (hasColumn(connection, "account", "key_ref")) {
                collectReferences(connection, "SELECT key_ref FROM account",
                        "(?i)(?:[0-9]+|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})", references);
            }
            if (hasColumn(connection, "account_archive", "source_key")) {
                collectReferences(connection, "SELECT source_key FROM account_archive", "[0-9]+", references);
            }
            // Both databases migrated from version zero and untouched prototype databases have numeric key refs.
            if (hasColumn(connection, "legacy_account", "id_account")) {
                collectReferences(connection, "SELECT id_account FROM legacy_account", "[0-9]+", references);
            } else if (hasColumn(connection, "account", "id_profile")) {
                collectReferences(connection, "SELECT id_account FROM account", "[0-9]+", references);
            }
        }
        return references;
    }

    private static boolean hasColumn(Connection connection, String table, String column) throws SQLException {
        try (var query = connection.prepareStatement("SELECT 1 FROM pragma_table_info(?) WHERE name=?")) {
            query.setString(1, table);
            query.setString(2, column);
            try (var rows = query.executeQuery()) { return rows.next(); }
        }
    }

    private static void collectReferences(Connection connection, String sql, String pattern, Set<String> references)
            throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                String reference = rows.getString(1);
                if (reference == null || !reference.matches(pattern)) throw new SQLException("Invalid account key reference");
                references.add(reference);
            }
        }
    }
}
