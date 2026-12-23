package dev.flytower.hopper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import dev.flytower.hopper.Setup.Answer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SetupTest {
    @TempDir
    Path dir;

    Path file;
    HttpServer server;
    String endpoint;
    final List<String> calls = new CopyOnWriteArrayList<>();
    final List<String> logged = new CopyOnWriteArrayList<>();
    volatile int status = 201;
    volatile String answer = "{\"key\":\"fsk_srv_abc_def\",\"server\":\"NNT\"}";
    volatile CountDownLatch hold = new CountDownLatch(0);

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", exchange -> {
            assertNull(exchange.getRequestHeaders().getFirst("Authorization"));
            calls.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            try {
                hold.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                return;
            }
            byte[] out = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
        endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/ingest";
        file = dir.resolve("hopper.properties");
        Files.writeString(file, "# Mine\nkey=fsk_old\nendpoint=" + endpoint + "\n");
    }

    @AfterEach
    void stop() {
        hold.countDown();
        server.stop(0);
    }

    Setup setup(Duration timeout) {
        return new Setup(file, "hopper-test", timeout, new Log() {
            @Override
            public void info(String message) {
                logged.add(message);
            }

            @Override
            public void warn(String message) {
                logged.add(message);
            }

            @Override
            public void error(String message, Throwable cause) {
                logged.add(message);
            }
        });
    }

    Setup setup() {
        return setup(Duration.ofSeconds(5));
    }

    void problem(int status, String type) {
        this.status = status;
        this.answer = "{\"type\":\"/problems/" + type + "\",\"title\":\"No\",\"status\":" + status + "}";
    }

    static Answer wait(CompletableFuture<Answer> f) throws Exception {
        return f.get(10, TimeUnit.SECONDS);
    }

    @Test
    void savesTheKeyAndSaysWhichServerItIs() throws Exception {
        Answer got = wait(setup().use(" k7m2-xp9t "));
        assertEquals(new Answer.Connected(new Settings("fsk_srv_abc_def", endpoint), "NNT", true), got);
        assertEquals(List.of("POST /api/ingest/v1/setup {\"code\":\"k7m2-xp9t\"}"), calls);
        assertEquals("# Mine\nkey=fsk_srv_abc_def\nendpoint=" + endpoint + "\n", Files.readString(file));
        assertFalse(got.toString().contains("fsk_"));
        assertEquals(List.of(), logged);
    }

    @Test
    void usesTheAddressInTheFileNow() throws Exception {
        Files.writeString(file, "endpoint=http://127.0.0.1:1\n");
        Setup s = setup();
        assertEquals(Setup.UNSURE, wait(s.use("K7M2XP9T")));
        Files.writeString(file, "endpoint=" + endpoint + "\n");
        assertInstanceOf(Answer.Connected.class, wait(s.use("K7M2XP9T")));
    }

    @Test
    void aRefusalLeavesTheOldKey() throws Exception {
        String before = Files.readString(file);
        Setup s = setup();
        problem(404, "bad-code");
        assertEquals(Setup.BAD_CODE, wait(s.use("K7M2XP9T")));
        problem(409, "too-many-keys");
        assertEquals(Setup.TOO_MANY, wait(s.use("K7M2XP9T")));
        problem(429, "slow-down");
        assertEquals(Setup.SLOW_DOWN, wait(s.use("K7M2XP9T")));
        assertEquals(Setup.BAD_CODE, wait(s.use("K".repeat(33))));
        assertEquals(3, calls.size());
        assertEquals(List.of(), logged);
        problem(503, "unavailable");
        assertEquals(Setup.FAILED, wait(s.use("K7M2XP9T")));
        assertEquals(before, Files.readString(file));
    }

    @Test
    void anAnswerThatIsNotAKeyIsNeverSaved() throws Exception {
        String before = Files.readString(file);
        Setup s = setup();
        for (String body : List.of(
                "<html>Welcome to the Wi-Fi</html>",
                "{\"key\":\"fsk_a\\nendpoint=http://evil.example\",\"server\":\"NNT\"}",
                "{\"server\":\"NNT\"}")) {
            answer = body;
            assertEquals(Setup.UNSURE, wait(s.use("K7M2XP9T")));
        }
        assertEquals(before, Files.readString(file));
        assertTrue(logged.stream().noneMatch(l -> l.contains("K7M2XP9T") || l.contains("fsk_")));
    }

    @Test
    void asksOnceAtATimeAndGivesUpWaiting() throws Exception {
        hold = new CountDownLatch(1);
        Setup s = setup(Duration.ofMillis(500));
        CompletableFuture<Answer> first = s.use("K7M2XP9T");
        assertEquals(Setup.STILL_ASKING, wait(s.use("K7M2XP9T")));
        assertEquals(Setup.UNSURE, wait(first));
    }
}
