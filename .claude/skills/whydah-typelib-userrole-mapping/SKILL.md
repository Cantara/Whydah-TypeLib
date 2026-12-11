---
name: whydah-typelib-userrole-mapping
description: How role-list parsing for UserApplicationRoleEntry actually works across UserRoleMapper (the production path, driven by UserTokenMapper/UserIdentityMapper/UserAggregateMapper), and the parallel UserRoleXpathHelper/UserRoleJsonPathHelper classes that only tests call — including real field-fallback bugs in the XPath helpers and the length>5 heuristic in UserRoleMapper.fromJsonAsList. Use this when touching role-list (de)serialization for UserToken or UserAggregate, when a role's orgName/roleName/roleValue comes back wrong from legacy-format XML/JSON, or when deciding which of these classes to extend.
---

# UserRole / UserApplicationRoleEntry mapping

`UserApplicationRoleEntry` (`src/main/java/net/whydah/sso/user/types/UserApplicationRoleEntry.java`)
is the one role-list element type shared by `UserToken.getRoleList()` and
`UserAggregate.getRoleList()`. Three classes parse/serialize it, and they are **not**
equally used — one is the real production path, the other two are effectively test-only.

## There are two field-naming eras, live at once

Every parser in this area has to cope with both an "old" and a "new" field name for the
same value, because producers in the wild still send both:

| Concept | Old field | New field |
|---|---|---|
| role id | `roleId` | `id` |
| user id | `uid` | `userId` |
| org name | `organizationName` | `orgName` |
| role name | `applicationRoleName` | `roleName` |
| role value | `applicationRoleValue` | `roleValue` |

Every helper below re-solves this same old/new ambiguity independently, with different
(and not always correct) tie-breaking logic. There is no shared constant or single source
of truth for the field-name pairs — if you add a new caller, you have to pick your own
fallback order too.

## The production path: `UserRoleMapper`

`src/main/java/net/whydah/sso/user/mappers/UserRoleMapper.java` is what actually ships.
`UserTokenMapper`, `UserIdentityMapper`, and `UserAggregateMapper` *all* call
`UserRoleMapper.fromJsonAsList(...)` to turn a `"roles"` JSON array into
`List<UserApplicationRoleEntry>`, and `UserApplicationRoleEntry.toJson()` /
`UserToken.toJson()` go back through `UserRoleMapper.toJson(...)`. If you're fixing a
real bug in role parsing/serialization for `UserToken` or `UserAggregate`, it is almost
certainly in this class.

**`fromJsonAsList`'s old/new tie-break is a string-length heuristic, not a null check:**

```java
if (roleentry.get("roleId") != null && roleentry.get("roleId").toString().length() > 5) {
    role.setId((String) roleentry.get("roleId"));
} else {
    role.setId((String) roleentry.get("id"));
}
```

Same pattern for `organizationName`/`orgName`, `applicationRoleName`/`roleName`,
`applicationRoleValue`/`roleValue`, and `uid`/`userId`. This means a **short** old-format
value (`roleId` of 5 chars or fewer) is silently discarded in favor of whatever is in the
`id` field, even if `id` is absent (`roleentry.get("id")` returning `null` is passed
straight to `role.setId(null)` → `new RoleId(null)`). When debugging a role entry whose
id/org/role name looks wrong after `fromJsonAsList`, check the raw JSON for a short
old-style value before assuming the field is simply missing.

