---
name: whydah-typelib-regex-pattern-catalog-unicode-gotchas
description: The ~25 named regex patterns in Validator.java (DEFAULT_EMAIL_PATTERN, FULL_EMAIL_PATTERN2, DEFAULT_SENSIBLE_PERSON_NAME, etc.) and Patterns.java have inconsistent, independently-patched Unicode/Nordic character coverage, and four of them contain a stray literal em-dash. Use this when adding or editing any DEFAULT_*/FULL_EMAIL_PATTERN* constant in Validator.java, when a bug report says a name/email/role with ä, ö, ü, ć, ñ or a Nordic letter is being rejected, or before copying one of these patterns into a new value-object class.
---

# Whydah-TypeLib regex pattern catalog and Unicode gotchas

All validation regexes live as `public static final String DEFAULT_*` / `FULL_EMAIL_PATTERN*`
constants in `src/main/java/net/whydah/sso/basehelpers/Validator.java` (lines ~64-155).
`Patterns.java` (`src/main/java/net/whydah/sso/user/helpers/Patterns.java`) is the separate,
unrelated Android `android.util.Patterns` source (copied in verbatim, see commit `308b894`) —
it supplies `Patterns.WEB_URL`/`DOMAIN_NAME`/`EMAIL_ADDRESS`, and only `WEB_URL.pattern()` is
actually reused, as `Validator.DEFAULT_URL_PATTERN` (line 74). Nothing else in `Patterns.java`
is wired into the DDD value objects.

## The four email patterns are NOT interchangeable

Four different email regexes exist, each picked by a different caller, with different
Unicode coverage:

| Constant | Line | Local part | Domain labels | Used by |
|---|---|---|---|---|
| `DEFAULT_EMAIL_PATTERN` | 64 | ASCII only | ASCII only | `RoleName.java:16`, `DefaultRoleNames.java:17` |
| `DEFAULT_EMAIL_WITH_PLUS_PATTERN` | 65 | `æøå` + `+` | `öøå` only (no `æ`, no `ä`/`ü`) | `UserName.java:18` |
| `FULL_EMAIL_PATTERN` | 66 | ASCII only | ASCII only | unused by any value object (dead) |
| `FULL_EMAIL_PATTERN2` | 67 | `æøå` | `öåø` only (no `æ`) | `Email.java:15` (the actual `Email` value object) |

So a Norwegian email local-part with `æ` passes in `Email`/`UserName` but is rejected by
`RoleName`/`DefaultRoleNames`, and a German/Finnish domain with `ä`/`ü` is rejected by **all
four** — there is no email pattern anywhere in the file that accepts a non-Nordic accented
domain label. `Email.java:16` has `DEFAULT_EMAIL_PATTERN` commented out as an alternate —
don't uncomment it without noticing it drops Unicode entirely.

`ValidatorTest.java` (`test_isValidTextInput_email`, lines ~53-59) only exercises
`DEFAULT_EMAIL_PATTERN` with plain ASCII addresses (`misterhuydo@gmail.com`,
`totto@totto.net`) — there is **no test anywhere** that feeds an accented email through any
of the four patterns, which is why regressions here keep shipping unnoticed.

## Four patterns contain a literal em-dash, not a hyphen

`DEFAULT_EMAIL_WITH_PLUS_PATTERN` (65), `FULL_EMAIL_PATTERN` (66) and `FULL_EMAIL_PATTERN2`
(67) all contain `...~—-]` inside a character class — that `—` is a literal U+2014 em-dash,
not a typo rendering of `-`. It sits right before a real trailing hyphen, so it doesn't break
the class (the em-dash is just an extra literal member), but it silently means **an em-dash is
a legal character in an email address** under these three patterns. This almost certainly
came from pasting in smart-typography text rather than a deliberate design choice — verify
with `grep -n 'U+2014\|—' Validator.java` or `python3 -c "print(hex(ord(ch)))"` over the
line before assuming any `-`-adjacent character in these three patterns is a plain hyphen.

## The \p{L}/\p{M} patchwork: four separate Sentinel auto-fixes, same root cause

`CHANGELOG.md` records four "Sentinel auto-fix" commits, all for the same underlying bug
class (Nordic/European letters rejected), landed as narrow one-pattern-at-a-time patches
rather than a systemic fix:

1. `e429e79` (fingerprint `a15857d5`) — initial PR #250 merge.
2. `63cad7c` (fingerprint `a17326e2`) — added `\p{L}` to `DEFAULT_SENSIBLE_ADDRESSLINE` and
   `\p{L}\p{M}` to `DEFAULT_SENSIBLE_ESCAPED_JSON`.
