---
name: whydah-typelib-useraggregate-assembly
description: How UserAggregate (identity + full role list, consumed as the combined XML/JSON object downstream services like UIB authenticate against) is assembled from UserIdentity plus a separately-parsed roles array across UserAggregateMapper, UserIdentityMapper and UserAggregateXpathHelper — including three documented bugs in that assembly path (a hardcoded JSONPath typo that nulls out UserIdentityMapper.fromUserAggregateJson, a dropped role list / dropped cellPhone in UserAggregateMapper.fromXML, and the multi-"uid"-match bug behind the manual bypass in getFromJson). Use when writing or debugging code that builds, parses or round-trips a UserAggregate, or when roles/cellPhone/personRef come back empty or null from one of these paths but not another.
---

# UserAggregate assembly (identity + roles, two mappers)

`UserAggregate` (`src/main/java/net/whydah/sso/user/types/UserAggregate.java`) is just
`UserIdentity` (uid/username/firstName/lastName/personRef/email/cellPhone) plus one extra
field, `roleList` (`List<UserApplicationRoleEntry>`), with its own getter/setter. The field is
**never initialized** — a `new UserAggregate(...)` has `roleList == null` until something calls
`setRoleList(...)`. Both serializers iterate it directly with no null check:

```java
// UserAggregateMapper.toJson / toXML
for (UserApplicationRoleEntry role : userAggregate.getRoleList()) { ... }
```

So any code path that builds a `UserAggregate` but skips the roles step throws `NullPointerException`
the moment someone calls `toJson()`/`toXML()` on it. Always confirm `setRoleList()` was called
(even to an empty list) before serializing a hand-built `UserAggregate`.

## Two mappers do the assembly, not one

Both `UserAggregateMapper` (`src/main/java/net/whydah/sso/user/mappers/UserAggregateMapper.java`)
and `UserIdentityMapper` have their own **private** `parseUserAggregateJson`/`parseUserIdentityJson`
methods that each independently: extract the 7 identity fields, then separately pull `"roles"`
out of the raw JSON via `UserRoleMapper.fromJsonAsList(json.getAsString("roles"))` and
`setRoleList()` it onto the identity-derived object. The two implementations are not shared code
— they've drifted, see the bug below.

### `UserAggregateMapper.fromJson` fallback chain

```java
fromJson(json) ->
  1. parseUserAggregateJson(json)      // expects nested "$.identity.uid" etc.
  2. parseUserIdentityJson(json)       // delegates identity fields to UserIdentityMapper,
                                        //   then independently re-parses "roles" from json
  3. parseUserAggregateOldJson(json)   // @Deprecated, flat "$..uid" JsonPath (recursive)
```

All real-world fixtures in `UserAggregateMapperTest` (`testJSONFromUAWA`, `testUIBJson`,
`testBigRealWorldExample`) are **flat** (`{"uid":..., "username":..., "roles":[...]}`), not
nested under an `"identity"` key. For those, step 1's own internal try/catch fails on
`$.identity.username` (JsonPath not found), logs `"Error parsing userAggregateJSON ..."` via
`log.error`, and returns `null` — `parseUserAggregateJson` never actually throws out to
`fromJson`'s own (empty, unreachable in practice) catch block. `fromJson` then falls through to
step 2. In practice, the nested-`"identity"` shape in step 1 is dead code against real UIB
payloads; don't assume it's exercised just because it's first in the chain, and expect one
`log.error` line per flat-JSON call to `fromJson` as a (harmless) side effect.

### Verified bug: `UserIdentityMapper.fromUserAggregateJson` always returns `null`

`UserIdentityMapper.parseUserAggregateJson` (private, backs the public
`fromUserAggregateJson`) has a hardcoded JSONPath typo on the `cellPhone` line:

```java
// src/main/java/net/whydah/sso/user/mappers/UserIdentityMapper.java:127
String cellPhone = JsonPathHelper.getStringFromJsonpathExpression(
    userAggregateJSON, "userAggregateJSON,$.identity.cellPhone");   // <- not a valid JSONPath
```

