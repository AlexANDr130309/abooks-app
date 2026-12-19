import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { decodeStrDecode, extractExpiresAt, parsePlaylist } from '../src/source/playlistDecoder.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const fixture = fs.readFileSync(path.join(__dirname, 'fixtures', 'book-185843.html'), 'utf8');

function rawFromFixture(): string {
  const match = fixture.match(/var file = strDecode\("([^"]+)"\)/);
  assert.ok(match, 'fixture must contain strDecode call');
  return match[1];
}

test('decodeStrDecode decodes a real playlist blob', () => {
  const decoded = decodeStrDecode(rawFromFixture());
  assert.match(decoded, /^\[\{"title":"1","file":"https:\/\/1s\.abooka\.casa\/a\/[0-9a-f]+\/\d{10}\/185843\/1\/1\.mp3"\}/);
  const parsed = JSON.parse(decoded) as Array<{ title: string; file: string }>;
  assert.equal(parsed.length, 32);
});

test('parsePlaylist returns 32 playable tracks with expiry', () => {
  const tracks = parsePlaylist(rawFromFixture());
  assert.equal(tracks.length, 32);
  assert.deepEqual(tracks[0], {
    index: 1,
    title: '1',
    url: tracks[0].url,
  });
  assert.match(tracks[0].url, /^https:\/\/1s\.abooka\.casa\/a\/[0-9a-f]+\/\d{10}\/185843\/1\/1\.mp3$/);
  assert.equal(tracks[31].index, 32);
  assert.equal(tracks[31].title, '32');
  assert.match(tracks[31].url, /\/32\.mp3$/);
  assert.equal(extractExpiresAt(tracks), 1797761777);
});

test('parsePlaylist tolerates malformed data', () => {
  assert.deepEqual(parsePlaylist('not-a-valid-blob'), []);
  assert.deepEqual(parsePlaylist('W10='), []); // decodes to "[]"
  assert.equal(extractExpiresAt([{ url: 'https://example.com/1.mp3' }]), null);
});
