"""Rebuild the small, read-only Android catalog from the backend snapshot."""

import gzip
import json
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


def identity(value):
    return " ".join(value.lower().replace("ё", "е").split())


def rows(source, genre_ids):
    for (book_id, title, author, authors_json, narrator, genres, slug, duration, cover,
         page, cycle, number) in source.execute("""
        SELECT id, title, author, authors_json, narrator, genres, primary_genre_slug,
               duration_sec, cover_url, page_url, cycle, cycle_number
        FROM books ORDER BY added_date DESC, id DESC
    """):
        cycle = cycle or ""
        words = terms(" ".join([title, author, narrator, genres, cycle, str(number or "")]))
        yield (book_id, title, author, narrator, genres, duration or 0, cover, page,
               cycle, genre_ids.get(slug), words, authors_json, number, identity(cycle))


def build_relationships(target):
    # Identical cycle names can refer to unrelated authors. Merge author groups
    # only when they share authorship of a book within that cycle.
    parents = {}
    seen = {}
    author_links = []
    series_books = []

    def root(book_id):
        while parents[book_id] != book_id:
            parents[book_id] = parents[parents[book_id]]
            book_id = parents[book_id]
        return book_id

    for book_id, author, authors_json, cycle in target.execute(
        "SELECT id, author, authors, cycle_key FROM books"
    ):
        names = json.loads(authors_json) or ([author] if author else [])
        authors = set(identity(name) for name in names if name.strip())
        author_links.extend((name, book_id) for name in sorted(authors))
        if not cycle:
            continue
        parents[book_id] = book_id
        series_books.append(book_id)
        for name in authors or {""}:
            key = (cycle, name)
            other = seen.setdefault(key, book_id)
            first, second = sorted((root(book_id), root(other)))
            parents[second] = first
    target.executemany("INSERT INTO book_authors VALUES (?, ?)", author_links)
    target.executemany("UPDATE books SET series_id = ? WHERE id = ?",
                       ((root(book_id), book_id) for book_id in series_books))


def build(source, target):
    # No FTS5/trigram extension required on the device. rowid preserves release
    # order and is also the tie-breaker in search results.
    target.executescript("""
        CREATE TABLE genres(slug TEXT, title TEXT);
        CREATE TABLE books(
            id INTEGER UNIQUE, title TEXT, author TEXT, narrator TEXT, genres TEXT,
            duration INTEGER, cover TEXT, page TEXT, cycle TEXT, genre_id INTEGER, words TEXT,
            authors TEXT, cycle_number INTEGER, cycle_key TEXT, series_id INTEGER
        );
        CREATE TABLE book_authors(author_key TEXT, book_id INTEGER,
            PRIMARY KEY(author_key, book_id)) WITHOUT ROWID;
    """)
    genres = source.execute("""
        SELECT primary_genre_slug, MIN(primary_genre) FROM books
        WHERE primary_genre_slug <> '' GROUP BY primary_genre_slug
        ORDER BY COUNT(*) DESC, MIN(primary_genre)
    """).fetchall()
    target.executemany("INSERT INTO genres VALUES (?, ?)", genres)
    ids = {slug: n for n, (slug, _) in enumerate(genres, 1)}
    target.executemany("""INSERT INTO books
        (id, title, author, narrator, genres, duration, cover, page, cycle, genre_id,
         words, authors, cycle_number, cycle_key)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", rows(source, ids))
    build_relationships(target)
    target.execute("CREATE INDEX genre_filter ON books(genre_id)")
    target.execute("CREATE INDEX series_filter ON books(series_id)")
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
