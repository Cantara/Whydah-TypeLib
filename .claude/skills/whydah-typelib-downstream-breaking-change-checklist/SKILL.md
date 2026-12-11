---
name: whydah-typelib-downstream-breaking-change-checklist
description: Cross-repo impact-analysis checklist for renaming or removing an XML tag, XML attribute, or JSON property name in Whydah-TypeLib — what to grep for, where, and in which casing, before merging, because there is no JAXB/schema layer and every field name is a hand-written string literal duplicated across this repo's own mappers/helpers and every other Whydah repo that parses the same wire formats. Use this before merging a rename/removal of a UserToken, UserAggregate, UserIdentity, ApplicationToken, or UserApplicationRoleEntry field, or when a sibling Whydah repo starts getting nulls/blanks for a field that "didn't change."
---

# Whydah-TypeLib downstream breaking-change checklist

TypeLib has zero schema enforcement. No class in `net.whydah.sso.*.types` or `*.mappers` carries
a JAXB annotation (`@XmlElement`, `@XmlRootElement`, etc. — grep confirms none exist anywhere in
`src/main/java`). Every XML tag name and JSON property name is a bare string literal, written
independently in an emitter (`toXML`/`toJson`) and a reader (`XpathHelper`/`JsonpathHelper`
subclass, or inline `xPath.evaluate(...)` / `getStringFromJsonpathExpression(...)` calls inside
the mapper itself). Renaming a field here means hunting down every one of those literals, in this
repo and in every sibling repo that speaks the same wire format — grep is the only enforcement
mechanism that exists. This skill is the checklist for that hunt. It does not cover any single
mapper's internal logic (see `whydah-typelib-usertoken-xml-json-mapping`,
`whydah-typelib-userrole-mapping`, `whydah-typelib-applicationtoken-mapping`,
`whydah-typelib-useridentity-usercredential-mapping` for that).

## Step 1 — enumerate every spelling the field already has, inside TypeLib itself

A field renamed "once" in TypeLib is usually already written under 2+ spellings, because readers
accept legacy casing that emitters no longer produce. Don't grep for just the name you're
touching — grep for the whole literal-string family around it. Confirmed examples in this repo
today (`UserTokenXpathHelper.java`, `UserXpathHelper.java`, `UserTokenMapper.java`):

| Logical field | XML tag(s) actually read | JSON key(s) actually read |
|---|---|---|
| first name | `/usertoken/firstname` **and** `/usertoken/firstName` (tried in order) | `$.firstName` (identity/aggregate paths) **vs.** `$.firstname` (`UserTokenMapper.fromJson`) |
| last name | `/usertoken/lastname` and `/usertoken/lastName` | same split as above (`lastName` vs `lastname`) |
| username | `/usertoken/username` and `/usertoken/userName` | `$.username` everywhere (no split here) |
| cell phone | `/usertoken/cellphone` and `/usertoken/cellPhone` | `$.cellPhone` (identity/aggregate) vs `$.cellphone` (`fromJson`) |
| person ref | `/usertoken/personRef` and `/usertoken/personref` | `$.personRef` vs `$.personref` (same split) |
| security level | `/usertoken/securitylevel` and `/usertoken/securityLevel` | `$.securitylevel` (lowercase only in `fromJson`) |
| last seen | `/usertoken/lastseen` and `/usertoken/lastSeen` | n/a |

Note the pattern: `UserTokenMapper.toXML()` only ever **emits** the all-lowercase tag
(`<firstname>`, `<cellphone>`, `<personref>`, `<securitylevel>`...), but `UserTokenMapper.fromJson()`
(the JSON sibling of the same emitter) reads the all-lowercase JSON key, while
`parseUserIdentityJson()`/`parseUserAggregateJson()` — different entry points producing the *same*
`UserToken` — read the camelCase JSON key instead. If you only grep sibling repos for the spelling
the emitter produces, you will miss consumers written against the other entry point's spelling.

Role sub-objects (`UserApplicationRoleEntry`, via `UserRoleMapper`) have a **second, fully
independent vocabulary**, both still live:
- new: `roleName`, `roleValue`, `organizationName`→`orgName` (yes, both keys are tried), `uid`→`userId`, `roleId`→`id`
- old: `applicationRoleName`, `applicationRoleValue`, `organizationName`, `uid`, `roleId`

`UserRoleMapper.toJson()` emits the new vocabulary; `toJsonOld()` (still present, still callable)
emits the old one. `fromJsonAsList()` disambiguates with a `length() > 5` heuristic between the
two spellings per field (see `whydah-typelib-userrole-mapping` for exactly how that heuristic
breaks). For this checklist, the point is: renaming a role field means searching sibling repos for
**both** vocabularies, not just whichever one the current `toJson()` happens to emit.

