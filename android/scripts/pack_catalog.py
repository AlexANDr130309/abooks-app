"""Rebuild the small, read-only Android catalog from the backend snapshot."""

import gzip
import re
import shutil
import sqlite3
import tempfile
from contextlib import closing
from pathlib import Path

ANDROID = Path(__file__).resolve().parents[1]
SOURCE = ANDROID.parent / "data/catalog.sqlite"
ASSET = ANDROID / "app/src/main/assets/catalog.abz"

# Android's SQLite lower() is ASCII-only. Pre-normalize Cyrillic and initials
# (e.g. S-T-I-K-S) at build time instead of converting 100k rows per query.
INITIALS = re.compile(r"\b\w(?:[.\s/_·–—-]+\w\b){2,}")


def terms(value):
    value = value.lower().replace("ё", "е")
    return INITIALS.sub(lambda m: "".join(c for c in m[0] if c.isalnum()), value)


def rows(source, genre_ids):
    for (book_id, title, author, narrator, genres, slug, duration, cover,
         page, cycle, number) in source.execute("""
        SELECT id, title, author, narrator, genres, primary_genre_slug,
               duration_sec, cover_url, page_url, cycle, cycle_number
        FROM books ORDER BY added_date DESC, id DESC
    """):
        cycle = cycle or ""
        if number is not None:
            cycle += f" · {number}"
        words = terms(" ".join([title, author, narrator, genres, cycle]))
        yield (book_id, title, author, narrator, genres, duration or 0, cover, page,
               cycle, genre_ids.get(slug), words)


def build(source, target):
    # No FTS5/trigram extension required on the device. rowid preserves release
    # order and is also the tie-breaker in search results.
    target.executescript("""
        CREATE TABLE genres(slug TEXT, title TEXT);
        CREATE TABLE books(
            id INTEGER, title TEXT, author TEXT, narrator TEXT, genres TEXT,
            duration INTEGER, cover TEXT, page TEXT, cycle TEXT, genre_id INTEGER, words TEXT
        );
    """)
    genres = source.execute("""
        SELECT primary_genre_slug, MIN(primary_genre) FROM books
        WHERE primary_genre_slug <> '' GROUP BY primary_genre_slug
        ORDER BY COUNT(*) DESC, MIN(primary_genre)
    """).fetchall()
    target.executemany("INSERT INTO genres VALUES (?, ?)", genres)
    ids = {slug: n for n, (slug, _) in enumerate(genres, 1)}
    target.executemany("INSERT INTO books VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", rows(source, ids))
    target.execute("CREATE INDEX genre_filter ON books(genre_id)")
    target.commit()
    total = target.execute("SELECT COUNT(DISTINCT id) FROM books").fetchone()[0]
    if total == 0 or total != source.execute("SELECT COUNT(*) FROM books").fetchone()[0]:
        raise ValueError("Incomplete Android catalog")
    print(f"{total:,} books, {len(genres)} genres")


def main():
    ASSET.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        source_path = SOURCE
        if not source_path.exists():
            source_path = Path(tmp) / "source.sqlite"
            with gzip.open(SOURCE.with_suffix(".sqlite.gz"), "rb") as src, source_path.open("wb") as dst:
                shutil.copyfileobj(src, dst)
        db_path = Path(tmp) / "android.sqlite"
        with closing(sqlite3.connect(source_path.as_uri() + "?mode=ro", uri=True)) as src:
            with closing(sqlite3.connect(db_path)) as dst:
                build(src, dst)

        packed = ASSET.with_suffix(".tmp")
        with db_path.open("rb") as src, packed.open("wb") as raw:
            with gzip.GzipFile(filename="", fileobj=raw, mode="wb", mtime=0) as dst:
                shutil.copyfileobj(src, dst)
        packed.replace(ASSET)
        print(f"{ASSET.name}: {ASSET.stat().st_size:,} bytes in APK, {db_path.stat().st_size:,} unpacked")


if __name__ == "__main__":
    main()
