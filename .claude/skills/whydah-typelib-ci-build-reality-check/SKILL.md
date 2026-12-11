---
name: whydah-typelib-ci-build-reality-check
description: What actually gates a PR on Whydah-TypeLib today — GitHub Actions runs only CodeQL and a knowledge.yaml signing job, neither of which runs `mvn test`; the Travis config that does run the test suite targets a dead Travis/Zulu-8 setup. Use this before assuming "tests pass" or "CI is green" means the test suite ran, before relying on .travis.yml as evidence of what gates merges, or when asked to add/fix CI.
---

# Whydah-TypeLib: what CI actually runs

Two things in this repo invite the wrong assumption: a `.travis.yml` that looks like
the active test gate, and a green PR check that looks like it means tests passed.
Neither is true as of this writing. Read `.github/workflows/*.yml` and `.travis.yml`
directly before trusting either.

## What actually runs on a PR

`.github/workflows/` has exactly two workflows:

- **`codeql-analysis.yml`** — `github/codeql-action` static analysis for Java.
  Triggers: `push`/`pull_request` on `master`, plus a weekly cron (`16 1 * * 5`).
  This is security scanning, not a test run — it builds the code (via
  `codeql-action/autobuild`) but never invokes the project's test suite.
- **`sign-kcp.yml`** — calls the reusable `Cantara/.github/.github/workflows/sign-kcp.yml@main`
  on `push` to `main`/`master`, scoped to `paths: [knowledge.yaml]`. It signs the KCP
  manifest; it has nothing to do with code correctness and doesn't even trigger on PRs
  (push-only).

Neither workflow runs `mvn test`, `mvn verify`, or anything under `src/test/java`.
**There is no GitHub Actions workflow in this repo that runs the Maven test suite on
pull requests.**

## `.travis.yml` is not what it looks like

`.travis.yml` at the repo root defines a real test job: Zulu JDK 8, with
`CMD="mvn clean test -Dcheckstyle.skip=true"`. If you only read this file you'd
reasonably conclude "CI runs the tests on every build." But:

- There's no corresponding GitHub Actions workflow — Travis only runs if the repo is
  still connected to travis-ci.com/org and that app is actually enabled, which is not
  verifiable from the repository contents itself.
- The JDK target (Zulu 8) predates the project's actual toolchain assumptions; nothing
  in `.github/workflows/` touches Java setup at all, because neither GH workflow builds
  with Maven in the first place.
- `README.md`'s build badge points at `jenkins.cantara.no/buildStatus/icon?job=Whydah-TypeLib`
  — a *third*, external CI system, also unverifiable from inside the repo. Don't treat
  a green README badge as evidence either; check what actually ran.

Bottom line: don't infer "tests gate merges" from the presence of `.travis.yml`, a
README build badge, or a green PR status check. Confirm by reading the workflow
trigger/`run` lines, or by checking the actual GitHub branch protection / required-checks
settings for the repo (not stored in this repo — check via the GitHub UI/API, not by
reading files here).

## Practical implications

- A PR can merge green today without the test suite (`src/test/java/net/whydah/...`,
  including the DDD value-object and serialization tests) ever executing in CI.
- If you're asked to "fix CI" or "make tests required," the gap is a *missing*
  GitHub Actions workflow, not a broken one — there's nothing wrong with
  `codeql-analysis.yml` or `sign-kcp.yml` to debug; they're doing exactly what they're
  configured to do. The fix is adding a new workflow (e.g. `maven-test.yml`) that runs
  `mvn test` (or `mvn verify`) on `pull_request`, and only then wiring it into required
  status checks.
- If you're reviewing a PR and want actual test evidence, run `mvn test` locally
  yourself — don't trust the PR's check marks to mean the suite ran.
