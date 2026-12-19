import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import { parseArgs } from 'node:util';
import { DatabaseSync } from 'node:sqlite';

/**
 * Packs data/catalog.sqlite into data/catalog.sqlite.gz for deployment.
 *
 * The uncompressed catalog is usually >100 MB (GitHub's file limit), while
 * the gzipped file stays small enough to commit/deploy. The runtime
 * (src/db.ts) transparently decompresses the .gz into /tmp on cold start
 * when the uncompressed file is not present.
 */
function main(): void {
  const { values } = parseArgs({
    options: {
      db: { type: 'string', default: path.join(process.cwd(), 'data', 'catalog.sqlite') },
    },
    allowPositionals: false,
  });

  const dbPath = path.resolve(values.db as string);
  if (!fs.existsSync(dbPath)) {
    throw new Error(`Catalog DB not found: ${dbPath}. Run "npm run crawl" first.`);
  }

  // Validate/checkpoint the database before packing so no -wal/-shm data is lost.
  const db = new DatabaseSync(dbPath);
  db.exec('PRAGMA wal_checkpoint(TRUNCATE)');
  db.exec('PRAGMA journal_mode = DELETE');
  const countRow = db.prepare('SELECT COUNT(*) AS c FROM books').get() as { c: number };
  const integrity = db.prepare('PRAGMA integrity_check').get() as { integrity_check?: string } | undefined;
  db.close();

  if (integrity?.integrity_check && integrity.integrity_check !== 'ok') {
    throw new Error(`Catalog integrity check failed: ${integrity.integrity_check}`);
  }

  const raw = fs.readFileSync(dbPath);
  const gzPath = `${dbPath}.gz`;
  const gz = zlib.gzipSync(raw, { level: 9 });
  const tmpPath = `${gzPath}.tmp`;
  fs.writeFileSync(tmpPath, gz);
  fs.renameSync(tmpPath, gzPath);

  console.log(
    `[pack] books=${countRow.c} raw=${(raw.length / 1024 / 1024).toFixed(1)}MB gz=${(gz.length / 1024 / 1024).toFixed(1)}MB -> ${gzPath}`,
  );
}

try {
  main();
} catch (error) {
  console.error('[pack] error:', error instanceof Error ? error.message : error);
  process.exitCode = 1;
}
