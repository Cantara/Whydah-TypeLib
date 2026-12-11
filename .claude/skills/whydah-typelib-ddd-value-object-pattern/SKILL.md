---
name: whydah-typelib-ddd-value-object-pattern
description: The AssertionConcern/ValueObject base-class contract every DDD type in Whydah-TypeLib extends — the assertArgumentWithSafeInput overloads, the protected final _input field, and the per-subclass "not set"/"notset" whitelist bypass that skips validation entirely. Use this when writing, reviewing, or debugging any class under net.whydah.sso.ddd.model (e.g. AbstractId, AbstractName, AbstractUrl, AbstractJSON, BaseLifespan, SecurityLevel, SessionTimeout, TimeStamp) or when a value object's constructor is silently accepting input that looks like it should fail validation.
---

# Whydah-TypeLib DDD value object base contract

Every DDD type in `net.whydah.sso.ddd.model.*` is built on two base classes in
`src/main/java/net/whydah/sso/ddd/model/base/`:

- `ValueObject.java` — holds the raw input and the whitelist-bypass check
- `AssertionConcern.java` — the assertion/validation API subclasses call from their constructors

Concrete types (`AbstractId`, `AbstractName`, `AbstractUrl`, `AbstractJSON`, `BaseLifespan`,
and leaf types like `SecurityLevel`, `SessionTimeout`, `TimeStamp`) all follow the same
constructor shape: `super(input)` → check whitelist → bail out early if whitelisted →
otherwise validate and normalize.

## The `_input` field

`ValueObject` stores the constructor argument verbatim:

```java
protected final String _input;
```

`getInput()` and the default `toString()` both just return `_input`. Two things to know:

1. **It is never normalized or null-coalesced.** If a subclass's constructor returns early
   because the value was whitelisted, `_input` (and therefore `toString()`/`getInput()`) holds
   the literal sentinel string the caller passed in (e.g. `"notset"`, `"n/a"`), not `null` and
   not some canonical default. Code that does `someValueObject.toString().equals(...)` or logs
   the value needs to expect these literal sentinels to appear verbatim.
2. Subclasses that override `getInput()`/`toString()` (e.g. `AbstractId.getId()`,
   `AbstractUrl.getInput()`) just re-expose the same `_input` — there's no hidden second copy.

## The whitelist bypass — `isWhiteListed`

```java
protected boolean isWhiteListed(String value){
    if(value==null || value.equals("null")){
        return true;
    }
    if(getWhiteList()!=null){
        WhiteListArrayList white = new WhiteListArrayList();
        white.addAll(Arrays.asList(getWhiteList()));
        return white.contains(value);
    }
    return false;
}
```

Every validating constructor calls this immediately after `super(input)` and returns before
running any assertions if it's `true`:

```java
public AbstractName(String input, int minLength, int maxLength, boolean checkSafeInput) {
    super(input);
    if(isWhiteListed(input)){
        return;   // all validation below is skipped
    }
    ...
}
```

**Key gotchas, verified by reading each subclass's `getWhiteList()`:**

- `getWhiteList()` is abstract on `ValueObject` and every concrete subclass defines its own
  list — **the sentinel set is not consistent across the codebase**:
  - `AbstractId` → `{"not set", "notset"}`
  - `AbstractName`, `AbstractJSON` → `{"notset", "not set", "unknown", "n/a"}`
  - `AbstractUrl` → `{"n/a", null, "null"}`
  - `TimeStamp` → `{"not set", "n/a"}`
  - `SecurityLevel`, `SessionTimeout`, `BaseLifespan` → return `null`
- When `getWhiteList()` returns `null` (SecurityLevel, SessionTimeout, BaseLifespan), the
  whitelist check in `isWhiteListed` falls through to `return false` — **`"notset"`/`"not set"`
  do NOT bypass validation for these types.** Only a literal `null` or the string `"null"`
  bypasses them, via the first `if` in `isWhiteListed` itself. Don't assume every value object
  in this library honors the `"notset"` convention — check that specific class's
  `getWhiteList()` before relying on it.
