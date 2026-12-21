# Changesets

Every pull request that changes something server owners will notice adds a note here.
Each release's notes are built from the notes added since the previous
`hopper-v*` tag (`scripts/release-notes.ts`), so there's nothing to tidy up after a release.

Write one with:

```sh
bun run changeset
# or, without questions:
bun run changeset --type fix --area core --issue 12 --message "A restart no longer sends a batch twice."
```

A note is a Markdown file with a short header:

```markdown
---
type: feature
area: fabric
issue: 12
---

Hopper reads modded stats too.
```

- **type**: `breaking`, `feature`, `fix`, `performance`, or `internal`. Internal notes stay
  out of the release notes.
- **area**: the loader the change ships for (`fabric`), or `core` for a change every loader gets.
  It goes in bold in front of the note.
- **issue**: optional, one or more issue numbers. The pull request is linked anyway.

Write in British English, in one or two sentences, for whoever reads the release: what
works now that didn't, or what changed.

The **Changeset** check fails a pull request with no note unless it only touches docs,
tests, scripts or workflows, or carries the `no-changeset` label (for refactors and other
changes with nothing to tell). A release with no notes to list falls back on GitHub's
generated notes.

Each merge to `main` with notes other than internal ones is a release, named `YEAR.MONTH.N`.
`bun scripts/changeset.ts next` prints the version a release made now would get, and
`bun scripts/changeset.ts pending` whether there's anything to release.
