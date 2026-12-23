# The Flytower Stats batch format

How a collector (a plugin, mod or agent on a Minecraft server) sends player statistics to
Flytower Stats. Format version 1.

This folder is generated from the Stats service's own schema and copied as it stands into
collectors' repositories:

| File                | What it is                                               |
| ------------------- | -------------------------------------------------------- |
| `batch.schema.json` | A batch, as JSON Schema (draft 2020-12)                  |
| `reply.schema.json` | The replies, as JSON Schema                              |
| `fixtures/*.json`   | Valid and invalid batches. Each says whether it is valid |

A collector's tests should run every fixture through its own encoder or validator. Two rules
aren't in the JSON Schema, so only the fixtures check them: each player appears once per batch,
and a batch holds at most 500,000 values.

## The idea

Send each player's **current** counter values, not what changed. Stats works out the change.
So a lost batch loses nothing, because the next one carries the newer value, and a batch sent
twice counts nothing twice.

Values are shaped exactly like the `stats` object the game writes to
`world/players/stats/<uuid>.json`: stat type, then stat id, then the value.

## Sending a batch

```http
POST /v1/batches
Authorization: Bearer <server key>
Content-Type: application/json
Content-Encoding: gzip
```

```json
{
  "format": 1,
  "collector": {
    "instance": "0f6c1d2e-7a54-4c1b-9a43-3d2f8e1b6c70",
    "seq": 4182,
    "name": "hopper-fabric",
    "version": "1.0.0",
    "minecraft": "26.1",
    "onlineMode": true
  },
  "world": "b7e1c0a4-2f6d-4f0e-8c55-91a7d3e2f104",
  "sentAt": "2026-12-21T15:04:05.123Z",
  "players": [
    {
      "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5",
      "name": "Notch",
      "stats": {
        "minecraft:mined": { "minecraft:diamond_ore": 15 },
        "minecraft:custom": { "minecraft:play_time": 3528000 }
      }
    }
  ],
  "events": [
    {
      "type": "join",
      "player": "069a79f4-44e9-4726-a5be-fca90e38aaf5",
      "at": "2026-12-21T15:03:58.000Z"
    }
  ]
}
```

| Field                  | Rules                                                                                                                                                                        |
| ---------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `format`               | `1`.                                                                                                                                                                         |
| `collector.instance`   | A random UUID made once and saved beside the collector's config. A reinstall makes a new one.                                                                                |
| `collector.seq`        | Rises with every batch cut, saved to disk; gaps are fine. Stats applies a batch only if its `seq` beats the last one it applied. A sent batch never changes under its `seq`. |
| `collector.name`       | Lowercase letters, digits and hyphens, such as `hopper-paper`.                                                                                                               |
| `collector.version`    | The collector's version.                                                                                                                                                     |
| `collector.minecraft`  | The game version, such as `26.1`.                                                                                                                                            |
| `collector.onlineMode` | `false` when player UUIDs come from names rather than Mojang accounts.                                                                                                       |
| `world`                | A random UUID saved inside the world folder. A new world gets a new id, which tells Stats the counters started again.                                                        |
| `sentAt`               | The collector's clock, in UTC with a `Z`. Used for logs only.                                                                                                                |
| `players`              | Up to 1,000 players, each once. Lowercase UUIDs, the current name, and the stats that changed since the last acknowledged batch.                                             |
| `events`               | Up to 10,000. `join` and `leave` with `player` and `at`. Stats ignores types it doesn't know.                                                                                |

Values are whole numbers from 0 to 2,147,483,647, in the game's own units (ticks, centimetres).
Any namespace is allowed, so modded stats work.

## Replies

Successful replies tell the collector how many seconds to wait before it sends stat values
again (`flushAfter`). Stats sets the pace, so a collector never needs a setting for it, and
clocks never need to agree. Errors are RFC 7807 problem details (`application/problem+json`).

| Status | Body                                                   | The collector                                           |
| ------ | ------------------------------------------------------ | ------------------------------------------------------- |
| 200    | `{ "seq": 4182, "flushAfter": 60 }`                    | Marks its values acknowledged, waits `flushAfter`       |
| 200    | `{ "seq": 4182, "flushAfter": 60, "duplicate": true }` | The same: this batch was already applied                |
| 429    | `too-early`, with `flushAfter`                         | Returns its contents to pending, waits                  |
| 401    | `unauthorised`                                         | Returns its contents to pending, stops, tells the owner |
| 413    | `too-large`                                            | Returns its contents to pending, cuts smaller batches   |
| 422    | `invalid`, with `issues`                               | Drops the batch and logs it: a collector bug            |
| 426    | `collector-outdated`                                   | Returns its contents to pending, asks for an update     |
| 5xx    | anything, or no reply                                  | Resends the same batch unchanged, with backoff          |

## What Stats promises

- **A batch whose `seq` was already applied always gets `200` with `"duplicate": true`.** Stats
  checks this straight after the key, before the pace, version and size checks, so a resent
  batch is never refused once it has been applied.
- **Events count once.** Stats ignores an event it already has with the same `player`, `type`
  and `at`. Where the `seq` check can't help (a body too large to read, or a key revoked while a
  reply was lost), events that come back in a later batch still count once.

- **Players who deleted their stats are ignored.** Their values and events are accepted and
  thrown away, so a collector never needs to know who they are.

## Hiding a player

A player can ask, in the game, to be left out of this server's stats pages, with no account.
Send this with the server's key:

```http
PUT /v1/players/<uuid>/hidden
Authorization: Bearer <server key>
```

`DELETE` on the same path shows them again. Only send either when the player themselves asked,
such as with a command, and only for their own UUID. It changes this server alone. Keep sending
their values either way.

Both answer `200` with how things now stand:

| Body                                      | What it means                                                            |
| ----------------------------------------- | ------------------------------------------------------------------------ |
| `{ "hidden": true, "source": "game" }`    | Hidden, and `DELETE` undoes it                                           |
| `{ "hidden": true, "source": "website" }` | Hidden by their choice on the website, which is where they can change it |
| `{ "hidden": false, "source": null }`     | Shown                                                                    |

Errors are the same problem details as for batches. After a 5xx or no reply, tell the player it
didn't work and let them try again: repeating either is safe.

## Rules for collectors

A collector keeps **pending** values and events, and cuts a batch from them only when it sends.

- **Cut, then freeze.** Cutting a batch takes everything pending (the newest value of each stat,
  and every event) and gives it the next `seq`. From then on that batch never changes. While
  it's out, new values and events stay pending.
- **One batch in flight.** Send nothing else until the current batch is answered.
- **A lost reply means resend it as it is.** After a 5xx, a timeout or no reply, the batch may
  have been applied, so send exactly the same batch again (same `seq`, same contents) until it
  is answered. Never merge anything into it.
- **Any problem reply means it wasn't applied.** Its contents go back to pending, merged with
  anything newer, and its `seq` is spent. The next cut takes a higher one. (On `invalid`, drop
  them instead and log it: that's a collector bug.)
- **Events don't wait for the pace.** When events are pending but stat values aren't due yet,
  cut a batch with the events alone. It may be sent at any time, at most once every 5 seconds.
  Values left pending go in a later batch.
- **Keep pending values and any batch in flight on disk,** so a restart loses nothing.
- **Mark values acknowledged only on a 200.** Send a stat again whenever it differs from its last
  acknowledged value. After a restart with nothing saved, send every stat of every online
  player: it's always safe.
- A batch can be at most 1 MB gzipped and 16 MB unzipped. Cut smaller batches, split by
  player, if it would be larger.

A long outage still means one batch: everything piles up as pending, newest values only.
