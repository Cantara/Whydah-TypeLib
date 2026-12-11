---
name: whydah-typelib-usertoken-xml-json-mapping
description: Covers UserTokenMapper's four parse paths (fromUserTokenXml, fromUserAggregateXml, fromJson, fromUserIdentityJson/fromUserAggregateJson), its isSane() XML-injection guard, and UserTokenXpathHelper's dual-tag-name lookups. Use when debugging why a UserToken round-trip drops or nulls a field, why fromUserTokenXml returns null for XML that looks well-formed, or why fromJson returns null for a token missing one optional JSON key.
---

# UserTokenMapper XML/JSON mapping

`net.whydah.sso.user.mappers.UserTokenMapper` (436 lines) is the mapper for `UserToken`
(`net.whydah.sso.user.types.UserToken`). It has four independent "from" paths and they do
NOT share field-extraction logic — know which one you're debugging.

## The four parse paths differ in strictness

- **`fromUserTokenXml(String)`** — the main XML path. Parses `<usertoken>` XML. Calls
  `isSane()` first (see below); returns `null` (just logged) if that fails. For most fields
  it goes through `UserTokenXpathHelper` (which tries both casing variants, see below), but
  `uid`, `email`, `tokenId` (`@id`), `timestamp`, `defcon`, `lifespan`, `issuer`,
  `embeddedPublicKey`, `encryptedSignature` are read with plain
  `xPath.evaluate("/usertoken/X", ...)` directly in the mapper — only ONE casing is
  recognized for those fields, unlike the helper-backed fields below.
- **`fromUserAggregateXml(String)`** — parses a *different* XML shape, root `<whydahuser>`
  with `<identity>` and `<applications>/<application>` (this is the UserIdentityBackend /
  UserAdminService aggregate shape, not a usertoken). Note it still evaluates
  `"/usertoken/DEFCON"` against the `whydahuser` doc (line ~159) — that xpath never matches
  this root, so `defcon` is always `""` here. That's not a bug you'll see though: `UserToken.setDefcon("")`
  falls through to `DEFCON.DEFCON5` whenever the field isn't a valid `DEFCON` enum value, so
  `getDefcon()` ends up as `DEFCON5` by accident, not by the xpath working.
- **`fromJson(String)`** — parses the flat JSON shape (`uid`, `username`, `firstname`,
  `lastname`, `email`, `cellphone`, `personref`, `timestamp`, `lifespan`, `issuer`,
  `securitylevel`, `DEFCON`, `roles`). **All-or-nothing beyond `uid`**: `uid` is read in its
  own try/catch (missing `uid` just logs a warning), but every other field is read with
  `JsonPathHelper.getStringFromJsonpathExpression`, which throws `PathNotFoundException` if
  the key is absent. That whole block is in one try/catch, so a single missing optional key
  (e.g. no `"DEFCON"` in the payload) aborts the entire method and returns `null` for the
  whole token — not a partially-populated one.
- **`fromUserIdentityJson` / `fromUserAggregateJson`** — thin wrappers around
  `parseUserIdentityJson`/`parseUserAggregateJson` that always stamp a fresh
  `UUID` token id, current-time timestamp, `securityLevel="0"`, and `DEFCON.DEFCON5`. These
  ignore any identity/defcon info that might be in the source JSON — by design, since the
  source is a UserIdentity/UserAggregate, not an existing token.

## `isSane()` is a blacklist filter, not an XML-schema check

```java
public static boolean isSane(String inputString) {
    return Validator.isValidXml(inputString);
}
```

`Validator.isValidXml` (in `net.whydah.sso.basehelpers.Validator`) does two things:
1. Runs `sanitizeXml(input)` and rejects if sanitizing *changed the string's length at all*
   (i.e. any invalid XML char, or any of the blacklisted substrings below, was present).
   `sanitizeXml` strips: non-XML-legal chars (per the XML 1.0 charset spec), `<script>...</script>`,
   any `<...javascript:...>...</...>`, any `<... on*...>...</...>` (inline event handlers),
   the literal strings `alert`, `prompt`, `confirm`, `ENTITY`, `DOCTYPE`/`doctype`, `%00`/`\0`,
   and the URL-encoded fragments `%3c%2fnoscript%3e` / `%2fscript%3e` — case-insensitively.
   It also tries `URLDecoder.decode` first, to catch percent-encoded evasions.
