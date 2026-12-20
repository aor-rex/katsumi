# Parsium (vendored)

- Upstream: https://github.com/NepiRaw/Parsium (MIT, see `LICENSE`)
- Version: parsium-media 1.1.1
- Source commit: `4f5250a3f623ee96b83186c677c161573a7d23d6` (GitHub main tarball extracted 2026-12-15)
- File vendored: `demo/parsium.browser.js` (upstream browser bundle, ESM)

## Transform applied

The upstream browser bundle ends with an ESM export:

```
export{vn as FIELD_REGISTRY,...,Om as parse,...};
```

QuickJS (embedded in the Android app) and the JVM evaluator both evaluate a
classic script, so the export statement is rewritten to a single global
assignment (names unchanged, no other bytes touched):

```
globalThis.Parsium={FIELD_REGISTRY:vn,...,parse:Om,...};
```

The transformed file is checked in at
`parser-core/src/main/resources/dev/katsumi/parser/parsium.js` and loaded by
`dev.katsumi.parser.Parsium`. To regenerate: take upstream
`demo/parsium.browser.js` and replace the trailing `export{...};` with the
equivalent `globalThis.Parsium={...};`.

## Compatibility patch (Android QuickJS)

One additional byte-level change: the season/episode range matcher is built as
`new RegExp(..., "gdi")` and the embedded QuickJS in the Android app is older
than the `d` (hasIndices, ES2022) flag, so creating it throws
`invalid regular expression flags` and the app crashes on the first scan. The
flag is changed to `"gi"` (one occurrence, `"gdi"` -> `"gi"`): the only use of
the indices (`l.indices?.[2]?.[1] ?? g`) already falls back when they are
absent. The JVM parser gate (GraalJS) runs the same patched bundle and must
stay 71/71.

SHA-256 of the vendored `parsium.js` is recorded in `SHA256SUMS`.
