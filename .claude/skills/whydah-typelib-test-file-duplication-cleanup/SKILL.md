---
name: whydah-typelib-test-file-duplication-cleanup
description: Flags two same-named test classes left in different packages after past package reorganizations in this repo — ApplicationTagMapperTest (application/ vs application/mappers/) and UserTokenLifespanTest (ddd/model/sso/ vs ddd/user/) — where the two files test genuinely different scenarios of the same production class rather than one being a stale duplicate. Use this before deleting, merging, or "cleaning up" any test file whose class name also exists at another path in src/test/java/net/whydah/sso/, so you check both files' actual test methods instead of assuming the newer-looking path wins.
---

# TypeLib test-file duplication cleanup

This repo's test tree carries leftover test classes from at least two historical
package moves. The danger isn't that they exist — it's that an agent sees "two files,
same class name" and deletes the one that looks stale without reading what it actually
asserts. In both known cases, the two files are **not** duplicates of each other: they
cover different inputs/edge cases of the same production class, so deleting either
loses real test coverage.

## Case 1: `ApplicationTagMapperTest`

Two files, same class name, same `getTagList`/`toApplicationTagString` target
(`net.whydah.sso.application.mappers.ApplicationTagMapper`), different packages:

- `src/test/java/net/whydah/sso/application/ApplicationTagMapperTest.java`
  (package `net.whydah.sso.application`) — oldest, first committed 2017-05-16.
  Three tests (`testSimpleTagMapping`, `testLessSimpleTagMapping`,
  `testLessTagListMapping`) covering normal comma-separated tag string parsing
  (`"HIDDEN, JURISDICTION_NORWAY"` etc.) and the `getTagMap` grouping path. Lives in
  the pre-reorg package even though `ApplicationTagMapper` itself has long since moved
  to the `application.mappers` sub-package (it imports it explicitly).
- `src/test/java/net/whydah/sso/application/mappers/ApplicationTagMapperTest.java`
  (package `net.whydah.sso.application.mappers`) — added 2018-07-06, co-located with
  the production class. One test, `thatItHandlesNPECorrectly`, specifically a
  regression test for a null-input NPE fix (`getTagList(null)` then
  `toApplicationTagString(null)`).

Neither file is dead: the first is the only one that tests normal multi-tag parsing
and the `getTagMap` path; the second is the only NPE-regression coverage. If you were
asked to "fix the duplicate test file naming", the right move is to merge both sets of
`@Test` methods into the co-located `application/mappers/` file (matching where
`ApplicationTagMapper.java` actually lives) and delete the stale-package one — not to
pick one file and discard the other's test methods.

## Case 2: `UserTokenLifespanTest`

Two files, same class name, both exercising
`net.whydah.sso.ddd.model.sso.UserTokenLifespan.isValid(...)`, different packages:

- `src/test/java/net/whydah/sso/ddd/model/sso/UserTokenLifespanTest.java`
  (package `net.whydah.sso.ddd.model.sso`, co-located with the production class) —
  first committed 2017-11-20. Covers negative-delta and "time in the past" rejection,
  plus several numeric/string acceptance cases; has a handful of assertions commented
  out with inline `//TODO` notes rather than deleted.
- `src/test/java/net/whydah/sso/ddd/user/UserTokenLifespanTest.java`
  (package `net.whydah.sso.ddd.user` — note: this package has no other files; this
  test is the only thing left in it) — first committed 2017-10-29, i.e. **older** than
  the co-located one, predating `UserTokenLifespan`'s move into `ddd.model.sso`.
  Explicitly imports `net.whydah.sso.ddd.model.sso.UserTokenLifespan` across packages.
  Covers `isValid(null)`, negative-int and negative-string rejection, and a much wider
  spread of "far future" acceptance cases via `BaseLifespan.addPeriod(Calendar.MONTH, N)`
  for N = 6, 12, 17 months — none of which appear in the other file.

So the `ddd/user/` copy is the one left behind by the package move (it's the only
remaining file in that package, and it imports the class from where it moved to), but
it is **not redundant**: it's the only place `isValid(null)` and the multi-month
`addPeriod` future-date cases are tested. The `ddd/model/sso/` copy is the one in the
"correct" current package but has weaker future-date coverage and some assertions
disabled.

## The pattern to apply

Before deleting or merging a test file that shares a class name with another path
under `src/test/java/net/whydah/sso/`:

1. `grep -rn "class <Name>" src/test/java` to find all copies.
2. Read both files' `@Test` methods fully — don't diff by file size or git blame date
   alone. In both cases above, the chronologically older file is not a strict subset
   of the newer one.
3. Check which package the *production* class actually lives in now
   (`grep -rn "class <ProductionClass>" src/main/java`) — that's normally where the
   merged test file should end up, but confirm no test-only context (e.g. a package the
   test needs for a visibility-scoped constructor) makes the other package deliberate.
4. If consolidating, union the `@Test` methods (dedupe only true duplicates — in both
   known cases there are none), then delete the other file and remove its now-empty
   package directory if nothing else references it (true today for `ddd/user/`).