- The whitelist check is case-insensitive, but only because `WhiteListArrayList` (an inner
  class of `ValueObject`) overrides `contains()`:
  ```java
  public class WhiteListArrayList extends ArrayList<String> {
      @Override
      public boolean contains(Object o) {
          String paramStr = (String)o;
          for (String s : this) {
              if (paramStr.equalsIgnoreCase(s)) return true;
          }
          return false;
      }
  }
  ```
  This is why `"NotSet"` or `"NOT SET"` also bypass validation on `AbstractId`/`AbstractName`.
  Note the loop is safe against `null` entries in the whitelist array (like `AbstractUrl`'s)
  because `equalsIgnoreCase(null)` returns `false` rather than throwing — `paramStr` itself is
  guaranteed non-null by the earlier `value==null` check in `isWhiteListed`.
  `WhiteListArrayList` is a `public` non-static inner class of `ValueObject` (not `private`),
  but it's only ever instantiated inside `isWhiteListed` — treat it as an implementation detail.
- Because the whitelist check runs before the subclass sets its own validation fields
  (`minLength`, `maxLength`, `checkSafeInput`, etc.), a whitelisted value leaves those fields
  at whatever default was assigned at field-declaration time, not the constructor argument's
  values. Don't assume a whitelisted object's configuration fields reflect what was passed in.

## AssertionConcern's assertion API

`AssertionConcern` (extended by `ValueObject`, so every value object inherits these as
`protected` methods) centers on one pattern: compute a boolean, and if it fails call
`throwException(aMessage)`, which logs at `error` and throws `IllegalArgumentException`:

```java
protected void throwException(String aMessage) {
    log.error(aMessage);
    throw new IllegalArgumentException(aMessage);
}
```

Every validation failure in this library surfaces as an `IllegalArgumentException` — there is
no checked-exception or `Optional`-based validation path anywhere in this base contract.

### The `assertArgumentWithSafeInput` overload family

This is the main "validate untrusted text" entry point, with four overloads of increasing
strictness, all backed by `net.whydah.sso.basehelpers.Validator`:

| Overload | Delegates to | Use case |
|---|---|---|
| `(aString, min, max, aMessage)` | `Validator.isValidTextInput(aString, min, max)` | plain length + safe-content check |
| `(aString, min, max, patterns, aMessage)` | `Validator.isValidTextInput(aString, min, max, patterns)` | add a regex pattern constraint |
| `(aString, min, max, patterns, invalidCharacters, aMessage)` | `Validator.isValidTextInput(..., invalidCharacters)` | add an explicit forbidden-character list |
| `(aString, min, max, patterns, invalidCharacters, XpathInjectionCheck, htmlWhiteListPolicy, aMessage)` | `Validator.isValidTextInput(..., boolean, Safelist)` | full check incl. XPath-injection guard and a Jsoup `Safelist` for embedded HTML |

These are a distinct family from `assertArgumentWithSafeJsonInput` and
`assertArgumentWithSafeXMLInput`, which are separate single-purpose methods (not overloads of
`assertArgumentWithSafeInput`) delegating to `Validator.isValidJsonInput` /
`Validator.isValidXMLInput` respectively.

### How a concrete subclass picks which assertion to call

`AbstractName.validateInput(String)` is the clearest example of dispatch-by-content-sniffing —
the same `_input` string is routed to a different assertion depending on what it looks like:

```java
protected void validateInput(String input){
     if(!checkSafeInput) { //only check length
         this.assertArgumentLength(input, minLength, maxLength, ...);
     } else { //check length and the content
         if(input.startsWith("<![CDATA[") && input.endsWith("]]>") ) {
             validateInput(input.substring(9, input.length()-3));   // recurse on unwrapped content
             return;
         }
         if(input.startsWith("<?xml")) {
             this.assertValidXmlText(input, ...);
         } else if(input.startsWith("{") && input.endsWith("}") || input.startsWith("[") && input.endsWith("]") ) {
             this.assertArgumentWithSafeJsonInput(input, minLength, maxLength, ...);
         } else if(input.startsWith("<html>") && input.endsWith("</html>")) {
             this.assertValidHtmlText(input, Safelist.relaxed(), ...);
         } else {
             this.assertArgumentWithSafeInput(input, minLength, maxLength, ...);
         }
     }
}
```

So a single `AbstractName`-derived type can legitimately hold XML, JSON, or HTML-wrapped
content and still be "valid" — the content sniffing happens purely on string prefixes/suffixes
(`<?xml`, `{`/`}`, `[`/`]`, `<html>`/`</html>`, `<![CDATA[...]]>`), not on any declared type.
`AbstractJSON.validateInput` is the simpler version of this same pattern (no content sniffing —
it only ever calls `assertArgumentWithSafeJsonInput` when `checkSafeInput` is true).

### Other assertion methods available to every value object

Beyond the safe-input family: `assertArgumentNotNull`, `assertArgumentNotEmpty`,
`assertArgumentEquals`/`NotEquals`, `assertArgumentTrue`/`False`, `assertArgumentLength`
(two overloads: max-only, and min+max), `assertArgumentRange` (overloaded for `double`,
`float`, `int`, `long`), `assertStateTrue`/`False`, `assertArgumentWithAPattern` (raw regex via
`Pattern`/`Matcher`), and `assertArgumentShouldNotContainSpecifiedChars`. All follow the same
"compute boolean, call `throwException` on failure" shape — there's no need to learn a new
idiom per method.

## Writing a new value object

The established shape, copied from every existing subclass in this package:

```java
public class MyType extends ValueObject {   // or extend AbstractId/AbstractName/AbstractUrl/AbstractJSON instead of ValueObject directly when the shape fits
    public MyType(String input) {
        super(input);
        if (isWhiteListed(input)) {
            return;
        }
        // validate using AssertionConcern methods, assign any local fields
    }

    @Override
    public String[] getWhiteList() {
        return new String[]{"not set", "notset"};   // or null if this type should never bypass validation
    }
}
```

Decide `getWhiteList()` deliberately — returning `null` is a valid, deliberate choice (see
`SecurityLevel`/`SessionTimeout`/`BaseLifespan` above) when a type must never silently accept
an unvalidated "not set" sentinel.
