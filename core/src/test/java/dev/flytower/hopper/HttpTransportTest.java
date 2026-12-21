package dev.flytower.hopper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HttpTransportTest {
    HttpServer server;
    final AtomicReference<String> auth = new AtomicReference<>();
    final AtomicReference<String> encoding = new AtomicReference<>();
    final AtomicReference<String> body = new AtomicReference<>();
    volatile int status = 200;
    volatile String answer = "{\"seq\":1,\"flushAfter\":60}";
    volatile long delayMs = 0;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/batches", exchange -> {
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            encoding.set(exchange.getRequestHeaders().getFirst("Content-Encoding"));
            body.set(EngineTest.gunzip(exchange.getRequestBody().readAllBytes()));
            try {
                Thread.sleep(delayMs);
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
        server.stop(0);
    }

    HttpTransport transport(Duration timeout) {
        return new HttpTransport("http://127.0.0.1:" + server.getAddress().getPort() + "/", "fsk_test", "hopper-test", timeout);
    }

    @Test
    void postsAGzippedBatchWithTheKey() {
        Reply r = transport(Duration.ofSeconds(5)).send(Engine.gzip("{\"hello\":1}"));
        assertEquals(new Reply.Accepted(1, 60, false), r);
        assertEquals("Bearer fsk_test", auth.get());
        assertEquals("gzip", encoding.get());
        assertEquals("{\"hello\":1}", body.get());
    }

    @Test
    void readsProblems() {
        status = 429;
        answer = "{\"type\":\"/problems/too-early\",\"title\":\"Too early\",\"status\":429,\"flushAfter\":12}";
        Reply.Problem p = assertInstanceOf(Reply.Problem.class, transport(Duration.ofSeconds(5)).send(Engine.gzip("{}")));
        assertEquals("too-early", p.type());
    }

    @Test
    void aTimeoutIsALostReply() {
        delayMs = 2000;
        assertInstanceOf(Reply.Lost.class, transport(Duration.ofMillis(200)).send(Engine.gzip("{}")));
    }

    @Test
    void noServerIsALostReply() {
        server.stop(0);
        assertInstanceOf(Reply.Lost.class, transport(Duration.ofSeconds(2)).send(Engine.gzip("{}")));
    }
}
