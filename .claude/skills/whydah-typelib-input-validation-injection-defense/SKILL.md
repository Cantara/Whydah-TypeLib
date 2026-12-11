---
name: whydah-typelib-input-validation-injection-defense
description: The internals of net.whydah.sso.basehelpers.Validator (474 lines) — its isValidTextInput/isValidXMLInput/isValidJsonInput overload families, the XPath- and NoSQL-injection character blocklists, and the jsoup Safelist-based HTML/XML sanitization. Use this when calling, extending, or debugging Validator directly (not through AssertionConcern's wrappers), when a value seems to fail or pass validation for a non-obvious reason, or when deciding which Validator overload actually enforces what you think it enforces.
---

# Whydah-TypeLib Validator internals

`src/main/java/net/whydah/sso/basehelpers/Validator.java` is the single utility class behind
every `assertArgumentWithSafe*` call in `AssertionConcern` (see the
`whydah-typelib-ddd-value-object-pattern` skill for that calling layer). This skill is about
what `Validator` itself actually does — several of its methods don't do what their names imply.

## The three `isValid*Input` overload families don't behave the same way

All three take `(text, minLength, maxLength, ...)` and look parallel, but only
`isValidTextInput` and `isValidJsonInput` pre-process the string before the length check:

```java
text = text.replaceAll("&(?!.{2,4};)", "&amp;");
text = text.trim();
```

- `isValidTextInput` (line 176) and `isValidJsonInput` (line 228) both trim and
  ampersand-escape *before* checking `text.length() < minLength || text.length() > maxLength`.
- `isValidXMLInput` (line 275) does **neither** — it checks length against the raw, untrimmed
  string. A value with leading/trailing whitespace can pass length bounds as XML input but fail
  (or behave differently) as text/JSON input, purely because of this inconsistency.

The `&`→`&amp;` escape exists only so jsoup's `clean()` doesn't itself mangle a bare `&` later in
`isValidTextInput`'s HTML check — but `isValidJsonInput` carries the same escape+trim step
despite never calling into jsoup at all. It's vestigial there; its only real effect for JSON is
that the length check runs on the trimmed/escaped string, not the original.

## `isValidTextInput`'s HTML check is pass/fail, not sanitize-and-continue

The 7-arg canonical overload (line 176) ends with:

```java
if (isValidHtml(text, htmlPolicy)) { // allow HTML tags
    return true;
} else {
    ...
    return false;
}
```

`isValidHtml` (line 354) is a strict equality check, not a sanitizer:

```java
public static boolean isValidHtml(String inputString, Safelist htmlPolicy) {
    if (inputString == null || inputString.length() != sanitizeHtml(inputString, htmlPolicy).length()) {
        return false;
    }
    return true;
}
```

It runs `Jsoup.clean(inputString, htmlPolicy)` and compares *lengths*, not content, against the
original. Any character jsoup would strip or re-encode under the given `Safelist` makes the
whole input invalid — the method never returns the cleaned string for use. This means:

- Of the three convenience overloads that drop the trailing params —
  `isValidTextInput(text,min,max,pattern,invalidChars)` (line 318),
  `(text,min,max,pattern)` (line 323), `(text,min,max)` (line 329) — **all three hardcode
  `Safelist.none()`**, i.e. *zero* HTML is tolerated. Any `<`, unescaped `&`, or jsoup-normalized
  entity makes these fail. To allow any HTML at all you must call the 7-arg overload directly
  with an explicit `Safelist` (e.g. `Safelist.relaxed()`, as `AbstractName` does for
  `<html>...</html>`-wrapped input) — there is no shortcut overload for that.
- A length-equality check can also false-positive-pass unsafe-looking input that jsoup happens
  to re-encode to the same length, and false-positive-fail a benign value that merely contains a
  lone `&` jsoup would normally fix up (hence the pre-escape step above) or a character jsoup
  reorders/re-escapes to a different length.

Separately, `sanitize(value)` (line 398) and `sanitizeHtml(value, policy)` (line 402) *do*
return the cleaned string — use these when you want the scrubbed value, not a boolean.

## XPath/NoSQL blocklists are opt-in flags, not always-on

```java
public static final String[] DEFAULT_INVALID_CHARACTERS_FOR_XPATH_INJECTION =
    {"(", ")", "=", "'", "[", "]", ":", ",", "*", "/", " "};
public static final String[] DEFAULT_INVALID_CHARACTERS_FOR_NOSQL_API_ATTACK =
    {"'", "\"", "\\", ";", "{", "}", "$"};
```

- The XPath list is only enforced when the caller passes `xpathInjectionCheck=true` into the
  7-arg `isValidTextInput`/`isValidJsonInput`/`isValidXMLInput` overloads — none of the shorter
  convenience overloads enable it. It includes a bare space, so enabling it on any multi-word
  field (names, addresses) will reject all of them.
- `DEFAULT_INVALID_CHARACTERS_FOR_NOSQL_API_ATTACK` is defined but **nothing in this class ever
  passes it** as the `invalidChars` argument anywhere in `Validator.java` or `AssertionConcern`.
  It's only usable if a caller explicitly does
  `Validator.isValidTextInput(text, min, max, pattern, Validator.DEFAULT_INVALID_CHARACTERS_FOR_NOSQL_API_ATTACK)`
  themselves — don't assume NoSQL-injection characters are blocked anywhere by default.
- Both lists are consumed by `containsInvalidCharacters(value, invalidChars)` (line 161), which
  uses throw/catch of a locally-created `AssertionError` as control flow (no stack trace, caught
  immediately) rather than a plain loop-and-return — functionally fine, but don't mistake the
  `catch(AssertionError e){}` block for swallowing a *real* assertion failure elsewhere. It also
  has no null-check on `value`; a `null` here throws `NullPointerException` from `toCharArray()`,
  not a logged validation failure — only safe because every `isValid*Input` caller already
  null-checks `text` first.

## `isValidXml`, `isValidURL`, and `isValidXMLInput` validate far less than their names suggest

- `isValidXml(String)` (line 365) builds an XML tag-matching `Pattern`/`Matcher`
  (`XML_PATTERN_STR = "<(\\S+?)(.*?)>(.*?)</\\1>"`) but **discards the match result** — there's
  a literal `// TODO revisit this to make it work // return matcher.matches();` comment at the
  call site. The method actually just returns `true` whenever the trimmed input starts with
  `"<"` and `sanitizeXml(input)` didn't change its length. It is not a well-formedness check;
  malformed XML that starts with `<` and contains no XML-invalid characters passes.
- `isValidURL(String)` (line 386) doesn't look at `Validator.DEFAULT_URL_PATTERN` (the
  Android-derived URL regex defined at line 74) at all — it just re-runs the same
  `sanitizeXml`-length-unchanged check as `isValidXml`, without even requiring a leading `<`.
  Real URL-shape validation in this codebase happens separately: `AbstractUrl.validateInput`
  calls `Validator.isValidURL(input)` for the XSS/XML-char scrub *and then separately* does
  `assertArgumentWithAPattern(input, Validator.DEFAULT_URL_PATTERN, ...)` for the actual format
  check. If you call `isValidURL` on its own expecting format validation, you won't get it.
