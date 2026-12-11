# Whydah-TypeLib

## Purpose
Core type library containing the key data structures used throughout the Whydah IAM system. Defines the canonical representations of users, applications, roles, organizations, and tokens that are serialized and transmitted between Whydah components.

## Tech Stack
- Language: Java 8+
- Framework: None (pure library)
- Build: Maven
- Key dependencies: SLF4J
- Default branch: `master` (not `main`)

## Architecture
Foundational library with zero runtime dependencies beyond logging. Defines POJOs, XML/JSON serialization, and XPath helpers for all Whydah data structures. Every other Whydah component depends on this library for consistent data handling.

Two extension subpackages live outside the main `net.whydah.sso` tree and are not yet represented in `knowledge.yaml`: `extensions/crmcustomer` (CRM customer value objects + mapper) and `extensions/useractivity` (user-activity/session-log JSON helper) — see the `whydah-typelib-crmcustomer-extension` and `whydah-typelib-useractivity-extension` skills.

## Java 8 Compatibility Constraint
TypeLib must stay usable by Java 8 consumers. Its own build/CI still targets Zulu 8 (via the legacy `.travis.yml`), and that is not incidental — do **not** introduce Java 9+/21+ syntax or APIs here, even though other Whydah repos (e.g. Whydah-Java-SDK, Whydah-Admin-SDK) have already moved on to Java 21 and have a JDK 21->24/25 bump planned (see `whydah-sdk-development`'s existing note). TypeLib sits at the bottom of that dependency chain and has to keep working for the oldest consumer, not the newest.

## CI Reality
Only two GitHub Actions run automatically on this repo: CodeQL and the `sign-kcp.yml` knowledge.yaml signing job. **Neither runs `mvn test`.** There is no automated test gate on PRs — `.travis.yml` looks like it would run the suite, but it targets a dead Travis/Zulu-8 setup that no longer executes. An agent must run `mvn clean test` itself before claiming a change is safe; "CI is green" does not mean the test suite ran. See `whydah-typelib-ci-build-reality-check`.

## Dual XML/JSON Mapping Rule
Every domain type is mapped by hand to **both** XML (raw XPath via `*XpathHelper`, no JAXB) and JSON (Jackson + JSONPath helpers via `*Mapper`). There is no schema layer. Adding or renaming a field means updating both the XML path and the JSON path — otherwise `UserToken`, `ApplicationToken`, and `UserAggregate` silently drift between wire formats. See `whydah-typelib-downstream-breaking-change-checklist` before merging any field rename or removal.

## CHANGELOG.md
`CHANGELOG.md` is a Sentinel-bot auto-fix log of specific bug fingerprints (currently all Nordic/Unicode name-validation 500-errors), not a human-authored release changelog. Don't hand-edit it as if it were one. See `whydah-typelib-release-and-versioning-process`.

## Fleet Impact
This is the shared type vocabulary for 15+ other Whydah repos (see the `cantara-whydah` / `whydah-core-backend` skills). Any XML tag or JSON property rename here is a breaking change across the fleet until proven otherwise.

## Key Entry Points
- Whydah data structure classes (User, Application, Role, UserToken, ApplicationToken)
- `pom.xml` - Maven coordinates: `net.whydah.sso:Whydah-TypeLib`
- Documentation: https://wiki.cantara.no/display/whydah/Key+Whydah+Data+Structures

## Development
```bash
# Build
mvn clean install

# Test
mvn test
```

## Domain Context
Whydah IAM data model. The single source of truth for all data structures in the Whydah ecosystem. Changes here affect every Whydah component, so modifications must be made carefully and versioned appropriately.

## Skills
Topic-specific depth lives in `.claude/skills/` (23 repo-specific skills covering the DDD value-object base pattern and its concrete subclasses, Validator's injection defenses and regex/Unicode gotchas, the per-type XML/JSON mappers (UserToken, ApplicationToken, UserAggregate, UserRole, UserIdentity/UserCredential), the base XPath/JSONPath utilities, the two extension packages, DEFCON/ThreatSignal, the ACL model, the legacy Tag encoding scheme, escape/sanitizer helpers, Java-serialization compat testing, the test-file-duplication trap, the downstream breaking-change checklist, the real CI picture, the release/versioning process, and KCP manifest maintenance), plus the broader grouped skills `cantara-whydah`, `whydah-core-backend`, and `whydah-sdk-development`. Load the relevant one rather than expecting this file to carry that depth.
