#!/usr/bin/env python3
"""Convert a Tibetan-Chinese MDX dictionary into an Android-ready SQLite DB.

Schema:
  words(id, headword, compact, syl)      - one row per unique headword
  senses(id, word_id, html, plain)       - one row per definition (multi-sense kept)
  words_fts                              - FTS5 over headword/compact/syl/plain

  headword: original headword with tsheg separators
  compact:  headword with tsheg removed, for input without separators
  syl:      space-separated syllables, token source for FTS5 + segmentation
  html:     definition HTML stripped of Word-specific bloat, for WebView
  plain:    plain text of the definition, for preview and Chinese->Tibetan lookup
"""

import sys
import re
import sqlite3

sys.path.insert(0, "/root/.codebuddy/artifact/2f8a7d30-9c21-4f0b-1d9d-d90749705000/tibetan_dict/venv/lib/python3.11/site-packages")
from mdict_utils.base.readmdict import MDX
from bs4 import BeautifulSoup

SRC = "/root/.codebuddy/artifact/2f8a7d30-9c21-4f0b-1d9d-d90749705000/tibetan_dict/dict.mdx"
OUT = "/root/.codebuddy/artifact/2f8a7d30-9c21-4f0b-1d9d-d90749705000/tibetan_dict/dict.db"

TSHEG = "\u0f0b"  # Tibetan tsheg mark (་) used between syllables
SHAD = "\u0f0d"   # Tibetan shad (།), sentence terminator


def syllables(word: str) -> list[str]:
    """Split a Tibetan word into syllable tokens by the tsheg delimiter."""
    return [s for s in word.split(TSHEG) if s]


def clean_definition(raw: str) -> tuple[str, str]:
    """Return (lightweight html, plain text) from a raw MDX definition."""
    soup = BeautifulSoup(raw, "html.parser")
    for tag in soup(["style", "script", "head"]):
        tag.decompose()
    # Strip all presentation attributes but keep structural tags and text.
    for tag in soup.find_all(True):
        tag.attrs = {}
    html = str(soup)
    html = re.sub(r"\s+", " ", html).strip()
    plain = soup.get_text(separator=" ")
    plain = re.sub(r"\s+", " ", plain).strip()
    return html, plain


def main() -> None:
    mdx = MDX(SRC, "UTF-8", False, None)
    print(f"MDX entries: {len(mdx)}", flush=True)

    con = sqlite3.connect(OUT)
    con.execute("PRAGMA journal_mode=OFF")
    con.execute("PRAGMA synchronous=OFF")
    con.executescript(
        """
        DROP TABLE IF EXISTS words;
        DROP TABLE IF EXISTS senses;
        DROP TABLE IF EXISTS words_fts;
        DROP TABLE IF EXISTS meta;

        CREATE TABLE words(
            id INTEGER PRIMARY KEY,
            headword TEXT NOT NULL,
            compact  TEXT NOT NULL,
            syl      TEXT NOT NULL
        );
        CREATE TABLE senses(
            id INTEGER PRIMARY KEY,
            word_id INTEGER NOT NULL,
            html TEXT NOT NULL,
            plain TEXT NOT NULL
        );
        CREATE INDEX idx_senses_word ON senses(word_id);
        CREATE INDEX idx_words_headword ON words(headword);
        CREATE INDEX idx_words_compact ON words(compact);

        CREATE VIRTUAL TABLE words_fts USING fts5(
            headword, compact, syl, plain,
            content='words', content_rowid='id',
            tokenize='unicode61'
        );
        CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT);
        """
    )

    word_ids: dict[str, int] = {}
    pending_senses: list[tuple[int, str, str]] = []
    next_id = 1

    for idx, (key, value) in enumerate(mdx.items()):
        try:
            headword = key.decode("utf-8").strip()
            raw_def = value.decode("utf-8")
        except UnicodeDecodeError:
            continue
        if not headword:
            continue

        wid = word_ids.get(headword)
        if wid is None:
            wid = next_id
            word_ids[headword] = wid
            next_id += 1
            compact = headword.replace(TSHEG, "")
            syl = " ".join(syllables(headword))
            con.execute(
                "INSERT INTO words(id, headword, compact, syl) VALUES(?,?,?,?)",
                (wid, headword, compact, syl),
            )
        html, plain = clean_definition(raw_def)
        pending_senses.append((wid, html, plain))

        if (idx + 1) % 20000 == 0:
            print(f"  parsed {idx + 1}...", flush=True)

    con.executemany(
        "INSERT INTO senses(word_id, html, plain) VALUES(?,?,?)", pending_senses
    )
    # FTS5 external-content index must be fed rows explicitly; plain lives in
    # senses, so build a temporary inline index for full-text Chinese lookup.
    con.execute("DROP TABLE IF EXISTS words_fts")
    con.executescript(
        """
        CREATE VIRTUAL TABLE words_fts USING fts5(
            headword, compact, syl,
            content='words', content_rowid='id',
            tokenize='unicode61'
        );
        CREATE VIRTUAL TABLE senses_fts USING fts5(
            plain, content='senses', content_rowid='id', tokenize='unicode61'
        );
        """
    )
    con.execute("INSERT INTO words_fts(words_fts) VALUES('rebuild')")
    con.execute("INSERT INTO senses_fts(senses_fts) VALUES('rebuild')")
    con.executemany(
        "INSERT INTO meta(key,value) VALUES(?,?)",
        [
            ("source", "Tibetan-Chinese dictionary (MDX 2.0)"),
            ("total_entries", str(len(mdx))),
            ("unique_headwords", str(len(word_ids))),
            ("total_senses", str(len(pending_senses))),
            ("schema_version", "2"),
        ],
    )
    con.commit()

    # Report sizes.
    pages = con.execute("PRAGMA page_count").fetchone()[0]
    size = con.execute("PRAGMA page_size").fetchone()[0] * pages
    con.close()
    print(
        f"DONE: {len(word_ids)} words, {len(pending_senses)} senses, "
        f"db={size / 1024 / 1024:.1f} MB -> {OUT}",
        flush=True,
    )


if __name__ == "__main__":
    main()
