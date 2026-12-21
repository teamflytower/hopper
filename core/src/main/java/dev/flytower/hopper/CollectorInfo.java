package dev.flytower.hopper;

/**
 * Who is sending: this install's random id ({@code instance}), the collector's name and version,
 * the game version, and whether the server checks players with Mojang.
 */
public record CollectorInfo(String instance, String name, String version, String minecraft, boolean onlineMode) {}