3. `eed04e7` (fingerprint `883d59d9`) — added `\p{L}\p{M}` to `DEFAULT_SENSIBLE_PERSON_NAME`.
4. `7871953` (fingerprint `6b53327b`, "Re-queue") — removed a **second, stricter, stacked**
   pattern check from `FirstName.validateInput`/`LastName.validateInput` that had no `\p{L}`
   at all (`DEFAULT_TEXT_WITH_LETTERS_NUMBERS_SPACE_HYPHEN_PLUS_UNDERSCORE`), and added a
   `sanitize()` step stripping invisible/bidi-control characters before validation.

Two things worth knowing before you touch any of this again:

- **`\p{L}` already matches every hardcoded Nordic/Latin letter in these constants.**
  `DEFAULT_SENSIBLE_PERSON_NAME` (line 154) is literally
  `"^[\\p{L}\\p{M}a-zæøåéćíúáäýóööôðüñA-ZÆØÅÑ]+..."` — the explicit `æøåéćíúáäýóööôðüñ` list
  (note `öö` even appears duplicated) is now 100% redundant with `\p{L}`. If a bug report says
  some *other* accented letter is rejected, the hardcoded list is not where to look — `\p{L}`
  already covers it. The real remaining gap is `\p{M}` (combining marks, for names typed as
  base-letter + separate combining diacritic, i.e. NFD-normalized input) and invisible/bidi
  format characters, neither of which `\p{L}` implies.
- **Only `DEFAULT_SENSIBLE_PERSON_NAME` and `DEFAULT_SENSIBLE_ESCAPED_JSON` got `\p{M}`.**
  Every other `\p{L}`-bearing constant (`DEFAULT_SENSIBLE_ADDRESSLINE`,
  `DEFAULT_SENSIBLE_APPLICATIONNAME`, `DEFAULT_TEXT_WITH_LETTERS_NUMBERS_HYPHEN_UNDERSCORE`,
  `DEFAULT_TEXT_NORWEGIAN`, `DEFAULT_SENSIBLE_USERNAME`, `DEFAULT_SENSIBLE_REFERENCE`,
  `DEFAULT_BASE_ID`, `DEFAULT_PASSWORD_STRING`, `DEFAULT_TEXT_WITH_LETTERS_NUMBERS_SPACE_HYPHEN`,
  etc., all in lines 128-146) has `\p{L}` but **not** `\p{M}` — an NFD-decomposed name with a
  combining diacritic will pass `FirstName`/`LastName` but can still fail `CompanyName`,
  `AddressLine2`, `ApplicationName`, or any other field that routes through one of those
  constants. This is the next shoe to drop, same bug class, different field.
- **`DEFAULT_SENSIBLE_ROLENAMES` (line 132, used only by `DefaultRoleNames.java:20,28`) has
  no `\p{L}` at all** — it's `"^[a-zæøåA-ZÆØÅ, 0-9\\-_\\,.]+$"`, hardcoded Nordic-only. A
  German/Polish/French accented character in a default role name will currently be rejected,
  and it never went through the `\p{L}` patching rounds the other constants got. Don't assume
  "person name" fixes cover role names.

## The invisible-character sanitize only exists in two classes

`FirstName.java` and `LastName.java` each define their own copy of
`INVISIBLE_FORMAT_CHARS = "[\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]"` (zero-width
spaces, bidi control characters, BOM) and strip it in a private `sanitize()` before the
superclass constructor runs (`super(sanitize(name), ...)`, from commit `7871953`). No other
`AbstractName` subclass (`CompanyName`, `AddressLine2`, `ApplicationName`, `RoleName`,
`UserName`, `Email`, ...) does this stripping — if one of those starts rejecting (or silently
accepting garbled) input with copy-pasted bidi marks, the fix pattern already exists in
`FirstName`/`LastName`, it just hasn't been generalized or pulled into `AbstractName` itself.

## Before editing any pattern here

1. `grep -rn "<CONSTANT_NAME>" src/main --include=*.java` to find every caller — the same
   logical check (e.g. "is this an email") is often spread across 2-4 different constants
   picked ad hoc per class, as shown above.
2. Check whether `\p{L}` is already present before adding more literal accented characters to
   a class — if it is, a rejected letter means the gap is `\p{M}`, length limits, or an
   allowed-punctuation set, not the letter range.
3. Add a test case with the specific failing string to `ValidatorTest.java` — none of the
   four email patterns, and none of `DEFAULT_SENSIBLE_ROLENAMES`, currently have Unicode
   coverage in tests, which is exactly how the four repeat incidents in `CHANGELOG.md` shipped
   unnoticed in the first place.
