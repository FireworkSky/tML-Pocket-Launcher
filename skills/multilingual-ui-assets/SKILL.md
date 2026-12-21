---
name: multilingual-ui-assets
description: Check all five Android launcher locales for labels, settings, errors, accessibility text and translation assets. Verify both website languages when changing the site.
---

# Multilingual UI and assets

Treat a visible string as incomplete until the supported locales, placeholders, fallback, and layout behavior are checked together.

## Supported surfaces

- Android `launcher-strings.xz` with `k`, `en`, `ru`, `es`, and `pt` arrays
- Android XML under `android/app/src/main/res/values*/strings.xml` with English defaults, `zh-rCN`, `ru`, `es` and `pt`
- Website editions defined in `scripts/website/build.mjs` (currently Simplified Chinese and English)

## Workflow

1. Trace all displayed strings, including card tags, short summaries, dynamic descriptions and accessibility text. Compare the actual UI inputs to the catalog independently of the test key list.
2. Route Compose and Rust UI text through the Android translation mechanism. Keep website strings aligned in English and Simplified Chinese. Keep stable keys separate from localized values.
3. Keep source keys unique and nonblank. Require one nonblank translation at the same index in each locale. Match placeholder names and counts and preserve technical tokens such as CPU, ADPF, `.NET`, Gen0, percentages, and ABI names.
4. For Android, follow `LauncherStrings.translate` through the selected catalog, English, `extraEnglish` and the source. Check for missing keys as well as empty entries. Compare with the parent revision to distinguish old omissions from regressions. Require translations for new launcher strings in every supported language.
5. Check long Russian, Spanish, and Portuguese strings in the affected narrow and wide layouts.
6. Keep the same translatable XML keys and format arguments in all five resource directories. Preserve positional arguments such as `%1$s`. Update locale tests with new required feature keys. Adding a language requires changing the supported locale type, resolver, assets, and tests together.

## Required checks

For Android changes, run the launcher locale tests. They check the whole compressed catalog, XML resources and required performance settings. Also review the changed translations for meaning and layout. A populated entry alone cannot establish either.

```powershell
Push-Location android
try { .\gradlew.bat :app:testDebugUnitTest --tests '*LauncherStringsLocaleTest' --no-daemon } finally { Pop-Location }
```

For website changes, run `node scripts/website/build.mjs build/site`. Check the English and Simplified Chinese versions of the changed pages, including any strings selected at runtime.

Do not accept a Chinese source string silently appearing in another locale when the feature has a user-visible translation requirement.

## Completion report

List changed keys, placeholder checks, layout checks and any intentional fallback. Report all five locale results for Android changes and both languages for website changes.
