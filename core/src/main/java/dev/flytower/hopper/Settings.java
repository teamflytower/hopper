package dev.flytower.hopper;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** hopper.properties: the server key, and where batches go. Written with notes on first start. */
public record Settings(String key, String endpoint) {
    public static final String DEFAULT_ENDPOINT = "https://stats-ingest.flytower.workers.dev";

    private static final String TEMPLATE = """
            # Hopper sends this server's player statistics to Flytower Stats.
            #
            # Paste your server key here, then restart the server. You'll find it in your server's
            # settings on Flytower Stats. Keep it secret: anyone with it can send stats as this server.
            key=

            # Where Hopper sends stats. Leave this as it is unless Flytower asks you to change it.
            endpoint=%s
            """.formatted(DEFAULT_ENDPOINT);

    public static Settings load(Path file) throws IOException {
        if (!Files.exists(file)) {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, TEMPLATE, StandardCharsets.UTF_8);
        }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        String endpoint = p.getProperty("endpoint", "").strip();
        return new Settings(p.getProperty("key", "").strip(), endpoint.isEmpty() ? DEFAULT_ENDPOINT : endpoint);
    }

    public boolean hasKey() {
        return !key.isEmpty();
    }
}
