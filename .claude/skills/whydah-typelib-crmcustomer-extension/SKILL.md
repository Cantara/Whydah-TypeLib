---
name: whydah-typelib-crmcustomer-extension
description: The extensions/crmcustomer package (Customer, DeliveryAddress, EmailAddress, PhoneNumber, CustomerMapper) plus its own JsonDateSerializer/JsonDateDeserializer and MapKeyValidator helpers, living outside the main net.whydah.sso DDD tree. Use this when reading, writing, or debugging JSON for a CRM customer record — label/default-key resolution, the extension's own MM-dd-yyyy birthdate format, or a DeliveryAddress NPE from toString().
---

# Whydah-TypeLib crmcustomer extension

`net.whydah.sso.extensions.crmcustomer` is a self-contained extension namespace — it reuses
value objects from `net.whydah.sso.ddd.model.customer`/`.user` but ships its own JSON
plumbing instead of the DDD tree's. Files:

```
src/main/java/net/whydah/sso/extensions/crmcustomer/
├── types/
│   ├── Customer.java
│   ├── EmailAddress.java
│   ├── PhoneNumber.java
│   └── DeliveryAddress.java
├── mappers/
│   └── CustomerMapper.java
└── helpers/
    ├── MapKeyValidator.java
    ├── JsonDateSerializer.java
    └── JsonDateDeserializer.java
```

## CustomerMapper is the only entry point that's safe to use directly

```java
Customer c = CustomerMapper.fromJson(json);   // null in -> null out
String json = CustomerMapper.toJson(c);       // null in -> "{}" (NOT null)
```

`fromJson` builds its own `ObjectMapper` with
`DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES` disabled, and wraps any `IOException`
(including a `JsonMappingException` caused by a value-object constructor rejecting bad
input) in an unchecked `RuntimeException` — so a malformed email/phone in the payload
surfaces as `RuntimeException` → `IllegalArgumentException`, not a checked exception you
can catch narrowly.

`toJson`/`fromJson` use a **plain, un-shared `ObjectMapper` instance created on every
call** — there's no caching, so don't assume thread-local state or a shared config exists
to hook into.

## The `@JsonIgnoreProperties(ignoreUnknown = true)` gap on DeliveryAddress

`Customer`, `EmailAddress`, and `PhoneNumber` all carry `@JsonIgnoreProperties(ignoreUnknown
= true)`. `DeliveryAddress` has the same annotation present but **commented out**
(`src/main/java/net/whydah/sso/extensions/crmcustomer/types/DeliveryAddress.java:9`).
It doesn't matter when you go through `CustomerMapper`, because that mapper already
disables `FAIL_ON_UNKNOWN_PROPERTIES` globally — but if any other code path ever
deserializes a `DeliveryAddress` with a fresh default-configured `ObjectMapper` (default
Jackson behavior is to fail on unknown properties), it will throw where the sibling types
would silently ignore the extra field.

## DeliveryAddress.toString() NPEs on any null field

Every getter in this package null-checks before calling `.getInput()` (e.g.
`addressLine1 != null ? addressLine1.getInput() : null`), but `DeliveryAddress.toString()`
does not:

```java
@Override
public String toString() {
    return "DeliveryAddress{" +
            "addressLine1='" + addressLine1.getInput() + '\'' +
            ...
}
```

`addressLine2` is routinely `null` in real payloads (the test fixture in
`CustomerMapperTest`'s sibling `CustomerTest.generateDummyCustomerData()` sets
`"addressLine2": null` explicitly), so calling `.toString()` on a `DeliveryAddress` built
from typical CRM data throws `NullPointerException`. Nothing in the test suite exercises
`toString()`, so this is live, not caught by CI — avoid logging a raw `DeliveryAddress`
with `+` / `String.valueOf()`; log the individual getters instead.

## Customer.setBirthdate(Date) NPEs on null; the constructor doesn't

