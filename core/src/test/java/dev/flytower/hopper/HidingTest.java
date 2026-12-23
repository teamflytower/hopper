package dev.flytower.hopper;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpServer;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HidingTest {
    static final String STEVE = "11111111-1111-4111-8111-111111111111";
    static final String ALEX = "22222222-2222-4222-8222-222222222222";

    HttpServer server;
    final List<String> calls = new CopyOnWriteArrayList<>();
    final List<String> warnings = new CopyOnWriteArrayList<>();
    volatile int status = 200;
    volatile String answer = "{\"hidden\":true,\"source\":\"game\"}";
    volatile CountDownLatch hold = new CountDownLatch(0);

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", exchange -> {
            calls.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                    + exchange.getRequestHeaders().getFirst("Authorization"));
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

    Hiding hiding(Duration timeout) {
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
        return new Hiding(endpoint, "fsk_test", "hopper-test", timeout, log);
    }

    static Hiding.Answer wait(CompletableFuture<Hiding.Answer> f) throws Exception {
        return f.get(10, TimeUnit.SECONDS);
    }

    @Test
    void hidesAndShowsWithTheKey() throws Exception {
        Hiding h = hiding(Duration.ofSeconds(5));
        assertEquals(Hiding.Answer.HIDDEN, wait(h.set(STEVE, true)));
        answer = "{\"hidden\":false,\"source\":null}";
        assertEquals(Hiding.Answer.SHOWN, wait(h.set(STEVE, false)));
        String path = " /api/ingest/v1/players/" + STEVE + "/hidden Bearer fsk_test";
        assertEquals(List.of("PUT" + path, "DELETE" + path), calls);
    }

    @Test
    void saysWhenOnlyTheWebsiteCanUndoIt() throws Exception {
        answer = "{\"hidden\":true,\"source\":\"website\"}";
        assertEquals(Hiding.Answer.HIDDEN_ON_WEBSITE, wait(hiding(Duration.ofSeconds(5)).set(STEVE, false)));
    }

    @Test
    void anythingElseIsAFailureThePlayerCanTryAgain() throws Exception {
        Hiding h = hiding(Duration.ofSeconds(5));
        status = 503;
        assertEquals(Hiding.Answer.FAILED, wait(h.set(STEVE, true)));
        status = 401;
        assertEquals(Hiding.Answer.FAILED, wait(h.set(STEVE, true)));
        status = 200;
        answer = "<html>Welcome to the Wi-Fi</html>";
        assertEquals(Hiding.Answer.FAILED, wait(h.set(STEVE, true)));
        answer = "{}";
        assertEquals(Hiding.Answer.FAILED, wait(h.set(STEVE, true)));
        assertEquals(4, warnings.size());
    }

    @Test
    void noAnswerIsAFailure() throws Exception {
        hold = new CountDownLatch(1);
        Hiding h = hiding(Duration.ofMillis(200));
        assertEquals(Hiding.Answer.FAILED, wait(h.set(STEVE, true)));
        server.stop(0);
        assertEquals(Hiding.Answer.FAILED, wait(h.set(STEVE, true)));
    }

    @Test
    void onePlayerAsksOnceAtATime() throws Exception {
        hold = new CountDownLatch(1);
        Hiding h = hiding(Duration.ofSeconds(8));
        CompletableFuture<Hiding.Answer> first = h.set(STEVE, true);
        assertEquals(Hiding.Answer.STILL_ASKING, wait(h.set(STEVE, false)));
        CompletableFuture<Hiding.Answer> other = h.set(ALEX, true);
        hold.countDown();
        assertEquals(Hiding.Answer.HIDDEN, wait(first));
        assertEquals(Hiding.Answer.HIDDEN, wait(other));
        assertEquals(Hiding.Answer.HIDDEN, wait(h.set(STEVE, true)));
        assertEquals(3, calls.size());
    }
}
