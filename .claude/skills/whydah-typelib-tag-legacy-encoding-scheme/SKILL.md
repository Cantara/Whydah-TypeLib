---
name: whydah-typelib-tag-legacy-encoding-scheme
description: Tag.java's char-escape codec (EscapeHelper, escape char '!') used to pack a tag name and value into one "_"-joined, ","-separated string, plus the heuristic that detects pre-escaping legacy tag strings and falls back to a different (and behaviorally different) parse. Use this when reading, modifying, or debugging anything that constructs a Tag from a raw string, round-trips tags through ApplicationTagMapper, or hits unexpected name casing / truncated values / "Encoding error" log warnings from EscapeHelper.
---

# Tag's legacy-aware escape codec

`Tag(String encodedTag)` in
`src/main/java/net/whydah/sso/application/types/Tag.java` has two completely different
parse paths depending on a heuristic sniff of the input. Which path runs changes the
result for the same-looking input, so you need to know both.

## The codec: `EscapeHelper`

`src/main/java/net/whydah/sso/basehelpers/EscapeHelper.java` is a generic two-char escape
codec: `escapeControl` + a replacement char stands in for one "control" character. `Tag`
instantiates it as:

```java
public static EscapeHelper ESCAPE_HELPER = new EscapeHelper('!',
        ',', 'c',
        ':', 'C',
        ' ', 's',
        ';', 'S',
        '_', 'u'
);
```

So `,` `:` ` ` `;` `_` each become `!c` `!C` `!s` `!S` `!u`, and a literal `!` becomes `!!`.
These five characters are exactly the ones `ApplicationTagMapper` uses as structural
separators (`toApplicationTagString` joins tags with `", "`, `Tag.toString()` joins
name/value with `"_"` — see `EscapeHelperTest.aggregateAndSplit()` for a worked example of
why escaping these particular five characters keeps `split(", ")` then `split("_")` safe
even when the escaped content itself contains commas/underscores).

Both `escapeChars`/`reverseChars` lookup tables are sized `128` (ASCII only). `encode()`
silently passes through any char `>= 128` unescaped (`c < escapeChars.length` guard).
`decode()` has the matching behavior for malformed input: if `!` is followed by a
character with no reverse mapping (out of ASCII range, or in range but not one of the
five), it logs a `warn` ("Encoding error...") and **emits the `!` literally**, then
continues scanning from the next char (the lookahead char is *not* consumed as part of
the escape, so it gets processed normally on the next iteration — this is deliberate,
not an accidental skip). A trailing `!` with nothing after it is handled the same way via
a separate last-character branch. Net effect: `decode()` never throws on malformed
escape sequences, it just echoes what it couldn't interpret.

## The legacy-detection heuristic (the nasty part)

Before touching `ESCAPE_HELPER`, the constructor decides whether `encodedTag` predates
the escaping scheme at all:

```java
if (encodedTag.contains(",") || encodedTag.contains(":") || encodedTag.contains(" ") || encodedTag.contains(";")
        || (encodedTag.contains("!") && !(encodedTag.contains("!!") || encodedTag.contains("!c") || encodedTag.contains("!C") || encodedTag.contains("!s") || encodedTag.contains("!S") || encodedTag.contains("!u")))) {
    // legacy path
} else {
    // escaping path
}
```

