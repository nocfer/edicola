---
status: accepted
---
# A native Android app lives beside the PWA, in `android/`

Edicola has two apps with the same features: the PWA at the root of the
repository, and an Android app in Kotlin and Compose in `android/`. They share
the vocabulary, the decisions, the Catalog and the test fixtures. They do not
share code: the PWA's modules lean on the browser (`DOMParser`, DOMPurify,
IndexedDB), and a WebView or a cross-platform layer would give up what a native
app is for.

## Considered options

- A second repository: the Catalog and the fixtures would exist twice, and a
  rule changed in one app would be missed in the other.
- Moving the PWA into its own folder, for symmetry: GitHub Pages deploys from
  the root of the branch, and installed copies live at that address.
- Wrapping the PWA in a WebView: it would still be a web page, with its CORS
  limits and its storage that the browser may evict.

## What is shared

- `data/catalog.json` is an asset of the Android app too, read from where it is.
- `test/fixtures/` is read by both test suites. A fixture added for one parser
  is there for the other.
- `CONTEXT.md` and these records hold for both apps, with the exceptions below.

## Where Android differs

- **There is no Proxy** ([ADR-0001](0001-no-backend-direct-fetch-with-proxy-fallback.md)).
  CORS is a rule of browsers, so the app asks every site directly and no relay
  sees what is read. One fetcher is still the only way to the network.
- **The system looks up names.** A DNS service built into the app would tell a
  third party which sites are read ([ADR-0009](0009-no-data-leaves-the-device.md))
  and would bypass the Private DNS the reader chose.
- **The app says who it is.** Its User-Agent names Edicola and nothing about
  the reader. Under [ADR-0004](0004-extraction-is-reader-mode-only-no-paywall-circumvention.md)
  a site that refuses it is left alone.
- **Room and files replace Dexie** ([ADR-0003](0003-dexie-indexeddb-is-the-single-content-store.md)).
  Images are files in the app's own storage, deleted with the last Article that
  uses them. Migrations stay additive ([ADR-0008](0008-update-prompt-and-database-version-guard.md)).
- **Android's cloud backup and device transfer are off**, or the content would
  leave the device.
- **Cleartext http is allowed**, because a Custom Publication may have no https.
  Nothing in the Catalog needs it.
- **Readability is a Kotlin port** of the version the PWA pins, on jsoup.
  Readability4J was measured first and kept repeated headlines, enough to lift a
  paywall teaser over the word floor.
- **No Sync runs in the background.** Version 1.0 had one every twelve hours. The
  Sync on open does the same job when it matters, and costs no battery or data
  while the app is closed.
- **No Shell, install prompt or update prompt**: Android installs and updates
  the app ([ADR-0007](0007-service-worker-owns-only-the-shell.md)).

## Consequences

- A rule about Feeds, Extraction, Sync or Retention is written twice. A change
  to one app says in its pull request whether the other needs it. The shared
  fixtures show most disagreements.
- When the PWA moves to another Readability, `Readability.kt` has to follow.
- An entry added to the Catalog changes both apps, so its tests run in both.
