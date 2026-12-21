package dev.flytower.hopper;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * What came back for a batch. {@link Accepted}: applied (or applied before). {@link Problem}: not
 * applied, and Stats said why. {@link Lost}: no usable answer, so the batch may have been applied
 * and is sent again exactly as it was.
 */
public sealed interface Reply {
    record Accepted(long seq, long flushAfter, boolean duplicate) implements Reply {}

    /** {@code type} is the problem's last path segment, such as {@code too-early}. */
    record Problem(String type, int status, String title, Long flushAfter, String body) implements Reply {}

    record Lost(String why) implements Reply {}

    /** Reads an HTTP answer to POST /v1/batches. */
    static Reply read(int status, String body) {
        if (status >= 500) return new Lost("HTTP " + status);
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            if (status == 200) {
                return new Accepted(
                        o.get("seq").getAsLong(),
                        o.get("flushAfter").getAsLong(),
                        o.has("duplicate") && o.get("duplicate").getAsBoolean());
            }
            if (status >= 400 && o.has("type") && o.has("status")) {
                String type = o.get("type").getAsString();
                return new Problem(
                        type.substring(type.lastIndexOf('/') + 1),
                        status,
                        o.has("title") ? o.get("title").getAsString() : "",
                        o.has("flushAfter") ? o.get("flushAfter").getAsLong() : null,
                        body);
            }
        } catch (RuntimeException e) {
            // Not the JSON Stats sends: a proxy's error page, a captive portal, a wrong address.
        }
        // Anything else may not have come from Stats at all, so the batch may still have been
        // applied: send it again unchanged.
        return new Lost("HTTP " + status + " that Stats didn't send");
    }
}
