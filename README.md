# Tibetan Dictionary · བོད་ཡིག་ཚིག་མཛོད།

[![CI](https://github.com/hubowey/tibetan-dict/actions/workflows/ci.yml/badge.svg)](https://github.com/hubowey/tibetan-dict/actions/workflows/ci.yml)

An offline, on-device Tibetan dictionary for Android. Import your own MDX or
SQLite dictionaries, segment long Tibetan sentences into words, look words up
live under the cursor **in any other app**, search headwords by a definition
written in the target language, and let successful lookups turn into
spaced-repetition flashcards. No account, no OCR, no overlay permission, no
root, and no query ever leaves the device.

[中文说明](README.zh-CN.md)

## Highlights

| | |
| --- | --- |
| **Bring your own dictionaries** | Import `.mdx`, `.db` or a `.tsv` / `.csv` / `.txt` glossary from local storage. Nothing is uploaded and no dictionary data is bundled with the app. |
| **Live cursor lookup** | Enable the accessibility service once and a small card shows the definition of the Tibetan phrase under the caret while you read or type in other apps. |
| **Real segmentation** | A syllable-level Aho-Corasick automaton plus longest-coverage dynamic programming splits `བོད་ཀྱི་སྐད་ཡིག` into `བོད་ཀྱི` / `སྐད་ཡིག` instead of guessing at fixed granularity. |
| **Reverse lookup** | Type a word in the target language and get the Tibetan headwords whose senses contain it, ranked by sense rather than by whole-entry match. |
| **Multiple dictionaries** | Enable several dictionaries at once; their results are merged and grouped per dictionary. |
| **Flashcards** | Successful searches and cursor lookups become cards with a simple spaced-repetition schedule. Recording can be turned off. |
| **Tolerant matching** | Exact → stem → "did you mean" → similar words, so a missing tsheg or a wrong case particle still finds the entry. |

## What it does

### 1. Search in both directions

Search by Tibetan to get headword results, or by a word in the target language
to reverse search definitions. The input language is detected automatically and
the result header tells you which direction ran. Results are ranked in tiers:

| Tier | Meaning |
| --- | --- |
| Exact match | The headword as written. |
| Stem match | Case particles and fused endings were stripped to reach the headword. |
| Did you mean | No exact entry; the closest headword by syllable distance is offered. |
| Similar words | Neighbouring headwords that share syllables. |
| Reverse lookup | Only for target-language input: senses containing the query, ranked by sense position. |

### 2. Segment long sentences

Pasted or selected Tibetan is split into words before lookup. Each part is
shown as its own card, and parts that are function words or unknown syllables
are labelled instead of being silently mistranslated. Maximum word length is
adjustable from 4 to 12 syllables in Settings.

### 3. Look up while reading in other apps

With the optional accessibility service enabled, the app watches **only** the
caret and selection changes of the focused text field, picks the Tibetan phrase
around the caret (a bounded window, aligned to tsheg boundaries), and shows a
compact, non-focusable card with the definition. The card never dims the screen
and never takes focus, so typing continues.

- The card can stay for **2, 3, 4 or 5 seconds, or until you close it** (Settings → Definition popup duration).
- Touching the card pauses the countdown; lifting your finger restarts it.
- If you typed or moved the caret to a different word, the card follows.
- Tibetan text is read only when the caret or selection changes; it is never networked, stored or uploaded.

### 4. Look up from the text selection menu

`PROCESS_TEXT` and `ACTION_SEND` are both registered, so "Tibetan Dictionary"
appears in the text selection menu of other apps. Selected text is queried and
shown in a full screen, including sentence segmentation.

### 5. Flashcards that build themselves

Every successful search or cursor lookup can be recorded as a card (word on the
front, definition on the back). Cards have a due date and an interval that grows
when you mark them as remembered, and the list is capped so the store cannot
grow without bound. The automatic recording switch is in Settings.

### 6. Manage several dictionaries

Dictionaries you import are listed in the library, where each one can be enabled,
disabled or removed; enabled dictionaries are queried together and their hits are
grouped per dictionary. At least one dictionary always stays enabled, so lookups
keep working while you swap them around.

### 7. Language and diagnostics

The UI follows the system language by default and can be pinned to English or
Simplified Chinese, including the text-selection label and the live lookup
service. "Export logs" writes this app's own logcat output to a file through a
`FileProvider` — no permissions or root required.

## Requirements

- Android 7.0 (API 24) or newer, `targetSdk 37`
- JDK 21 and the Android SDK to build
- Gradle wrapper is included; no local Gradle install needed

## Build and test

```bash
./gradlew testDebugUnitTest   # pure JVM tests for the matcher and segmenter
./gradlew assembleDebug       # debug APK -> app/build/outputs/apk/debug/
./gradlew assembleRelease     # release APK (wire up your own signing config)
```

CI (`.github/workflows/ci.yml`) runs the unit tests and builds a debug APK on
every push and pull request to `master`. `.github/workflows/android.yml` builds a
release APK on demand and publishes it as a GitHub release for `v*` tags.

## Adding a dictionary

Imports accept three shapes:

- `.mdx` — an MDict dictionary; headwords and senses are converted on import.
- `.db` — the SQLite schema produced by `tools/build_dict.py`.
- `.tsv` / `.csv` / `.txt` — a UTF-8 glossary, one entry per line, headword and
  definition separated by a tab; repeated headwords are merged into multiple
  senses.

`tools/build_dict.py` is the converter that turns an MDX file into the runtime
schema (`words`, `senses`, an FTS5 index and a syllable column). It expects
`mdict_utils` and is meant for preparing dictionary data ahead of time, not for
building the app.

Dictionary content belongs to its respective authors; check the terms of the
source dictionary before redistributing it.

## Project layout

| Path | Contents |
| --- | --- |
| `app/src/main/java/.../data` | Dictionary sources (MDX, SQLite), query and tier ranking, reverse-lookup index, flashcard store and glossary import. |
| `app/src/main/java/.../match` | Syllable automaton, longest-coverage segmenter, vocabulary cache, tolerant matcher, segmentation settings. |
| `app/src/main/java/.../tap` | Accessibility service, caret word picker, popup card and its palette. |
| `app/src/main/java/.../ui` | Compose screens: search, flashcards, settings, dictionary library, about, language dialog, text-selection entry point. |
| `app/src/main/java/.../util` | Locale override and log capture/export. |
| `app/src/test/java/...` | JVM unit tests for matching, segmentation and scheduling logic. |

## Privacy

- Lookups, imports and flashcards run entirely on the device. There is no
  analytics and no account.
- Nothing on the lookup path uses the network; the `INTERNET` permission is
  declared only for optional dictionary fetching, so a purely local setup stays
  fully offline.
- The accessibility service reads the focused text field's text and caret
  position and nothing else; the text is never stored or transmitted.
- The app's own logs are exported locally only when you ask for it.

## License

This repository does not currently ship a `LICENSE` file. Contact the repository
owner before redistributing the app.
