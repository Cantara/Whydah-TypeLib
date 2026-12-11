---
name: whydah-typelib-xpath-jsonpath-base-utilities
description: Covers the low-level net.whydah.sso.basehelpers.XpathHelper and JsonPathHelper classes that every type-specific *XpathHelper/*JsonpathHelper (ApplicationXpathHelper, UserXpathHelper, UserRoleJsonPathHelper, etc.) wraps — their silent-failure vs throwing method pairs, per-call re-parsing cost, and which JsonPathHelper methods are actually unused dead weight. Use when deciding whether to call a base helper directly instead of a type-specific wrapper, when a field extraction silently returns null/empty instead of throwing, or when adding a new *XpathHelper/*JsonpathHelper class and unsure which base method to build on.
---

# XpathHelper / JsonPathHelper base utilities

`net.whydah.sso.basehelpers.XpathHelper` and `net.whydah.sso.basehelpers.JsonPathHelper` are
the only two classes that actually touch `javax.xml.xpath` / Jayway JsonPath. Every
type-specific helper (`ApplicationXpathHelper`, `ApplicationTokenXpathHelper`,
`ApplicationJsonpathHelper`, `UserXpathHelper`, `UserTokenXpathHelper`,
`UserAggregateXpathHelper`, `UserRoleXpathHelper`, `UserRoleJsonPathHelper`) and most mappers
(`UserTokenMapper`, `UserAggregateMapper`, `UserCredentialMapper`, `UserIdentityMapper`,
`UserRoleMapper`, `ApplicationCredentialMapper`) go through one of these two classes rather
than touching `XPath`/`JsonPath` themselves. If you're adding a new field extraction, build it
on these, the same way the existing wrappers do — don't call `javax.xml.xpath` or
`com.jayway.jsonpath.JsonPath` directly.

## XpathHelper: parse-once-per-instance, two parallel method families

`XpathHelper(String xmlString)` parses eagerly in the constructor and never throws — any
failure (null/empty input, `Validator.isValidXml` rejecting it, a `DocumentBuilder`/parse
exception) is logged and leaves `doc = null` internally. There is no way to see *why* parsing
failed from the instance; only `isValid()` tells you *that* it failed.

Every lookup method checks `isValid()` first and returns `null` on an invalid doc — including
the "throwing" family:

```java
public Object findValue(String expression, QName type) throws XPathExpressionException {
    if(!isValid()){
        return null;              // NOT an exception — same as the nullable variant
    }
    ...
}
```

So `findValue`'s declared `XPathExpressionException` only fires for a malformed *expression*
against a *valid* document — never for bad/empty input XML. A `catch
(XPathExpressionException e)` around `findValue` (as in `ApplicationXpathHelper.
getAppTokenIdFromAppToken`) will never see the "input XML was garbage" case; that case
returns `null` silently through the same path as success-with-no-match.

Two string-returning overloads are what nearly everything calls:
- `findValue(String expression)` → throws, used by `ApplicationXpathHelper.
  getAppTokenIdFromAppToken` / `getExpiresFromAppTokenXml`.
- `findNullableValue(String expression)` → never throws, used by almost everything else
  (`UserXpathHelper`, `UserTokenXpathHelper`, `UserRoleXpathHelper`, `UserAggregateXpathHelper`
  all use this one almost exclusively).

The `QName`-typed overloads (`findValue`/`findNullableValue(expression, QName type)`) exist so
callers could ask for `XPathConstants.NODESET`/`NUMBER`/etc., but nothing in `src/main` actually
calls them with anything other than the String convenience wrappers — `grep -rn
"XPathConstants" src/main` only turns up inside `XpathHelper.java` itself. If you need a
non-String XPath result today, you'd be the first caller of that overload.

**Re-parses on every call, by convention.** `XpathHelper` has no caching across instances, and
most wrapper methods construct a *fresh* `new XpathHelper(xml)` per field:

```java
// UserXpathHelper.getUserTokenId / getUserIdFromUserTokenXml / getRoleNamesFromUserToken:
// each is its own `new XpathHelper(userTokenXml)...` — 3 calls = 3 parses of the same XML
```

A few methods instead hold one instance across multiple lookups (`UserXpathHelper.
getRealNameFromUserTokenXml` builds one `XpathHelper x` and calls `x.findNullableValue(...)`
twice for firstname/lastname). If you're extracting more than one field from the same XML
string, prefer the single-instance pattern — it's already established in the codebase, just
not applied consistently.

**No injection escaping at this layer.** `XpathHelper` does not sanitize or escape the
expression string. Callers that interpolate untrusted values into the XPath expression build
the string themselves, e.g. `UserXpathHelper.hasRoleFromUserToken`:

```java
String expression = "count(/usertoken/application[@ID='"+applicationId+"']/role[@name='"+roleName+"'])";
```

`net.whydah.sso.basehelpers.Validator` documents the OWASP XPath-injection pattern in a long
comment block (`DEFAULT_INVALID_CHARACTERS_FOR_XPATH_INJECTION`), but that validation is
opt-in and happens (if at all) in the caller/mapper before the string reaches `XpathHelper` —
`XpathHelper` itself has no awareness of it. Don't assume passing a value through
`XpathHelper` is itself a sanitization step.

## JsonPathHelper: 8 static methods, inconsistent casing, 3 are dead code

All methods are `static`, no shared parsed-document state (each call re-parses the JSON string
via `Configuration.defaultConfiguration().jsonProvider().parse(jsonString)` or
`JsonPath.parse(jsonString)`). Method names mix `Jsonpath`/`JsonPath` casing inconsistently —
`findJsonpathList` vs `findJsonPathValue` vs `getStringFromJsonpathExpression` — which makes
grepping/autocomplete unreliable; check both casings when searching for call sites.

Verified by grepping `src/` for each method (counts exclude the definition file itself):

| Method | Error behavior | Used elsewhere in repo |
|---|---|---|
| `findJsonpathList` | catches **all** `Exception`, logs `warn`, returns `null` (the declared `throws PathNotFoundException` never actually escapes — it's swallowed internally) | yes (4 files) |
| `findJsonPathValue` | no try/catch — `PathNotFoundException` propagates | yes (3 files) |
| `findJsonPathNullableValue` | catches only `PathNotFoundException`, returns `null`; delegates to `findJsonPathValue` | yes (1 file) |
| `getStringFromJsonpathExpression` | no try/catch; also risks `ClassCastException` if the expression resolves to non-`String` (assigns `JsonPath.read(...)` straight into a `String` local) | yes (4 files) |
| `getJsonArrayFromJsonpathExpression` | no try/catch | yes (6 files) |
| `getStringArrayFromJsonpathExpression` | no try/catch; does fragile manual string surgery (see below) | **no callers outside this class** |
| `getStringFromJsonpathArrayExpression` | no try/catch | **no callers outside this class** |
| `getJsonObjectFromJsonpathExpression` | no try/catch, returns raw `LinkedHashMap` | **no callers outside this class** |

The three with zero outside callers are genuinely unused — confirmed via `grep -rl
<methodname> --include=*.java src` returning only `JsonPathHelper.java` itself. Don't treat
their existence as evidence of a supported pattern; new code should follow
`findJsonpathList` / `findJsonPathNullableValue` / `getJsonArrayFromJsonpathExpression`
instead, which is what the active type-specific helpers actually do.

`getStringArrayFromJsonpathExpression`'s string surgery, for reference (this exact approach is
*re-implemented* separately and slightly differently in
`ApplicationJsonpathHelper.getApplicationsFromApplicationsJson` rather than calling this base
method — another sign this base method isn't the established path):

```java
String resArray = JsonPath.read(document, expression);
String resString = resArray.toString().substring(1, resArray.toString().lastIndexOf("]") - 1);
resString = resString.replace("},{", " ,");
String[] array = resString.split(" ");
```

This breaks on any JSON value containing a literal space or a literal `"},{"` substring — it's
string-splitting a `toString()`-rendered array, not actually walking JSON structure. If you
need an array-of-objects flattened to strings, `getJsonArrayFromJsonpathExpression` (returning
a `net.minidev.json.JSONArray`) is the method the live callers actually use; don't reach for
the two zero-caller "array" methods above, their names (`getStringArrayFromJsonpathExpression`
vs `getStringFromJsonpathArrayExpression`) are easy to confuse with each other and with
`getJsonArrayFromJsonpathExpression`.

## Picking a base method

- Extracting **one optional XML field, want `null` on any failure**: `new
  XpathHelper(xml).findNullableValue(expr)` — the dominant pattern.
- Extracting **several fields from the same XML**: hold one `XpathHelper` instance, call
  `findNullableValue` repeatedly on it (saves re-parsing; see `UserXpathHelper.
  getRealNameFromUserTokenXml`).
- Extracting **one JSON field, want `null` if absent**: `JsonPathHelper.
  findJsonPathNullableValue`.
- Extracting **a JSON list**: `JsonPathHelper.findJsonpathList` (swallows all exceptions to
  `null`) if you want silence, or `getJsonArrayFromJsonpathExpression` (lets
  `PathNotFoundException` propagate) if the caller should handle absence explicitly — both are
  live patterns, pick based on whether the field is expected to be optional.
- Avoid `getStringArrayFromJsonpathExpression`, `getStringFromJsonpathArrayExpression`,
  `getJsonObjectFromJsonpathExpression` — unused elsewhere, and the first does fragile string
  surgery rather than real JSON traversal.
