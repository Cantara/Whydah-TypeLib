---
name: whydah-typelib-applicationtoken-mapping
description: Explains how ApplicationTokenMapper and ApplicationTokenXpathHelper parse application-side XML (ApplicationToken and ApplicationCredential) into ApplicationToken/ApplicationCredential objects, and where this diverges from the structurally similar UserToken mapping. Use when fixing a bug in application-token XML parsing/serialization, adding a field to ApplicationToken or ApplicationCredential, or when a change to UserTokenMapper/UserTokenXpathHelper is being mirrored onto the application side without checking whether the two actually match.
---

# ApplicationToken / ApplicationCredential XML mapping

Files involved (all under `src/main/java/net/whydah/sso/application/`):

- `mappers/ApplicationTokenMapper.java` — `toXML(ApplicationToken)` / `fromXml(String)` for `<applicationtoken>` XML, plus `fromApplicationCredentialXML(String)`.
- `helpers/ApplicationTokenXpathHelper.java` — the xpath expressions, for **both** `<applicationtoken>` and `<applicationcredential>` XML.
- `mappers/ApplicationCredentialMapper.java` — the *separate*, full `toXML`/`fromXml` for `<applicationcredential>` → `ApplicationCredential`.
- `types/ApplicationToken.java`, `types/ApplicationCredential.java`, `types/ApplicationSecurity.java`.

## Two independent parsers read `<applicationcredential>` XML — they are not the same code path

This is the trap a developer hits most often on this class hierarchy: there are **two** separate pieces of code that parse `<applicationcredential>` XML, built for different destination types, with different xpath syntax and different fallback logic. Fixing one does not fix the other.

1. **`ApplicationCredentialMapper.extractApplicationCredential`** — builds a full `ApplicationCredential` (id, name, secret, url, minimumsecuritylevel, DEFCON). Uses `XpathHelper.findValue("//applicationID")` (double-slash, searches anywhere in the doc, throws `XPathExpressionException` on compile failure) with a legacy fallback to `//appid` only `if (!ApplicationId.isValid(applicationId))`.
2. **`ApplicationTokenXpathHelper.getApplicationIDFromApplicationCredential`** (and the sibling `getApplicationNameFromApplicationCredential` / `getApplicationSecretFromApplicationCredential`) — called only from `ApplicationTokenMapper.fromApplicationCredentialXML`, which builds an `ApplicationToken`, *not* an `ApplicationCredential`. Uses `findNullableValue("/applicationcredential/*/applicationID[1]")` (anchored path with a `*` wildcard for the `<params>` wrapper element, never throws) with its own legacy fallback to `/applicationcredential/appid[1]`.

`ApplicationTokenMapper.fromApplicationCredentialXML` only pulls three fields off the credential XML (id, name, secret) and then fabricates everything else on the `ApplicationToken`:

```java
appToken.setExpires(String.valueOf(System.currentTimeMillis() + 100));
appToken.setApplicationTokenId(appToken.getMD5hash(appToken.getApplicationID() + appToken.getExpires()));
```

i.e. the token's "expiry" is `now + 100ms` and its token ID is an MD5 hash of `applicationID + expires` computed at call time — it is not read from any XML field. If a test or caller expects this to round-trip a stable token ID, it won't.

**Gotcha — dead/misleading logging:** `getApplicationIDFromApplicationCredential` calls `log.warn("Old appid fallback for applicationID")` *unconditionally*, outside the `if (!ApplicationId.isValid(...))` block. It logs the "fallback" warning on every single call, even when the modern `applicationID` element was found cleanly and no fallback happened. Don't use this log line to diagnose whether legacy `<appid>` XML is actually in play — it's always printed.

## `<applicationtoken>` field xpaths all use a `*` wildcard, unlike `<applicationcredential>`'s `//`

`ApplicationTokenXpathHelper`'s token-side methods (`getApplicationTokenIDFromApplicationToken`, `getApplicationIDFromApplicationToken`, `getApplicationNameFromApplicationToken`, `getApplicationExpiresFromApplicationToken`, `getApplicationTagsFromApplicationToken`) all use the shape:

```
/applicationtoken/*/applicationid[1]
```

The `*` matches the `<params>` wrapper that `ApplicationTokenMapper.toXML` always emits (`<applicationtoken><params>...</params><Url .../></applicationtoken>`). If you add a new field to the `<applicationtoken>` XML and put it *outside* `<params>` (e.g. as a sibling of `<Url>`), this xpath shape will not find it — you'd need `/applicationtoken/newfield[1]` instead, matching how `<Url>` itself has no helper at all (it's a template string assembled in `toXML`, not parsed back out by anything).

## `toXML(ApplicationToken)` silently drops `applicationSecret`

`ApplicationTokenMapper.toXML` emits `applicationtokenID`, `applicationid`, `applicationname`, `applicationtags`, `expires` — **it never writes `applicationSecret`**. `ApplicationToken`'s field default is `new ApplicationSecret(UUID.randomUUID().toString())` (a fresh random value per instance, not null/empty), and `extractApplicationToken` (the `fromXml` path) never calls `setApplicationSecret(...)`. So:

- `fromXml(toXML(token))` does **not** round-trip the secret — the result has a brand-new random secret, different on every call, not the original.
- Only `fromApplicationCredentialXML` ever sets a real `applicationSecret` on an `ApplicationToken` (via `ApplicationTokenXpathHelper.getApplicationSecretFromApplicationCredential`), and even then it's lost again the moment that token is serialized with `toXML`.

If you're debugging "why is my application token's secret wrong/random after a round trip," this is why — it's working as coded, not an XML-escaping bug.

## Contrast with `UserTokenXpathHelper` — don't assume the same shape

`UserTokenXpathHelper` (the `UserToken` parallel, in `net.whydah.sso.user.helpers`) uses flat, unwrapped paths with no `*` wildcard — `/usertoken/firstname`, `/usertoken/uid`, `/usertoken/@id` — and its legacy-fallback pattern is a **casing** fallback checked per-call (`firstname` then `firstName`, `cellphone` then `cellPhone`, etc.), always as an explicit `if (value == null || value.isEmpty())` check before trying the alternate. `ApplicationTokenXpathHelper`'s fallback, by contrast, is a **structural** fallback (new nested `applicationID` under `<params>` vs. old flat `<appid>`) gated by the DDD value object's `isValid(...)` rather than null/empty-checking the raw string. Porting a fix from one helper to the other by pattern-matching the code shape will produce the wrong fallback condition.

## Validation on parsed values happens in the DDD value objects, not in the mapper

`ApplicationId` (`ddd/model/application/ApplicationId.java`) requires length 2–36 (`super(id, 2, 36)`, with an inline comment noting "test fails when minLength=3"). `ApplicationSecret` (`ddd/model/application/ApplicationSecret.java`) requires length 8–80 *and* matches `Validator.DEFAULT_PASSWORD_STRING`. Both expose a static `isValid(String)` that just try/catches the constructor. `ApplicationTokenXpathHelper` and `ApplicationCredentialMapper` both lean on these `isValid()` checks to decide whether to use the legacy-field fallback — if you change either value object's validation rule, you change which XML shape the parsers think they're looking at, on both of the two independent parse paths described above.
