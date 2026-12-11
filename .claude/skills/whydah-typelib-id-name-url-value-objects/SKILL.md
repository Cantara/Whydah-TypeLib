---
name: whydah-typelib-id-name-url-value-objects
description: Conventions for writing a concrete AbstractId/AbstractName/AbstractUrl subclass in Whydah-TypeLib — which base to extend (by validation behavior, not by the field's name), what each base's default min/max length and safety checks actually are, how to override validateInput correctly, and the trim/whitelist/virtual-dispatch gotchas that silently disable the length check you think you set. Use this when adding or reviewing a new value-object class under net.whydah.sso.ddd.model.* (or a subclass like ApplicationId) in this repo.
---

# AbstractId / AbstractName / AbstractUrl subclassing conventions

All concrete value objects live under `src/main/java/net/whydah/sso/ddd/model/{base,application,customer,user,userrole,sso}/` and ultimately extend one of three bases in `base/`: `AbstractId.java`, `AbstractName.java`, `AbstractUrl.java` (all extend `ValueObject` → `AssertionConcern`). This skill is about the leaf classes, not the base pattern itself.

## Pick the base by validation behavior, not by the field's English name

The class name does **not** tell you which base it extends — several "Id"/"URL" fields deliberately don't extend the base you'd guess:

- `customer/CustomerId.java` extends **`AbstractName`**, not `AbstractId`/`AbstractBaseId` — it needs the `DEFAULT_SENSIBLE_REFERENCE` pattern and an open-ended length (`0, 70`), not `AbstractId`'s tight numeric-id range.
- `application/RedirectURI.java` extends **`AbstractName`**, not `AbstractUrl` — because its real validation isn't "is this a well-formed URL", it's "is this URI in a whitelist of known application redirect URIs / local paths" (it takes an optional `List<Application>` and a `whiteListedLocalDomain` in the constructor and checks membership, falling back to `ApplicationMapper.toShortListJson(applicationList)`).
- `user/Issuer.java`, `user/Ns2link.java`, `application/ApplicationUrl.java`, `application/LogoUrl.java` do extend `AbstractUrl` — these are genuinely "must look like a URL" fields.

**Rule of thumb:** extend `AbstractId` only for short, tightly-bounded tokens with character-class validation (`AbstractBaseId`'s `DEFAULT_BASE_ID` pattern). Extend `AbstractUrl` only when you actually want `Validator.isValidURL(...)` + `DEFAULT_URL_PATTERN` enforcement. Extend `AbstractName` for everything else, including many fields whose name ends in "Id" or "URI" — it's the most permissive/general base (default `minLength=0`, i.e. empty allowed, `maxLength=250` via `Validator.DEFAULT_MAX_LENGTH_250`, `checkSafeInput=false` by default).

## Each base's real defaults

| Base | File | Default ctor → (min,max) | checkSafeInput / containsPathsOnly default |
|---|---|---|---|
| `AbstractId` | `base/AbstractId.java` | `AbstractId(id)` → `(3, 36)` | n/a (pure length + optional subclass pattern) |
| `AbstractName` | `base/AbstractName.java` | `AbstractName(input)` → `(0, 250)` | `checkSafeInput = Validator.DEFAULT_CHECK_INVALID_HTML_USE` = **`false`** |
| `AbstractUrl` | `base/AbstractUrl.java` | `AbstractUrl(input)` → `(0, 10240)` | `containsPathsOnly = false` |

Important: `AbstractName`'s `checkSafeInput=false` default means **the base itself only checks length** (`assertArgumentLength`) unless a constructor explicitly passes `true` (e.g. `userrole/RoleName.java`: `super(input, 0, 60, true)`, `customer/PostalCode.java`: `super(name, 0, 30, true)`). Most leaf classes don't bother with that flag at all and instead add their own `assertArgumentWithAPattern(...)` in an overridden `validateInput` (see below) — the two mechanisms are independent, don't assume one implies the other.

## Overriding `validateInput` — the normal pattern

The constructor chain only calls `this.validateInput(anInput)` when the value isn't null, isn't the literal string `"null"`, and isn't empty-with-nonzero-minLength. Because of virtual dispatch, that call always lands on the **leaf class's** override if one exists — the base class's own `validateInput` body only runs if the override calls `super.validateInput(...)`.

The normal, correct pattern is: call `super.validateInput(x)` first (gets you the base's length/URL/HTML-safety check), then tighten with a pattern assert. Examples that follow it:

```java
// application/ApplicationName.java
@Override
protected void validateInput(String name) {
    super.validateInput(name);
    assertArgumentWithAPattern(name, Validator.DEFAULT_SENSIBLE_APPLICATIONNAME, "...");
}
```
Same shape in `application/CompanyName.java`, `application/Description.java`, `customer/CustomerId.java`, `user/PersonRef.java`, `user/CellPhone.java`, `customer/Gender.java`, and `base/AbstractBaseId.java` (which `ApplicationId` inherits from).

**Trap: some leaf classes skip `super.validateInput` entirely**, re-implementing length + pattern themselves instead. When that happens, the `(minLength, maxLength)` you pass into the `super(...)` constructor call is stored in the base's fields but **never actually used for length enforcement**, because the overridden `validateInput` never reaches the base's `assertArgumentLength`:

- `user/Email.java` — `validateInput` is fully replaced by a single `assertArgumentWithAPattern(input, Validator.FULL_EMAIL_PATTERN2, ...)`; the `(8, 1024)` passed to `super(input, 8, Validator.DEFAULT_MAX_LENGTH_1024)` is dead for length purposes — only the regex constrains length (implicitly, if at all).
- `user/Password.java` — re-implements `assertArgumentNotEmpty` + `assertArgumentLength(input, 4, 128, ...)` + pattern from scratch, duplicating the `(4, 128)` already passed to `super(pwd, 4, 128)`.
- `sso/NewPasswordToken.java` — same duplication pattern, and its own error message is wrong: it enforces `assertArgumentLength(input, 3, 36, ...)` but the message says `"NewPasswordToken must be 4-36 characters."` (min is actually 3, not 4).

If you add a new class this way, either don't bother passing length args to `super(...)` (they'll be ignored for validation), or just call `super.validateInput(x)` like the rest of the codebase does.

## Length is measured after `trim()`, not on the raw string

`AssertionConcern.assertArgumentLength(String, int min, int max, String)` (`base/AssertionConcern.java`) does `aString.trim().length()`. A value padded with leading/trailing whitespace to reach `minLength` will still fail — trailing/leading whitespace never counts toward satisfying a minimum.

## The whitelist bypass skips length/pattern validation completely

`ValueObject.isWhiteListed(value)` (`base/ValueObject.java`) returns `true` — short-circuiting the constructor before `_minLength`/`_maxLength` are even assigned and before `validateInput` is ever called — when:
- `value == null`, or
- `value.equals("null")` (literal string), or
- `value` case-insensitively matches an entry in the subclass's `getWhiteList()`.

Each base has its own whitelist, inherited unless the leaf overrides `getWhiteList()`:
- `AbstractId`: `{"not set", "notset"}`
- `AbstractName`: `{"notset", "not set", "unknown", "n/a"}`
- `AbstractUrl`: `{"n/a", null, "null"}`

Practical effect: `new ApplicationId(null)` or `new ApplicationId("not set")` will **not** throw, regardless of the `(minLength, maxLength)` you configured — this is by design for "unset" sentinel values, but it means you can't rely on validation alone to reject `null`/sentinel inputs if the caller actually needs to.

## Worked example: `ApplicationId`

`application/ApplicationId.java` extends `AbstractBaseId` (which extends `AbstractId`):

```java
public class ApplicationId extends AbstractBaseId {
    public ApplicationId(String id) {
        super(id, 2, 36); //test fails when minLength=3
    }
    public static boolean isValid(String appId) { ... }
}
```

It deliberately overrides the inherited `AbstractId` default of `minLength=3` down to `2`, with the inline comment flagging *why* — a real application id as short as 2 characters needs to validate. Validation itself (character-class check) comes from `AbstractBaseId.validateInput`, which calls `super.validateInput` then applies `Validator.DEFAULT_BASE_ID` (`^[a-zA-Z0-9\p{L}\s\-_.@]+$`). `ApplicationIdTest.java` confirms the boundary: `isValid("100")` and other short numeric/alphanumeric ids must pass.

When you add a new subclass and need a non-default min/max, follow this shape: override the length in the constructor call to the parent, and leave a one-line comment saying what real-world value forced the change (a specific failing test or a specific id format), not a generic "tightened validation" comment.

## Every leaf class exposes a static `isValid(String)`

Every concrete value object in this package family follows the same static-helper convention, used by callers that want a boolean instead of a try/catch:

```java
public static boolean isValid(String input) {
    try {
        new ThisClass(input);
        return true;
    } catch (Exception e) {
        return false;
    }
}
```
Add this to any new value object — it's the idiomatic way the rest of the codebase (and tests) probe validity.

## Other message/implementation mismatches seen in this package (don't copy, but expect them when debugging)

- `user/Issuer.java` calls `super.validateInput(input)` (full `AbstractUrl` check with `containsPathsOnly=true`) and then an extra `assertArgumentWithSafeInput(input, 3, 1360, ...)` — the error message says `"must have the length 3 - 136"` but the enforced max is actually `1360` (message has a missing zero).
- `application/LogoUrl.java` overrides `validateInput` to special-case `data:` URIs (base64-embedded logos) via `Validator.isValidTextInput(input, 1, Integer.MAX_VALUE, Validator.DEFAULT_IMAGE_BASE64_PATTTERN)` *before* falling back to `super.validateInput` for ordinary URLs — a useful pattern to copy if you need a value object that accepts two shapes of input, but note the base64 branch has no explicit max length (relies on the regex alone).

These are listed so you recognize them while reading test failures, not as patterns to replicate in new code.
