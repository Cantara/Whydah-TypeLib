---
name: whydah-typelib-defcon-threatsignal-signaling
description: The DEFCON enum (net.whydah.sso.whydah.DEFCON) and ThreatSignal's JsonPropertyOrder + JsonAnyGetter/JsonAnySetter extensible-bag pattern (net.whydah.sso.whydah.ThreatSignal) for representing and emitting security signals. Use when adding a field to ThreatSignal, wiring DEFCON into any new JSON path, or debugging why a round-tripped DEFCON1 value or an "unknown" ThreatSignal JSON property behaves unexpectedly.
---

# DEFCON / ThreatSignal security signaling types

Both types live in their own small package, `net.whydah.sso.whydah`
(`src/main/java/net/whydah/sso/whydah/`), separate from the `application.types` and
`user.types` DTOs and from the `ddd.model` value-object tree. Today this package holds
exactly two classes: `DEFCON.java` and `ThreatSignal.java`, plus one test,
`src/test/java/net/whydah/sso/whydah/ThreatSignalTest.java`. `ThreatSignal` is not yet
wired into any mapper, REST resource or `UserToken`/`Application` flow — the only
production reference to it in the repo is its own file; grepping for `ThreatSignal`
turns up nothing else. Treat it as a standalone signal payload type you compose into
other flows, not as something already integrated.

## DEFCON — a real, live-wired enum with a serialization trap

```java
public enum DEFCON {
    @JsonProperty("DEFCON")
    DEFCON1, DEFCON2, DEFCON3, DEFCON4, DEFCON5
}
```

Unlike `ThreatSignal`, `DEFCON` is wired in heavily: `ApplicationSecurity.minimumDEFCONLevel`,
`ApplicationCredential.minimumDEFCONlevel`, `Application.getMinimumApplicationDEFCON()`,
and `UserToken.defcon` (as a `String`, via `UserTokenMapper`/`UserTokenXpathHelper`).

**The gotcha:** only the first constant, `DEFCON1`, carries `@JsonProperty("DEFCON")`.
`DEFCON2`..`DEFCON5` have no annotation, so Jackson's default enum (de)serializer uses
their plain `name()` for those four, but renames `DEFCON1` to the bare string `"DEFCON"`
on the wire. This only bites on the one live Jackson JSON path that serializes the enum
itself rather than a hand-called `.toString()`:

- `ApplicationSecurity.getMinimumDEFCONLevel()` returns the `DEFCON` enum directly, and
  `ApplicationMapper.toJson(Application)` serializes the whole `Application` graph with a
  plain `ObjectMapper` — so a security block with `minimumDEFCONLevel == DEFCON1` is
  written out as `"minimumDEFCONLevel":"DEFCON"`.
- But `ApplicationSecurity.setMinimumDEFCONLevel(String)` takes a `String` and calls
  `DEFCON.valueOf(minimumDEFCONLevel)` — plain `Enum.valueOf`, which matches only on
  `name()` ("DEFCON1".."DEFCON5"), not on the `@JsonProperty` alias. Jackson binds the
  setter's declared `String` parameter directly from the JSON text, so it hands
  `valueOf()` the literal `"DEFCON"` — which is not a constant name, so
  `mapper.readValue(json, Application.class)` throws `IllegalArgumentException` for any
  application whose minimum DEFCON level is `DEFCON1`.
- The XML path (`ApplicationCredentialMapper`) is **not** affected: it round-trips via
  `minimumDEFCONlevel.toString()` / `DEFCON.valueOf(name)` / its own
  `contains(String)` helper (`for (DEFCON c : DEFCON.values()) if (c.name().equals(test))`),
  all of which use `.name()`/`.toString()` and never touch the `@JsonProperty` alias — so
  it's internally consistent and safe for every level including `DEFCON1`.

If you add a 6th level or touch this enum, either remove the stray `@JsonProperty` on
`DEFCON1` or give every constant a matching one — a partial annotation is the trap, not
having one at all.

Don't confuse this with `net.whydah.sso.ddd.model.application.MinimunDEFCONLevel`
(note the typo "Minimun") — it's an empty, unused placeholder class with no fields or
methods, not a DDD wrapper around `DEFCON`.

## ThreatSignal — extensible-bag Jackson pattern

```java
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"source", "signal-emitter", "instant", "signal-severity", "text"})
public class ThreatSignal implements Serializable {
    @JsonProperty("source") private String source = "";
    @JsonProperty("signal-emitter") private String signalEmitter = "";
    @JsonProperty("instant") private String instant = "";
    @JsonProperty("signal-severity") private String signalSeverity = "LOW";
    @JsonProperty("text") private String text = "";

    @JsonIgnore
    private Map<String, Object> additionalProperties = new HashMap<>();

    @JsonAnyGetter
    public Map<String, Object> getAdditionalProperties() { return this.additionalProperties; }

    @JsonAnySetter
    public void setAdditionalProperty(String name, Object value) {
        this.additionalProperties.put(name, value);
    }
}
```

This is the one place in the package that uses the `@JsonAnyGetter`/`@JsonAnySetter`
extensible-bag idiom — the plain DTOs elsewhere (`UserToken`, `Application`,
`ApplicationCredential`, ...) have a fixed field set and rely on the mapper-level
`ObjectMapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)`
(set in `ApplicationMapper`) to silently *drop* anything they don't recognize.
`ThreatSignal` instead *captures* anything it doesn't recognize into
`additionalProperties` and re-emits it on the next serialize — so a `ThreatSignal` round
trip is lossless for arbitrary extra signal fields, and it stays that way even against a
caller's own plain `new ObjectMapper()` with default settings (no
`FAIL_ON_UNKNOWN_PROPERTIES` tweak needed — `@JsonAnySetter` alone is what keeps Jackson
from throwing `UnrecognizedPropertyException`).

Field names are hyphenated on the wire (`signal-emitter`, `signal-severity`) but
camelCase in Java (`signalEmitter`, `signalSeverity`) — every one of the five fixed
fields has a matching `@JsonProperty` on both the field and its getter/setter; the
`@JsonPropertyOrder` list above the class uses the wire names, not the Java names.

**Gotcha:** `SeverityLevel` is a nested enum (`LOW`, `MEDIUM`, `HIGH`) declared right at
the top of the class, but `signalSeverity` is a plain `String` (default `"LOW"`) — the
enum is never referenced anywhere, including by its own class. Grepping the whole repo
for `SeverityLevel` turns up only its declaration. Don't assume severity is validated
against it; nothing stops `setSignalSeverity("whatever")`.

**When extending this type:** adding a fixed field means touching five places by hand
(no Lombok/builder here) — the field + `@JsonProperty`, the getter + `@JsonProperty`,
the setter + `@JsonProperty`, the `@JsonPropertyOrder` array (if you want it to serialize
in a specific position), and `equals()`/`hashCode()`/`toString()`, which are all
hand-written and will silently stop comparing/printing the new field if you forget them.
`ThreatSignalTest.testThreadSignalMappings` only exercises the single-arg
`ThreatSignal(String text)` constructor through one write/read cycle and compares via
`toString()` — it won't catch a broken `equals()`/`hashCode()`, and it doesn't exercise
`additionalProperties` at all, so a new skill/test targeting the any-getter/any-setter
bag round trip is genuinely uncovered ground today.
