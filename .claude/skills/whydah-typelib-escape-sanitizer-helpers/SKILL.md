---
name: whydah-typelib-escape-sanitizer-helpers
description: Covers net.whydah.sso.basehelpers.EscapeHelper (a reversible char-substitution codec for packing multiple fields into one delimited string) and Sanitizers.java (a fully commented-out, dead class with zero live call sites). Use this when deciding whether to reach for EscapeHelper, Sanitizers, or Validator for a given job — encode/decode is not the same operation as sanitize, which is not the same as validate — or when tracing why a value round-trips oddly through Tag's encoded-string format.
---

# EscapeHelper and Sanitizers: not Validator, and not each other

Three classes live in `src/main/java/net/whydah/sso/basehelpers/` and get confused because of
their similar names and shared package. They do three different jobs:

- **`Validator`** (see `whydah-typelib-input-validation-injection-defense`) — accept/reject a
  value, or strip HTML/XML down to a scrubbed copy.
- **`EscapeHelper`** — reversibly transform a string so it can be safely embedded as one field
  inside a larger delimited string, then get the exact original back out.
- **`Sanitizers`** — dead code. Read on.

## `Sanitizers.java` is entirely commented out — there is no live Sanitizers class

Open the file: every line from `package` to the closing `}` (lines 1–86) is prefixed with `//`.
The whole class — `isSane`, `sanitize`, `sanitizeHTML`, `sanitizeXML` — is commented out, so
`net.whydah.sso.basehelpers.Sanitizers` does not exist as compilable code in this repo today.

It still shows up in four other files, but only as dead references, confirmed by checking every
occurrence:

| File | What's there |
|---|---|
| `user/mappers/UserTokenMapper.java` | `//import ...Sanitizers;` and a commented-out `if` at line 428 calling `Sanitizers.sanitize(...)` |
| `ddd/model/application/RedirectURI.java` | `//import ...Sanitizers;` only |
| `application/types/ApplicationCredential.java` | `//import static ...Sanitizers.sanitize;` only |
| `application/mappers/ApplicationCredentialMapper.java` | `//import ...Sanitizers;` only |

Every single reference to `Sanitizers` anywhere in the codebase is commented out — imports and
call sites alike. **Do not write new code that calls `Sanitizers`** — it won't compile — and
don't assume its regex logic (stripping `<script>`, `alert`, `DOCTYPE`, null bytes, etc. via
`replaceAll`) is running anywhere just because the class still exists on disk. If you need that
behavior today, it lives (actively) in `Validator.sanitizeXml(String, boolean)`, whose body has
a comment `//moved from totto's Sanitizer` immediately above the same regex chain — that's where
this logic actually survived. If you're asked to revive HTML/XML string-scrubbing that isn't
already covered by `Validator`, uncomment-and-fix is not a shortcut: check `isSane`'s own logic
first — it compares `inputString.length() != sanitize(inputString).length()`, i.e. it's a
length-diff check wearing a validator's name, exactly the `isValidHtml` pattern already
documented in the Validator skill.

## `EscapeHelper` is a reversible codec, not a filter

`EscapeHelper` (`src/main/java/net/whydah/sso/basehelpers/EscapeHelper.java`) does the opposite
job from sanitizing: it never removes or rejects anything. It substitutes "control" characters
(delimiters you need free for parsing, e.g. `,` `:` `;` ` ` `_`) with an escape-control character
followed by a configured replacement character, and reverses that exactly on `decode`.

Constructor: `new EscapeHelper(char escapeControl, char... escapePairs)` — pairs are
`(charToEscape, replacementChar)`, e.g. the pattern used everywhere in this repo:

```java
new EscapeHelper('!',
    ',', 'c',
    ':', 'C',
    ' ', 's',
    ';', 'S',
    '_', 'u'
);
```
`encode("a b")` → `"a!sb"` (space becomes `!` + `s`); `decode("a!sb")` → `"a b"`.

Gotchas verified from the source and `EscapeHelperTest.java`:

- **ASCII-only, silently**: `escapeChars`/`reverseChars` are `char[128]` arrays indexed directly
  by char code. `escapePairs` entries `>= 128` throw `IllegalArgumentException` at construction
  time. Characters *in the plain string* above 127 (e.g. `å`, `ø`, the test's `ɸ`) are just
  passed through unescaped on `encode` — that's expected and tested
  (`nonAsciiChars()` in `EscapeHelperTest`), not a bug, but it means `EscapeHelper` gives you no
  protection against non-ASCII delimiter collisions, only the ASCII set you configured.
- **The escape-control character is also auto-registered as its own escape pair** — the
  constructor does `escapeChars[escapeControl] = escapeControl` before the loop, so the control
  char (`!` above) always escapes to itself (`!` → `!!`) even though you never pass it in
  `escapePairs`. Forgetting this is why the "trickyEnd" and "encodingError" tests exist: a
  trailing lone `!` in an already-encoded string is a real ambiguity `decode` has to detect
  (logs a warning via `log.warn(...)` and echoes the orphan control char back literally rather
  than throwing).
- **`decode` is forgiving, not strict**: an unrecognized character after the control char (not
  in `reverseChars`, e.g. out of ASCII range) is *not* an exception — it logs a warning and
  echoes the control character back unchanged, leaving the rest of the string as-is. Don't
  assume a malformed encoded string throws; write a test against the actual output if that
  matters to you.
- **One instance = one fixed alphabet.** There's no static/default `EscapeHelper`; every caller
  builds and reuses its own instance with its own control char and pairs. The two existing
  instances in this repo use the *identical* configuration above: the static
  `ESCAPE_HELPER` field in `Tag.java` (`src/main/java/net/whydah/sso/application/types/Tag.java`)
  and the test fixture in `EscapeHelperTest`. If you add a new caller, don't assume it can share
  `Tag.ESCAPE_HELPER`'s instance for a different delimiter scheme — construct your own with the
  pairs your format actually needs escaped.

## `Tag`'s encoded format: EscapeHelper plus a legacy fallback, not just EscapeHelper

`Tag(String encodedTag)`'s constructor is the one real consumer of `EscapeHelper` end-to-end,
and it is not a plain `decode()` call — it first sniffs whether the input looks pre-escaped:

```java
if (encodedTag.contains(",") || encodedTag.contains(":") || encodedTag.contains(" ") || encodedTag.contains(";")
        || (encodedTag.contains("!") && !(encodedTag.contains("!!") || encodedTag.contains("!c") || ...))) {
    // treat as legacy, unescaped format — split on "_" (or ":" rewritten to "_") directly
} else {
    // treat as EscapeHelper-encoded — split on "_", then ESCAPE_HELPER.decode() each part
}
```

So a `Tag` string containing a raw `,`/`:`/` `/`;`, or a `!` not immediately followed by one of
the five known replacement chars, is assumed to predate the escaping scheme and is parsed with
the old raw `_`-split logic instead of `ESCAPE_HELPER.decode`. If you're constructing `Tag`
strings by hand (tests, migrations, data fixtures) and want the *new* encoded path exercised,
your string must contain none of those raw delimiter characters — use
`Tag.ESCAPE_HELPER.encode(...)` to produce it rather than hand-writing it, or you'll silently
exercise the legacy branch instead. `toString()` only ever writes the new encoded form (always
via `ESCAPE_HELPER.encode`), so round-tripping an object you built in code is safe; the ambiguity
only bites hand-written or externally-sourced encoded strings.
