---
name: whydah-typelib-release-and-versioning-process
description: Explains Whydah-TypeLib's maven-release-plugin release flow (the prepare-release/prepare-for-next-iteration commit pair, Whydah-TypeLib-x.y.z tags, and the no.cantara.emi:parent POM that actually supplies the release/deploy config) and clarifies that CHANGELOG.md is a Sentinel-bot auto-fix issue log, not a human-authored changelog. Use this before bumping a version, cutting or inspecting a release, reading git tags/history to figure out "what's the current version", or being asked to read, write, or "update" CHANGELOG.md.
---

# Whydah-TypeLib release and versioning process

## The release flow is two Jenkins-authored commits, not a GitHub Actions job

There is no release workflow in `.github/workflows/` — only `codeql-analysis.yml` and
`sign-kcp.yml` (knowledge.yaml signing). Releases are cut by Jenkins running
`maven-release-plugin`, which always produces exactly two commits, both authored by
`Jenkins`:

1. `[maven-release-plugin] prepare release Whydah-TypeLib-X.Y.Z`
   — `pom.xml`'s `<version>` drops `-SNAPSHOT` (e.g. `3.0.20-SNAPSHOT` → `3.0.20`),
   and `<scm><tag>` is set to `Whydah-TypeLib-X.Y.Z`. A matching git tag
   `Whydah-TypeLib-X.Y.Z` is created on this commit.
2. `[maven-release-plugin] prepare for next development iteration`
   — `<version>` bumps to the next `-SNAPSHOT` (`3.0.20` → `3.0.21-SNAPSHOT`).

Verify with `git log --all --oneline | grep 'maven-release-plugin'` and
`git tag -l 'Whydah-TypeLib-*' | sort -V`.

## Trap: `pom.xml`'s `<scm><tag>` is almost always stale — never trust it for "what's released"

After step 2 above, `<scm><tag>` is **not** reset to `HEAD` or removed — it's hardcoded
back to the literal `Whydah-TypeLib-3.0.3` every single time, regardless of what was
actually just released. This has been true across at least six consecutive release
cycles (3.0.16→3.0.21 all confirmed in history). So at any snapshot commit,
`pom.xml`'s `<tag>` field tells you nothing about the real latest release — it will
almost always read `Whydah-TypeLib-3.0.3` even when the actual latest tag is
`Whydah-TypeLib-3.0.21` or later. To find the real current/latest release, use
`git tag -l 'Whydah-TypeLib-*' | sort -V | tail -1`, never the `<scm><tag>` value.

## The release config itself lives in the parent POM, not here

`pom.xml` has no `<build><plugins>` section and no `<distributionManagement>` at all.
Everything `maven-release-plugin` needs — the release profile, the Nexus deploy
target (`mvnrepo.cantara.no`), SCM push behavior — is inherited from:

```xml
<parent>
    <groupId>no.cantara.emi</groupId>
    <artifactId>parent</artifactId>
    <version>8</version>
</parent>
```

If a release fails or deploys somewhere unexpected and nothing in this repo's own
`pom.xml` explains it, the cause is almost certainly in that parent POM (a different
repo), not in Whydah-TypeLib. Bumping the parent's `<version>` here is itself a
version-coordination event worth calling out in a PR, since it can silently change
the inherited release/deploy behavior for this repo.

## `CHANGELOG.md` is Sentinel's auto-fix log, not release notes

Despite the filename, `CHANGELOG.md` has never been edited by a human and has no
relationship to version numbers or releases. Every entry is appended (not
prepended — oldest entry stays on top, newest goes at the bottom) by an automated
bug-fix bot ("Sentinel") in commits shaped like:

```
fix(sentinel): <truncated error description> [auto]

Error fingerprint: <16-hex fingerprint>
Source: issues/<retry-or-slack-id>.txt
```

(author `huy <misterhuydo@gmail.com>`, sometimes `misterhuydo`). Each entry follows:

```markdown
## [<8-hex id>] Sentinel auto-fix
- Source: issues/retry-7-3dd5b2-54abff.txt
- Error: <one-line description of the production error Sentinel patched>
- Fingerprint: `<16-hex fingerprint>`
```

Gotchas if you're asked to touch this file:

- **"Update the CHANGELOG" from a human almost never means append a `## [...]`
  entry by hand** — that format is Sentinel's bug-tracking convention, not a
  release-notes convention. Ask what the request actually wants (a real changelog
  section, a different file) before mimicking this format.
- The referenced `Source: issues/*.txt` files are **not in this repo** — the
  `issues/` directory doesn't exist in the checkout. They're Sentinel's own
  ephemeral input, unrecoverable from this repo's history.
- The 16-hex `Fingerprint` is **not a stable bug identifier**. Three separate
  entries in this file all describe the same underlying issue — Nordic/European
  character rejection in `FirstName`/`LastName` validation — each with a
  *different* fingerprint (`a15857d5bb6c26cc`, `a17326e2fbf1f5fa`,
  `883d59d94ca587b6`). Don't deduplicate or cross-reference fixes by fingerprint
  alone; check the `Error` text and the actual diff instead.

## `knowledge.yaml`'s `version:` field drifts from the real Maven version

`knowledge.yaml` carries its own `version: 3.0.10` (`updated: "2026-06-20"`), which
is **not** kept in sync with `pom.xml`/the release tags — at the time of writing
`pom.xml` was already at `3.0.22-SNAPSHOT` with tags past `3.0.21`. Don't read
`knowledge.yaml`'s `version` as "the current release"; it's maintained on its own
cadence (see the KCP-manifest-maintenance skill for that file specifically).
