package dev.flytower.hopper;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;

/** hopper.properties: the server key, and where batches go. Written with notes on first start. */
public record Settings(String key, String endpoint) {
    public static final String DEFAULT_ENDPOINT = "https://stats.flytower.dev/api/ingest";

    private static final Pattern KEY_LINE = Pattern.compile("\\s*key\\s*([=:]|\\s|$)");

    private static final String TEMPLATE = """
            # Hopper sends this server's player statistics to Flytower Stats.
            #
            # /stats setup fills this in, with a code from your server's page at
            # stats.flytower.dev/manage. Or make a key there, paste it here and restart the server.
            # Keep it secret: anyone with it can send stats as this server.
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

    /** Puts a key in the file, leaving everything else in it as it was. */
    static void saveKey(Path file, String key) throws IOException {
        List<String> lines = new ArrayList<>();
        boolean written = false;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!KEY_LINE.matcher(line).lookingAt()) {
                lines.add(line);
            } else if (!written) {
                lines.add("key=" + key);
                written = true;
            } // A second key line would win over the first, so it goes.
        }
        if (!written) lines.add("key=" + key);
        // Written in place, so the file keeps its owner and permissions.
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    public boolean hasKey() {
        return !key.isEmpty();
    }
}
