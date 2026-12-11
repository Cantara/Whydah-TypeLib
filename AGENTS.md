# Agent Operating Notes — Whydah-TypeLib

These are "do this" procedures, not project background (that's in `CLAUDE.md`).

## Run the full test suite yourself before calling a change safe
No CI gate runs `mvn test` on PRs here (CodeQL and `sign-kcp.yml` are the only automated checks). Before saying a change is done, run `mvn clean test` yourself — don't infer safety from CI being green.

## Check for an existing Sentinel auto-fix before "fixing" a Unicode/Nordic-character validation bug
A Sentinel auto-fix bot has already round-tripped through the Nordic/Unicode name-validation 500-error bug class at least four times. Before re-implementing a fix, check `CHANGELOG.md` and run `git log --grep=sentinel` — re-implementing from scratch risks reverting or duplicating an existing fix.

## Never delete an apparent duplicate test file without checking for its sibling first
If a test class name appears to be an orphaned duplicate left over from a package reorganization (see the `whydah-typelib-test-file-duplication-cleanup` skill), grep for its sibling under a different package path before deleting or merging — the two files may be testing genuinely different scenarios of the same production class.
