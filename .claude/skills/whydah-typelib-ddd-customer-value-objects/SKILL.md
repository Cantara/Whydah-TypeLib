---
name: whydah-typelib-ddd-customer-value-objects
description: Business-rule behavior of the customer leaf value objects in net.whydah.sso.ddd.model.customer — FirstName/LastName's invisible-character stripping, Gender's reused username pattern, NorwayCellPhone's broken E.164 getValue(), PostalCode's no-op format check, and TagName/TagValue/Tags being unrestricted pass-throughs. Use this when adding/changing validation for these specific classes, when a customer field rejects or silently mangles input you expected to pass, or when deciding whether a "country-specific" or "business rule" check actually exists for one of them.
---

# Customer DDD leaf value objects — actual business-rule behavior

This is about what each class in `src/main/java/net/whydah/sso/ddd/model/customer/` actually
enforces, as opposed to what its name implies. For the shared `AbstractName` constructor
mechanics (whitelist bypass, `checkSafeInput` flag, `validateInput` dispatch) see the
`whydah-typelib-ddd-value-object-pattern` and `whydah-typelib-id-name-url-value-objects`
skills — this skill assumes that layer and only covers per-class specifics.

**`Email` is not one of these classes.** It lives at
`src/main/java/net/whydah/sso/ddd/model/user/Email.java`, not under `ddd/model/customer/`.
If you're looking for customer email handling, `customer/EmailLabel.java` exists next to
`PhoneLabel.java`/`AddressLabel.java` (simple labels, not validated email addresses) — the
actual `Email` value object is a `user/` type reused wherever an email is needed.

## FirstName / LastName — invisible-character sanitization before pattern check

Both (`customer/FirstName.java`, `customer/LastName.java`) strip bidi-control and
zero-width Unicode characters *before* running `AbstractName`'s validation:

```java
private static final String INVISIBLE_FORMAT_CHARS =
    "[\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]";

private static String sanitize(String name) {
    if (name == null) return null;
    return name.replaceAll(INVISIBLE_FORMAT_CHARS, "").trim();
}
```

This runs in the constructor (`super(sanitize(name), 2, 80)` for `FirstName`, `2, 90` for
`LastName`) — it's a real defense against zero-width-joiner / RTL-override homograph tricks
in names, not just whitespace trimming. After sanitizing, both delegate the actual shape
check to `Validator.DEFAULT_SENSIBLE_PERSON_NAME` via an overridden `validateInput` (pattern
details covered by `whydah-typelib-regex-pattern-catalog-unicode-gotchas` — don't re-derive
them here). Min length is **2** for both (not `AbstractName`'s default 0), so a single-letter
first/last name is rejected (`FirstNameTest` asserts `"a"` fails as "too short").

Both files carry duplicated `log.info("sentinel-6b53327b sentinel-auto-fix [safe to remove
after verification]")` lines — one in `sanitize()`, one in the overridden `validateInput()`,
in *both* classes (four copies total). These are leftover auto-fix markers, not behavior;
don't treat them as meaningful logging or add handling around them. `LastName.isValid()`
also has a stray `log.debug("tt")` in its catch block — debug droppings, not an intentional
trace point.

## Gender — reuses the *username* pattern, not a person-name or enum pattern

`customer/Gender.java` is `AbstractName(name, 0, 8)`. Because `minLength=0`, the base
constructor's guard (`if (!input.equals("") || minLength!=0) this.validateInput(input);`)
means an empty string skips `validateInput` entirely — `new Gender("")` is accepted
unconditionally. For any non-empty input, validation is:

```java
assertArgumentWithAPattern(name, Validator.DEFAULT_SENSIBLE_USERNAME, "...");
```

There is no gender-specific vocabulary check (no enum of `M`/`F`/`Male`/`Female`, no
restriction to a fixed set) — it's just "a sensible-username-shaped string of at most 8
characters." `GenderTest.testOKGender()` passes `"Åse"` and `"Bjørnar"` (actual Norwegian
first/last names, not genders) to make the point explicit — the test comment says *"should
probably block international characters"*, i.e. this is a known, accepted gap, not a bug
someone forgot to fix. Don't assume `Gender.isValid(x)` tells you `x` is a plausible gender
value; it only tells you it's a short, safe-charset token.

## NorwayCellPhone — `getValue()` does not produce a usable E.164 number

`customer/NorwayCellPhone.java` extends `user/CellPhone.java` (not `AbstractName` directly).
Validation: it takes `CellPhone`'s stripped input (`CellPhone.getValue()` strips
`.`/space/`-`/`()` but keeps digits and a leading `+`), strips those same separator chars
again plus `+`, and matches against
`Validator.DEFAULT_NORWAY_CELLPHONE_NUMBER_PATTERN`:

