import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { parseBookPage, parseListingPage } from '../src/source/bazaParser.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const listingHtml = fs.readFileSync(path.join(__dirname, 'fixtures', 'listing-page-1.html'), 'utf8');
const bookHtml = fs.readFileSync(path.join(__dirname, 'fixtures', 'book-185843.html'), 'utf8');

test('parseListingPage parses all 11 books and pagination', () => {
  const page = parseListingPage(listingHtml);
  assert.equal(page.totalPages, 9801);
  assert.equal(page.items.length, 11);

  const first = page.items[0];
  assert.equal(first.id, 185934);
  assert.equal(first.title, 'Расследования Зои Бентли');
  assert.equal(first.author, 'Омер Майк');
  assert.deepEqual(first.authors, ['Омер Майк']);
  assert.equal(first.narrator, 'Греб Елена');
  assert.equal(first.genres, 'Детективы, триллеры');
  assert.deepEqual(first.genreList, ['Детективы, триллеры']);
  assert.equal(first.primaryGenreSlug, 'detektivy-trillery');
  assert.equal(first.durationSec, 120903);
  assert.equal(first.addedDate, '2026-12-19');
  assert.equal(first.cycle, null);
  assert.match(first.coverUrl ?? '', /^https:\/\/baza-knig\.top\/uploads\/posts\/2026-12\/.+\.webp$/);
  assert.match(first.pagePath, /^\/detektivy-trillery\/185934-rassledovanija-zoi-bentli-majk-omer\.html$/);
  assert.equal(first.pageUrl, `https://baza-knig.top${first.pagePath}`);
  assert.ok(first.description && first.description.length > 20);
});

test('parseListingPage parses multiple authors, cycle and series number', () => {
  const page = parseListingPage(listingHtml);
  const withCycle = page.items.find((item) => item.id === 185933);
  assert.ok(withCycle);
  assert.equal(withCycle.cycle, 'Сыщица в белом халате');
  assert.equal(withCycle.cycleNumber, 14);

  const multiAuthor = page.items.find((item) => item.id === 185932);
  assert.ok(multiAuthor);
  assert.deepEqual(multiAuthor.authors, ['Коэн Анна', 'Дашкевич Виктор', 'Понизовская Мария']);
  assert.equal(multiAuthor.narrators.length, 9);
});

test('parseBookPage extracts metadata, voice and 32 tracks', () => {
  const parsed = parseBookPage(bookHtml);
  const meta = parsed.metadata;
  assert.equal(meta.author, 'Шилдс Фелисити');
  assert.deepEqual(meta.authors, ['Шилдс Фелисити']);
  assert.equal(meta.narrator, 'Федоров Кирилл');
  assert.deepEqual(meta.narrators, ['Федоров Кирилл']);
  assert.equal(meta.year, 2026);
  assert.equal(meta.durationSec, 35884);
  assert.equal(meta.genres, 'Детективы, триллеры');
  assert.equal(meta.primaryGenreSlug, 'detektivy-trillery');
  assert.equal(meta.sizeBytes, 411 * 1024 * 1024);
  assert.equal(meta.bitrateKbps, 96);
  assert.equal(meta.addedDate, '2026-12-18');
  assert.match(meta.coverUrl ?? '', /^https:\/\/baza-knig\.top\/uploads\/posts\/2026-12\/.+\.webp$/);
  assert.ok(meta.description && meta.description.includes('Атмосферный детективный квест'));

  assert.equal(parsed.voices.length, 1);
  const voice = parsed.voices[0];
  assert.equal(voice.voiceId, 1);
  assert.equal(voice.narrator, 'Федоров Кирилл');
  assert.equal(voice.tracks.length, 32);
  assert.equal(voice.expiresAt, 1797761777);
  assert.equal(voice.tracks[0].title, '1');
  assert.match(voice.tracks[0].url, /^https:\/\/1s\.abooka\.casa\/a\//);
});

test('parseBookPage parses multiple voice tabs', () => {
  const raw = bookHtml.match(/strDecode\("([^"]+)"\)/)?.[1];
  assert.ok(raw);
  const extraSection = `
    <section id="content-tab2">
      <button class="create_archive" data-id="185843" data-voice="2">.mp3</button>
      Озвучивает: <a href="/reader/2/">Другой Чтец</a><br>
      <script>var file = strDecode("${raw}");</script>
    </section>`;
  const parsed = parseBookPage(bookHtml + extraSection);
  assert.deepEqual(
    parsed.voices.map((voice) => [voice.voiceId, voice.narrator, voice.tracks.length]),
    [
      [1, 'Федоров Кирилл', 32],
      [2, 'Другой Чтец', 32],
    ],
  );
});
