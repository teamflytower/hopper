package dev.flytower.hopper;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Runs an {@link Engine} on its own thread. The game calls {@link #joined}, {@link #left} and
 * {@link #stop} from the server thread; they only queue work, so the game never waits on the
 * network. Each step says when the next is due, and a join or leave wakes it early: nothing polls.
 */
public final class Hopper {
    private static final long STOP_WAIT_MS = 10_000;

    private final Engine engine;
    private final Log log;
    private final ScheduledExecutorService thread = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Hopper");
        t.setDaemon(true);
        return t;
    });
    private ScheduledFuture<?> next;

    public Hopper(Engine engine, Log log) {
        this.engine = engine;
        this.log = log;
    }

    public void start() {
        queue(() -> {});
    }

    public void joined(String uuid, Instant at) {
        queue(() -> engine.event(Event.join(uuid, at)));
    }

    /** Sends with a new key from now on, once any batch already on its way has been answered. */
    public void reconnect(Transport transport) {
        queue(() -> engine.reconnect(transport));
    }

    /** A player leaving, with their values read just before they left. */
    public void left(PlayerValues last, Instant at) {
        queue(() -> {
            engine.observe(List.of(last));
            engine.event(Event.leave(last.uuid(), at));
            engine.forget(last.uuid());
        });
    }

    /**
     * The server is stopping: everyone online leaves with their last values. Saves everything and
     * makes one last try at sending, then stops. Whatever isn't sent goes after the next start.
     */
    public void stop(List<PlayerValues> online, Instant at) {
        try {
            thread.submit(() -> {
                        if (next != null) next.cancel(false);
                        engine.observe(online);
                        for (PlayerValues p : online) engine.event(Event.leave(p.uuid(), at));
                        engine.step(System.currentTimeMillis(), false);
                    })
                    .get(STOP_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            log.warn("Hopper couldn't send everything before the server stopped; it will after the next start");
        } finally {
            thread.shutdownNow();
        }
    }

    private void queue(Runnable work) {
        try {
            thread.execute(() -> {
                work.run();
                step();
            });
        } catch (RejectedExecutionException e) {
            // Stopped: the server is shutting down and stop() has already saved everything.
        }
    }

    private void step() {
        if (next != null) next.cancel(false);
        long now = System.currentTimeMillis();
        long wake;
        try {
            wake = engine.step(now, true);
        } catch (RuntimeException e) {
            log.error("Hopper hit a problem; trying again in a minute", e);
            wake = now + 60_000;
        }
        if (wake == Engine.IDLE) {
            next = null;
            return;
        }
        try {
            next = thread.schedule(this::step, Math.max(0, wake - now), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            // Stopped.
        }
    }
}
