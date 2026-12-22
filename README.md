# ABooks

Бэкенд для приложения-аудиокниотеки: поиск по каталогу `baza-knig.top` и получение прямых ссылок на MP3.
Бэкенд **не хранит и не проксирует аудио**: приложение получает JSON со ссылками и качает/стримит файлы
напрямую с CDN (`*.abooka.casa` или `archive.org`).

Предназначен для деплоя на **Vercel Hobby** (одна Node.js-функция, без внешней БД).

---

## Статус

- Каталог собран полностью: **9 801 / 9 801 страница**, **107 318 книг**, ошибок нет.
- Период книг в каталоге: `2017-11-19` … `2026-12-19`.
- `data/catalog.sqlite.gz` (54 МБ) в репозитории и в деплое; сырая база `data/catalog.sqlite` (~265 МБ) в git не коммитится.
- Бэкенд задеплоен на Vercel: **https://abooks-app.vercel.app** (team `alexandr130309s-projects`, project `abooks-app`, region `fra1`).
- Проверено на проде: `/api/health` → 200 (`books: 107318`), поиск, жанры, `manifest` (включая Range-загрузку MP3 с CDN).
- Тесты: 22/22, `npm run typecheck` проходит.

## Android и обновления

[Скачать ABooks 1.4 для Android](https://abooks-android-updates.vercel.app/ABooks-5.apk)

Если установлена версия 1.3 или новее, откройте приложение и нажмите «Обновить», когда появится предложение. Для версий до 1.3 установите APK по ссылке поверх старой версии. При первом обновлении из ABooks Android запросит разрешение на установку приложений, затем потребуется подтвердить установку. Библиотека, загрузки, закладки и прогресс сохраняются.

### Выпуск новой версии

1. Увеличьте `versionCode` и обновите `versionName` в [android/app/build.gradle.kts](android/app/build.gradle.kts).
2. Убедитесь, что доступны JDK 17, Android SDK 35 с Build Tools 35.0.0, Python 3 и Vercel CLI. Должны быть настроены `JAVA_HOME` и `ANDROID_HOME`, а Vercel CLI должен иметь доступ к команде `alexandr-shalanin`.
3. Используйте существующий ключ подписи из приватной папки `android/signing/`. Храните резервную копию ключа и пароля вне GitHub.
4. Из корня проекта запустите

   ```bash
   python3 android/scripts/publish.py
   ```

Скрипт запускает Android-тесты, собирает подписанный APK, проверяет сертификат и номер версии, публикует APK и метаданные на Vercel и сверяет SHA-256 опубликованного файла. Локальная копия доступна в `dist/ABooks.apk`. Для уже собранного и протестированного релиза можно использовать `--built`.

Проект доставки APK — `abooks-android-updates` в команде `alexandr-shalanin`. Приложение получает метаданные из [latest.json](https://abooks-android-updates.vercel.app/latest.json). APK публикуется по адресу `https://abooks-android-updates.vercel.app/ABooks-<versionCode>.apk`. Хостинг каталога и публикация Android-релизов независимы. Коммит в GitHub сохраняет исходный код, а скрипт публикации выпускает обновление для пользователей.

Подробное руководство по Android находится в [android/README.md](android/README.md).

---

## Для разработчика приложения (TL;DR)

- Все ответы — JSON, `UTF-8`, только метод `GET` (плюс `OPTIONS` для CORS).
- **Базовый URL** после деплоя: `https://<ваш-проект>.vercel.app` (ниже обозначен как `API_BASE_URL`).
- Аудио через бэкенд **не идёт** — только JSON. Ссылки в `manifest` качаются напрямую с CDN.
- Авторизация не нужна, пока на сервере не задан `API_KEY` (см. раздел «Авторизация»).
- Основной сценарий:
  1. `GET /api/search?q=...` — найти книгу;
  2. `GET /api/books/:id` — карточка книги (опционально, если нужно показать детали до скачивания);
  3. `GET /api/books/:id/manifest?voice=...` — получить список MP3-ссылок;
  4. скачать треки напрямую по `url` (с поддержкой `Range`/докачки) и сохранить локально.

---

## Базовый URL для приложения

Бэкенд задеплоен. В приложении используется константа:

```ts
const API_BASE_URL = 'https://abooks-app.vercel.app';
```

Если позже на Vercel будет задан `API_KEY`, приложение должно добавлять заголовок:

```http
Authorization: Bearer <API_KEY>
```

или

```http
X-Api-Key: <API_KEY>
```

`GET /api/health` всегда доступен без ключа.

---

## Эндпоинты

| Метод | Путь | Назначение |
|---|---|---|
| `GET` | `/` | Служебная информация и список эндпоинтов |
| `GET` | `/api/health` | Проверка сервиса и статистика каталога |
| `GET` | `/api/search` | Поиск и листинг книг |
| `GET` | `/api/genres` | Жанры с количеством книг |
| `GET` | `/api/books/:id` | Метаданные одной книги |
| `GET` | `/api/books/:id/manifest` | Голоса и прямые MP3-ссылки для скачивания |

### `GET /api/health`

```json
{
  "ok": true,
  "service": "abooks-backend",
  "catalog": {
    "books": 107318,
    "totalPages": 9801,
    "builtAt": "2026-12-19T15:00:03.251Z",
    "crawledPages": 9801,
    "failedPages": 0,
    "baseUrl": "https://baza-knig.top"
  }
}
```

Если база отсутствует или не распаковалась, вернётся `503`:

```json
{
  "ok": false,
  "service": "abooks-backend",
  "error": { "code": "CATALOG_NOT_READY", "message": "Catalog database has not been built yet" }
}
```

По этому эндпоинту удобно показывать «сервер доступен / каталог готов» и, при желании, общее число книг.

---

### `GET /api/search`

Параметры запроса:

| Параметр | Тип | По умолчанию | Описание |
|---|---|---|---|
| `q` | string | `""` | Поисковая строка (до 200 символов). Без `q` возвращает последние добавленные книги |
| `limit` | integer `1..50` | `20` | Размер страницы |
| `offset` | integer `>= 0` | `0` | Смещение (для пагинации) |
| `page` | integer `>= 1` | — | Альтернатива `offset`: номер страницы (1-based). Игнорируется, если передан `offset` |
| `genre` | string | — | Фильтр по жанру: slug (`detektivy-trillery`) или название (`Детективы`) |
| `sort` | string | `relevance` при `q`, иначе `newest` | `relevance`, `newest`, `oldest`, `duration_asc`, `duration_desc` |

Особенности поиска:

- токены от 3 символов — FTS5 trigram (подстрока, регистронезависимо); несколько слов объединяются по `AND`;
- токены из 1–2 символов ищутся по предвычисленному нижнему регистру;
- аббревиатуры через дефис (`S-T-I-K-S`, `С-Т-И-К-С`) ищутся как слитная фраза (`stiks` / `стикс`),
  а не как набор отдельных букв;
- морфология не поддерживается: запрос `Пушкин` найдёт `Пушкина`, но `Пушкина` не найдёт `Пушкин`;
- `relevance` работает для обычных текстовых запросов; для аббревиатур/коротких запросов сортировка
  фактически падает на `newest`, поэтому для предсказуемости можно передавать `sort` явно.

Ответ `200`:

```json
{
  "query": "Пушкин",
  "total": 260,
  "limit": 20,
  "offset": 0,
  "hasMore": true,
  "items": [
    {
      "id": 185843,
      "title": "Клуб искателей мертвецов",
      "author": "Шилдс Фелисити",
      "authors": ["Шилдс Фелисити"],
      "narrator": "Федоров Кирилл",
      "narrators": ["Федоров Кирилл"],
      "genres": "Детективы, триллеры",
      "genreList": ["Детективы, триллеры"],
      "primaryGenre": "Детективы, триллеры",
      "primaryGenreSlug": "detektivy-trillery",
      "cycle": null,
      "cycleNumber": null,
      "durationSec": 35884,
      "year": null,
      "bitrateKbps": null,
      "sizeBytes": null,
      "coverUrl": "https://baza-knig.top/uploads/posts/2026-12/1797571010_logo.webp",
      "pageUrl": "https://baza-knig.top/detektivy-trillery/185843-klub-iskatelej-mertvecov-felisiti-shilds.html",
      "pagePath": "/detektivy-trillery/185843-klub-iskatelej-mertvecov-felisiti-shilds.html",
      "description": "Атмосферный детективный квест, где мрачные секреты небольшого городка…",
      "addedDate": "2026-12-18"
    }
  ]
}
```

Важно про поля:

- `description` в поиске — обрезанный сниппет (~180 символов).
- `year`, `bitrateKbps`, `sizeBytes` в поиске и `/api/books/:id` обычно `null` (в листинге этих данных нет);
  они заполняются в ответе `manifest`, когда сервер загружает страницу книги.
- `durationSec`, `year`, `cycle`, `cycleNumber`, `coverUrl`, `primaryGenreSlug` могут быть `null`.
- `author`, `narrator`, `genres` — готовые строки для отображения; `authors`, `narrators`, `genreList` — массивы.

Примеры:

```bash
curl "$API_BASE_URL/api/search?q=$(python3 -c 'import urllib.parse;print(urllib.parse.quote("Гарри Поттер"))')&limit=10"
curl "$API_BASE_URL/api/search?limit=20&sort=newest"
curl "$API_BASE_URL/api/search?genre=detektivy-trillery&sort=duration_desc&limit=20"
curl "$API_BASE_URL/api/search?q=$(python3 -c 'import urllib.parse;print(urllib.parse.quote("S-T-I-K-S"))')&limit=20"
curl "$API_BASE_URL/api/search?q=$(python3 -c 'import urllib.parse;print(urllib.parse.quote("С-Т-И-К-С"))')&limit=20"
```

---

### `GET /api/genres`

Возвращает основные жанры (по `primaryGenreSlug`) с количеством книг:

```json
{
  "items": [
    { "slug": "fantastika-fentezii", "title": "Фантастика, фэнтези", "count": 19015 },
    { "slug": "detektivy-trillery", "title": "Детективы, триллеры", "count": 12160 },
    { "slug": "roman-proza", "title": "Роман, проза", "count": 10772 }
  ]
}
```

Подходит для экрана фильтров/чипов. У некоторых книг основной жанр может быть `null` — они не попадут в счётчики.

---

### `GET /api/books/:id`

`id` — целое положительное число из ответа поиска (`item.id`). Возвращает один объект книги (та же структура,
что и элемент `items` в поиске) **без обёртки**:

```json
{
  "id": 1062,
  "title": "Цвет ее глаз (S-T-I-K-S.)",
  "author": "Каменистый Артем",
  "authors": ["Каменистый Артем"],
  "narrator": "Полонецкая Елена",
  "narrators": ["Полонецкая Елена"],
  "genres": "Боевик / Постапокалипсис / Фантастика, фэнтези / S-T-I-K-S",
  "genreList": ["Боевик", "Постапокалипсис", "Фантастика, фэнтези", "S-T-I-K-S"],
  "primaryGenre": "Боевик",
  "primaryGenreSlug": "boevik",
  "cycle": "S-T-I-K-S : Приключения Элли",
  "cycleNumber": 1,
  "durationSec": 8184,
  "year": null,
  "bitrateKbps": null,
  "sizeBytes": null,
  "coverUrl": "https://...",
  "pageUrl": "https://...",
  "pagePath": "/...",
  "description": "...",
  "addedDate": "2018-01-13"
}
```

Ошибки: `400 INVALID_ID`, `404 BOOK_NOT_FOUND`.

---

### `GET /api/books/:id/manifest`

Главный эндпоинт для скачивания. Сервер загружает страницу книги с `baza-knig.top`, декодирует плейлист
(включая `strDecode`) и возвращает прямые MP3-ссылки по голосам/озвучкам.

Параметр `voice` (необязательный, целое положительное число) — вернуть только один голос.
Без `voice` возвращаются все озвучки книги.

Ответ `200` (сокращённо):

```json
{
  "book": {
    "id": 185843,
    "title": "Клуб искателей мертвецов",
    "author": "Шилдс Фелисити",
    "authors": ["Шилдс Фелисити"],
    "narrator": "Федоров Кирилл",
    "narrators": ["Федоров Кирилл"],
    "genres": "Детективы, триллеры",
    "genreList": ["Детективы, триллеры"],
    "primaryGenre": "Детективы, триллеры",
    "primaryGenreSlug": "detektivy-trillery",
    "cycle": null,
    "cycleNumber": null,
    "durationSec": 35884,
    "year": 2026,
    "bitrateKbps": 96,
    "sizeBytes": 430964736,
    "coverUrl": "https://baza-knig.top/uploads/posts/2026-12/1797571010_logo.webp",
    "pageUrl": "https://baza-knig.top/detektivy-trillery/185843-klub-iskatelej-mertvecov-felisiti-shilds.html",
    "pagePath": "/detektivy-trillery/185843-klub-iskatelej-mertvecov-felisiti-shilds.html",
    "description": "…до 1000 символов…",
    "addedDate": "2026-12-18"
  },
  "voices": [
    {
      "voiceId": 1,
      "narrator": "Федоров Кирилл",
      "trackCount": 32,
      "expiresAt": 1797761914,
      "tracks": [
        { "index": 1, "title": "1", "url": "https://1s.abooka.casa/a/<hash>/1797761914/185843/1/1.mp3" },
        { "index": 2, "title": "2", "url": "https://1s.abooka.casa/a/<hash>/1797761914/185843/1/2.mp3" }
      ]
    }
  ],
  "expiresAt": 1797761914,
  "resolvedAt": "2026-12-19T10:20:00.000Z",
  "cached": false
}
```

Что важно знать приложению:

- `book` в `manifest` — та же книга из каталога, но с полями, дозаполненными со страницы книги (`year`,
  `bitrateKbps`, `sizeBytes`, более длинное `description`).
- `voices` — массив озвучек. У книги может быть несколько (разные чтецы/варианты), обычно одна.
  `voiceId` нужно передавать в `?voice=`, если пользователь выбрал конкретного чтеца.
- `tracks[]` уже упорядочены по `index`; `title` у треков часто просто номер (`"1"`, `"2"`), но может быть и
  осмысленным названием — используй его только для отображения.
- `url` — прямой HTTP(S)-адрес MP3. Скачивать нужно **напрямую с этого URL**, не через бэкенд.
  Поддерживается `Range` (докачка/возобновление).
- `expiresAt` — Unix-время (секунды) окончания подписи ссылок (обычно ~24 ч), либо `null` для старых ссылок
  `archive.org`. Если `expiresAt === null` — ориентироваться на ошибки загрузки (403/404): тогда запросить
  manifest заново.
- Сервер кэширует разобранную страницу в памяти на ~5 минут; поле `cached: true` означает, что ответ взят
  из этого кэша. На клиенте на это можно не ориентироваться.
- После истечения подписи или при ошибках 403/404/410 по треку — заново запросить `/manifest`, получить
  свежие ссылки и продолжить скачивание (индексы/названия треков сохраняются).
- Для ссылок `*.abooka.casa` достаточно обычного `User-Agent`; заголовок `Authorization` (API_KEY) на CDN
  **не отправлять** — он относится только к нашему API.

Ошибки:

| HTTP | `error.code` | Когда |
|---|---|---|
| `400` | `INVALID_ID` | `id` не положительное целое |
| `400` | `INVALID_REQUEST` | `voice` не целое положительное |
| `404` | `BOOK_NOT_FOUND` | Книги с таким `id` нет в каталоге |
| `404` | `VOICE_NOT_FOUND` | В manifest нет озвучки с таким `voice` |
| `404` | `UPSTREAM_NOT_FOUND` | Страница книги вернула 404/410 на источнике |
| `502` | `MANIFEST_NOT_FOUND` | На странице книги не нашлось треков |
| `502` | `UPSTREAM_UNAVAILABLE` | Источник недоступен/таймаут |

Пример:

```bash
curl "$API_BASE_URL/api/books/185843/manifest"
curl "$API_BASE_URL/api/books/185843/manifest?voice=1"
```

---

## Модели данных (TypeScript)

```ts
export interface Book {
  id: number;
  title: string;
  author: string;
  authors: string[];
  narrator: string;
  narrators: string[];
  genres: string;
  genreList: string[];
  primaryGenre: string | null;
  primaryGenreSlug: string | null;
  cycle: string | null;
  cycleNumber: number | null;
  durationSec: number | null;
  year: number | null;
  bitrateKbps: number | null;
  sizeBytes: number | null;
  coverUrl: string | null;
  pageUrl: string;
  pagePath: string;
  description: string | null;
  addedDate: string | null; // YYYY-MM-DD
}

export interface SearchResponse {
  query: string;
  total: number;
  limit: number;
  offset: number;
  hasMore: boolean;
  items: Book[];
}

export interface Genre {
  slug: string;
  title: string;
  count: number;
}

export interface ManifestTrack {
  index: number;
  title: string;
  url: string;
}

export interface ManifestVoice {
  voiceId: number;
  narrator: string | null;
  trackCount: number;
  expiresAt: number | null; // unix seconds
  tracks: ManifestTrack[];
}

export interface ManifestResponse {
  book: Book;
  voices: ManifestVoice[];
  expiresAt: number | null; // unix seconds
  resolvedAt: string;       // ISO datetime
  cached: boolean;
}

export interface ApiErrorResponse {
  error: {
    code: string;
    message: string;
  };
}
```

---

## Авторизация

По умолчанию API открыт. Если в окружении Vercel задана переменная `API_KEY`, то все маршруты `/api/*`
кроме `/api/health` требуют один из заголовков:

```http
Authorization: Bearer <API_KEY>
```

```http
X-Api-Key: <API_KEY>
```

Без ключа вернётся `401`:

```json
{ "error": { "code": "UNAUTHORIZED", "message": "Invalid or missing API key" } }
```

Учитывай: ключ в мобильном приложении — это не полноценная защита (его можно извлечь из APK), а лишь
отсечение случайных запросов. CORS настроен как `*`.

---

## Ошибки

Единый формат для всех ошибок, кроме `/api/health` при `503`:

```json
{ "error": { "code": "BOOK_NOT_FOUND", "message": "Book 123 was not found in the catalog" } }
```

| HTTP | Код | Описание |
|---|---|---|
| `400` | `INVALID_REQUEST` | Некорректный параметр запроса (например, `voice=abc`) |
| `400` | `INVALID_ID` | Некорректный `id` книги |
| `401` | `UNAUTHORIZED` | Неверный/отсутствует API-ключ (если включён) |
| `404` | `BOOK_NOT_FOUND` | Книга не найдена |
| `404` | `VOICE_NOT_FOUND` | Озвучка не найдена |
| `404` | `UPSTREAM_NOT_FOUND` | Страница книги не найдена на источнике |
| `404` | `NOT_FOUND` | Неизвестный маршрут API |
| `502` | `MANIFEST_NOT_FOUND` | Нет треков на странице книги |
| `502` | `UPSTREAM_UNAVAILABLE` | Ошибка/таймаут обращения к источнику |
| `503` | `CATALOG_NOT_READY` | База каталога ещё не распакована/отсутствует |
| `500` | `INTERNAL_ERROR` | Внутренняя ошибка сервера |

---

## Как это использовать в приложении

Рекомендуемый поток:

1. **Старт приложения** — `GET /api/health` (показать статус/число книг, если сервер недоступен — работать с
   уже скачанными книгами офлайн).
2. **Главный экран / каталог** — `GET /api/search?limit=20&sort=newest` (или с `genre`), пагинация через
   `offset` / `page`.
3. **Поиск** — `GET /api/search?q=<encodeURIComponent(query)>` с задержкой 300–500 мс и отменой предыдущего
   запроса (`AbortController`). Для фильтров загрузить `GET /api/genres`.
4. **Карточка книги** — можно показать сразу из результата поиска; для подробностей —
   `GET /api/books/:id`.
5. **Скачивание**:
   - запросить `GET /api/books/:id/manifest`;
   - если озвучек несколько — дать выбрать `voiceId`;
   - скачать треки по `url` в порядке `index`, в приватное хранилище приложения;
   - поддерживать докачку (`Range`), повторять при сетевых ошибках, при `403/404`/истечении `expiresAt`
     заново запросить manifest;
   - можно начинать воспроизведение после загрузки первых треков, не дожидаясь всех.
6. **Офлайн** — хранить локально метаданные книги, выбранный `voiceId` и файлы; сервер не хранит прогресс
   пользователя, историю, закладки и скачанное.
7. **Обновление ссылок** — если книга давно скачивается и ссылки протухли, запросить manifest заново;
   соответствие треков сохраняется по `index`.

Клиентские подсказки:

- обложки (`coverUrl`) и аудио лежат на сторонних хостах — не отправляй туда `Authorization`/`X-Api-Key`;
- форматировать `durationSec` в `HH:MM:SS` (может быть `null`);
- `coverUrl` может быть `null`, предусмотреть плейсхолдер;
- в поиске `description` короткий; в `manifest` — до ~1000 символов;
- `limit` ограничен 50, не запрашивай больше;
- обычный поиск отвечает за 1–15 мс; короткие/аббревиатурные запросы (`С-Т-И-К-С`, `S-T-I-K-S`) могут
  занимать ~0.5 с — это нормально.

---

## Ограничения и особенности

- Источник данных — сторонний сайт `baza-knig.top`; бэкенд не хранит аудио и не проверяет права на
  произведения. Использование — на ответственность владельца.
- Каталог статичен: он лежит в деплое (`catalog.sqlite.gz`) и сам не обновляется. Обновление — вручную:
  докачать/перекачать нужные страницы, пересобрать индекс, упаковать `.gz`, задеплоить.
- `manifest` ходит на `baza-knig.top` **в момент запроса** (с кэшем в памяти функции на ~5 минут). Если
  источник недоступен, manifest вернёт `502`, а поиск и карточки книг продолжат работать (они читают
  локальную SQLite).
- Аудио на бэкенде не проксируется: весь трафик MP3 идёт напрямую с CDN на устройство.
- Обновления каталога быстрые: новые книги появляются на первых страницах листинга. Для ручного
  обновления достаточно перекачать первые несколько страниц:

```bash
npm run crawl -- --to 5 --force   # перекачать страницы 1..5 и пересобрать FTS
npm run db:pack                   # получить data/catalog.sqlite.gz (~54 МБ)
```

  после чего закоммитить изменившийся `data/catalog.sqlite.gz` и задеплоить.

---

## Локальный запуск

Требования: Node.js 24.x (локально работает и 25.x).

```bash
npm install
npm run dev        # http://127.0.0.1:3000
npm test           # 22 теста
npm run typecheck
```

`npm run dev` поднимет локальный сервер с тем же API. Для работы нужен `data/catalog.sqlite` или
`data/catalog.sqlite.gz` в `data/` (или путь в `CATALOG_DB_PATH`). Если есть только `.gz`, он распакуется
в `/tmp` при первом запросе.

Проверить локально:

```bash
curl http://127.0.0.1:3000/api/health
curl 'http://127.0.0.1:3000/api/search?q=%D0%9F%D1%83%D1%88%D0%BA%D0%B8%D0%BD&limit=3'
curl 'http://127.0.0.1:3000/api/books/185843/manifest'
```

Переменные окружения см. в `.env.example`:

| Переменная | Назначение |
|---|---|
| `API_KEY` | Если задана — включает проверку заголовка для `/api/*` (кроме `/api/health`) |
| `BAZA_BASE_URL` | Переопределить источник (по умолчанию `https://baza-knig.top`) |
| `CATALOG_DB_PATH` | Путь к SQLite (по умолчанию `data/catalog.sqlite`) |
| `MANIFEST_CACHE_TTL_MS` | TTL кэша manifest в памяти (по умолчанию `300000` — 5 мин) |
| `UPSTREAM_TIMEOUT_MS` | Таймаут запроса к источнику (по умолчанию `15000`) |
| `PORT`, `HOST` | Порт/адрес локального сервера (`3000`, `127.0.0.1`) |

---

## Деплой на Vercel

Уже задеплоено: https://abooks-app.vercel.app (production). Ниже — чек-лист для будущих передеплоев
после обновления каталога или кода.

Когда придёт время деплоить:

1. Убедись, что в репозитории есть `data/catalog.sqlite.gz` (54 МБ). Сырой `data/catalog.sqlite` (265 МБ)
   не коммить — он в `.gitignore` и `.vercelignore`.
2. Инициализируй git и запушь репозиторий в GitHub/GitLab/Bitbucket.
3. Импортируй репозиторий в Vercel:
   - Framework Preset определится как **Hono** по `src/index.ts`; если нет — выбери Hono/Other;
   - build command не нужен, Node.js — `24.x` из `package.json`;
   - желательно выбрать регион функций **Frankfurt (`fra1`)** в настройках проекта.
4. `vercel.json` уже включает `data/catalog.sqlite.gz` в бандл функции (`includeFiles`). Никаких rewrites
   не нужно — Hono-приложение обрабатывает все пути через `src/index.ts`.
5. Опционально добавь переменную `API_KEY` в Project Settings → Environment Variables.
6. После деплоя проверь:

```bash
curl https://<your-project>.vercel.app/api/health
curl 'https://<your-project>.vercel.app/api/search?q=%D0%93%D0%B0%D1%80%D1%80%D0%B8%20%D0%9F%D0%BE%D1%82%D1%82%D0%B5%D1%80&limit=3'
curl 'https://<your-project>.vercel.app/api/books/185843/manifest'
```

7. Подставь полученный `https://<your-project>.vercel.app` в приложение как `API_BASE_URL`.

Технические детали:

- в деплой-бандл функции попадает только `catalog.sqlite.gz` (~54 МБ, лимит Vercel — 250 МБ);
- на холодном старте функция распаковывает его в `/tmp` (получается ~265 МБ) один раз на инстанс;
  локально это ~0.64 с, тёплый поиск — миллисекунды;
- лимиты Vercel Hobby (1 млн вызовов, 100 ГБ трафика) для одного пользователя избыточны; аудио через Vercel
  не идёт;
- Hobby разрешён только для личных/некоммерческих проектов.

---

## Команды бэкенда

```bash
npm run dev                  # локальный API-сервер
npm run crawl -- [опции]     # краулер каталога (по умолчанию data/catalog.sqlite)
npm run db:pack              # проверить БД и упаковать в data/catalog.sqlite.gz
npm run typecheck            # tsc --noEmit
npm test                     # unit + API-тесты
```

Опции краулера:

```text
--db <path>        SQLite-файл (по умолчанию data/catalog.sqlite)
--base-url <url>   источник (по умолчанию https://baza-knig.top)
--from <n>         первая страница (1)
--to <n>           последняя страница (по умолчанию все 9801)
--max-pages <n>    ограничить число страниц (для мини-тестов)
--concurrency <n>  параллельных запросов (по умолчанию 1)
--delay <ms>       пауза между запросами воркера (по умолчанию 1200)
--force            перекачать страницы, уже отмеченные как выполненные
--reset            удалить файл БД перед стартом
```

Краулер сохраняет прогресс в `crawl_state` и умеет продолжать с места остановки. При серии сетевых ошибок
делает паузы и останавливается, не теряя данные. При штатном завершении пересобирает FTS-индекс.

---

## Структура проекта

```text
src/index.ts                 точка входа Vercel Function (Hono)
src/http-app.ts              маршруты, CORS, опциональный API-ключ, обработка ошибок
src/db.ts                    доступ к SQLite: поиск, книга, жанры, метаданные (read-only)
src/types.ts                 модели Book, Manifest и т.д.
src/errors.ts                AppError / UpstreamError
src/config.ts                конфигурация из env
scripts/dev.ts               локальный dev-сервер (@hono/node-server)
src/source/bazaClient.ts     HTTP-клиент к источнику (таймауты, ретраи)
src/source/bazaParser.ts     парсер листинга и страницы книги
src/source/playlistDecoder.ts декодер strDecode и разбор плейлиста
src/source/manifestResolver.ts получение manifest + кэш в памяти
src/crawler/crawlCatalog.ts  CLI-краулер каталога
src/crawler/schema.ts        SQLite-схема, upsert, FTS-индекс
src/crawler/packCatalog.ts   проверка и упаковка в .gz
src/utils/text.ts            разбор HTML/длительности/размера/дат
tests/                       тесты + HTML-фикстуры
data/catalog.sqlite          локальная сырая база (gitignored, ~265 МБ)
data/catalog.sqlite.gz       готовый к деплою каталог (~54 МБ)
vercel.json                  includeFiles для catalog.sqlite.gz
```

---

## Что пока не реализовано

- Авторизация пользователей, синхронизация прогресса/закладок между устройствами (это задача приложения).
- Отдельный endpoint для ZIP-архива книги (сейчас архивы на сайте готовятся вручную/в очереди — приложение
  качает треки напрямую по manifest).
- Автообновление каталога по расписанию (обновление — ручной пересборкой и редеплоем).
- Проксирование обложек/аудио через бэкенд (намеренно не делаем).
