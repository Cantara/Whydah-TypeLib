---
name: whydah-typelib-application-acl-model
description: Explains ApplicationACL's access-rights model — the six READ/WRITE/CREATE/DELETE/OAUTH2_REDIRECT/SSO_REDIRECT string constants, how the two public constructors seed accessRights differently, and why neither the constants nor the class actually validate what goes into the list. Use this when constructing or comparing ApplicationACL instances, adding a new access right, or debugging why a deserialized ACL has a null or unexpected accessRights list.
---

# ApplicationACL access-rights model

`src/main/java/net/whydah/sso/application/types/ApplicationACL.java`. One `ApplicationACL`
is one grant: a target `ApplicationId`, a target `ApplicationPath`, and a `List<String>` of
rights. `Application` (`application/types/Application.java`) holds a `List<ApplicationACL>`
via `getAcl()`/`setAcl()`/`addAcl()` — ACLs only ever appear nested inside an `Application`.

This is a flat permissions grant, not a generic tagging scheme (`Tag`, same package, pairs a
name/value with a custom `!`/`_`-escaping codec — unrelated model) and not a token/claims
mapping (`ApplicationTokenMapper` — ACLs aren't part of that XML at all).

## The six rights are plain strings, not an enum — nothing enforces the set

```java
public static final String READ = "READ";
public static final String WRITE = "WRITE";
public static final String CREATE = "CREATE";
public static final String DELETE = "DELETE";
public static final String OAUTH2_REDIRECT = "OAUTH2_REDIRECT";
public static final String SSO_REDIRECT = "SSO_REDIRECT";
```

The class-level comment above `accessRights` documents these as the "valid rights", but
`setAccessRights(List<String> accessRights)` just assigns whatever list it's given — no
regex, no whitelist check, no length bound (rights don't even go through `AbstractName`).
A caller can put `"ADMIN"` or `""` in there and nothing in TypeLib will object. A `grep` for
`ApplicationACL.READ` etc. across this repo turns up exactly one use — inside the class's own
constructor — so the real validation of these strings, if any, lives in the Whydah
components that *read* the ACL (core/admin webapp), not here.

## The two public constructors seed `accessRights` differently — know which you're calling

```java
public ApplicationACL(String applicationId, String applicationACLPath) {
    ...
    this.accessRights = new ArrayList<>();
    accessRights.add(ApplicationACL.READ);     // defaults to READ-only
}

public ApplicationACL(String applicationId, String applicationACLPath, String right) {
    ...
    this.accessRights = new ArrayList<>();
    accessRights.add(right);                   // exactly one right, whatever you pass
}
```

There's no varargs/list constructor and no `addAccessRight` method. To grant more than one
right you either call `setAccessRights(List.of(...))` wholesale, or mutate in place —
`getAccessRights()` returns the live backing list (no defensive copy), so
`acl.getAccessRights().add(ApplicationACL.WRITE)` works and is the only way to *add* a right
to an ACL built with the 2-arg constructor without replacing the whole list.

## Jackson deserialization bypasses both constructors — `accessRights` can be `null`

There's also a `private ApplicationACL()` no-arg constructor, used by Jackson (the
`ObjectMapper` in `ApplicationMapper`, default config, no custom deserializer for this class)
when reading JSON back. Jackson reflectively calls this private constructor and then sets
fields via setters/field access — it never goes through either public constructor, so the
"always has at least one right" guarantee those constructors look like they give you does
**not** hold for anything that came off the wire. `src/test/java/.../ApplicationMapperTest.java`'s
own fixtures confirm this is a real, live shape, not a theoretical one — e.g. its `jsonList`
fixture repeatedly contains:

```json
"acl":[{"applicationId":"2211","applicationACLPath":"/user","accessRights":null}]
```

Any code calling `acl.getAccessRights().contains(...)` after a JSON round-trip needs a null
check first, even though a freshly-`new`'d `ApplicationACL` never has a null list.

## `applicationId` / `applicationACLPath` validation quirks worth knowing here

- `applicationId` is an `ApplicationId` (extends `AbstractBaseId extends AbstractId`,
  `ddd/model/application/ApplicationId.java`), normally 2–36 chars matching
  `Validator.DEFAULT_BASE_ID`. The field default is `new ApplicationId("Not set")`, and
  `"not set"`/`"notset"` are whitelisted case-insensitively in `AbstractId.getWhiteList()`,
  so that default (and any caller who passes exactly that string) skips length/pattern
  validation entirely rather than failing it.
- `applicationACLPath` is an `ApplicationPath` (`ddd/model/application/ApplicationPath.java`),
  extending `AbstractName` with `minLength=0` and `maxLength=Validator.DEFAULT_MAX_LENGTH_10240`
  — explicitly "allow long paths" per the constructor comment. This is far more permissive
  than most `AbstractName` subclasses (default max is 250), and empty string is valid (unlike
  most id-like fields, since `minLength==0` skips the empty-string check in `AbstractName`'s
  constructor logic).

## `equals()`/`hashCode()` are order-sensitive on `accessRights`

`equals()` delegates to `List.equals()` on `accessRights`, which compares order. Two ACLs for
the same `applicationId`/`applicationACLPath` with rights `[READ, WRITE]` vs `[WRITE, READ]`
are **not** equal. If you're deduping or diffing ACL lists, normalize/sort `accessRights`
first or you'll get false negatives.
