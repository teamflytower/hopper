package dev.flytower.hopper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsTest {
    @TempDir
    Path dir;

    @Test
    void writesATemplateWithNoKey() throws IOException {
        Settings s = Settings.load(dir.resolve("hopper/hopper.properties"));
        assertFalse(s.hasKey());
        assertEquals(Settings.DEFAULT_ENDPOINT, s.endpoint());
        assertTrue(Files.readString(dir.resolve("hopper/hopper.properties")).contains("key="));
    }

    @Test
    void readsTheKey() throws IOException {
        Path file = dir.resolve("hopper.properties");
        Files.writeString(file, "key = fsk_srv_abc_def \nendpoint=\n");
        Settings s = Settings.load(file);
        assertEquals("fsk_srv_abc_def", s.key());
        assertEquals(Settings.DEFAULT_ENDPOINT, s.endpoint());
    }

    @Test
    void keepsAnIdOnceMade() throws IOException {
        Path file = dir.resolve("world/flytower-stats-world");
        String id = Ids.readOrCreate(file);
        assertEquals(id, Ids.readOrCreate(file));
        Files.writeString(file, "not an id");
        assertFalse(Ids.readOrCreate(file).equals("not an id"));
    }
}