Rationale: in correctly-escaped input, a raw `,` `:` ` ` `;` should never appear literally
(they'd have been turned into `!c`/`!C`/`!s`/`!S`), and every `!` should be the start of
one of the six known two-char sequences. If any of that is violated, the tag is assumed to
be old data written before `EscapeHelper` existed, written by a tool that didn't escape, or
otherwise foreign.

**This is a substring sniff, not a positional validator** — it checks whether a valid pair
*appears somewhere*, not whether *every* `!` in the string is paired. A string containing
both one genuine orphan `!` and, elsewhere, an unrelated `!c`/`!!`/etc. substring will be
misclassified as "escaped" and routed to the escaping path instead of the legacy path. In
practice this is mostly harmless because `decode()` degrades gracefully on orphan `!`s (see
above) — but don't assume the legacy/escaped split is a precise classifier; it's a
best-effort sniff tuned to real historical data shapes, not a parser.

### Legacy path — real behavioral traps

```java
if (encodedTag.contains(":") && !encodedTag.contains("_")) {
    encodedTag = encodedTag.replace(":", "_");
}
String[] values = encodedTag.split("_");
this.value = new TagValue(values[0].trim());
this.name = new TagName(DEFAULTNAME);
if (values.length > 1) {
    this.name = new TagName(values[0].toUpperCase().trim());
    this.value = new TagValue(values[1].trim());
}
```

Three things worth knowing before touching this:

1. **The `:`→`_` rewrite only fires when there is no `_` anywhere in the string.** If a
   legacy tag happens to contain *both* (`"NAME:sub_value"`), the colon is left in place,
   `split("_")` runs directly, and you get `name = "NAME:SUB"` (colon baked into the name,
   now uppercased) and `value = "value"`. There's no code path that strips a leftover `:`
   once `_` is present.
2. **Only `values[0]` and `values[1]` are ever used.** `split("_")` on a legacy string with
   more than one `_` (e.g. `"NAME_Hei_Du"` → `["NAME","Hei","Du"]`) silently drops every
   segment past index 1 — `value` becomes `"Hei"`, `"Du"` is lost with no warning. Same
   truncation shape exists in the escaping-path split a few lines down.
3. **Legacy names are uppercased (`values[0].toUpperCase()`); escaped-path names are not.**
   A mixed-case legacy name like `"myName_val"` comes back as `"MYNAME"`. The non-legacy
   branch (`ESCAPE_HELPER.decode(values[0].trim())`) preserves case exactly. If you're
   diffing tag names across the legacy/modern boundary, case is not a safe comparison key.

See `TagTest.legacyTag1/2/3` and `.nonLegacyTag` in
`src/test/java/net/whydah/sso/application/types/TagTest.java` for the currently-asserted
triggers: a bare `!` not part of a known pair, a `:`, and a literal space all force legacy
mode; a clean `NAME_HeiDu` does not (and is parsed identically either way, since there's
nothing to decode).

### Escaping path

```java
String[] values = encodedTag.split("_");
if (values.length == 1) {
    this.name = new TagName(DEFAULTNAME);
    this.value = new TagValue(ESCAPE_HELPER.decode(values[0].trim()));
} else if (values.length > 1) {
    this.value = new TagValue(ESCAPE_HELPER.decode(values[1].trim()));
    this.name = new TagName(ESCAPE_HELPER.decode(values[0].trim()));
}
```

Straightforward given a well-formed `name_value` or bare `value` string — but relies on
`_` never appearing raw outside the one separator position, which only holds if everything
upstream (`Tag.toString()`, `ApplicationTagMapper`) escaped it correctly. If some other
producer writes an unescaped `_` into a value, you get the same values[1]-only truncation
as the legacy path.

## Round-trip entry points

- `Tag.toString()` is the only encoder: `ESCAPE_HELPER.encode(name) + "_" + ESCAPE_HELPER.encode(value)`,
  or just the encoded value when `name` is `Tag.DEFAULTNAME` ("UNNAMED").
- `ApplicationTagMapper.getTagList(String)` (`src/main/java/net/whydah/sso/application/mappers/ApplicationTagMapper.java`)
  splits an aggregate string on `"[, ]+"` before constructing each `Tag` — this is why comma
  and space had to join the escaped-character set in the first place.
- `ApplicationTagMapper.toApplicationTagString(...)` joins encoded tags with `", "`.

If you change which characters `Tag.ESCAPE_HELPER` escapes, you must keep it in sync with
whatever `getTagList`/`toApplicationTagString` use as structural separators, or the
legacy-detection heuristic above will start firing on legitimately-escaped data (or stop
firing on legacy data).
