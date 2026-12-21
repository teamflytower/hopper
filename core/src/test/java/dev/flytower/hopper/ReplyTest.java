package dev.flytower.hopper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.junit.jupiter.api.Test;

class ReplyTest {
    @Test
    void readsAnAcceptedBatch() {
        assertEquals(new Reply.Accepted(4182, 60, false), Reply.read(200, "{\"seq\":4182,\"flushAfter\":60}"));
        assertEquals(new Reply.Accepted(4182, 60, true),
                Reply.read(200, "{\"seq\":4182,\"flushAfter\":60,\"duplicate\":true}"));
    }

    @Test
    void readsAProblem() {
        String body = "{\"type\":\"/problems/too-early\",\"title\":\"Too early for this batch\",\"status\":429,\"flushAfter\":42}";
        Reply.Problem p = assertInstanceOf(Reply.Problem.class, Reply.read(429, body));
        assertEquals("too-early", p.type());
        assertEquals(42L, p.flushAfter());
    }

    /** Anything that may not have come from Stats could hide an applied batch: resend it. */
    @Test
    void takesAnythingElseAsLost() {
        assertInstanceOf(Reply.Lost.class, Reply.read(503, "{\"type\":\"/problems/unavailable\",\"status\":503}"));
        assertInstanceOf(Reply.Lost.class, Reply.read(502, "<html>Bad gateway</html>"));
        assertInstanceOf(Reply.Lost.class, Reply.read(404, "Not found"));
        assertInstanceOf(Reply.Lost.class, Reply.read(200, "<html>Sign in to the Wi-Fi</html>"));
    }
}
