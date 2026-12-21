package dev.flytower.hopper;

/** Where Hopper writes what it is doing. The Fabric mod passes the server's own log. */
public interface Log {
    void info(String message);

    void warn(String message);

    void error(String message, Throwable cause);

    default void error(String message) {
        error(message, null);
    }
}
