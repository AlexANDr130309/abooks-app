import assert from 'node:assert/strict';
import test from 'node:test';
import {
  decodeHtmlEntities,
  parseAddedDate,
  parseBitrateKbps,
  parseDurationSec,
  parseSizeBytes,
  parseYear,
  stripTags,
} from '../src/utils/text.js';

test('text helpers handle Russian metadata formats', () => {
  assert.equal(decodeHtmlEntities('&laquo;Книга&raquo; &amp; &#171;автор&#187;'), '«Книга» & «автор»');
  assert.equal(stripTags('<b>Федоров <i>Кирилл</i></b><br> &nbsp; '), 'Федоров Кирилл');

  assert.equal(parseDurationSec('09:58:04'), 35884);
  assert.equal(parseDurationSec('00:29:48'), 1788);
  assert.equal(parseDurationSec('bad'), null);

  assert.equal(parseSizeBytes('[411 Мб]'), 411 * 1024 * 1024);
  assert.equal(parseSizeBytes('1,5 Гб'), Math.round(1.5 * 1024 ** 3));
  assert.equal(parseSizeBytes('96 kb/s'), null);
  assert.equal(parseSizeBytes('96 kb/s'), null, 'bitrate must not be parsed as size');

  assert.equal(parseBitrateKbps('96 kb/s'), 96);
  assert.equal(parseBitrateKbps('VBR 80–100 kbps'), 90);
  assert.equal(parseBitrateKbps('128 kbps'), 128);
  assert.equal(parseBitrateKbps('no bitrate'), null);

  assert.equal(parseAddedDate('19.12.26'), '2026-12-19');
  assert.equal(parseAddedDate('05.01.2025'), '2025-01-05');
  assert.equal(parseAddedDate('2026-12-19'), '2026-12-19');
  assert.equal(parseYear('2026'), 2026);
});