```java
// constructor — null-safe
if (birthdate != null) {
    this.birthdate = (Date) birthdate.clone();
}

// setter — NOT null-safe
public void setBirthdate(Date birthdate) {
    this.birthdate = (Date) birthdate.clone();
}
```

Constructing a `Customer` with a null birthdate works; calling `setBirthdate(null)` on an
existing instance throws NPE. Null-check before calling the setter.

## The birthdate format is this package's own, and it's ambiguous

`JsonDateSerializer`/`JsonDateDeserializer`
(`src/main/java/net/whydah/sso/extensions/crmcustomer/helpers/`) format dates as
`MM-dd-yyyy` — US month-first, distinct from the rest of the codebase, which consistently
uses `yyyy-MM-dd HH:mm:ss` (`UserToken.java`, `UserActivityHelper.java`, `TimeStamp.java`,
`BaseLifespan.java`). A birthdate like `"01-02-2026"` means January 2nd here, not February
1st — don't assume ISO ordering when reading or constructing CRM customer JSON.

These two classes are also **only** wired to `Customer`, via annotations stacked on the
getter:

```java
@JsonSerialize(using=JsonDateSerializer.class)
@JsonDeserialize(using=JsonDateDeserializer.class)
public Date getBirthdate() { ... }
```

Note `@JsonDeserialize` is declared on the *getter*, not `setBirthdate(Date)` — Jackson's
default introspection still merges accessor annotations onto the one logical "birthdate"
property, so this works, but it's an unusual enough placement that copying this pattern to
a class with a different getter/setter naming convention is easy to get wrong. Also:
`Customer`'s multi-arg constructor takes birthdate as a plain `@JsonProperty("birthdate")
Date` parameter with no deserializer wired to it at all — that constructor parameter would
fall back to Jackson's default date handling if Jackson's creator ever bound to it directly,
bypassing the `MM-dd-yyyy` format entirely. In practice `Customer` also has a no-arg
constructor, so `CustomerMapper.fromJson` (default-constructor-plus-setters binding) is the
only path that's actually been exercised — the annotated constructor's `birthdate` param is
otherwise effectively untested for date handling.

## MapKeyValidator — silent fallback to "lowest key", not an error

`MapKeyValidator.validateKey(key, map)`
(`src/main/java/net/whydah/sso/extensions/crmcustomer/helpers/MapKeyValidator.java`) backs
every "default" lookup on `Customer`: `getDefaultEmail()`, `getDefaultEmailLabel()`,
`getDefaultPhoneLabel()`, `getDefaultAddressLabel()`. Behavior, confirmed by
`MapKeyValidatorTest`:

- `map` null or empty → returns `null`.
- `key` present in `map` → returns `key` unchanged.
- `key` absent (including `key == null`) but `map` non-empty → returns the
  **alphabetically-first key** (`Arrays.sort(keys)[0]`), not an error and not an arbitrary
  map-iteration-order pick.

So `customer.getDefaultEmailLabel()` can silently return a *different* label than whatever
was actually stored as `defaultEmailLabel` if that label doesn't match a key in
`emailaddresses` — e.g. after an email address keyed `"jobb"` gets renamed/removed but
`defaultEmailLabel` still says `"jobb"`, `getDefaultEmailLabel()` quietly starts returning
the alphabetically-first remaining key instead of raising anything. Don't rely on
`getDefaultEmailLabel()`/`getDefaultPhoneLabel()`/`getDefaultAddressLabel()` to tell you
whether the stored default label is still valid — compare it against the map's keys
yourself if that distinction matters.

## Not covered here

General DDD value-object validation (`AbstractName`/`AssertionConcern`, the `_input` field,
whitelist bypass for `"notset"`/`"n/a"`/etc.), SDK-level `commands.extensions.crmapi`
operations, and the broader `net.whydah.sso` package layout are covered by
`whydah-typelib-ddd-value-object-pattern`, `whydah-sdk-development`, and
`whydah-core-backend`/`cantara-whydah` respectively — this skill only covers what's
specific to the `extensions/crmcustomer` package itself.
