# Giving a collector its server key

How a collector offers `/stats setup <code>`, so an owner can connect a server without opening its
config file. The owner gets the code from their server's page on Flytower Stats. It has eight
characters, lasts fifteen minutes and works once.

Offer it only to the console and to operators who could stop the server: whoever sets the key
decides where the server's stats go.

```http
POST /v1/setup

{ "code": "k7m2-xp9t" }
```

This is the one call with no `Authorization` header. It answers `201`:

```json
{ "key": "fsk_srv_…", "server": "My survival server" }
```

Save the key where the collector keeps it, then start sending with it, without a restart if you
can. The key is new, and Stats won't show it again. **Never log or display the key.** Do show
`server`, so whoever typed the code can see where the stats are going. A key the collector had
before keeps working until the owner revokes it.

## Problems

Errors are RFC 7807 problem details, as for batches. Go by `type`:

| Status | `type`                    | What it means                                                    |
| ------ | ------------------------- | ---------------------------------------------------------------- |
| 404    | `/problems/bad-code`      | The code is wrong, used or expired                               |
| 409    | `/problems/too-many-keys` | The server has two keys already; its owner must revoke one       |
| 429    | `/problems/slow-down`     | Too many tries; wait a minute                                    |
| 422    | `/problems/invalid`       | The call doesn't match the format: a collector bug               |
| 5xx    | anything                  | Nothing was used up: try the same code again                     |
| none   |                           | The code may be spent: get a new one, and revoke the key it made |