```java
"(?:(?:^*(?:\\+?47[49]))|(?:^[459]))\\d{7}$"
```

Two things worth knowing about this pattern itself:
- It requires the first significant digit (after an optional `+47`) to be `4`, `5`, or `9`
  — Norwegian mobile prefixes — which is why `NorwayCellPhoneTest` asserts `"22225555"` and
  `"22002200"` (landline-shaped) are rejected even though they're 8 digits.
- The `^*` inside it (zero-or-more of the `^` start anchor) looks like it would let the
  `+47` branch match anywhere in the string, not just the start — but
  `AssertionConcern.assertArgumentWithAPattern` calls `Matcher.matches()`, which anchors the
  whole pattern at both ends regardless. The `^*` is inert noise, not a validation bypass;
  don't "fix" it without checking `assertArgumentWithAPattern` first.

The real issue is the overridden `getValue()`, meant to normalize to a `+47`-prefixed
number:

```java
@Override
public String getValue() {
    String number = super.getValue();
    if (!number.startsWith("47")) {
        number += "+47" + number;
    }
    return number;
}
```

Since every *valid* Norwegian cellphone number (per the pattern above) starts with `4`, `5`,
or `9` — never literally `"47"` as its first two characters unless the input already
included a `+47`/`47` prefix — this branch fires for the common case of a bare 8-digit
number. It **appends** `"+47" + number` to the existing (unstripped) `number`, rather than
replacing or prepending it, so `getValue()` on `new NorwayCellPhone("96909999")` returns
`"96909999+4796909999"`, not `"+4796909999"`. Any caller treating this as a normalized
E.164 value is getting a garbled duplicate string for the normal case; it only happens to
look right when the input already starts with `47`/`+47`.

## PostalCode — the name implies a format check that doesn't exist

```java
public PostalCode(String name) {
    super(name, 0, 30, true);
}
```

The `true` fourth argument turns on `checkSafeInput`, so `AbstractName.validateInput`'s
content-sniffing branch runs (XML/JSON/HTML detection, then `assertArgumentWithSafeInput`
for the plain-text case). **`PostalCode` does not override `validateInput`.** There is no
digit pattern, no length-exactly-4 check, no Norwegian-postal-code lookup — any string from
0 to 30 characters that passes the generic "safe text" check (no injection-shaped content)
is accepted. `"1234"`, `"ABC"`, `"N-1234 Oslo"`, and `""` are all equally valid as far as
this class is concerned. If a caller needs an actual Norwegian 4-digit postal code
constraint, it isn't enforced here — it would need to be added as an overridden
`validateInput` with its own pattern, following the shape used by `FirstName`/`Gender`/
`NorwayCellPhone` above.

## TagName / TagValue / Tags — unrestricted pass-throughs, not a format contract

All three are minimal:

```java
// TagName.java / TagValue.java
public TagName(String input) { super(input); }      // AbstractName(input): (0, 250), checkSafeInput=false

// Tags.java
public Tags(String input) { super(input, 0, Validator.DEFAULT_MAX_LENGTH_10240); }
```

With `checkSafeInput` left at its default `false`, `AbstractName.validateInput` only runs
`assertArgumentLength` — no character-class or injection-shape check at all. So:
- `TagName`/`TagValue` accept any string up to 250 chars.
- `Tags` accepts any string up to 10240 chars — `Application.java`'s field comment calls it
  "A comma-separated string of tags for organizing and convenience," but nothing in `Tags`
  itself validates commas, delimiters, or structure; it's a free-text blob by construction.

`TagName`/`TagValue` are the leaf types behind `application/Tag.java`'s name/value pair
(constructed both directly, `new Tag(name, value)`, and parsed out of one encoded string).
The encode/decode and legacy-format-detection logic in `Tag(String encodedTag)` is covered
in depth by `whydah-typelib-tag-legacy-encoding-scheme` — this skill is only about the
leaf-level fact that `TagName`/`TagValue` themselves impose no format restriction, so any
"what characters is this tag name allowed to contain" question has to be answered by
`Tag`'s codec, not by `TagName`.

`Tags` (plural, the blob) is also used directly by
`extensions/crmcustomer/types/EmailAddress.java` and
`extensions/crmcustomer/types/PhoneNumber.java` (both do `this.tags = new Tags(tags)`),
separately from the `Tag`/`TagName`/`TagValue` trio.
