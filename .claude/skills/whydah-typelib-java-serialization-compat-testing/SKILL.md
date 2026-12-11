---
name: whydah-typelib-java-serialization-compat-testing
description: The serialVersionUID discipline across net.whydah.sso.* types and the *JavaSerializationTest / UserTokenCompabillityTest pattern of round-tripping objects through ObjectOutputStream/ObjectInputStream (used because Hazelcast in the STS serializes UserToken/ApplicationToken with plain Java serialization). Use this when adding, renaming, or retyping a field on UserToken, ApplicationToken, or any Serializable DDD value object, or when extending/debugging one of the *JavaSerializationTest or *CompabillityTest classes.
---

# Java serialization compatibility testing in Whydah-TypeLib

`UserToken` and `ApplicationToken` are serialized with plain Java `ObjectOutputStream`/
`ObjectInputStream` by Hazelcast inside the STS (see the `// java serialization (used by
hazelcast in STS)` comments in the tests below). That means every field you add or change
on these types can break deserialization of objects already sitting in a live Hazelcast
cluster across a rolling deploy — this is a stricter compatibility bar than the XML/JSON
mappers get.

## `serialVersionUID`: who has one and who doesn't

Checked across every `implements Serializable` class in `src/main/java`:

- `UserToken` (`src/main/java/net/whydah/sso/user/types/UserToken.java`) and
  `ApplicationToken` (`src/main/java/net/whydah/sso/application/types/ApplicationToken.java`)
  — the two classes actually round-tripped by the Hazelcast-facing tests — **do NOT declare
  a `serialVersionUID`.** Neither does `ThreatSignal`
  (`src/main/java/net/whydah/sso/whydah/ThreatSignal.java`).
- Every DDD value object they're built from (`UID`, `PersonRef`, `UserName`, `FirstName`,
  `LastName`, `Email`, `CellPhone`, `TimeStamp`, `LastSeen`, `SecurityLevel`, `Issuer`,
  `Ns2link`, `UserTokenLifespan`, ...) gets `serialVersionUID = 1L` for free by extending
  `ValueObject` → `AbstractId`/`AbstractName`/`AbstractUrl`/`AbstractJSON`/`BaseLifespan`,
  all of which declare it explicitly in `src/main/java/net/whydah/sso/ddd/model/base/`.
- `UserApplicationRoleEntry` (the `roleList` element type) declares its own
  `serialVersionUID = 1L` directly.

**Consequence:** because `UserToken`/`ApplicationToken` have no explicit UID, the JVM
computes an implicit one from the class's structure (fields, method signatures, interfaces)
at compile time. Any shape change to the class — not just adding a field, also reordering,
retyping, or adding/removing a method — changes that implicit value and will make an old
serialized blob fail to deserialize against the new class with `InvalidClassException:
local class incompatible`, even if the actual data you care about hasn't changed. If you
add a field to `UserToken` or `ApplicationToken`, either add an explicit
`serialVersionUID` now (so you control when it bumps) or accept that it already moves on
every change and verify that's acceptable for the STS's rolling-deploy story.

## `*JavaSerializationTest` — same-process round trip

`UserTokenJavaSerializationTest` and `ApplicationTokenJavaSerializationTest`
(`src/test/java/net/whydah/sso/{user,application}/types/`) both do the same thing: build a
token from a literal XML fixture via the mapper, write it to a `ByteArrayOutputStream` with
`ObjectOutputStream`, read it back in the same JVM with `ObjectInputStream`, then
field-by-field `assertEquals` every getter. This only proves the class is `Serializable`
and round-trips *within one classfile version* — it says nothing about compatibility with
an *older* compiled version of the class. If you add a field, add it to the `assertEquals`
list too (both tests enumerate every getter explicitly — there's no reflection-based
"all fields" check, so a forgotten field passes silently).

## `UserTokenCompabillityTest` — the one that's supposed to test old-vs-new, but doesn't quite

`UserTokenCompabillityTest` (`src/test/java/net/whydah/sso/user/types/`, note the
misspelling "Compabillity" — that's the actual class name, not a typo to fix casually since
anything referencing it by name would break) is clearly meant to validate that a `UserToken`
serialized by an *older* jar can still be deserialized by the *current* code. In its current
form it doesn't do that:

- `testSerializeUserToken()` builds a fresh token and writes it with
  `new FileOutputStream("usertoken_new.ser")` — a relative path resolved against the JVM's
  working directory (the Maven project root when run via `mvn test`), **not**
  `src/test/resources/`.
- `testDeSerializeUserToken()` reads via `loadByName("./usertoken_new.ser")`, which first
  checks the filesystem at that relative path, and only falls back to
  `getClassLoader().getResourceAsStream("./usertoken_new.ser")` if no such file exists.
  That fallback uses a `ClassLoader`-relative resource name with a leading `./`, which
  classpath lookup does not resolve the way a filesystem path does — so the fallback is
  unlikely to ever find the committed classpath resource.
- Net effect: unless `testSerializeUserToken` has already run in the *same* working
  directory (writing a fresh `usertoken_new.ser` that `testDeSerializeUserToken` then reads
  back), the "compatibility" check is comparing current code against a blob current code
  *just wrote*, not against a historical one.
- `src/test/resources/usertoken_old.ser` and `src/test/resources/usertoken_new.ser` **are**
  committed to the repo (`git log` shows them added in the "added
  serialization/deserialization testcase to detect incompatible..." commit) and are real
  Java-serialized `UserToken` blobs — but no test class currently references
  `usertoken_old.ser` by name, and `usertoken_new.ser` is read by a path that doesn't
  reliably hit the checked-in classpath copy either. Treat these `.ser` files as a fixture
  that needs rewiring, not as something already protecting you: if you're asked to "make
  this test actually check old-version compatibility," the fix is pointing
  `testDeSerializeUserToken` at the **checked-in** `src/test/resources/usertoken_old.ser`
  (e.g. via `getClassLoader().getResourceAsStream("usertoken_old.ser")`, no `./` prefix,
  no reliance on test execution order) rather than at a same-run artifact.
- The stray `usertoken_new.ser` written at the project root by `testSerializeUserToken`
  is **not** `.gitignore`d (the `.gitignore` only excludes `*.class`/`*.jar`/`target/`/IDE
  files) — after running `mvn test` locally, `git status` will show it as an untracked
  file at the repo root. Don't `git add` it by reflex.

## When you add a field to `UserToken` or `ApplicationToken`

1. Decide whether old serialized instances (already in a live Hazelcast cluster) need to
   keep deserializing. If yes, give the field a sane default so an old blob without it
   deserializes to that default rather than null/0.
2. Add the getter to the `assertEquals` list in the matching `*JavaSerializationTest`.
3. If you want a real backward-compatibility guarantee instead of the same-run check
   described above, generate a `.ser` blob with the *pre-change* code, commit it under
   `src/test/resources/`, and read it back explicitly by classpath resource name (not a
   relative-path/classloader fallback pair) in a new or fixed test.
