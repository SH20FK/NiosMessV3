# 02. HTTP REST, Аутентификация, Nios+, Платежи, Bot API, NiosAV и Internal Apps

Исчерпывающая спецификация HTTP-слоя, аутентификации, сессий, WS-действий аутентификации и профиля, подсистемы Nios+ (тарифы, лимиты, платежи PayPalych, ваучеры, уведомления), Bot HTTP API, NiosAV API, Internal Apps API, загрузки публичного медиа и Firebase Web Push на основе исходников `f:\Niosmess V2\server_core\`.

> Все пути к файлам указаны относительно `f:\Niosmess V2\`. Номера строк соответствуют текущему состоянию исходников. Секреты (`.env`, `*.pem`, `*.key`) не читались; задокументированы только имена переменных окружения и дефолты из `server_core/app/config.py`.

---

## 1. Общая архитектура FastAPI-приложения

### 1.1 Точка входа и подключаемые роутеры (`server_core/app/main.py`)

- Экземпляр FastAPI: `title="Messenger & License API"`, `version="3.0.0"`, `lifespan=lifespan` (`server_core/app/main.py:368-373`).
- Аддитивные роутеры протокола (`device`/`mailbox`/`stream`/`MLS`) подключаются через `install_production(app)` (`server_core/app/main.py:376-379`). Для retention-проверок назначается `_protocol_services.blobs.retention_check = stream_access`.
- Подключаемые FastAPI-роутеры (`server_core/app/main.py:403-408`):
  1. `bot_api_router` — префикс `/bot-api` (`server_core/app/bot_api.py:18`)
  2. `internal_apps_router` — префикс `/internal/nios-apps`, `include_in_schema=False` (`server_core/app/internal_apps.py:17`)
  3. `plus_router` — префикс `/api/plus` (`server_core/app/plus_api.py:17`)
  4. `niosav_router` — префикс `/api/plus/niosav` (`server_core/app/niosav_api.py:55`)
- WebSocket мессенджера: `@app.websocket("/ws")` → `ws_endpoint(websocket)` (`server_core/app/main.py:534-536`).
- Lifespan (`server_core/app/main.py:276-356`):
  - `init_db()`, `init_plugin_db()`, `init_servers_db()`, `seed_licenses()`.
  - Создаёт каталоги `UPLOAD_DIR/{avatars,media,temp,voice,voices,circle,circles}` и `FILES_DIR`.
  - Запускает фоновые задачи: `emergency_bot` (Telegram polling), `chat_productivity.worker()`, `packets_file_watcher()`, `account_deletion_worker()`, `ephemeral_messages_worker()`, `niosai_greeting_worker()`.
  - Инициализирует/закрывает HTTP-клиенты NiosID (`start_nios_http_clients()` / `close_nios_http_clients()`).

### 1.2 CORS (`server_core/app/main.py:390-401`)

- `allow_origins`: список из `settings.CORS_ALLOWED_ORIGINS` (разделённый `,`, по умолчанию `["https://ni-os.ru"]`).
- `allow_credentials`: `True`.
- `allow_methods`: `["GET", "HEAD", "PUT", "POST", "DELETE", "OPTIONS"]`.
- `allow_headers`: `["Authorization", "Content-Type", "Range", "X-Admin-Key", "X-Nios-Bot-Token"]`.
- `expose_headers`: `["Content-Range", "Accept-Ranges", "X-Nios-Manifest-Hash", "X-Nios-Ciphertext-Length"]`.

### 1.3 Глобальные обработчики ошибок (`server_core/app/main.py:1304-1350`)

- **`StarletteHTTPException`**:
  - Если путь начинается с `/bot-api/` или `/api/`: возвращает JSON `{"ok": false, "description": "<str(exc.detail)>"}` со статусом `exc.status_code` и исходными `headers` (например `Retry-After`).
  - Для остальных путей: HTML-страница `render_nios_error(code, title, desc)` (шаблон `FILES_DIR/error.html` с подстановками `[CODE]`, `[TITLE]`, `[DESC]`). Для `404`: `"A cat ate this page..."`; для `500`: `"Internal Error"`.
- **`RequestValidationError`**:
  - Если путь начинается с `/bot-api/` или `/api/`: JSON `{"ok": false, "description": "Invalid request", "errors": <exc.errors()>}`, HTTP `422`.
  - Иначе: HTML `422`, `"Data validation error"`.
- **`Exception`** (необработанное): логирует только имя типа (`[Global Exception] <type>`) без трассировки и данных запроса, возвращает HTML `500`.

### 1.4 Переменные окружения (из `server_core/app/config.py`)

| Переменная | Тип | Дефолт | Назначение |
| --- | --- | --- | --- |
| `DATABASE_URL` | `str` | `"sqlite+aiosqlite:///./messenger.db"` | DSN основной БД |
| `ACCESS_TOKEN_EXPIRE_MINUTES` | `int` | `1440` | TTL локальной сессии в минутах (24 часа) |
| `CORS_ALLOWED_ORIGINS` | `str` | `"https://ni-os.ru"` | Разрешённые CORS-источники через `,` |
| `UPLOAD_DIR` | `str` | `"static/uploads"` | Корень загружаемых медиа |
| `FILES_DIR` | `str` | `"files"` | Корень статики/HTML/APK/EXE/`version.json` |
| `LEGACY_ADMIN_API_KEY` | `str` | `""` | Ключ заголовка `X-Admin-Key` для legacy admin API |
| `SANLSAN_EMERGENCY_TOKEN` | `str` | `""` | Query-токен для `WS /api/sanlsan` |
| `DECOCRAFT_SECRET_KEY` | `str` | `""` | Секрет для `POST /decocraft/get` |
| `YOOMONEY_WALLET` / `YOOMONEY_TOKEN` | `str` | `""` | Legacy YooMoney интеграция |
| `OPENROUTER_API_KEY` / `DEEPSEEK_API_KEY` | `str` | `""` | Legacy Velox генератор цитат |
| `ACCOUNT_DELETION_GRACE_DAYS` | `int` | `31` | Отсрочка удаления аккаунта |
| `NIOS_ID_BASE_URL` | `str` | `"http://127.0.0.1:8010"` | Базовый URL сервиса NiosID |
| `NIOS_ID_SERVICE_TOKEN` | `str` | `""` | Заголовок `X-Nios-Service-Token` к NiosID |
| `NIOS_APPS_SERVICE_TOKEN` | `str` | `""` | Токен для `/internal/nios-apps/*` |
| `NIOS_ID_CLIENT_ID` | `str` | `"niosmess_web"` | Официальный OAuth client_id web |
| `NIOS_ID_NATIVE_CLIENT_ID` | `str` | `"niosmess_native"` | Официальный OAuth client_id native (требуется для активации/каталога Nios+) |
| `NIOS_ID_REGION_HEADER` | `str` | `"X-Nios-Country"` | Заголовок страны от Nginx |
| `NIOS_ID_UNSUPPORTED_COUNTRIES` | `str` | `"IR"` | Список запрещённых ISO-кодов стран через `,` |
| `PLUS_LINK_ORIGIN` | `str` | `"https://ni-os.ru"` | Домен ссылок активации ваучеров |
| `PLUS_PROMO_PEPPER` | `str` | `""` | Pepper для HMAC-SHA256 антифрода промотарифа `14d` |
| `PLUS_MARKETPLACE_URLS` | `dict[str, str]` | `{}` | Маппинг `"<plan>:<tier>"` → URL маркетплейса |
| `PAYPALYCH_SHOP_ID` | `str` | `"QX2XlxZ25a"` | `shop_id` в запросе создания счёта PayPalych |
| `PAYPALYCH_API_TOKEN` | `str` | `""` | Bearer-токен API и секрет MD5-подписей вебхуков PayPalych |
| `PAYPALYCH_API_URL` | `str` | `"https://pally.info"` | Базовый URL API PayPalych |
| `PAYPALYCH_SUCCESS_URL` | `str` | `"https://ni-os.ru/ok"` | URL успешного возврата |
| `PAYPALYCH_FAIL_URL` | `str` | `"https://ni-os.ru/err"` | URL неуспешного возврата |
| `PAYPALYCH_MOCK_MODE` | `bool` | `False` | Мок-режим создания счёта |
| `NIOSAV_LICENSE_PRIVATE_KEY_FILE` | `str` (из `os.environ`) | `""` | Путь к PEM-файлу приватного Ed25519 ключа (`server_core/app/niosav_api.py:298`) |
| `FILE_SIZE_LIMIT` | `int` | `31457280` (30 MB) | Базовый лимит файла |
| `FILE_SIZE_LIMIT_PLUS` | `int` | `104857600` (100 MB) | Лимит файла с Nios+ |
| `MEDIA_LIMIT_OVERRIDES` | `dict[str, int]` | `{"hello_sanlsan": 524288000}` | Персональные переопределения по `username` (lowercase) |
| `AI_CHAR_LIMIT` / `AI_CHAR_LIMIT_PLUS` | `int` | `50000` / `300000` | Лимиты символов AI |
| `EMOJI_PACKS_LIMIT` / `EMOJI_PACKS_LIMIT_PLUS` | `int` | `50` / `100` | Лимиты наборов эмодзи |
| `PUBLIC_CHANNELS_LIMIT` / `PUBLIC_CHANNELS_LIMIT_PLUS` | `int` | `110` / `220` | Лимиты публичных каналов |
| `PUBLIC_GROUPS_LIMIT` / `PUBLIC_GROUPS_LIMIT_PLUS` | `int` | `110` / `220` | Лимиты публичных групп |

---

## 2. Каталог HTTP REST эндпоинтов основного мессенджера (`server_core/app/main.py`)

### 2.1 Health & Public Stats

#### `GET /health/ready` (`server_core/app/main.py:382-387`)
- Авторизация: нет. `include_in_schema=False`.
- Действие: выполняет `SELECT 1` через `AsyncSessionLocal`.
- Ответ `200`: `{"status": "ok"}`.

#### `GET /api/public/stats` (`server_core/app/main.py:826-838`)
- Авторизация: нет.
- Кэш в памяти (`_public_stats_cache`): TTL `600` секунд (`monotonic()`).
- Считает `User` (`is_bot == False`, `is_active == True`) и `Message` (`is_deleted == False`), затем округляет вниз функцией `_bucket(n)` (`server_core/app/main.py:818-823`): при `n < 100` шаг `10`, иначе шаг `5 * 10^(len(str(n)) - 2)` (примеры из docstring: `41 → 40`, `548 → 500`, `575 → 550`, `5094 → 5000`, `5560 → 5500`).
- Ответ `200`: `{"accounts": <int>, "messages": <int>}`.

### 2.2 Статика и публичные медиа

#### `GET /static/{file_path:path}` и `GET /api/media/{file_path:path}` (`server_core/app/main.py:858-888`)
- Авторизация: нет.
- Валидация пути `_normalise_relative_path` (`server_core/app/main.py:926-940`): запрещает `\x00`, длину `> 1024`, абсолютные пути, `.`, `..`, `:` в первом сегменте.
- Допустимые верхние директории (`public_area`): **только** `{"avatars", "posts", "stickers", "emoji"}`. Остальные (например `media`, `voice`, `circles`) отклоняются `404` (`"File not found"`).
- Для `public_area == "emoji"`: дополнительно проверяет в БД `CustomEmoji` join `CustomEmojiSet` по `file_path == normalized_path` и `is_public == True OR is_official == True`. Возвращает `FileResponse` с `media_type = emoji.media_type` и заголовками:
  - `Cache-Control: public, max-age=86400`
  - `X-Content-Type-Options: nosniff`
  - `Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; sandbox`
- Для остальных зон: обычный `FileResponse(full_path)`. (Явной ручной обработки `Range` в этом роуте нет; отдачу диапазонов обеспечивает стандартный `FileResponse` Starlette.)
- Ошибки: `404 {"ok": false, "description": "File not found"}` (для `/api/media/...`) или HTML `404` (для `/static/...`).

#### `GET /id-avatar/{nios_id}` (`server_core/app/main.py:891-907`)
- Авторизация: нет. `include_in_schema=False`.
- Валидация `nios_id`: regex `^[A-Za-z0-9_-]{1,64}$`.
- Отказывает `404`, если пользователь не найден, нет `avatar_path`, `avatar_is_video` истинно, либо путь не под `avatars/`.
- Ответ `200`: `FileResponse` с заголовком `Cache-Control: private, max-age=300`.

### 2.3 Быстрая загрузка и скачивание файлов (Chunkless HTTP)

#### `POST /api/files/upload` (`server_core/app/main.py:1145-1210`)
- Формат: `multipart/form-data`.
- Поля формы:
  - `token: str` (обязательное) — человеческий сессионный токен (`authenticate_human_session`).
  - `file: UploadFile` (обязательное).
  - `media_subtype: str = "media"` — допустимо только `"media"`, `"voice"`, `"circle"`.
- Ошибки:
  - `400 "Invalid media_subtype"`
  - `401 "Unauthorized"`
  - `413 "File too large (max 50 MB)"` (жёсткий потоковый лимит `50 * 1024 * 1024` байт, чтение чанками по `1024 * 1024`; при превышении временный файл удаляется).
- Сохранение на диск:
  - Подкаталог: `voice` → `voice`, `circle` → `circles`, иначе → `media`.
  - Имя файла: `UPLOAD_DIR/{subdir}/{user.id}_{upload_id}.{ext}`, где `upload_id = uuid.uuid4().hex`, `ext` очищается от `[^A-Za-z0-9]`, обрезается до 16 символов, дефолт `"bin"`.
  - Создаёт запись `MediaUploadChunk` с `total_chunks=1`, `received_chunks=1`.
- Ответ `200`:
  ```json
  {
    "status": "success",
    "upload_id": "<uuid_hex>",
    "filename": "<original_name>",
    "size": 12345
  }
  ```

#### `POST /api/files/download` (`server_core/app/main.py:1213-1290`)
- Тело (`FileDownloadRequest`): `{"token": "<str>", "file_path": "<str>"}`.
- Авторизация: `authenticate_human_session(db, payload.token)` → иначе `401 "Unauthorized"`.
- Проверка доступа: ищет `Message` через `JOIN ChatMember ON ChatMember.chat_id == Message.chat_id` где `ChatMember.user_id == user.id`, `ChatMember.is_banned == False`, `available_message_clause()` (retention), и путь совпадает (включая алиасы `voice↔voices`, `circle↔circles`, прямые/обратные слеши и суффикс `/{filename}`). При отсутствии записи — `404 "File not found"`.
- Поиск файла: проверяет `database_path` и `database_path + ".enc"` внутри `UPLOAD_DIR`.
- Поведение отдачи:
  - Если `not msg.is_e2ee and msg.media_iv and msg.media_tag`: расшифровывает в память через `decrypt_file_to_bytes(...)` (при сбое `500 "Failed to decrypt file"`), возвращает `Response` с заголовками:
    - `Content-Disposition: attachment; filename="<msg.media_name>"`
    - `X-Is-E2EE: false`
    - `Cache-Control: private, no-store`
  - Иначе (включая E2EE-файлы): возвращает `FileResponse` с `media_type = msg.media_type or "application/octet-stream"`, `filename = msg.media_name or filename`, заголовками `X-Is-E2EE: true|false`, `Cache-Control: private, no-store`.

### 2.4 Валидация токена и AI / FlowBuilder

Во всех AI-эндпоинтах используется `resolve_nios_token_user(db, token)` (`server_core/app/main.py:968-992`): сначала проверяет `authenticate_human_session`, затем `get_bot_by_token` (требуется активный, не забаненный, не замороженный владелец).

#### `POST /api/validate-token` (`server_core/app/main.py:1001-1005`)
- Тело (`TokenValidationRequest`): `{"token": "<str>"}`.
- Ответ `200`: `{"valid": true|false}`.

#### `POST /api/ai/generate-flow` (`server_core/app/main.py:1007-1046`)
- Тело (`AIFlowRequest`): `{"token": "<str>", "prompt": "<str>"}`.
- Ошибка авторизации: `403 "Access denied. Active NiosMess account required."` (или `"Account unavailable."`).
- Вызывает `call_glm(..., system=FLOWBUILDER_SYSTEM_INSTRUCTION, max_tokens=512)`, очищает markdown-ограды, парсит JSON (с regex-фолбэком `\{.*\}`).
- Ответ `200`: `{"status": "success", "flow": <parsed_json>}`.
- Ошибки: `500 "Syntax error: AI returned invalid JSON format. Try again."` или `500 "Scenario generation error: <exc>"`.

#### `POST /api/ai/generate-flow/stream` (`server_core/app/main.py:1066-1109`)
- Тело (`AIFlowRequest`): `{"token": "<str>", "prompt": "<str>"}`.
- Ответ: `text/event-stream` с заголовками `Cache-Control: no-cache, no-transform`, `X-Accel-Buffering: no`.
- Формат SSE (`_sse`, `server_core/app/main.py:1063-1064`):
  - `event: delta` → `{"delta": "<chunk>"}`
  - `event: complete` → `{"status": "success", "flow": <parsed_json>, "ai_usage": <dict>}`
  - `event: error` → `{"error": "account_unavailable" | "invalid_flow_json" | "<str(exc)>", "ai_usage": <dict>}` (`ai_usage` отсутствует при `account_unavailable`).
- `max_tokens=2304`.

#### `POST /api/ai/rewrite/stream` (`server_core/app/main.py:1111-1143`)
- Тело (`AIRewriteRequest`): `{"token": "<str>", "text": "<str>", "mode": "<str>", "target_language": "<str|null>"}`.
- Валидация до стрима:
  - `len(text.strip()) <= 10` → `422 "Text must be longer than 10 characters."`
  - `len(text.strip()) > 12000` → `422 "Text is too long."`
  - `mode`: `"formalize"`, `"correct"`, `"translate"`; иначе `422 "Unknown text processing mode."`.
  - Для `"translate"` допустимы `target_language`: `ru`, `en`, `de`, `fr`, `es`, `it`, `pt`, `tr`, `uk`, `pl`, `zh`, `ja`, `ko`, `ar`; иначе `422 "Choose a supported translation language."`.
- Ошибка авторизации: `403 "Access denied. Active NiosMess account required."`.
- Ответ: `text/event-stream` (`Cache-Control: no-cache, no-transform`, `X-Accel-Buffering: no`), `max_tokens=2304`:
  - `event: delta` → `{"delta": "<chunk>"}`
  - `event: complete` → `{"status": "success", "text": "<result>", "mode": "<mode>", "ai_usage": <dict>}`
  - `event: error` → `{"error": "account_unavailable" | "empty_response" | "<str(exc)>", "ai_usage": <dict>}`

### 2.5 Вебхуки и лендинги PayPalych в `main.py`

| Метод | Путь | Строки | Описание |
| --- | --- | --- | --- |
| `POST` | `/reply` | `main.py:2131-2156` | Webhook результата оплаты PayPalych. Принимает JSON или form-data. Поля: `InvId`/`inv_id`/`order_id`, `OutSum`/`out_sum`/`amount`, `SignatureValue`/`signature_value`/`signature` (эти 3 обязательны → иначе `400 "Missing required webhook parameters"`), `TrsId`/`trs_id`/`bill_id`, `Status`/`status` (дефолт `"SUCCESS"`), `CurrencyIn`/`currency_in`/`currency` (дефолт `"RUB"`). Ответ: `text/plain` (`"SUCCESS"` или `"OK"`). |
| `POST` | `/refund` | `main.py:2159-2187` | Webhook возврата. Поля: `Id`/`id`, `Amount`/`amount`, `Currency`/`currency` (`"RUB"`), `Status`/`status` (`"SUCCESS"`), `InvId`/`inv_id`, `BillId`/`bill_id`, `PaymentId`/`payment_id`, `SignatureValue`/`signature_value`. Обязательны `refund_id`, `amount`, `signature_value` → иначе `400 "Missing required refund parameters"`. Ответ: `text/plain` (`"SUCCESS"`). |
| `POST` | `/charge` | `main.py:2190-2215` | Webhook чарджбека. Поля: `Id`/`id`, `Status`/`status` (`"SUCCESS"`), `InvId`/`inv_id`, `BillId`/`bill_id`, `PaymentId`/`payment_id`, `SignatureValue`/`signature_value`. Обязательны `charge_id`, `signature_value` → иначе `400 "Missing required chargeback parameters"`. Ответ: `text/plain` (`"SUCCESS"`). |
| `GET` | `/ok`, `/plus/ok` | `main.py:2218-2236` | HTML-страница успешной оплаты (query `order_id: str \| None`), кнопка `niosmess://`. |
| `GET` | `/err`, `/plus/err` | `main.py:2239-2257` | HTML-страница отклонённой оплаты (query `order_id: str \| None`), кнопка `niosmess://`. |
| `GET` | `/plus/activate` | `main.py:410-413` | Проксирует на `plus_api.activation_page()`. |

### 2.6 Веб-клиент, Universal Links, NiosGram и статика (`main.py`)

| Метод | Путь | Строки | Поведение |
| --- | --- | --- | --- |
| `GET` | `/` | `1356-1363` | Отдаёт `FILES_DIR/index_dwn.html` (или HTML `500`). |
| `GET` | `/web`, `/WEB` | `1394-1402` | Отдаёт `FILES_DIR/index.html` (веб-клиент NiosMess). |
| `GET` | `/u/{username}` | `1768-1774` | Universal link на пользователя → `FILES_DIR/index.html` (иначе `503`). |
| `GET` | `/g/{username}` | `1777-1783` | Universal link на профиль/группу → `FILES_DIR/index.html` (иначе `503`). |
| `GET` | `/stickers/{set_id}` | `1786-1794` | `set_id <= 0` → `404 "Sticker set not found"`; иначе `FILES_DIR/index.html` (`503` если нет). |
| `GET` | `/niosgram?page=1` | `1715-1765` | SSR HTML-лента публичных постов (`page` клампится в `[1, 1000]`, `limit = 20`), шаблон `FILES_DIR/niosgram.html`, `Cache-Control: no-cache`. Аватары ссылаются на `https://ni-os.ru/static/...`, медиа на `/static/...`. |
| `GET` | `/w/{code}` | `1797-2093` | Интерактивная HTML-страница превью процедурного узора **Nios Weave** (`nwv1:<base64url>`, минимум 14 байт, `data[0] == 1`). Кнопка `niosmess://w/<clean_code>`, копирование кода, ссылка на `/apk`. |
| `GET` | `/niosbot` | `1404-1409` | `FILES_DIR/niosbot.html` (иначе `503`). |
| `GET` | `/dox` | `1364-1371` | `FILES_DIR/dox.html` (условия использования). |
| `GET` | `/ul`, `/UL` | `1372-1380` | `FILES_DIR/site.html`. |
| `GET` | `/cr`, `/constructor` | `1382-1390` | `FILES_DIR/constructor.html`. |
| `GET` | `/nioscraft` | `1391-1393` | `FILES_DIR/nioscraft.html`. |
| `GET` | `/apk` | `1411-1418` | `FILES_DIR/niosmess.apk`. |
| `GET` | `/avatar` | `1420-1427` | `FILES_DIR/niosmess.png`. |
| `GET` | `/exe` | `1429-1436` | `FILES_DIR/niosmess.exe`. |
| `GET` | `/{full_path:path}` | `2097-2120` | Catch-all: `/static/*` → HTML `404`; если файл найден внутри `FILES_DIR` → `FileResponse`; иначе `FILES_DIR/index_dwn.html` или JSON `{"message": "Messenger API v3.0", "docs": "WebSocket only"}`. |

---

## 3. Аутентификация, сессии, NiosID и `auth_handler.py`

### 3.1 Локальные пароли и сессии (`server_core/app/services/auth_svc.py`)

- Хэширование паролей: `passlib.context.CryptContext(schemes=["bcrypt"], deprecated="auto")` (`auth_svc.py:10`).
- Правило пароля: `PASSWORD_RE = re.compile(r"^(?=.*[A-Z])(?=.*\d).{8,}$")` — минимум 8 символов, хотя бы 1 заглавная латинская буква `A-Z`, хотя бы 1 цифра (`auth_svc.py:11-14`).
- Сессионный токен:
  - Генерация: `secrets.token_urlsafe(48)` (`auth_svc.py:28`).
  - В БД хранится только SHA-256 hex дайджест: `hash_token(token) = hashlib.sha256(token.encode()).hexdigest()` (`auth_svc.py:22-23`).
  - TTL: `now + timedelta(minutes=max(1, int(settings.ACCESS_TOKEN_EXPIRE_MINUTES)))` (`auth_svc.py:29-31`, по умолчанию `1440` минут = 24 часа).
  - Сохраняются поля `Session`: `user_id`, `token_hash`, `device_info`, `ip_address`, `expires_at`, `oauth_client_id`.
- Проверка сессии `get_session_by_token` (`auth_svc.py:38-49`): `is_active == True`, `expires_at IS NOT NULL`, `expires_at > now`, обновляет `session.last_active = now`.
- Поиск пользователя `get_user_by_identifier` (`auth_svc.py:55-58`): `(User.email == ident) | (User.username == ident.lower())`.

### 3.2 NiosID back-channel интеграция (`server_core/app/services/nios_id_svc.py`)

- Пул постоянных `httpx.AsyncClient` с `base_url=settings.NIOS_ID_BASE_URL`, `Limits(max_connections=64, max_keepalive_connections=16)`, таймауты `5.0` и `8.0` сек (`nios_id_svc.py:53-71`).
- Кэш статуса `_status_cache`: `OrderedDict[str, tuple[float, bool]]`, TTL `30.0` сек, макс. размер `4096` записей (`nios_id_svc.py:45-47`).
- Защита от thundering herd: `_status_inflight` (single-flight через `asyncio.create_task` + `asyncio.shield`) и `_status_generation` (сбрасывается при `_invalidate_status_cache()`).

Back-channel вызовы в NiosID:

| Метод и путь | Заголовок | Назначение |
| --- | --- | --- |
| `POST /internal/v1/sessions/introspect` | `X-Nios-Service-Token` | Интроспекция сырого токена `{"token": raw_token}` (`nios_id_svc.py:139-179`) |
| `GET /internal/v1/identities/{nios_id}/oauth-grants/{client_id}/status` | `X-Nios-Service-Token` | Проверка, что `active == True`, `grant_active == True`, `identity_status == "active"` (`nios_id_svc.py:217-263`) |
| `POST /internal/v1/identities/{nios_id}/regional-access` | `X-Nios-Service-Token` | Фиксация обращения из запрещённого региона (без передачи IP/страны). Сбрасывает `_status_cache` (`nios_id_svc.py:267-307`) |
| `POST /internal/v1/identities/{nios_id}/moderation-suspend` | `X-Nios-Service-Token` | Модерационная приостановка NiosID с `{"reason": reason}`. Таймаут `8.0` с. Сбрасывает кэш (`nios_id_svc.py:311-337`) |
| `GET /internal/v1/identities/{nios_id}/billing-region` | `X-Nios-Service-Token` | Получение авторитетного региона биллинга и `active` для Nios+ (`plus_api.py:67-73`) |
| `GET /oauth/userinfo` | `Authorization: Bearer <token>` | Валидация OAuth-токена `nios_at_*`. Требует `sub` с префиксом `nios_`, `aud` в `settings.nios_id_official_client_ids`, непустые `name`/`email` и `email_verified == True` (`nios_id_svc.py:445-489`) |

Единая проверка человеческой сессии `authenticate_human_session(db, raw_token)` (`nios_id_svc.py:387-441`):
1. Ищет `Session` по SHA-256 `token_hash` и `is_active == True`.
2. Нормализует `expires_at` к UTC (обход SQLite naive datetime) и проверяет `expires_at > now`.
3. Загружает `User`, проверяет `is_active == True`, `not is_banned`, `not is_frozen`.
4. Вызывает `central_identity_allows_user` с `session.oauth_client_id or settings.NIOS_ID_CLIENT_ID`.
   - Для пользователей **без** `user.nios_id` возвращает `True`.
   - Для привязанных пользователей работает **fail-closed**: при сетевой/серверной ошибке или отзыве гранта деактивирует **все** локальные `Session` пользователя, делает `await db.commit()` (чтобы последующий rollback эндпоинта не воскресил сессию) и возвращает `(None, None)`.

Создание/получение профиля `get_or_create_nios_profile(db, claims)` (`nios_id_svc.py:513-601`):
- Прогревает `_status_cache[claims.sub]`.
- Ищет по `User.nios_id == claims.sub`. Если найден — обновляет `email` (при конфликте владельца бросает `RuntimeError`).
- **Никогда не авто-линкует по `email`**: если `email` уже занят другим профилем — `RuntimeError("Existing messenger profile must be linked by the migration map")`.
- Требует `claims.email_verified == True` и `claims.status == "active"`.
- Генерирует уникальный `username` вида `nios_<suffix>` (до 32 символов), случайный непригодный пароль через `bcrypt.hashpw(secrets.token_urlsafe(48)...)`, `is_active=True`, `is_verified=True`.
- Автоматически подписывает нового пользователя на официальный канал `niosmess` (`ChatType.CHANNEL`, `is_banned == False`) и, если задан `comments_chat_id`, на его чат комментариев.

### 3.3 Региональные блокировки

- Настраиваются через `NIOS_ID_REGION_HEADER` (дефолт `"X-Nios-Country"`) и `NIOS_ID_UNSUPPORTED_COUNTRIES` (дефолт `"IR"`, свойство `nios_id_unsupported_country_set`).
- В WS-роутере (`server_core/app/ws/router.py:254-255`) сразу после аутентификации вызывается `_record_and_block_unsupported_niosmess_access(websocket, user, req_id)`. Если страна заблокирована — вызывается `record_niosmess_regional_access(user.nios_id)` и соединение завершается.

### 3.4 WS-действия из `auth_handler.py` и их статус в `ws/router.py`

Перед авторизованными WS-сообщениями сервер при подключении отправляет открытым текстом `{"action": "key_exchange", "key": "<conn_key>"}` (`server_core/app/ws/router.py:209`). Клиент может повысить ключ через `secure_key_exchange`.

| WS `action` | Статус в `ws/router.py` | Параметры `payload` | Ответ / поведение |
| --- | --- | --- | --- |
| `secure_key_exchange` | Активен (`router.py:236-244`), ответ **не шифруется** (`encrypt=False`) | `client_public_key` (base64 raw X25519 pubkey) | ECDH X25519 + HKDF-SHA256 (`length=32`, `salt=None`, `info=b"niosmess-secure-transport"`). Записывает base64-ключ в `connection_keys[ws_id]`. Ответ: `payload: {"status": "success", "server_public_key": "<b64>"}`. Ошибки: `"Missing client_public_key"`, `"Handshake failed: ..."`. |
| `check_version` | Активен (`router.py:271-272`) | `type`: `"exe"` \| `"apk"` | Читает `FILES_DIR/version.json` (массив объектов `{"type": ..., "version": ...}`), считает SHA-256 файла `FILES_DIR/niosmess.<type>`. Ответ: `{"version": "<str>", "sha256": "<hex>", "filename": "niosmess.<type>"}`. Дефолт версии: `"3.0.0"`. |
| `login_nios_id` | Активен (`router.py:284-303`). Rate limit: `20` req/min | `oauth_access_token` (обяз.), `device_info` (опц., max 512, дефолт `"NiosID"`), `ip_address` (опц., фолбэк если `client_ip` пуст) | Валидирует OAuth-токен в NiosID, вызывает `get_or_create_nios_profile`, создаёт локальную сессию с `oauth_client_id=claims.aud`. Ответ: `{"access_token", "token_type": "bearer", "user_id", "nios_id", "username", "display_name", "profile_created"}`. Ошибки: `"NiosID OAuth token is required"`, `"NiosID session is invalid or expired"`, `"NiosID authentication is temporarily unavailable"`. |
| `logout` | Активен (`router.py:305-314`) | `{}` (использует `token` конверта WS) | Ставит `session.is_active = False`, удаляет сокет из `user_connections`. Ответ: `{"message": "Logged out"}`. |
| `forgot_password` | Активен (`router.py:316-317`) | `identifier` | Генерирует код `reset_password` (TTL 15 мин), шлёт email. Ответ: `{"status": "ok", "message": "Code sent"}`. Ошибки: `"Missing identifier"`, `"User not found"`. |
| `reset_password` | Активен (`router.py:318-319`) | `identifier`, `code`, `new_password` | Проверяет код `reset_password`, меняет `hashed_password`, отзывает **все** сессии пользователя. **Нюанс исходника** (`auth_handler.py:209-212`): `validate_password()` возвращает `bool`, а обёртка ловит `ValueError`, поэтому невалидный пароль не остановит сброс! |
| `resend_code` | Активен (`router.py:320-321`) | `identifier`, `purpose` (дефолт `"verify_email"`) | Генерирует код с TTL 15 мин и отправляет письмо. Ответ: `{"status": "ok", "message": "Code sent"}`. |
| `register`, `verify_email`, `login`, `verify_2fa`, `reset_password_request`, `reset_password_confirm` | **Заблокированы** (`router.py:274-282`) | — | Всегда возвращают `{"error": "Use NiosID for account authentication"}`. |

Legacy-функции в `server_core/app/ws/handlers/auth_handler.py` (не вызываются из-за блокировки в `router.py`, оставлены для справки):
- `handle_register` (`auth_handler.py:86-114`): `email`, `username` (3–32, `[a-zA-Z0-9_.]`), `display_name`, `password` (`PASSWORD_RE`). Создаёт неактивного `User`, шлёт код `"register"` (TTL 15 мин).
- `handle_verify_email` (`auth_handler.py:117-128`): `email`, `code` → активирует `is_active = True, is_verified = True`.
- `handle_login` (`auth_handler.py:131-155`): `identifier`, `password`. При `two_fa_enabled` шлёт код `"2fa"` (TTL 10 мин) и возвращает `{"two_fa_required": True, "message": "2FA code sent to your email"}`.
- `handle_verify_2fa` (`auth_handler.py:158-178`): `identifier`, `code` → выдаёт `access_token`.

---

## 4. Спецификация WS-действий профиля (`profile_handler.py` + `profile_svc.py`)

Все перечисленные действия требуют авторизованного `user` (иначе `ValueError("Unauthorized")`; исключение — `set_public_key`, который использует `_local_session_access_error(db, token)`).

### 4.1 Структура `_user_summary` (`server_core/app/ws/handlers/profile_handler.py:60-108`)

Возвращается в `me_info`, `get_profile`, `update_profile` и (в зашифрованном виде) `get_profile_encrypted`:
```json
{
  "id": 123,
  "username": "alice",
  "display_name": "Alice",
  "bio": "",
  "avatar_url": "https://.../static/avatars/...",
  "badges": [],
  "status_emoji": null,
  "subscribers_count": 0,
  "is_online": true,
  "is_bot": false,
  "avatar_is_video": false,
  "avatar_duration": null,
  "phone_number": null,
  "birthday": "2000-01-31",
  "working_hours": {"mon": [["09:00", "18:00"]]}
}
```
При `viewer_id != u.id` дополнительно добавляются поля `is_blocked_by_me`, `is_blocked_by_user`, `is_blocked`, а при блокировке или запрете в `privacy_allows`:
- `profile_photos` → `avatar_url = null`, `avatar_is_video = false`, `avatar_duration = null`
- `bio` → `""`
- `phone` → `null`
- `birthday` → `null`
- `last_seen` → `is_online = false`

### 4.2 Правила приватности (`server_core/app/services/profile_svc.py`)

- `PRIVACY_KEYS` (15 ключей, `profile_svc.py:12-17`):
  `phone`, `last_seen`, `profile_photos`, `forwards`, `calls`, `voice_messages`, `messages`, `birthday`, `gifts`, `bio`, `saved_music`, `invites`, `read_receipts`, `typing_indicators`, `default_disappearing_seconds`.
- `PRIVACY_POLICIES` (`profile_svc.py:18`): `everyone`, `contacts`, `nobody`, `true`, `false`.
- Дефолтная политика при отсутствии записи: `"everyone"` (для `read_receipts` / `typing_indicators` — `"true"`, для `default_disappearing_seconds` — `"0"`).
- `contacts` вычисляется по наличию `Chat` с `chat_type == ChatType.DIRECT` между `owner_id` и `viewer_id` (`profile_svc.py:173-179`).
- `WEEKDAYS`: `mon`, `tue`, `wed`, `thu`, `fri`, `sat`, `sun`; не более 4 интервалов `["HH:MM", "HH:MM"]` в день, `start < end`.
- `phone_number`: E.164 regex `^\+[1-9]\d{6,14}$`.
- `birthday`: ISO `YYYY-MM-DD`, год `>= 1900`, дата `<= date.today()`.
- Исключения `always_allow` / `never_allow`: список уникальных положительных `int`, макс. `500`, не могут пересекаться и не могут содержать `user.id`.
- Оптимистическая блокировка: если передан `expected_revision > 0` и не равен текущей ревизии (`max(updated_at.timestamp())`), возвращается `"RevisionConflict"`.

### 4.3 Таблица всех WS-действий из `profile_handler.py`

| WS `action` | Параметры `payload` | Ответ / ошибки |
| --- | --- | --- |
| `me_info` | `{}` | Вызывает `enforce_plan_downgrade`. Возвращает `_user_summary` + `two_fa_enabled`, `spam_block`, `is_pending_deletion`, `deletion_scheduled_at`, `email` (только для своего профиля!). |
| `get_profile` | `user_id` **или** `username` (алиасы резолвятся через `resolve_username_alias`) | `_user_summary` для зрителя `user.id`. Ошибка: `"User not found"` (если нет или `is_banned`). |
| `get_profile_encrypted` | `username` | `{"encrypted_data": "<ciphertext>", "iv": "<iv>", "tag": "<tag>"}` (AES-GCM через `encrypt_text`). Ошибка: `"User not found"`. |
| `update_profile` | Опц.: `display_name` (≤128), `bio` (≤2000), `username` (regex `^[a-z0-9][a-z0-9_.]{1,30}[a-z0-9]$`, убирает `@`), `phone_number`, `birthday`, `working_hours` | `_user_summary`. Ошибки: `"Invalid display name"`, `"Invalid bio"`, `"Invalid username"`, `"Username must be 3-32 Latin letters, digits, dots or underscores"`, `"Username taken"`, ошибки `update_profile_details`. |
| `get_privacy` | `{}` | `{"rules": [{"key", "default_policy", "always_allow", "never_allow"}, ...]}` (все 15 ключей). |
| `set_privacy` | `key`, `default_policy`, опц. `always_allow`, `never_allow`, `expected_revision` | `{"key", "default_policy", "always_allow", "never_allow", "revision", "updated_at"}`. |
| `block_user` | `user_id` (`int > 0`, не себя, не `@support`) | `{"blocked": true, "user_id": <int>}`. Ошибки: `"Invalid blocked user"`, `"User not found"`, `"The official support account cannot be blocked"`. |
| `unblock_user` | `user_id` | `{"blocked": false, "user_id": <int>}`. |
| `list_blocked` / `list_blocked_users` | `{}` | `{"user_ids": [<int>], "users": [{"id": <int>, "username": "<str>"}]}`. |
| `upload_avatar` | `upload_id` или `data_base64` (+ `filename`) | Использует `save_public_media(..., directory=f"avatars/{user.id}", limit=8MB, max_seconds=5, square=True)`. Ответ: `{"avatar_url", "is_video", "duration_seconds"}`. |
| `toggle_2fa` | `enabled: bool`, `password: str` | Проверяет `verify_password`. Ответ: `{"two_fa_enabled": <bool>}`. Ошибка: `"Wrong password"`. |
| `list_sessions` | `{}` | Массив (не dict!): `[{"id", "device_info", "ip_address", "created_at", "last_active"}]`. |
| `kick_session` | `session_id` | Ставит `is_active = False`. Ответ: `{"message": "Session revoked"}`. Ошибка: `"Session not found"`. |
| `register_fcm_token` | `fcm_token`, опц. `platform` (`"unknown"`), поля настроек `notification_delivery.preferences(payload)` | Upsert `UserFCMToken`; при смене владельца сбрасывает `session_id = None`. В `router.py:374-375` дополнительно вызывает `bind_fcm_session`. Ответ: `{"message": "FCM token registered successfully"}`. |
| `unregister_fcm_token` | `fcm_token` | Удаляет токен текущего `user.id`. Ответ: `{"message": "FCM token removed"}`. |
| `follow_user` | `user_id` (не себя, не бот) | `{"message": "Followed successfully", "user_id"}` или `{"message": "Already following"}`. |
| `unfollow_user` | `user_id` | `{"message": "Unfollowed successfully", "user_id"}`. Ошибка: `"Not following this user"`. |
| `set_public_key` | `public_key` (1..10000), опц. `secret_protocol_version` (0), `stream_protocol_versions` | Записывает `session.public_key`, регистрирует capability в `secret_chat_v2` и `registered_stream_versions`. В `router.py:390-391` запоминает ключ в WS. Ответ: `{"message": "Public key set for this device successfully", "stream_protocol_versions": ...}`. |
| `get_public_key` | `user_id` | `{"user_id", "username", "devices": [{"session_id", "device_info", "public_key"}]}` (только активные сессии с `public_key != None`). |
| `erase_secret` | `public_key` (должен совпасть с `session.public_key` через `compare_digest`) | Удаляет все секретные чаты этого ключа устройства, их сообщения, реакции, участников, счётчики и физические файлы. Ответ: `{"status": "success", "deleted_chats_count", "deleted_files_count", "message"}`. |
| `get_my_badges` | `{}` | `{"badges": [...], "max_visible": 2}` (включая скрытые). |
| `set_visible_badges` | `badge_ids: list[int]` (до 2 уникальных, принадлежащих аккаунту) | `{"badge_ids": [...], "max_visible": 2}`. |
| `set_status_emoji` | `shortcode` (lowercase) | Только с активным Nios+. Доступен официальный, свой или сохранённый пак. **Одностороннее действие**: сбросить нельзя, перестаёт резолвиться сам при окончании Nios+. Ответ: `{"status_emoji": ...}`. |
| `claim_nios_plus_trial` | `{}` | Одноразовый триал на 1 день (подробнее в разд. 5.1). |
| `get_my_limits` | `{}` | Вызывает `enforce_plan_downgrade`. Возвращает `is_nios_plus`, `nios_plus_expires_at`, `nios_plus_trial_used`, `in_grace_period`, `grace_until`, `ai` (включая `budget`, для Nios+ `used_percent`/`remaining_percent` считаются по `weekly_used_percent`), `file_size_limit_bytes`, `emoji_packs: {used, limit}`, `public_groups: {used, limit}`, `public_channels: {used, limit}`. |
| `request_account_deletion` | `{}` | Запрещено при активном Nios+ или уже запланированном удалении. Шлёт email-код `delete_account` (TTL 15 мин). Ответ: `{"message": "Confirmation code sent to your email"}`. |
| `confirm_account_deletion` | `code` | Проверяет код, запускает `start_deletion`, отзывает **все** сессии. Ответ: `deletion_status(user)`. |
| `cancel_account_deletion` | `{}` | Вызывает `cancel_deletion(db, user)`. |
| `get_account_deletion_status` | `{}` | Вызывает `deletion_status(user)`. |

---

## 5. Nios Plus: планы, лимиты, платежи PayPalych, ваучеры и уведомления

### 5.1 Тарифные планы и лимиты (`plan_svc.py`, `plus_vouchers.py`)

Константы `server_core/app/services/plan_svc.py:8-10`:
- `TRIAL_DURATION_DAYS = 1`
- `TRIAL_MIN_ACCOUNT_AGE_DAYS = 14` (аккаунт должен быть старше 2 недель)
- `GRACE_PERIOD_DAYS = 5`

Тарифы `PLANS` (`server_core/app/services/plus_vouchers.py:18-21`):

| `plan` | `duration` | Базовая цена (копейки, `standard`) | Цена `RU` (`* 115 // 100`) |
| --- | --- | --- | --- |
| `"14d"` | `"14 дней"` | `7000` (70.00 ₽) | `8050` (80.50 ₽) |
| `"30d"` | `"30 дней"` | `16500` (165.00 ₽) | `18975` (189.75 ₽) |
| `"6m"` | `"6 месяцев"` | `96000` (960.00 ₽) | `110400` (1104.00 ₽) |
| `"1y"` | `"1 год"` | `180000` (1800.00 ₽) | `207000` (2070.00 ₽) |

Даунгрейд `enforce_plan_downgrade(db, user)` (`plan_svc.py:92-116`):
- При истечении `nios_plus_expires_at` переводит `is_nios_plus = False` и ставит `nios_plus_grace_until = expires_at + 5 дней`.
- После истечения grace-периода **не удаляет** данные, а переводит избыточные публичные группы (`ChatType.GROUP`), публичные каналы (`ChatType.CHANNEL`) и наборы эмодзи (`CustomEmojiSet.is_public = False`) сверх бесплатных лимитов в приватные (сортировка `created_at ASC`, первые `limit` остаются публичными).

`media_limit_override(user)` (`plan_svc.py:119-121`): возвращает `settings.MEDIA_LIMIT_OVERRIDES.get(username.lower(), 0)` — берётся `max(plan_limit, override)`.

### 5.2 HTTP API `/api/plus/*` (`server_core/app/plus_api.py`)

Две зависимости авторизации:
- `native_account` (`plus_api.py:57-76`): `Authorization: Bearer <token>`, требует `user.nios_id` **и** `session.oauth_client_id == settings.NIOS_ID_NATIVE_CLIENT_ID` (иначе `403 "Активировать Nios+ можно только в мобильном или десктопном приложении"`). Запрашивает `GET /internal/v1/identities/{user.nios_id}/billing-region` у NiosID; если `active is not True` → `403 "Аккаунт NiosID недоступен"`.
- `authenticated_human` (`plus_api.py:124-133`): `Authorization: Bearer <token>`, требует `user.nios_id` (работает и с web-сессией).

| Метод | Путь | Auth | Тело / параметры | Ответ / ошибки |
| --- | --- | --- | --- | --- |
| `GET` | `/api/plus/activation-page` | Нет | — | HTML-лендинг с CSP `default-src 'none'; style-src 'self'; font-src data:; script-src 'self'; base-uri 'none'; frame-ancestors 'none'`, `Cache-Control: no-store`, `Referrer-Policy: no-referrer`. |
| `GET` | `/api/plus/activation.css` | Нет | — | CSS (`text/css`). |
| `GET` | `/api/plus/activation.js` | Нет | — | JS (`text/javascript`): читает `location.hash.slice(1)` (regex `^[A-Za-z0-9_-]{40,128}$`), подставляет `niosmess://plus/activate#<code>`. Код в URL-фрагменте не уходит в HTTP-запросы и access-логи. |
| `POST` | `/api/plus/preview` | `native_account` | `{"code": "<40..128>"}` | `{"plan", "duration", "price_kopecks", "region_tier", "account", "username", "already_redeemed", "granted_until"}`. Ошибки: `400`. |
| `GET` | `/api/plus/catalog` | `native_account` | — | `409` если регион NiosID не определён. Ответ: `{"region_tier": "ru"\|"standard", "currency": "RUB", "plans": [{"id", "duration", "price_kopecks", "promo": <id=="14d">, "purchase_url"}]}`. |
| `POST` | `/api/plus/redeem` | `native_account` | `{"code", "expected_account", "device_hash": "^[a-f0-9]{64}$", "device_hash_consent": <StrictBool>}` | `409` если `expected_account != user.nios_id`. IP берётся строго из `request.client.host` (не `X-Forwarded-For`). Ответ: `{"active": true, "expires_at": "<iso>", "account": "<nios_id>"}`. Ошибки: `400`. |
| `POST` | `/api/plus/payments/pally/create` | `authenticated_human` | `{"plan_id": "<str\|null>", "plan": "<str\|null>", "custom": "<str\|null>"}` | `400` если не передан тариф или уже бессрочный Nios+. Ответ: `{"order_id", "payment_url", "status": "PENDING", "amount_kopecks", "currency": "RUB", "plan"}`. |
| `GET` | `/api/plus/payments/{order_id}` | `authenticated_human` | Path `order_id` | `404` если не найден, `403` если чужой заказ. Ответ: `{"order_id", "status": "SUCCESS"\|"FAIL"\|"PENDING", "raw_status", "is_activated", "expires_at", "plan", "amount_kopecks", "currency", "created_at", "paid_at"}`. (`FAIL` для `failed`, `amount_mismatch`, `currency_mismatch`, `refunded`, `charged_back`.) |
| `POST` | `/api/plus/payments/pally/reply` | Подпись MD5 | То же, что `POST /reply` в `main.py` | `text/plain` (`"SUCCESS"` / `"OK"`). |

### 5.3 PayPalych (Pally) платежи и вебхуки (`server_core/app/services/pally_payments.py`)

Таблица БД `payment_orders` (`pally_payments.py:34-54`):
- `id` (`String(64)` PK, формат `pally_<hex16>`), `user_id` (`FK users.id ON DELETE CASCADE`), `provider` (`"paypalych"`), `provider_order_id` (unique), `provider_bill_id`, `plan`, `amount` (копейки `int`), `currency` (`"RUB"`), `status` (`"pending"` / `"processed"` / `"failed"` / `"currency_mismatch"` / `"amount_mismatch"` / `"refunded"` / `"charged_back"`), `payment_url`, `custom`, `created_at`, `updated_at`, `paid_at`, `processed_at`, `error_message`.

Формулы MD5-подписей (сравнение в верхнем регистре через `hmac.compare_digest`):
- **Result webhook**: `UPPER(MD5("{OutSum}:{InvId}:{api_token}"))` (`pally_payments.py:59-63`).
- **Refund webhook**: `UPPER(MD5("{Amount}:{Currency}:{BillId}:{PaymentId}:{Id}:{api_token}"))` (`pally_payments.py:76-82`).
- **Chargeback webhook**: `UPPER(MD5("{BillId}:{PaymentId}:{Id}:{api_token}"))` (`pally_payments.py:98-103`).

Создание счёта `request_pally_bill` (`pally_payments.py:116-176`):
- Mock-режим срабатывает, если `not token`, `token == "test_token"` или `PAYPALYCH_MOCK_MODE == True` — возвращает `mock_bill_<hex8>` и `https://pally.info/bill/...`.
- Боевой запрос: `POST {base_url}/api/v1/bill/create`, `Authorization: Bearer {token}`, JSON:
  `amount` (float рублей = `Decimal(kopecks) / 100`), `shop_id`, `order_id`, `description` (`"NiosPlus <duration_label>"`), `type: "normal"`, `locale: "ru"`, `currency_in`, `success_url`, `fail_url`, `payer_pays_commission: 1`, `custom`.

Обработка вебхука результата `process_result_webhook` (`pally_payments.py:237-338`):
1. Проверка MD5-подписи → иначе `400 "Invalid signature"`.
2. Поиск `PaymentOrder` по `provider_order_id == inv_id` → иначе `404 "Order not found"`.
3. Идемпотентность: если `status == "processed"` и `processed_at is not None` → `(True, "SUCCESS")`.
4. Сверка валюты (`400 "Currency mismatch"`) и точной суммы в копейках (`400 "Amount mismatch"` / `400 "Invalid OutSum format"`).
5. Если `Status.upper() != "SUCCESS"` — сохраняет `status.lower()` и возвращает `(True, "OK")`.
6. Атомарный claim: `UPDATE payment_orders SET status='processed', ... WHERE id = :id AND processed_at IS NULL`. Если `rowcount != 1` — возвращает `(True, "SUCCESS")`.
7. Накопительное продление: `start = max(now, current_expiry)`, `until = add_duration(start, order.plan)` (бессрочный Nios+ не перезаписывается).
8. Пытается вызвать `neptun_access.record_grant(..., trial=order.plan == "14d", trial_days=14)` и `plus_notifications.announce_plus(..., event_key=f"pally:{order.id}", purchased=True)`.

Возврат и чарджбек (`process_refund_webhook`, `process_chargeback_webhook`): проверяют подпись, переводят статус в `refunded`/`charged_back`, вычитают длительность тарифа (`14`, `30`, `180` или `365` дней); если `new_expiry <= now`, сбрасывают `is_nios_plus = False` и `nios_plus_expires_at = now`.

### 5.4 Ваучеры и генератор NiosAdmin (`plus_vouchers.py`, `admin_vouchers.py`)

Таблицы БД (`plus_vouchers.py:24-52`):
- `plus_voucher_batches`: `id` (PK), `admin_id`, `chat_id`, `plan`, `region_tier` (`"standard"`/`"ru"`), `quantity` (1..500), `file_message_id`, `created_at`.
- `plus_vouchers`: `token_hash` (SHA-256, PK), `batch_id` (FK), `redeemed_by` (стабильный `nios_id`), `redeemed_at`, `expires_at` (`created + 366 дней`), `granted_until`.
- `plus_promo_claims`: `id` (PK), `kind` (`"account"`/`"ip"`/`"device"`), `subject_hash` (`HMAC-SHA256(PLUS_PROMO_PEPPER, f"{kind}\0{value}")`), `voucher_hash` (FK), `UniqueConstraint('kind', 'subject_hash')`.

Особенности `redeem` (`plus_vouchers.py:124-175`):
- Требует `consent == True`, `user.nios_id`, `device_hash` (64 hex lowercase).
- Атомарно клеймит строку `WHERE token_hash = :h AND redeemed_at IS NULL` до чтения срока подписки.
- Для промотарифа `"14d"` проверяет уникальность `account` (`user.nios_id`), канонического `ip` (IPv4-mapped IPv6 разворачивается в IPv4) и `device` (`device_hash`).
- После захвата блокировки делает `db.refresh(user)` и накопительно добавляет длительность через календарный `add_duration` (учитывает разное число дней в месяцах).

Генератор в `admin_vouchers.py`:
- Работает только в личном не-секретном чате администратора с `NiosAdmin` (`members == {user.id, bot_id}`).
- Callback-состояния: `na:plus` → `na:plus:plan:<plan>` → `na:plus:tier:<plan>:<tier>` → `na:plus:count:<plan>:<tier>:<n>` (`1, 10, 30, 50, 100, 500`) → `na:plus:make:<plan>:<tier>:<count>:<nonce>`.
- Шифрует `.txt` со ссылками через `encrypt_bytes`, сохраняет в `UPLOAD_DIR/media/plus-stock-<nonce>.txt.enc`, создаёт `Message(msg_type=MessageType.MEDIA)` и кладёт сериализованное сообщение в `db.info['voucher_messages']` (отправляется строго после commit).

### 5.5 Уведомления Nios+ (`server_core/app/services/plus_notifications.py`)

- Таблица БД `plus_notifications`: композитный PK `(user_id, event_key)`, `message_id` (FK `messages.id`, nullable), `created_at`.
- Listener `after_rollback` очищает `session.info.pop('voucher_messages', None)`.
- Дедупликация через SQLite `INSERT ... ON CONFLICT (user_id, event_key) DO NOTHING`. Если `_send_support_message(..., defer_until_commit=True)` возвращает `None`, строка претензии удаляется.
- `announce_existing_members(db, campaign_key)` рассылает `existing_text(user)` всем активным, не забаненным, не замороженным пользователям с действующим Nios+.

---

## 6. Bot HTTP API (`server_core/app/bot_api.py`)

- Префикс: `/bot-api`.
- Авторизация `_bot_auth` (`bot_api.py:34-61`):
  - Принимает **один** заголовок: `Authorization: Bearer <token>` **или** `X-Nios-Bot-Token: <token>`. Если переданы оба сразу, или неверная схема → `401 "Unauthorized"`.
  - Rate limit (в памяти на процесс, `deque` per `bot.id`): `120` запросов за `60.0` секунд → иначе `429 "Too many bot API requests"` с заголовком `Retry-After`.
- Устаревший URL-формат `/{legacy_token}/{legacy_method}` (`GET`/`POST`, `bot_api.py:324-332`): всегда возвращает `410 Gone` (`"Bot tokens must be sent in Authorization: Bearer or X-Nios-Bot-Token"`).
- Единый формат ответа: `{"ok": true, "result": ...}` или `{"ok": false, "description": "..."}`.

Все 18 POST-методов:

| Путь | Body (Pydantic / query) | Поля и ограничения |
| --- | --- | --- |
| `POST /bot-api/getMe` | — | Ответ: `{"id": bot.user_id, "is_bot": true, "first_name": bot.name, "username": bot.username}`. |
| `POST /bot-api/sendMessage` | `SendMessageBody` | `chat_id` (`>0`), `text` (`1..4096`), `reply_markup` (`dict\|null`), `reply_to_message_id` (`>0\|null`), `parse_mode` (`"Markdown"\|"MarkdownV2"\|"HTML"\|null`). |
| `POST /bot-api/editMessageReplyMarkup` | `EditMessageBody` | `chat_id` (`>0`), `message_id` (`>0`), `reply_markup` (`dict\|null`). |
| `POST /bot-api/editMessageText` | `EditMessageTextBody` | `chat_id`, `message_id`, `text` (`1..4096`), `reply_markup`, `parse_mode`. |
| `POST /bot-api/sendFile` | `SendFileBody` | `chat_id` (`>0`), `filename` (`1..128`), `mime_type` (дефолт `"application/octet-stream"`, `≤120`), `data_base64` (`4..16777216`), `caption` (`≤4096`, `""`), `reply_markup`, `parse_mode`. |
| `POST /bot-api/deleteMessage` | `DeleteMessageBody` | `chat_id` (`>0`), `message_id` (`>0`). Ответ: `result: true`. |
| `POST /bot-api/getUpdates` | `GetUpdatesBody` | `offset` (`>=0`, дефолт `0`), `limit` (`1..100`, дефолт `100`). |
| `POST /bot-api/answerCallbackQuery` | `AnswerCallbackQueryBody` | `callback_query_id` (`1..128`), `text` (`≤256\|null`). Всегда `{"ok": true, "result": true}`. |
| `POST /bot-api/setMyProfilePhoto` | `SetProfilePhotoBody` | `filename` (`1..128`), `data_base64` (`4..12582912`), `duration_seconds` (`1..5\|null`). |
| `POST /bot-api/setInlineMode` | `SetInlineModeBody` | `enabled: bool`. Ответ: `{"supports_inline": <bool>}`. |
| `POST /bot-api/banChatMember` | `ModerateMemberBody` | `chat_id` (`>0`), `user_id` (`>0`), `duration_seconds` (`1..31536000\|null`), `reason` (`≤512`, `""`). Action `"ban"`. |
| `POST /bot-api/unbanChatMember` | `ModerateMemberBody` | То же, action `"unban"`. |
| `POST /bot-api/restrictChatMember` | `ModerateMemberBody` | То же, action `"mute"`. |
| `POST /bot-api/unrestrictChatMember` | `ModerateMemberBody` | То же, action `"unmute"`. |
| `POST /bot-api/answerInlineQuery` | `AnswerInlineQueryBody` | `inline_query_id` (`1..64`), `results` (`list[dict]`, `max_length=50`). Ответ: `result: true`. |
| `POST /bot-api/sendDirectMessage` | `SendDirectMessageBody` | `user_id` (`>0`), `text` (`1..4096`), `reply_markup`, `parse_mode`. Вызывает `verified_bot_private_chat` и затем `send_bot_message`. |
| `POST /bot-api/getChat` | **Query**-параметр `chat_id: int` | Не JSON body! Ошибка: `{"ok": false, "description": "Chat not found"}`. |
| `POST /bot-api/getChatMember` | **Query**-параметры `chat_id: int`, `user_id: int` | Не JSON body! Ошибка: `{"ok": false, "description": "Member not found"}`. |

---

## 7. NiosAV API (`server_core/app/niosav_api.py`)

- Префикс: `/api/plus/niosav`, `route_class=BoundedRoute` — ограничивает тело запроса **4096 байт** (`413 "Запрос NiosAV слишком большой"`).
- Все ответы отдаются с `Cache-Control: no-store`.
- Отдельная таблица `niosav_sessions` (декларативная база `NiosAVBase`, **не** создаётся автоматически при `init_db()`):
  - `token_hash` (SHA-256, `String(64)` PK), `subject` (`String(64)` indexed), `display_name` (`String(128)`), `device_key_hash` (`String(64)`), `created_at`, `expires_at`, `revoked_at` (nullable).
- Авторизация:
  - Центральный OAuth-токен (`Authorization: Bearer <token>`, длина `9..8192`): проверяется через `GET /oauth/userinfo` в NiosID. Требуется `aud == "niosav_native"` и `sub` с префиксом `nios_` (≤64).
  - Локальная сессия приложения (префикс `niosav_session_`): проверяется в `niosav_sessions` (не отозвана, не истекла) **плюс** `is_nios_identity_active(row.subject, "niosav_native")` в NiosID.
- `device_public_key`: строгий Pydantic (`extra="forbid", strict=True`), длина base64 ровно `44`, декодируется в ровно `32` байта; `device_key_hash = sha256(public_bytes).hexdigest()`.

| Метод | Путь | Auth | Тело | Ответ |
| --- | --- | --- | --- | --- |
| `GET` | `/api/plus/niosav/entitlement` | Центральный или `niosav_session_*` | — | `{"sub", "is_nios_plus": <bool>, "expires_at": "<iso\|null>", "checked_at": "<iso>", "device_key_hash": "<hex\|null>"}` |
| `POST` | `/api/plus/niosav/session` (`201`) | Только центральный OAuth | `{"device_public_key": "<b64 44 chars>"}` | Отзывает предыдущие сессии для `(sub, device_key_hash)`, создаёт новую на `30` дней. Ответ: `{"session_token": "niosav_session_...", "sub", "expires_at"}`. |
| `GET` | `/api/plus/niosav/session` | Только `niosav_session_*` | — | `{"sub", "aud": "niosav_native", "name", "device_key_hash", "expires_at"}`. |
| `DELETE` | `/api/plus/niosav/session` | Только `niosav_session_*` | — | Ставит `revoked_at = now`. Ответ: `{"revoked": true}`. |
| `POST` | `/api/plus/niosav/lease` | Центральный или `niosav_session_*` | `{"device_public_key": "<44>", "nonce": "^[a-f0-9]{32}$"}` | Требует активный Nios+ (`403`) и совпадение `device_key_hash` для сессии приложения (`403`). Подписывает JSON-payload Ed25519 ключом из `NIOSAV_LICENSE_PRIVATE_KEY_FILE`. TTL = `min(now + 24h, expires_at)`. Ответ: `{"payload": "<b64>", "signature": "<b64>"}`. |

Структура декодированного `payload` в `/lease`:
```json
{
  "schema": 1,
  "type": "niosav.entitlement",
  "aud": "niosav_native",
  "sub": "nios_...",
  "device_key_hash": "<sha256_hex>",
  "nonce": "<32_hex>",
  "issued_at": 1700000000,
  "expires_at": 1700086400,
  "features": ["auto_scan", "deep_scan"]
}
```

---

## 8. Internal Apps API (`server_core/app/internal_apps.py`)

Сверено с `server_core/tests/test_internal_apps.py`.
- Префикс: `/internal/nios-apps`, `include_in_schema=False`.
- Общая защита `_authorize(request, token)` (`internal_apps.py:21-28`):
  1. Если `settings.NIOS_APPS_SERVICE_TOKEN` пуст → `503`.
  2. Если присутствует заголовок `x-forwarded-for` или `x-real-ip` → `404` (отсекает любые проксированные запросы).
  3. Сравнение `X-Nios-Service-Token` через `hmac.compare_digest` → иначе `403`.
- Все 4 `POST`-эндпоинта дополнительно требуют `ipaddress.ip_address(request.client.host).is_loopback` (иначе `404`).

| Метод | Путь | Параметры | Ответ / назначение |
| --- | --- | --- | --- |
| `GET` | `/internal/nios-apps/user` | Query `nios_id` (regex `^nios_[A-Za-z0-9_-]{1,60}$`, иначе `422`) | `404` если нет. Ответ строго 3 ключа (подтверждено `test_internal_apps.py:45`): `{"id": <int>, "is_plus": <bool>, "plus_expires_at": "<iso\|null>"}`. |
| `POST` | `/internal/nios-apps/plus/announce-existing` | — (loopback) | Запускает `announce_existing_members(db, 'existing-plus-thanks:2026-10-18:v1')`. Ответ: `{"eligible", "created", "already_sent_or_unavailable"}`. |
| `POST` | `/internal/nios-apps/legal/announce-20261107` | — (loopback) | Фиксированная рассылка об обновлении условий (`legal-terms:2026-11-07:v1`, ссылка `https://ni-os.ru/dox`). Ответ: `{"eligible", "created", "skipped", "failed"}`. |
| `POST` | `/internal/nios-apps/niosai/farewell-neptun-20261116` | — (loopback) | Фиксированная рассылка от NiosAI из файла `app/neptun-farewell.txt` (`niosai-neptun-farewell:2026-11-16:v1`). Ответ: `{"eligible", "created", "skipped", "failed"}`. |
| `POST` | `/internal/nios-apps/niosai/recover-feed-395` | — (loopback) | Точечное восстановление ответа NiosAI на комментарий `PostComment(id=395)` в посте `60` пользователя `hello_sanlsan`. Ответ: `{"delivered": <bool>}`. |

---

## 9. Публичная загрузка медиа (`server_core/app/services/public_media_uploads.py`)

Функция `save_public_media(payload, db, user, *, directory, limit, max_seconds, square=False, max_dimension=8192, image_limit=None, consume=True, require_video=False, max_aspect_ratio=None)`:
- Ограничение конкурентности: `_probe_slots = asyncio.Semaphore(2)`, `_save_slots = asyncio.Semaphore(2)`, ожидание слота ≤ `15` сек (`"Media processing is busy; try again"`).
- Два источника байтов:
  1. `upload_id` (regex `^[a-f0-9]{32}$`): проверяет `MediaUploadChunk` владельца `user.id`, `received_chunks >= total_chunks`, `temp_path` строго внутри `UPLOAD_DIR/media`.
  2. Legacy inline `data_base64` (+ `filename`, дефолт `"image.png"`): ограничение длины `4 * ceil(limit / 3)`.
- Определение формата по magic bytes (без доверия расширению):
  - Изображения: `PNG` (`\x89PNG\r\n\x1a\n`), `JPG` (`\xff\xd8\xff`), `GIF` (`GIF87a`/`GIF89a`), `WEBP` (`RIFF....WEBP`).
  - Видео: `MP4`/`MOV` (`ftyp`/`moov`/`mdat`/`wide` на смещении 4; `qt  ` на смещении 8 → `mov`), `WEBM` (`\x1a\x45\xdf\xa3`).
- Проверка через `ffprobe` (таймаут `15` с, `-protocol_whitelist file,pipe`, жёстко выбранный `demuxer`, чтение stdout ≤ `65536` байт):
  - `1 <= width <= 8192`, `1 <= height <= 8192`, дополнительно `<= max_dimension`.
  - Если `max_aspect_ratio`: `max(w, h) / min(w, h) <= max_aspect_ratio`.
  - Для видео: конечная длительность `0 < duration <= max_seconds`; при `square=True` требует `width == height`.
- Сохраняет в `UPLOAD_DIR/{directory}/{uuid4().hex}.{ext}`; если `upload and consume`, переносит файл через `source.replace(target)` и удаляет запись `MediaUploadChunk`.
- Возвращает: `{"path", "width", "height", "duration", "is_video", "mime", "size"}`.

---

## 10. Firebase Web Config и Service Worker

### 10.1 `server_core/firebase-web-config.json`

Публичная клиентская конфигурация Firebase Web Push (не серверные креды):
- `projectId`: `"niosmess-push"`
- `authDomain`: `"niosmess-push.firebaseapp.com"`
- `storageBucket`: `"niosmess-push.firebasestorage.app"`
- `messagingSenderId`: `"1071718522582"`
- `appId`, `apiKey`, `measurementId` (передаются клиенту по `fetch('/firebase-web-config.json', { credentials: 'same-origin' })`).

### 10.2 `server_core/firebase-messaging-sw.js`

- Использует Firebase compat SDK `10.12.2` (`firebase-app-compat.js`, `firebase-messaging-compat.js`).
- `onBackgroundMessage` → `showNiosNotification(payload)`:
  - `data.type === 'incoming_call'`: `title = data.caller_nickname || 'NiosMess'`, `body = data.is_video === 'true' ? 'Входящий видеозвонок' : 'Входящий звонок'`, `tag = call-${data.room_id}`, `requireInteraction = true`, кнопки `accept_call` («Принять») / `decline_call` («Отклонить»).
  - `data.type === 'new_message'`: `title = data.title || title`, `body = data.body || 'Новое сообщение'`, `tag = chat-${data.chat_id}`.
  - Иначе: `title = payload.notification?.title || 'NiosMess'`, `body = payload.notification?.body || 'Новое событие'`, `tag = niosmess-${type}`.
  - Иконка и badge: `'/static/niosmess.png'`.
- `notificationclick`:
  - Формирует `/web?<params>`: для звонка добавляет `action=incoming_call`, `call_action=accept|decline` и поля `chat_id`, `room_id`, `message_id`, `caller_id`, `caller_nickname`, `is_video`; для сообщения — `chat_id`.
  - Если уже открыта вкладка того же `origin`, отправляет ей `postMessage({ type: 'niosmess_focus', payload: data, call_action })`, фокусирует и вызывает `navigate(targetUrl)`; иначе `clients.openWindow(targetUrl)`.

---

## Приложение A. Legacy non-messenger роуты в `server_core/app/main.py`

Эти эндпоинты и WS-шлюзы **не относятся к мессенджеру NiosMess** (обслуживают игровые плагины DecoCraft/Velox, лицензии `PLUGIN.DB`, статистику серверов `SERVERS.db` и старый саппорт). При переписывании клиента мессенджера их реализовывать не нужно.

| Протокол / Путь | Строки | Авторизация | Назначение |
| --- | --- | --- | --- |
| `POST /decocraft` | `416-423` | Нет | Добавляет заявку (`DecoCraftAppPayload`: `nick`, `age`, `telegram`, `about`, `ip="user"`) в in-memory очередь `decocraft_queue`. |
| `POST /decocraft/get` | `426-440` | `secret_key == DECOCRAFT_SECRET_KEY` | Возвращает и очищает `decocraft_queue`. |
| `POST /api/createinvoice` | `442-477` | Нет | Создаёт YooMoney QuickPay-ссылку (`CreateInvoicePayload`: `name`, `group`). `TIERS`: `shield` (25 ₽), `lightbolt` (40 ₽), `67` (67 ₽), `fire` (100 ₽), `cat` (216 ₽). |
| `POST /api/checkinvoice` | `480-531` | Нет | Проверяет оплату через `yoomoney.ru/api/operation-history` (порог ≥80%), пушит `give_prefix` в `decocraft_queue`. |
| `WS /ws/gateway` | `561-624` | XOR `0x77` + `licenseKey` (binding по `peer_address`) | Проверка лицензии из `PLUGIN.DB`, RSA-SHA256 подпись (`private_key.pem`), сохранение статистики в `SERVERS.db`, `ping`/`pong`. |
| `WS /ws/support` | `626-643` | Нет (по `client_ip`) | Legacy-чат поддержки с историей в `PLUGIN.DB`. |
| `GET /api/admin/chats` | `645-657` | `X-Admin-Key` (`LEGACY_ADMIN_API_KEY`) | Список чатов `PLUGIN.DB`. |
| `POST /api/admin/reply` | `659-677` | `X-Admin-Key` | Ответ в legacy `WS /ws/support` (`client_ip`, `text`). |
| `GET /api/admin/licenses` | `679-681` | `X-Admin-Key` | Список лицензий `PLUGIN.DB`. |
| `POST /api/admin/licenses/generate` | `683-705` | `X-Admin-Key` | Генерация лицензии `UL-KEY-XXXX-...` (`duration_days=30`, `custom_key`, `bound_address`). |
| `DELETE /api/admin/licenses/{key}` | `707-712` | `X-Admin-Key` | Удаление лицензии. |
| `WS /api/sanlsan` | `716-729` | Query `token == SANLSAN_EMERGENCY_TOKEN` | Emergency desktop-поток из `packets.json`. |
| `GET /api/download-core` | `742-776` | Query `license_key` + IP binding | Выдаёт `core.enc` (`application/octet-stream`). |
| `GET /api/stats` | `841-848` | Нет | Статистика `SERVERS.db` (`total_servers + 5`, `total_accounts`, `online_servers`). |
| `GET /api/stats_extended_or_database` | `850-852` | `X-Admin-Key` | Полная выгрузка `SERVERS.db`. |
| `POST /velox/presence` | `1446-1461` | Нет | In-memory онлайн по `server`/`username` (окно 30 с). |
| `POST /api/velox/generate` | `1649-1684` | Нет | Генератор игровых цитат через OpenRouter / DeepSeek / GLM с `FALLBACK_QUOTES` (`PlainTextResponse`). |
| `POST /send`, `POST /velox/get` | `1705-1712` | — | Выведены из эксплуатации: `410 "Legacy plaintext storage has been retired"`. |