## Step 2 — find every literal in TypeLib that touches the field, not just the helper class

The *Mapper classes also inline raw XPath/JsonPath literals directly, bypassing their own helper
classes — e.g. `UserTokenMapper.fromUserTokenXml()` calls `xPath.evaluate("/usertoken/email", ...)`
directly instead of going through `UserTokenXpathHelper`, and `fromUserAggregateXml()` uses yet
another path shape (`//identity/firstname`, `/whydahuser/applications/application[N]/roleName`)
for the same logical fields. Searching only the `*XpathHelper`/`*JsonpathHelper` files will miss
these. In this repo, grep for the bare tag/key string across all of `src/main/java`, not just the
helper class you assume owns it:

```bash
grep -rn '"firstname"\|"firstName"\|firstname\|firstName' src/main/java
```

## Step 3 — grep every sibling Whydah repo for every spelling found in Steps 1–2

There is no package registry of consumers; TypeLib doesn't know who depends on it. Per Cantara's
own codebase index, the Whydah family is ~16 repos, including (confirm which actually depend on
`Whydah-TypeLib` via `grep -l Whydah-TypeLib */pom.xml` first — don't assume all of them do):
`Whydah-SSOLoginWebApp`, `Whydah-SecurityTokenService`, `Whydah-UserAdminService`,
`Whydah-UserIdentityBackend`, `Whydah-UserAdminWebApp`, `Whydah-Admin-SDK`, `Whydah-Java-SDK`,
`Whydah-CRMService`, `Whydah-StatisticsService`, `Whydah-OAuth2Service`, `Whydah-SPAProxyService`,
`Whydah-HelidonProvider`, `Whydah-UserStateService`, `Whydah-StatisticsDashboard`,
`Whydah-TestWebApp`.

For each confirmed consumer, grep for the tag/key as both an XML element and a JSON key, in every
spelling from Steps 1–2, case-sensitively (casing is semantically different here, not cosmetic):

```bash
# XML: element open/close tags AND attribute-style (role name=/value=, application ID=)
grep -rn '<firstname\|<firstName\|firstname=\|firstName=' .
# JSON: quoted key, both spellings
grep -rn '"firstname"\|"firstName"' .
```

A hit in a sibling repo on a raw string (not a call into `net.whydah.sso.*` classes) means that
repo re-implements its own XPath/JSON parsing instead of calling back into TypeLib — the rename
will silently break it with no compile error, because nothing there references the TypeLib class
you changed.

## Step 4 — know the failure mode once you find a consumer: total object loss, not a blank field

`JsonPathHelper.getStringFromJsonpathExpression()` calls `JsonPath.read(...)` directly, which
throws `PathNotFoundException` when the key is absent — it does **not** return null. Look at how
each call site handles that:

- `UserRoleMapper.fromJson()` wraps **each** field read in its own try/catch, so a missing/renamed
  key only blanks that one field.
- `UserTokenMapper.fromJson()`, `parseUserAggregateJson()`, and `parseUserIdentityJson()` instead
  wrap the **entire sequence** of field reads (uid, username, firstname, lastname, email,
  cellphone, personref, timestamp, lifespan, issuer, securitylevel, DEFCON) in one try/catch that
  logs and returns `null` for the whole object on the first failure.

So: renaming/removing a field consumed through `UserTokenMapper.fromJson()` doesn't just null out
that field downstream — it nulls out the *entire* `UserToken` for any caller still sending the old
key, with only a log line (`"Error parsing userAggregateJSON " + userTokenJson`, mislabeled — it's
actually logged from the `fromJson`/`UserToken` path) to show it happened. When assessing blast
radius, check which bucket the field you're touching falls into before deciding a rename is "just
making one field go blank."

## Checklist summary

1. List every XML-tag and JSON-key spelling TypeLib itself reads or writes for this field
   (Step 1), including the role sub-object's old/new vocabulary if relevant.
2. Grep all of `src/main/java` for the bare literal — not just the helper class with the obvious
   name — to find every mapper that inlines its own copy (Step 2).
3. Confirm which sibling Whydah repos actually depend on `Whydah-TypeLib` (don't assume), then
   grep each for every spelling as both an XML tag/attribute and a JSON key (Step 3).
4. For every hit inside TypeLib's own mappers, check whether that field's read is wrapped
   individually or shares a try/catch with unrelated fields — that tells you whether the blast
   radius is "one blank field" or "the whole object becomes null" (Step 4).
