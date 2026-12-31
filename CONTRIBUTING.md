# Contributing to Edicola

[AGENTS.md](AGENTS.md) is the one guide: stack rules, commands, the four gates,
architecture, the Android app, QA and the known traps. It is written for agents
and holds for people too. [CONTEXT.md](CONTEXT.md) is the vocabulary, and
[docs/adr/](docs/adr/) says why things are as they are. If a change contradicts
an ADR, say so in the pull request and propose a new one.

This page has only what those do not say.

## The Catalog

Adding a Publication needs no JavaScript: edit `data/catalog.json`.
[docs/catalog.md](docs/catalog.md) has the schema, the rules and the
Publications left out on purpose. Then run both checks:

```
node tools/check-catalog.mjs            # schema
node tools/check-catalog.mjs --fetch    # also fetches and parses every Feed
```

## Code and tests

- **Modules that must run under Node take their dependencies as parameters**:
  DOM, `DOMParser`, Readability, DOMPurify, `fetch`, the store, `now`.
- **Bump a runtime library in two places**: its choke point in `src/` and
  `tools/ensure-test-deps.mjs`, or the browser and the tests run different code.
- **Fixtures come before fixes.** A parsing or Extraction bug becomes a real
  document in `test/fixtures/<area>/` first, listed in its `README.md`. Trim it,
  but keep it real.
- **Tests exercise behaviour at a seam**, not internal structure, class names or
  call order. Helpers live in `tools/testing/`, because Node runs every file
  under `test/` as a test.
- **Screens are checked by eye**, in both themes and both Languages, with
  `tools/screenshot.mjs`. The Story player is dark in both.

## Pull requests

Say what changed and why, and list the gates you ran. For a Catalog entry, add
the URL where the publisher advertises the Feed. For a screen, attach the
screenshots. New code is MIT, like the rest of the project.
