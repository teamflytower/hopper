package dev.flytower.hopper;

/** Sends one gzipped batch and says what came back. Never throws: a failure is {@link Reply.Lost}. */
public interface Transport {
    Reply send(byte[] gzippedBatch);
}
