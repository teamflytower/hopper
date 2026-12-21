package dev.flytower.hopper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Random ids kept in a file: this install's id, and each world's. */
public final class Ids {
    private Ids() {}

    /** The id in {@code file}, or a new random one saved there if it has none. */
    public static String readOrCreate(Path file) throws IOException {
        if (Files.exists(file)) {
            String id = Files.readString(file, StandardCharsets.UTF_8).strip().toLowerCase(java.util.Locale.ROOT);
            try {
                if (UUID.fromString(id).toString().equals(id)) return id;
            } catch (IllegalArgumentException e) {
                // Not an id: make a new one below.
            }
        }
        String id = UUID.randomUUID().toString();
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(file, id + "\n", StandardCharsets.UTF_8);
        return id;
    }
}