2. Then just checks `inputString.trim().startsWith("<")`. The commented-out
   `XML_PATTERN_STR` regex (`<(\S+?)(.*?)>(.*?)</\1>`) is built and matched but its result is
   **never checked** (`// TODO revisit this to make it work // return matcher.matches();`) —
   so `isSane` does NOT verify well-formedness or tag balance, only "no blacklisted content"
   + "starts with `<`".

Practical consequence: a legitimately-containing word like a username of `"alerted"` or a
role name containing `"DOCTYPE"` as a literal substring will make `isSane` reject the whole
token, because `sanitizeXml` strips the substring regardless of XML context. If
`fromUserTokenXml` mysteriously returns `null` for XML that parses fine by eye, check for
these substrings before suspecting the XML parser.

## `UserTokenXpathHelper` dual-casing fallbacks

`net.whydah.sso.user.helpers.UserTokenXpathHelper` wraps `XpathHelper` and, for several
fields, tries the lowercase tag first and falls back to the camelCase variant (handles two
generations of the XML format):

| Getter | Tries first | Falls back to |
|---|---|---|
| `getFirstName` | `/usertoken/firstname` | `/usertoken/firstName` |
| `getLastName` | `/usertoken/lastname` | `/usertoken/lastName` |
| `getUserName` | `/usertoken/username` | `/usertoken/userName` |
| `getPhoneNumber` | `/usertoken/cellphone` | `/usertoken/cellPhone` |
| `getPersonref` | `/usertoken/personRef` | `/usertoken/personref` (reversed order!) |
| `getSecurityLevelAsString` | `/usertoken/securitylevel` | `/usertoken/securityLevel` |
| `getLastSeen` | `/usertoken/lastseen` | `/usertoken/lastSeen` |

Fields `uid`, `email`, token `@id`, `timestamp`, `DEFCON`, `lifespan`, `issuer` get **no**
such fallback in `fromUserTokenXml` (they're read via plain `xPath.evaluate`, not via the
helper) — if an older or external producer emits e.g. `<Email>` instead of `<email>`, that
field will silently come back empty, while `firstname`/`lastname`/etc. would have survived
the same casing mismatch.

`getLifespan`/`getTimestamp` on the helper (returning `Long`, not `String`) have no
null-guard: they call `Long.parseLong(x.findNullableValue(...))` directly, so a token
missing `<lifespan>` or `<timestamp>` throws `NumberFormatException` from those two specific
helper methods (the mapper's own inline xpath reads of the same fields don't have this
problem, since they just assign the empty/`null` string).

## UserToken setters can silently null a field you just set

When wiring a freshly-mapped `UserToken`, two setters validate and silently drop invalid
input rather than throwing:

- `setEmail(String email)` only assigns if `Email.isValid(email)` — an invalid or malformed
  email leaves the field `null`, so `getEmail()` returns `null`, not the invalid string.
- `setLifespan(String lifespan)` wraps `new UserTokenLifespan(lifespan)` in a try/catch that
  swallows the exception — an unparsable lifespan leaves the previous value (the constructor
  default of now+6 months) in place rather than erroring.
- `setDefcon(String defcon)` only assigns if the value is a valid `DEFCON` enum name;
  otherwise it defaults to `DEFCON5` the first time (or leaves the prior value afterward).

If a round-tripped token is missing a field you're sure you put into the XML/JSON, check
these setters before assuming the mapper's extraction is at fault — the extraction may be
correct and the setter is the one discarding it.

## `toXML`/`toJson` are hand-built strings, not escaped

`UserTokenMapper.toXML` and `.toJson` build output via plain string concatenation
(`"<uid>" + userToken.getUid() + "</uid>"`, etc.) with no XML/JSON escaping of field values.
A name or role value containing `<`, `&`, `"`, or `}` will produce XML/JSON that
`fromUserTokenXml`/`fromJson` (or `isSane`) may then reject or mis-parse on the way back in —
this is a real asymmetry between the lenient writer and the stricter reader, not a
hypothetical concern given `isSane`'s blacklist above.