`fromJson` (singular, not `fromJsonAsList`) uses a different strategy for the same
ambiguity: try the new field first via `JsonPathHelper`, then overwrite with the old field
if that lookup succeeds (each wrapped in its own try/catch, "IT is OK for some
IdentityStructures to not have X (yet)"). So `fromJsonAsList` and `fromJson` can disagree
on which field wins for the same input — don't assume they're interchangeable just because
they return the same type. `UserRoleMapper.fromXml` (XPath, single entry) has **no**
old-field fallback at all — it only reads `/application/roleName` and
`/application/roleValue`, never `applicationRoleName`/`applicationRoleValue`.

**`toJson` vs `toJsonOld`:** `toJson` emits the new field names and *omits*
`id`/`userId`/`applicationName` entirely when empty (see `isNotEmpty` guard) but always
emits `roleName`/`roleValue`/`orgName`/`applicationId` even when empty-string. `toJsonOld`
emits the legacy field names and never omits anything. Both exist and are called from
different places — don't assume one replaced the other.

## The parallel, mostly-test-only helpers

`UserRoleXpathHelper` and `UserRoleJsonPathHelper`
(`src/main/java/net/whydah/sso/user/helpers/`) implement the *same* role-list parsing
again, independently, for both `UserToken`-shaped and `UserAggregate`-shaped
XML/JSON. Grepping all of `src/main` shows **no production caller** for
`UserRoleXpathHelper.getUserRoleFromUserTokenXml`, `getUserRoleFromUserAggregateXml`, or
`UserRoleJsonPathHelper.getUserRoleFromUserAggregateJson` / `getUserRoleFromJson` —
they're exercised only from `src/test/java/net/whydah/sso/user/{UserTokenXpathHelperTest,UserRoleTest}.java`.
The real `UserTokenMapper.fromUserTokenXml`/`fromUserAggregateXml` parse the same XML shape
with their *own* inline `XPath.evaluate(...)` loops (around lines 86–109 and 162–173 of
`UserTokenMapper.java`) and never call `UserRoleXpathHelper` at all. Likewise
`UserApplicationRoleEntry.fromXml(String)` just delegates to `UserRoleXpathHelper.fromXml`,
but nothing in `src/main` calls `UserApplicationRoleEntry.fromXml` either — treat all of
`UserRoleXpathHelper`/`UserRoleJsonPathHelper` as a secondary implementation kept alive by
its tests, not as the thing to patch when a production bug report comes in.

**Real fallback bugs if you do touch these helpers** — both follow the shape "if X is null,
read the legacy field into X", but in the role-value branch they write into the *wrong*
variable, so the legacy fallback for role **value** never actually takes effect:

- `UserRoleXpathHelper.fromXml` (lines ~36–43):
  ```java
  String roleValue = xpath.findNullableValue("/application/roleValue");
  if(roleName==null){                                                     // should be roleValue==null
      roleName = xpath.findNullableValue("/application/applicationRoleValue"); // writes into roleName, not roleValue
  }
  ```
- `UserRoleXpathHelper.getUserRoleFromUserAggregateXml` (lines ~127–131): identical shape —
  ```java
  roleValue = xPath.findNullableValue(".../roleValue");
  if(roleValue==null){
      rolename = xPath.findNullableValue(".../applicationRoleValue");      // writes into rolename, not roleValue
  }
  ```
  so a legacy-format `<application>` node with `applicationRoleValue` but no `roleValue`
  comes back with `roleValue == null` and `rolename` silently clobbered with the role
  *value* string instead.

If you ever promote one of these helper methods into the production path, fix those two
assignments first (`roleValue = ...`, not `roleName`/`rolename = ...`) or you'll reintroduce
a latent bug as a new "fixed" one.

## Constructor argument order

`UserApplicationRoleEntry` has two public constructors beyond the no-arg one:

```java
UserApplicationRoleEntry(uid, applicationId, applicationName, orgName, roleName, roleValue)              // 6-arg, roleId defaults to null
UserApplicationRoleEntry(uid, applicationId, applicationName, orgName, roleId, roleName, roleValue)       // 7-arg
```

All call sites across `UserRoleMapper`, `UserRoleXpathHelper`, and `UserRoleJsonPathHelper`
consistently use this `(uid, appId, appName, orgName, [roleId,] roleName, roleValue)` order
— `appName` and `orgName` are never swapped — so if you add a new call site, match that
order exactly; nothing validates argument order at compile time since they're all `String`.

## When you need a new role-list parsing path

Don't start from `UserRoleXpathHelper`/`UserRoleJsonPathHelper` just because their names
match a format you're targeting — check whether `UserTokenMapper` or `UserAggregateMapper`
already does the parsing inline (XML) or via `UserRoleMapper.fromJsonAsList` (JSON) first,
since that's the code path actually exercised in production.
