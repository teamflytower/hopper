# Hopper

Hopper sends a Minecraft server's player statistics to [Flytower Stats](https://flytower.dev),
for leaderboards, player profiles and Discord.

It reads the counters the game already keeps for every player (the same ones it saves to
`world/players/stats/<uuid>.json`) and sends their current values. Stats works out what changed,
so a lost batch loses nothing and a batch sent twice counts nothing twice.

## Install (Fabric)

1. Download `hopper-fabric-<version>.jar` from the
   [latest release](https://github.com/teamflytower/hopper/releases/latest) and put it in the server's
   `mods` folder. It needs Fabric Loader and Minecraft 26.1 or newer, and nothing else.
2. Start the server once. Hopper writes `config/flytower-hopper/hopper.properties`.
3. Get a setup code from your server's page at [stats.flytower.dev/manage](https://stats.flytower.dev/manage)
   and type `/stats setup <code>` in the console, or in game as an operator (level 4). Hopper starts
   sending straight away.

A code works once and lasts 15 minutes. Hopper swaps it for a server key and saves that in
`hopper.properties`. You can also make a key on the website, paste it into that file yourself and
restart.

Hopper runs on dedicated servers only and does nothing on a client.

## For players

Anyone can keep themselves off this server's stats pages, with no account:

- `/stats hide` hides you here. Your stats are kept, so you can come back.
- `/stats show` brings you back.

It only covers this server. Someone who has hidden on the Flytower Stats website shows themselves
again there.

They can also link their player on this server to their Flytower account:

- `/stats link` gives a code to type at [stats.flytower.dev/link](https://stats.flytower.dev/link).
- `/stats link <code>` uses a code from that page. It says whose account it is and asks before
  linking.

Nobody needs to link to appear on a leaderboard. Flytower Stats decides which servers can link
players, and a server in offline mode can't.

## What it keeps on disk

| File                                       | What it is                                                     |
| ------------------------------------------ | -------------------------------------------------------------- |
| `config/flytower-hopper/hopper.properties` | Your server key, and where stats go                            |
| `config/flytower-hopper/instance`          | A random id for this install                                   |
| `config/flytower-hopper/state.json`        | Stats waiting to be sent, so a restart or an outage loses none |
| `world/flytower-stats-world`               | A random id for this world. A new world gets a new one         |

## How it sends

Hopper follows the collector rules in [format/FORMAT.md](format/FORMAT.md). In short: values wait
on disk until a batch is cut, one batch is out at a time, a batch with no answer is sent again
exactly as it was, and Stats says how long to wait before the next. Joins and leaves go within
seconds.

## Building

Needs Java 25.

```sh
./gradlew build                # core's tests and the mod jar, in fabric/build/libs
./gradlew :fabric:runSmoke     # starts a real server, checks Hopper's hooks fit, then stops
```

- `core/` holds the rules: batching, the queue, replies. Plain Java with no Minecraft code, so
  other loaders can share it.
- `fabric/` is the Fabric mod: it reads the counters, joins and leaves.
- `format/` is the batch format, copied from Flytower Stats. Core's tests replay every fixture in
  it. Don't edit it here.

## Releasing

Pull requests merge into `dev`, each with a note in [.changeset/](.changeset/README.md). A release
pull request from `dev` to `main` stays open with the notes so far; merging it (a plain merge)
builds the jar, tags `hopper-vYEAR.MONTH.N` and publishes the release.

## Licence

MIT. See [LICENSE](LICENSE).
