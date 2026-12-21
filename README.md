# Hopper

Hopper sends a Minecraft server's player statistics to [Flytower Stats](https://flytower.dev).

It reads the counters the game already keeps for every player (the same ones it saves to
`world/players/stats/<uuid>.json`) and sends their current values. Stats works out what changed,
so a lost batch loses nothing and a batch sent twice counts nothing twice.

MIT licensed. See [LICENSE](LICENSE).
