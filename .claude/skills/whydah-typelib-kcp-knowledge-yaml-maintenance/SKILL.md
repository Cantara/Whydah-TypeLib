---
name: whydah-typelib-kcp-knowledge-yaml-maintenance
description: Explains how Whydah-TypeLib's knowledge.yaml (KCP manifest) maps to the repo's actual package tree, where that mapping has drifted (extensions/ is unmapped, version/updated fields are stale), and how the sign-kcp.yml Action re-signs it. Use when editing knowledge.yaml, adding/moving a top-level net.whydah.sso.* package, cutting a pom.xml release, or debugging why knowledge.yaml.sig doesn't match the manifest.
---

# Whydah-TypeLib KCP Manifest Maintenance

`knowledge.yaml` at the repo root is this repo's KCP manifest (currently `kcp_version: "0.26"`),
consumed by Synthesis/kcp-aware tooling for machine indexing. It is a hand-maintained file with
no CI check that its `units[].path` entries still match the real package tree, and no automation
that keeps its `version`/`updated` fields in sync with `pom.xml`. Both have already drifted.

## Current unit → package mapping (verified against this checkout)

| unit id | path | real contents |
|---|---|---|
| `user-types` | `src/main/java/net/whydah/sso/user` | `types/`, `helpers/`, `mappers/` |
| `application-types` | `src/main/java/net/whydah/sso/application` | `types/`, `helpers/`, `mappers/` |
| `whydah-types` | `src/main/java/net/whydah/sso/whydah` | `DEFCON.java`, `ThreatSignal.java`, `TimeLimitedCodeBlock.java`, `UserSessionSecurityLevel.java` |
| `serialisation` | `src/main/java/net/whydah/sso/basehelpers` | XML/JSON (de)serialization helpers, `depends_on: [user-types, application-types]` |
| `ddd` | `src/main/java/net/whydah/sso/ddd` | `model/{application,base,customer,sso,user,userrole}` |

All five paths exist and are non-trivial. There is also a `relationships:` block (e.g.
`serialisation depends_on user-types/application-types`, `whydah-types context user-types/application-types`)
that duplicates the per-unit `depends_on` info — if you add a unit with a `depends_on`, consider
whether it also needs a `relationships:` entry for symmetry with the existing style, though nothing
enforces that the two stay consistent.

## Gap: `src/main/java/net/whydah/sso/extensions/` is not mapped at all

`extensions/` is a real, sibling top-level package next to the five mapped ones, with two
non-trivial subpackages:

- `extensions/crmcustomer/` — `types/` (`Customer`, `DeliveryAddress`, `EmailAddress`,
  `PhoneNumber`), `mappers/` (`CustomerMapper`), `helpers/` (`JsonDateDeserializer`,
  `JsonDateSerializer`, `MapKeyValidator`)
- `extensions/useractivity/` — `helpers/` (`UserActivityHelper`)

Neither has a `knowledge.yaml` **unit** (a `units[]` entry mapping to its package path under
`src/main/java/net/whydah/sso/extensions/...`). Both do have a populated repo-local Claude skill
(`whydah-typelib-crmcustomer-extension`, `whydah-typelib-useractivity-extension`), and both skills
are themselves registered in `knowledge.yaml` as `kind: skill` entries (`skill-crmcustomer-extension`,
`skill-useractivity-extension`) — so `extensions/` has skill-level documentation and KCP skill
coverage, just no `units[]` entry treating the two subpackages as indexable content units the way
`user-types`/`application-types`/etc. are. If you're adding that unit-level coverage for
`extensions/`, treat it as two units (`crmcustomer`, `useractivity`), not one — they have no
package-level relationship to each other, only to the parent `extensions` namespace.

## Gap: `version` and `updated` are stale, and nothing catches it

