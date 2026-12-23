# Linking a player to a Flytower account

How a collector offers `/stats link`, so a player can link themselves to their Flytower account.
Linking is optional: nobody needs it to appear on a leaderboard. A link covers only the server it
was made on, so a player links once on each. A code has six characters, lasts
five minutes and works once.

Both calls take the same server key as batches, in `Authorization: Bearer <server key>`, and plain
JSON. Send them only when the player types the command, and only ever for that player: Stats takes
the server's word for who typed it.

## From the game: `/stats link`

```http
POST /v1/link-codes

{ "player": { "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5", "name": "Notch" } }
```

Answers `201` with `{ "code": "K7M2XP", "expiresIn": 300 }`. Show the code to that player alone,
with where to type it (`stats.flytower.dev/link`), and tell them not to share it. Asking again
replaces the player's last code.

## From the website: `/stats link <code>`

```http
POST /v1/links

{ "player": { "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5", "name": "Notch" }, "code": "k7m-2xp" }
```

Answers `200` with `{ "status": "confirm", "account": "Matt" }`, and nothing has changed yet.
**Show the player whose account it is and ask them to confirm.** Without that, someone could trick
a player into typing a code for an account that isn't theirs. Once they agree, send the same call
with `"confirm": true`. It answers `{ "status": "linked", "account": "Matt" }`.

`account` is `null` when the account has no display name. A player already linked to another
account on this server moves to the new one; their links on other servers don't change.

## Problems

Errors are RFC 7807 problem details, as for batches. Go by `type`, and tell the player:

| Status | `type`                       | What it means                                         |
| ------ | ---------------------------- | ----------------------------------------------------- |
| 404    | `/problems/bad-code`         | The code is wrong, used or expired                    |
| 403    | `/problems/offline-mode`     | The server is in offline mode, so UUIDs prove nothing |
| 409    | `/problems/too-many-players` | The account has as many players as it may             |
| 429    | `/problems/slow-down`        | Too many tries; wait a minute                         |
| 401    | `/problems/unauthorised`     | The server key isn't valid                            |
| 422    | `/problems/invalid`          | The call doesn't match the format: a collector bug    |
| 5xx    | anything, or no reply        | Ask the player to try again; never retry on your own  |