- `isValidXMLInput`'s own XML-shape check (line 306, `return isValidXml(text)`) inherits all of
  the above — it is bounds/pattern/blocklist checking plus the same non-well-formedness-checking
  `isValidXml`, not a schema or parser-based validation. For real structural XML validation, see
  `XpathHelper` (`net.whydah.sso.basehelpers.XpathHelper`), which calls
  `Validator.isValidXml()` only as a cheap pre-filter before actually parsing with
  `DocumentBuilderFactory` (and correctly disables `ACCESS_EXTERNAL_DTD`/`ACCESS_EXTERNAL_SCHEMA`
  there for XXE defense — that hardening lives in `XpathHelper`, not in `Validator`).

## `sanitizeXml` does blunt whole-string surgery, not tag-aware stripping

`sanitizeXml(String in, boolean tryDecoding)` (line 413):

1. If `tryDecoding`, URL-decodes the input first ("always avoid encoding evading") — if
   `URLDecoder.decode` throws (malformed percent-encoding), the exception is swallowed via
   `e.printStackTrace()` (not `log.error`, unlike everywhere else in this class) and the
   *original, un-decoded* string is used silently.
2. Strips characters outside the XML 1.0 valid charset (`\u0009\u000A\u000D -퟿...`).
3. Then runs a fixed chain of `replaceAll` calls that strip/blank, case-insensitively where
   noted: `%3C%2Fnoscript%3E`, `%2Fscript%3E`, `<script...>...</script...>`,
   `<...javascript:...>...</...>`, `<...\s+on...>...</...>` (event-handler-attribute tags),
   plus **literal substring removal, anywhere in the text, of**: `alert`, `prompt`, `confirm`,
   `ENTITY`, `DOCTYPE`, `doctype`, `%00`, and the NUL byte.

Two concrete gotchas worth knowing before relying on this for defense or for data fidelity:

- The word-stripping is not scoped to tags or scripts — legitimate business text containing
  "alert" (e.g. "set up a fraud **alert**"), "confirm" ("please **confirm** your email"), or
  "prompt" gets that substring silently deleted, not escaped. This is a data-corruption risk for
  any `AbstractJSON`/`AbstractName`-derived field whose `validateInput` routes through the XML
  branch (content starting with `<?xml`) or anything calling `sanitizeXml` directly.
- The `<script...>...</script...>` / `<...javascript:...>...</...>` regexes require both an
  opening *and* a matching closing tag to match. An unterminated or self-closing injection
  payload (e.g. `<script src=//evil.js>` with no `</script>`) is not removed by these patterns —
  `<` and `>` are themselves valid XML characters, so step 2 won't strip them either. Don't treat
  `sanitizeXml`/`isValidXml`/`isValidURL` as a complete XSS filter on their own.

## Quick reference: which overload actually enables which check

| Call | HTML allowed? | XPath blocklist? | Explicit invalidChars? |
|---|---|---|---|
| `isValidTextInput(text, min, max)` | No (`Safelist.none()`) | No | No |
| `isValidTextInput(text, min, max, pattern)` | No | No | No |
| `isValidTextInput(text, min, max, pattern, invalidChars)` | No | No | Yes, whatever you pass |
| `isValidTextInput(text, min, max, pattern, invalidChars, xpathCheck, htmlPolicy)` | Per `htmlPolicy` | Per `xpathCheck` | Yes |
| `isValidJsonInput(text, min, max)` | n/a | No | No — defaults to pattern `DEFAULT_SENSIBLE_ESCAPED_JSON` (a char-class allowlist, **not** a JSON parser) |
| `isValidXMLInput(text, min, max)` | n/a | No | No — delegates structural check to `isValidXml` (see above; not well-formedness) |

When auditing a call site, trace back to which overload is actually used — the short ones look
interchangeable but silently fix `Safelist.none()`/`xpathInjectionCheck=false`/no extra
blocklist, which is usually what's wanted but is easy to assume rather than confirm.
