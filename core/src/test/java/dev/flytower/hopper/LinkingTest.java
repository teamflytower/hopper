package dev.flytower.hopper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import dev.flytower.hopper.Linking.Answer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LinkingTest {
    static final String STEVE = "11111111-1111-4111-8111-111111111111";
    static final String ALEX = "22222222-2222-4222-8222-222222222222";
    static final String PLAYER = "\"player\":{\"uuid\":\"" + STEVE + "\",\"name\":\"Steve\"}";

    HttpServer server;
    final List<String> calls = new CopyOnWriteArrayList<>();
    final List<String> warnings = new CopyOnWriteArrayList<>();
    final AtomicLong nanos = new AtomicLong();
    volatile int status = 200;
    volatile String answer = "{}";
    volatile CountDownLatch hold = new CountDownLatch(0);

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", exchange -> {
            assertEquals("Bearer fsk_test", exchange.getRequestHeaders().getFirst("Authorization"));
            assertEquals("application/json", exchange.getRequestHeaders().getFirst("Content-Type"));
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
    }

    @AfterEach
    void stop() {
        hold.countDown();
        server.stop(0);
    }

    Linking linking(Duration timeout) {
        Log log = new Log() {
            @Override
            public void info(String message) {}

            @Override
            public void warn(String message) {
                warnings.add(message);
            }

            @Override
            public void error(String message, Throwable cause) {}
        };
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/ingest/";
        return new Linking(endpoint, "fsk_test", "hopper-test", timeout, log, nanos::get);
    }

    Linking linking() {
        return linking(Duration.ofSeconds(5));
    }

    void reply(int status, String body) {
        this.status = status;
        this.answer = body;
    }

    void problem(int status, String type) {
        reply(status, "{\"type\":\"/problems/" + type + "\",\"title\":\"No\",\"status\":" + status + "}");
    }

    static Answer wait(CompletableFuture<Answer> f) throws Exception {
        return f.get(10, TimeUnit.SECONDS);
    }

    @Test
    void getsACodeForTheWebsite() throws Exception {
        reply(201, "{\"code\":\"K7M2XP\",\"expiresIn\":300}");
        assertEquals(new Answer.Code("K7M2XP", 5), wait(linking().newCode(STEVE, "Steve")));
        assertEquals(List.of("POST /api/ingest/v1/link-codes {" + PLAYER + "}"), calls);
    }

    @Test
    void showsTheAccountThenLinksOnceConfirmed() throws Exception {
        Linking l = linking();
        reply(200, "{\"status\":\"confirm\",\"account\":\"Matt\"}");
        assertEquals(new Answer.Confirm("Matt"), wait(l.check(STEVE, "Steve", " k7m-2xp ")));
        reply(200, "{\"status\":\"linked\",\"account\":\"Matt\"}");
        assertEquals(new Answer.Linked("Matt"), wait(l.confirm(STEVE, "Steve")));
        assertEquals(
                List.of(
                        "POST /api/ingest/v1/links {" + PLAYER + ",\"code\":\"k7m-2xp\"}",
                        "POST /api/ingest/v1/links {" + PLAYER + ",\"code\":\"k7m-2xp\",\"confirm\":true}"),
                calls);
        assertEquals(Linking.NOTHING_TO_CONFIRM, wait(l.confirm(STEVE, "Steve")));
        assertEquals(2, calls.size());
    }

    @Test
    void nobodyConfirmsAnAccountTheyWereNotShown() throws Exception {
        Linking l = linking();
        assertEquals(Linking.NOTHING_TO_CONFIRM, wait(l.confirm(STEVE, "Steve")));
        reply(200, "{\"status\":\"confirm\",\"account\":\"Matt\"}");
        wait(l.check(STEVE, "Steve", "K7M2XP"));
        assertEquals(Linking.NOTHING_TO_CONFIRM, wait(l.confirm(ALEX, "Alex")));
        // A later code that fails replaces the one they were shown.
        problem(404, "bad-code");
        assertEquals(Linking.BAD_CODE, wait(l.check(STEVE, "Steve", "WRNG22")));
        assertEquals(Linking.NOTHING_TO_CONFIRM, wait(l.confirm(STEVE, "Steve")));
        // And what they were shown goes out of date.
        reply(200, "{\"status\":\"confirm\",\"account\":\"Matt\"}");
        wait(l.check(STEVE, "Steve", "K7M2XP"));
        nanos.addAndGet(Duration.ofMinutes(5).toNanos());
        assertEquals(Linking.NOTHING_TO_CONFIRM, wait(l.confirm(STEVE, "Steve")));
        assertEquals(3, calls.size());
    }

    @Test
    void anAccountNameCannotDressItselfUp() throws Exception {
        Linking l = linking();
        reply(200, "{\"status\":\"confirm\",\"account\":null}");
        assertEquals(new Answer.Confirm(null), wait(l.check(STEVE, "Steve", "K7M2XP")));
        reply(200, "{\"status\":\"confirm\",\"account\":\"§aMa\\ntt\\u202e §l\"}");
        assertEquals(new Answer.Confirm("Matt"), wait(l.check(STEVE, "Steve", "K7M2XP")));
        reply(200, "{\"status\":\"confirm\",\"account\":\"" + "a".repeat(500) + "\"}");
        assertEquals(new Answer.Confirm("a".repeat(64) + "…"), wait(l.check(STEVE, "Steve", "K7M2XP")));
    }

    @Test
    void saysWhyStatsRefused() throws Exception {
        Linking l = linking();
        problem(403, "linking-unavailable");
        assertEquals(Linking.UNAVAILABLE, wait(l.newCode(STEVE, "Steve")));
        problem(403, "offline-mode");
        assertEquals(Linking.OFFLINE_MODE, wait(l.newCode(STEVE, "Steve")));
        problem(429, "slow-down");
        assertEquals(Linking.SLOW_DOWN, wait(l.newCode(STEVE, "Steve")));
        assertEquals(Linking.BAD_CODE, wait(l.check(STEVE, "Steve", "K".repeat(33))));
        assertEquals(3, calls.size());
        assertEquals(List.of(), warnings);
    }

    @Test
    void afterMakingRoomTheyCanConfirmAgain() throws Exception {
        Linking l = linking();
        reply(200, "{\"status\":\"confirm\",\"account\":\"Matt\"}");
        wait(l.check(STEVE, "Steve", "K7M2XP"));
        problem(409, "too-many-players");
        assertEquals(Linking.TOO_MANY, wait(l.confirm(STEVE, "Steve")));
        reply(200, "{\"status\":\"linked\",\"account\":\"Matt\"}");
        assertEquals(new Answer.Linked("Matt"), wait(l.confirm(STEVE, "Steve")));
    }

    @Test
    void anythingElseIsLoggedWithoutTheCode() throws Exception {
        Linking l = linking();
        problem(401, "unauthorised");
        assertEquals(Linking.FAILED, wait(l.newCode(STEVE, "Steve")));
        reply(200, "<html>Welcome to the Wi-Fi</html>");
        assertEquals(Linking.FAILED, wait(l.check(STEVE, "Steve", "K7M2XP")));
        // Not asked to link yet, so an answer that says it did isn't to be believed.
        reply(200, "{\"status\":\"linked\",\"account\":\"Matt\"}");
        assertEquals(Linking.FAILED, wait(l.check(STEVE, "Steve", "K7M2XP")));
        assertEquals(3, warnings.size());
        assertTrue(warnings.stream().noneMatch(w -> w.contains("K7M2XP")));
    }

    @Test
    void aLostConfirmationDoesNotClaimNothingChanged() throws Exception {
        Linking l = linking(Duration.ofMillis(500));
        reply(200, "{\"status\":\"confirm\",\"account\":\"Matt\"}");
        wait(l.check(STEVE, "Steve", "K7M2XP"));
        reply(503, "{}");
        assertEquals(Linking.UNSURE, wait(l.confirm(STEVE, "Steve")));
        hold = new CountDownLatch(1);
        assertEquals(Linking.UNSURE, wait(l.confirm(STEVE, "Steve")));
        assertEquals(Linking.FAILED, wait(l.newCode(STEVE, "Steve")));
    }

    @Test
    void onePlayerAsksOnceAtATime() throws Exception {
        hold = new CountDownLatch(1);
        reply(201, "{\"code\":\"K7M2XP\",\"expiresIn\":300}");
        Linking l = linking();
        CompletableFuture<Answer> first = l.newCode(STEVE, "Steve");
        assertEquals(Linking.STILL_ASKING, wait(l.newCode(STEVE, "Steve")));
        hold.countDown();
        assertEquals(new Answer.Code("K7M2XP", 5), wait(first));
        assertEquals(1, calls.size());
    }
}
