---
name: whydah-typelib-useridentity-usercredential-mapping
description: Clarifies what UserIdentity, UserCredential, UserAggregate, and UserToken each actually hold and how their mappers convert between them (which formats each supports, and where a cast silently drops data). Use this when deciding which of these four `net.whydah.sso.user.types` classes to pass between Whydah components, when a UserCredentialMapper call silently returns a null password, or when debugging why a value returned as UserIdentity has more data than the type suggests.
---

# UserIdentity vs UserCredential vs UserAggregate vs UserToken

Whydah-TypeLib's `CLAUDE.md` calls these "canonical representations of users... serialized
and transmitted between Whydah components" but doesn't say how they differ. They answer four
different questions, and mixing them up (or trusting their declared static type) causes real
bugs in this codebase.

## The four types, by what they actually hold

All classes live in `src/main/java/net/whydah/sso/user/types/`, mappers in
`src/main/java/net/whydah/sso/user/mappers/`.

| Type | Holds | Does NOT hold | Class relationship |
|---|---|---|---|
| `UserIdentity` | `uid`, `username`, `firstName`, `lastName`, `personRef`, `email`, `cellPhone` | password, roles, token/session data | base class |
| `UserCredential` | `userName`, `password` only | everything else, including `uid` | standalone — does **not** extend `UserIdentity` |
| `UserAggregate` | everything `UserIdentity` has **+** `roleList` (`List<UserApplicationRoleEntry>`) | password, token/session data | `extends UserIdentity` |
| `UserToken` | its own copies of the identity fields **+** `userTokenId`, `timestamp`, `lastSeen`, `lifespan`, `issuer`, `securityLevel`, `defcon`, `encryptedSignature`, `embeddedPublicKey`, `roleList` | — | standalone — does **not** extend `UserIdentity`, despite duplicating its fields |

So: `UserIdentity` = the profile record. `UserCredential` = the login secret, kept
deliberately separate so it's never bundled with profile/role data. `UserAggregate` = identity
+ authorization (roles), no secret, no session. `UserToken` = the outcome of authenticating —
carries a signature (`encryptedSignature`/`embeddedPublicKey`), an expiry (`lifespan`), a
`securityLevel`/`defcon`, and is validated with
`UserTokenMapper.validateUserTokenMD5Signature(xml)`, not just parsed.

**Gotcha:** `UserAggregate extends UserIdentity` (so an aggregate *is* an identity, plus
roles), but `UserToken` does not extend anything in this hierarchy even though
`UserTokenMapper.fromUserAggregateXml`/`fromUserIdentityJson` build one from the same source
data. Don't assume you can treat a `UserToken` polymorphically with the other three.

## `UserCredential` is XML-only — there is no JSON path

`UserCredentialMapper` (`src/main/java/net/whydah/sso/user/mappers/UserCredentialMapper.java`)
has exactly three methods: `fromXml`, `toXML`, `toSafeXML`. Unlike the other three mappers,
there is no `fromJson`/`toJson` at all. If you're building a new integration and reach for
`UserCredentialMapper.fromJson(...)`, it doesn't exist — credentials travel as
`<usercredential><params><username>/<password></params></usercredential>` XML only.

`fromXml` reads exactly two XPath nodes:
```java
String password = (String) xPath.findNullableValue("/usercredential/params/password");
String userName = (String) xPath.findNullableValue("/usercredential/params/username");
```
and Base64-decodes `password` if `Base64Helper.isBase64(password)` says it looks encoded.

**Gotcha:** the test fixtures in `UserCredentialMapperTest` (`fbUserCredential`,
`netIqCredential`) show `<params>` blocks that carry `<fbId>`/`<netiqId>` instead of
`<password>` — i.e. federated-login credential shapes already exist as XML in this codebase.
`fromXml` doesn't read either field, so parsing one of those produces a `UserCredential` with
a non-null `userName` but a **silently null `password`**, not an exception. If you add support
for a new external-identity credential shape, you need to extend `fromXml` yourself — nothing
currently wires `fbId`/`netiqId` into the mapped object.

`toSafeXML` exists specifically so logging code can emit a credential without the password:
it hardcodes `<password>********</password>` instead of calling `Base64Helper` — use it (or
`UserCredential.toSafeXML()`, which just delegates to it) anywhere a credential might end up
in a log line.

## `UserIdentityMapper.fromJson` tries three shapes, and swallows every failure

```java
public static UserIdentity fromJson(String someUserIdentityJSON) {
    try { ... parseUserIdentityJson(...) ... } catch (Exception e) { }
    try { ... parseUserAggregateJson(...) ... } catch (Exception e) { }
    try { ... parseUserAggregateOldJson(...) ... } catch (Exception e) { }
    return null;
}
```
It first tries the nested `{"identity": {"uid":..., "username":...}}` shape
(`parseUserIdentityJson` → actually tries three sub-shapes itself: nested `$.identity.*`, then
flat `$.uid`/`$.username`, then flat-without-uid), falls back to the aggregate-with-`identity`
wrapper shape, then an even older flat `$..uid` JSONPath shape used nowhere else in this file.
All three swallow their own exceptions, so if your JSON matches none of them you get a bare
`null` back with **no log line indicating which of the three parse attempts ran or why they
failed** (contrast with `parseUserIdentityJson`, which does `log.error` on its final fallback).
When debugging an unexpected `null`, don't expect the log to tell you which shape was expected
— check the actual JSON against all three `$.identity.*` / `$.uid` / bare-field shapes by eye.

**Gotcha — type-widening on `fromUserAggregateJson`:** `UserIdentityMapper.fromUserAggregateJson`
calls `parseUserAggregateJson`, which internally constructs a full `UserAggregate` (with its
`roleList` populated from the JSON's `"roles"` array) — but the method's return type is
`UserIdentity`:
```java
public static UserIdentity fromUserAggregateJson(String userAggregateJson) {
    UserIdentity userIdentity = parseUserAggregateJson(userAggregateJson);  // actually a UserAggregate
    return userIdentity;
}
```
The object you get back genuinely has the roles — it's a real `UserAggregate` instance — but
the reference type hides `getRoleList()`. If you need the roles, call
`UserAggregateMapper.fromJson(...)` (or `fromUserIdentityJson`) instead, or downcast
explicitly; don't assume `UserIdentityMapper.fromUserAggregateJson` strips the roles — it just
hides them.

## `UserAggregateMapper` mirrors the same fallback-chain pattern

`UserAggregateMapper.fromJson` has the identical three-try/swallow structure as
`UserIdentityMapper.fromJson`, in a different order (current → identity-via-delegation → old),
and its `parseUserIdentityJson` literally calls back into
`UserIdentityMapper.parseUserIdentityJson(...)` and copies the fields into a new
`UserAggregate`. The `parseUserAggregateOldJson` variant here is explicitly `@Deprecated` and
has slightly different uid-extraction logic (checks for a comma in the raw JSONPath array
result) than `UserIdentityMapper`'s own `parseUserAggregateOldJson`, which is *not* marked
deprecated — the two classes have near-duplicate but not identical legacy parsers. Don't assume
fixing a parsing bug in one old-shape parser fixes the other.

## Practical rule of thumb

- Need to display or edit a profile → `UserIdentity`.
- Need to authenticate (verify a password) → `UserCredential`, XML in/out, never JSON.
- Need identity + what the user can do, no login/session concerns → `UserAggregate`.
- Need to represent an active, signed, expiring session → `UserToken`, and validate it with
  `UserTokenMapper.validateUserTokenMD5Signature` rather than trusting a bare parse.
