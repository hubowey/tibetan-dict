# Tibetan Dictionary · བོད་ཡིག་ཚིག་མཛོད།

[![CI](https://github.com/hubowey/tibetan-dict/actions/workflows/ci.yml/badge.svg)](https://github.com/hubowey/tibetan-dict/actions/workflows/ci.yml)

Offline on-device Tibetan dictionary for Android. Import your own MDX or SQLite
dictionaries, look up the word at the caret position in plain text, segment long
Tibetan sentences, and review lookups as flashcards.

[中文说明](README.zh-CN.md)

## Features

- **Your own dictionaries** — import `.mdx`, `.db`, or a `.tsv` / `.csv` / `.txt` glossary; enable several dictionaries at once and their results are grouped per dictionary.
- **Caret lookup in plain text** — with the accessibility service enabled, a small card shows the definition of the Tibetan phrase at the cursor position in a focused text field.
- **Sentence segmentation** — a syllable-level Aho-Corasick automaton plus longest-coverage dynamic programming splits `བོད་ཀྱི་སྐད་ཡིག` into `བོད་ཀྱི` / `སྐད་ཡིག`; maximum word length is adjustable (4–12 syllables).
- **Tolerant matching** — exact → stem → closest headword → similar words, so a missing tsheg or a wrong particle still finds the entry.
- **Flashcards** — successful lookups can be saved for spaced repetition; automatic recording can be turned off.
- **Language** — the UI follows the system locale by default, or can be pinned to English or Simplified Chinese.

## Caret lookup

The optional accessibility service listens only to caret and selection changes
in a focused plain-text field, picks the Tibetan phrase around the cursor
(aligned to tsheg boundaries), and shows a compact, non-focusable card. It does
not dim the screen or interrupt typing.

- Stay duration: **2 / 3 / 4 / 5 seconds, or until dismissed** (Settings).
- Touching the card pauses the countdown; lifting your finger restarts it.
- Moving the caret to another word updates the card.

This requires the editor to expose its text and cursor through Android's
accessibility tree (standard `EditText` / `TextView`). Custom-drawn editors such
as some code editors, web views and Flutter/Canvas inputs do not, so use the
text-selection menu there instead. No OCR or root is used.

Selected text can also be queried through the system `PROCESS_TEXT` /
`ACTION_SEND` menu.

## Adding a dictionary

- `.mdx` — an MDict dictionary, converted on import.
- `.db` — the SQLite schema produced by `tools/build_dict.py`.
- `.tsv` / `.csv` / `.txt` — a UTF-8 glossary, one `headword<TAB>definition` entry per line; repeated headwords merge into multiple senses.

`tools/build_dict.py` converts MDX into the runtime SQLite schema (`words`,
`senses`, an FTS5 index and a syllable column). It requires `mdict_utils` and is
not part of the app build. Dictionary content belongs to its respective authors;
check the source licence before redistributing.

## Build and test

Requires Android 7.0 (API 24)+ with `targetSdk 37`, JDK 21 and the Android SDK.
The Gradle wrapper is included.

```bash
./gradlew testDebugUnitTest   # JVM unit tests
./gradlew assembleDebug       # debug APK -> app/build/outputs/apk/debug/
./gradlew assembleRelease     # release APK (configure your own signing)
```

CI (`.github/workflows/ci.yml`) runs the unit tests and builds a debug APK on
pushes and pull requests to `master`.

## Project layout

| Path | Contents |
| --- | --- |
| `app/src/main/java/.../data` | Dictionary sources, query and tier ranking, flashcard store, glossary import. |
| `app/src/main/java/.../match` | Syllable automaton, segmenter, tolerant matcher, segmentation settings. |
| `app/src/main/java/.../tap` | Accessibility service, caret word picker, popup card. |
| `app/src/main/java/.../ui` | Compose screens and text-selection entry point. |
| `app/src/main/java/.../util` | Locale override, log export. |
| `app/src/test/java/...` | JVM unit tests. |

## Privacy

Lookups, imports and flashcards run entirely on the device; there is no account,
analytics or network access on the lookup path. The accessibility service reads
only the focused text field's text and cursor position; logs are exported
locally only on request.

## License

No `LICENSE` file is included. Contact the repository owner before redistributing
the app.