`JsonPathHelper.getStringFromJsonpathExpression` calls `JsonPath.read(document, expression)`
with that literal string, which always throws, which is caught by the method's outer
`catch (Exception e)` — so **every call to `UserIdentityMapper.fromUserAggregateJson(...)`
returns `null`**, regardless of input, even for a well-formed nested `{"identity": {...},
"roles": [...]}` payload. `UserAggregateMapper`'s own `parseUserAggregateJson` does not have
this typo (line 127 there reads `"$.identity.cellPhone"` correctly) — the bug is specific to the
`UserIdentityMapper` copy. If you need this parse path, call `UserAggregateMapper.fromJson(...)`
(which falls through to its own working `parseUserIdentityJson`), not
`UserIdentityMapper.fromUserAggregateJson(...)`.

## XML assembly: roles and cellPhone silently dropped in one path

Two different methods turn a `<whydahuser>` XML blob into a role-bearing object, and only one
of them actually keeps the roles:

- **`UserTokenMapper.fromUserAggregateXml(xml)`** (returns `UserToken`) properly XPaths
  `/whydahuser/applications/application[i]/{appId,applicationName,orgName,roleName,roleValue}`
  into a real `roleList`.
- **`UserAggregateMapper.fromXML(xml)`** (returns `UserAggregate`) reads `uid/username/
  firstname/lastname/email/personRef` via `XpathHelper`, builds a bare `UserIdentity`, and then
  calls `UserAggregateMapper.fromJson(UserIdentityMapper.toJson(identity))` — but the block that
  would walk `//application` nodes into roles is **commented out** (see the `/* NodeList
  applicationNodes = ... */` block right before the `fromJson` call). The result always has an
  empty/no role list. `cellPhone` is dropped too, more simply: `fromXML` never even XPaths it —
  the local-variable list is just `uid, userName, firstName, lastName, email, personRef`, so a
  `UserAggregate` built this way always has `cellPhone == null` no matter what the source XML
  contains.

If you need roles preserved from XML, use `UserTokenMapper.fromUserAggregateXml` (you get a
`UserToken`, not a `UserAggregate`) — don't reach for `UserAggregateMapper.fromXML` expecting
roles or cellPhone to survive.

`UserAggregateMapper.fromXML` also has an identity-validity gate: if neither `//identity/UID`
nor `//identity/uid` yields a `UID.isValid` value, it gives up on XML entirely and calls
`parseUserIdentityJson(userIdentityXML)` — i.e. feeds the raw XML string into a JSON-oriented
parser. That always fails internally and is caught there too, so you get a quiet `null` back,
logged only as `"Error parsing userIdentityJSON"` (no mention of XML) — don't search logs for
"XML" when chasing this fallback.

## Casing quirks when reading `personRef` from XML

`UserAggregateXpathHelper.getPersonref(xml)` (`src/main/java/net/whydah/sso/user/helpers/
UserAggregateXpathHelper.java`) tries `//identity/personref` (all-lowercase) first, and only
falls back to `//identity/personRef` if that's empty. This is the opposite of how
`UserAggregateMapper.toXML` serializes it (`<personRef>`, capital `R`) — this helper exists
specifically because some producer of this XML (consumed on the way into `UserTokenMapper.
fromUserAggregateXml`) emits the all-lowercase tag. `UID` itself is checked uppercase-first
(`//identity/UID` before `//identity/uid`) in `UserAggregateMapper.fromXML` — the two fields
don't follow the same casing-preference order, so don't assume one implies the other.

## `getFromJson`'s documented multi-`uid` bug

`UserAggregateMapper.getFromJson(jsonArray)` (bulk import of a `List<UserAggregate>`) has an
inline `//TODO` admitting it bypasses `UserAggregateMapper.fromJson(...)` per-element and
extracts fields manually with plain `JsonNode.get("uid")` etc. The comment: *"there is a bug
when reading uid (occurs when having more than one uid field in the json)"*. The root cause is
in the deprecated `parseUserAggregateOldJson`, which uses the recursive JSONPath `$..uid` —
this matches **both** the top-level `uid` and any nested role entry's `uid` (every
`UserApplicationRoleEntry` also has a `uid`). The result is a multi-element JSON array that the
surrounding `uid.substring(2, uid.indexOf(",") - 1)` string-slicing only handles correctly for
exactly one match. `getFromJson` sidesteps the whole mapper for this reason — don't "simplify"
it back to calling `fromJson` per element without fixing `$..uid` first.