`knowledge.yaml` currently reads:
```yaml
version: 3.0.10
updated: "2026-06-20"
```
but `pom.xml`'s `<version>` is `3.0.22-SNAPSHOT` — the manifest is ~12 releases behind the POM.
This isn't a one-off: `git log -- knowledge.yaml` shows `version: 3.0.10` has been copy-pasted
unchanged since the file's first commit (`735ac3c`, 2026-03-10, when the POM was already at
`3.0.11-SNAPSHOT`). It was already one release stale on day one and has never been bumped since.

Worse, `updated: "2026-06-20"` is itself stale relative to the manifest's *own* last edit: commit
`2e98686` ("KCP 0.26 — repair manifest YAML, add serving endpoint binding", 2026-07-14) bumped
`kcp_version` to `0.26`, dropped the empty `content_hash` stubs on every unit, and added the
`serving:` block — a real content change — but left `updated:` at the prior commit's date
(`95bce97`, 2026-06-20). So `updated:` cannot be trusted as "last touched"; check `git log -- knowledge.yaml`
instead.

There is no CI step that diffs `knowledge.yaml`'s `version:` against `pom.xml`'s `<version>`, and
`sign-kcp.yml` (below) only fires on `knowledge.yaml` content changes, not on POM releases — so a
`mvn versions:set` / release-plugin bump will **never** trigger a re-sign or a version-drift check
on its own. If you cut a release, manually bump `knowledge.yaml`'s `version:` and `updated:` in the
same PR, or this drift just keeps growing.

## How signing actually works (`.github/workflows/sign-kcp.yml`)

```yaml
on:
  push:
    branches: [main, master]
    paths: [knowledge.yaml]
jobs:
  sign:
    uses: Cantara/.github/.github/workflows/sign-kcp.yml@main
    secrets: inherit
```

- Fires only on push to `main`/`master`, and only when `knowledge.yaml` itself changed (path
  filter) — editing `pom.xml`, source files, or even `knowledge.yaml.sig` directly will not
  trigger it.
- It's a thin wrapper around the org-wide reusable workflow in `Cantara/.github`; the actual
  signing key material lives there, not in this repo — `secrets: inherit` passes this repo's
  inherited org/repo secrets through.
- The manifest declares `signing.scheme: ed25519`, `signing.scope: this-manifest`, and a
  `public_key` (base64 SPKI). The resulting signature is written to `knowledge.yaml.sig` at the
  repo root as a single base64 line (currently 88 bytes of base64 → a 64-byte raw ed25519
  signature), committed by the workflow with a `chore(kcp): update knowledge.yaml.sig [skip-sign]`
  commit (the `[skip-sign]` marker is presumably how the reusable workflow avoids re-triggering
  itself on its own commit — note this repo's commit still has to land on `main`/`master` for the
  signature to match what `signing.signature`'s URL (raw GitHub `master` branch) serves).
- `signing.scope: this-manifest` plus the separate `serving:` block (added in the 0.26 bump) are
  distinct KCP SPEC v0.26 §3.12 concepts: `serving.manifest` / `serving.mcp` declare *where* the
  authoritative manifest and an MCP representative (`https://mcp.cantara.no/mcp`) live, not part of
  what gets signed. A pre-0.26 verifier is expected to ignore the `serving:` block per the comment
  above it in the file.

## Practical checklist when touching `knowledge.yaml`

1. Adding/renaming a top-level `net.whydah.sso.*` package → add (or update) a `units[]` entry with
   a real `path` under `src/main/java/net/whydah/sso/...`. Check it still resolves — nothing else will.
2. Cutting a `pom.xml` release → manually bump `knowledge.yaml`'s `version:` and `updated:` in the
   same commit; the sign workflow's path filter won't catch a POM-only change.
3. Any `knowledge.yaml` edit, once pushed to `main`/`master`, will get a bot-authored
   `knowledge.yaml.sig` commit shortly after — don't hand-edit `knowledge.yaml.sig` yourself, and
   expect a short-lived mismatch between manifest and signature in the window before the workflow runs.
4. Don't duplicate `depends_on` info only in `units[]` — check whether the `relationships:` block
   at the bottom also needs the same edge added, since both exist today and nothing keeps them in sync.
