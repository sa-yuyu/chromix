# Brave scriptlet resources

The Rust engine embeds the generated catalog at build time. To reproduce it, run
`node import.mjs /path/to/adblock-resources /path/to/uBlock` from this directory with the following checkouts.

- [Brave custom resources](https://github.com/brave/adblock-resources/tree/3e3920c2d40f391f761efff27e72055cbef2fe26) supply the cookie-consent rejection scripts from dist/resources.json with source comments intact.
- [Brave's uBlock fork](https://github.com/brave/uBlock/tree/4dfbb048607ec4fd19c1c252fd255df6cc653720) supplies main-world functions, aliases, and their transitive dependencies. This revision is pinned by the [Brave component packager](https://github.com/brave/brave-core-crx-packager/tree/f11dbda464f8afa0819e7db0e48b1416d63e313a).

The catalog omits entries requiring isolated worlds or ordered execution, other Brave-specific scripts, and network redirect resources. Trusted functions and their aliases require filter-list permission bit 0. Helper functions are dependencies, not standalone rules.

The importer adapts early language reads in the InMobi, OneTrust, Osano and ZDConsent scripts so their language fallbacks work before Chrome creates the document element. It also supplies an empty argument list for filtered WebRTC construction and forwards the original new target.
