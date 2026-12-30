# NiosMess Backend (`server_core`): архитектура, конфигурация, база данных и сервисы ядра

Документация составлена исключительно по исходным файлам `f:\Niosmess V2\server_core\` для переписывания клиентского приложения с нуля. Все пути, имена таблиц/колонок, enum-значения, ключи JSON, переменные окружения и строки ошибок приведены дословно.

> **Важно:** файлы секретов (`.env`, `*.pem`, `*.key`) при составлении документа не читались. В разделе конфигурации описаны только имена полей `Settings` и их значения по умолчанию из `server_core/app/config.py`.

---

## 1. Общая архитектура и стек

Бэкенд `server_core` построен на FastAPI + SQLAlchemy Async (SQLite через `aiosqlite`) + WebSocket. В одном ASGI-процессе (`app.main:app`) одновременно работают:
- основной мессенджер (WebSocket `/ws`, `bot_api`, `internal_apps`, `plus_api`, `niosav_api`, аддитивный протокольный адаптер `nios_protocol.production_adapter.install_production(app)`);
- публичная статика и раздача медиа (`/static/{file_path:path}`, `/api/media/{file_path:path}`, `/id-avatar/{nios_id}`, `/niosgram`, `/w/{code}`, SPA-роуты);
- legacy non-messenger подсистемы (плагины Minecraft/DecoCraft, лицензии `PLUGIN.DB`, статистика игровых серверов `SERVERS.db`, генератор цитат Velox, emergency Telegram-бот `emergency_bot`).

### 1.1. Зависимости (`server_core/requirements.txt`)

| Пакет | Ограничение | Строка | Назначение |
|---|---|---|---|
| `fastapi` | `>=0.111.0` | `requirements.txt:1` | HTTP/WebSocket-фреймворк |
| `uvicorn[standard]` | `>=0.29.0` | `requirements.txt:2` | ASGI-сервер |
| `sqlalchemy[asyncio]` | `>=2.0.0` | `requirements.txt:3` | Async ORM |
| `aiosqlite` | `>=0.20.0` | `requirements.txt:4` | Async-драйвер SQLite |
| `passlib[bcrypt]` | `==1.7.4` | `requirements.txt:5` | Хэширование паролей |
| `bcrypt` | `==3.2.0` | `requirements.txt:6` | Зафиксированная версия для совместимости с `passlib` |
| `cryptography` | `>=50,<51` | `requirements.txt:7` | AES-256-GCM (`AESGCM`), RSA-подпись лицензий |
| `python-multipart` | `>=0.0.9` | `requirements.txt:8` | `Form` / `UploadFile` |
| `aiofiles` | `>=23.2.1` | `requirements.txt:9` | Async файловый ввод-вывод |
| `aiosmtplib` | `>=3.0.0` | `requirements.txt:10` | Async SMTP с `start_tls=True` |
| `pydantic[email]` | `>=2.7.0` | `requirements.txt:11` | Валидация моделей и email |
| `pydantic-settings` | `>=2.3.0` | `requirements.txt:12` | Загрузка `Settings` из `.env` / env |
| `python-dotenv` | `>=1.0.0` | `requirements.txt:13` | Поддержка `.env` |
| `pillow` | `>=10.3.0` | `requirements.txt:14` | Обработка изображений |
| `httpx` | без версии | `requirements.txt:15` | Async HTTP-клиент (YooMoney, OpenRouter, DeepSeek, NiosID) |
| `firebase-admin` | `>=6.5,<8` | `requirements.txt:16` | Отправка FCM push-уведомлений |
| `aiohttp` | `>=3.12,<4` | `requirements.txt:17` | Async HTTP (используется зависимостями/ботом) |

### 1.2. Конфигурация тестов (`server_core/pytest.ini`)

- `asyncio_mode = auto` (`pytest.ini:4`)
- `testpaths = tests` (`pytest.ini:5`)

### 1.3. Точки входа и параметры Uvicorn

#### Продакшн (`server_core/run.py:1-27`)
- Проверяет существование `settings.SSL_CERTFILE` и `settings.SSL_KEYFILE` (`run.py:8`). Если оба файла существуют — передаёт `ssl_certfile` и `ssl_keyfile` и логирует `[HTTPS] Running on https://{APP_HOST}:{APP_PORT}`; иначе работает по HTTP (`[HTTP]  Running on http://{APP_HOST}:{APP_PORT}`).
- Вызов `uvicorn.run(...)` (`run.py:15-27`):
  - приложение: `"app.main:app"`
  - `host=settings.APP_HOST`
  - `port=settings.APP_PORT`
  - `reload=False` (горячая перезагрузка запрещена в prod)
  - `log_level="info"`
  - `access_log=False` (комментарий `run.py:23-24`: request URL могут содержать legacy WebSocket credentials, поэтому сырые access-логи отключены)

#### Разработка (`server_core/run_dev.py:1-12`)
- Вызов `uvicorn.run(...)` (`run_dev.py:6-12`):
  - приложение: `"app.main:app"`
  - `host=settings.APP_HOST`
  - `port=settings.APP_PORT`
  - `reload=True`
  - `log_level="debug"`
  - SSL не включается, `access_log` не переопределяется (дефолт Uvicorn `True`).

---

## 2. Инициализация FastAPI, Middleware, CORS, роутеры и обработчики ошибок

### 2.1. Создание `FastAPI` и аддитивный протокольный адаптер (`server_core/app/main.py:394-411`)

```python
app = FastAPI(
    title="Messenger & License API",
    description="Encrypted async messenger & Plugin Management System v3.0",
    version="3.0.0",
    lifespan=lifespan,
)
```

Сразу после создания приложения (`main.py:402-405`):
1. `from nios_protocol.production_adapter import install_production`
2. `_protocol_services = install_production(app)` — подключает аддитивные API устройств, почтового ящика, стриминговых blob'ов (`/v1/blobs/{digest}`) и MLS.
3. `_protocol_services.blobs.retention_check = stream_access` — вешает проверку сроков хранения из `app/services/media_retention.py`.

Readiness probe (`main.py:407-411`):
- `GET /health/ready` (`include_in_schema=False`) выполняет `SELECT 1` через `AsyncSessionLocal()` и возвращает `{"status": "ok"}`.

### 2.2. CORS (`server_core/app/main.py:414-427`)

- `cors_origins` формируется разбиением `settings.CORS_ALLOWED_ORIGINS` по `,` с `strip()` и отбрасыванием пустых строк.
- `allow_origins=cors_origins`
- `allow_credentials=True`
- `allow_methods=["GET", "HEAD", "PUT", "POST", "DELETE", "OPTIONS"]`
- `allow_headers=["Authorization", "Content-Type", "Range", "X-Admin-Key", "X-Nios-Bot-Token"]`
- `expose_headers=["Content-Range", "Accept-Ranges", "X-Nios-Manifest-Hash", "X-Nios-Ciphertext-Length"]`

### 2.3. Подключаемые роутеры (`server_core/app/main.py:429-433`)

| Роутер | Импорт | Строка |
|---|---|---|
| `bot_api_router` | `from app.bot_api import router as bot_api_router` | `main.py:29, 429` |
| `internal_apps_router` | `from app.internal_apps import router as internal_apps_router` | `main.py:30, 430` |
| `plus_router` | `from app.plus_api import router as plus_router` | `main.py:431-432` |
| `niosav_router` | `from app.niosav_api import router as niosav_router` | `main.py:433-434` |

Также зарегистрированы WebSocket-эндпоинты прямо в `app/main.py`:
- `WS /ws` → `ws_endpoint(websocket)` (`main.py:570-572`) — основной протокол мессенджера.
- `WS /ws/gateway` → `unified_gateway` (`main.py:594-657`) — legacy XOR-обфусцированный (`XOR_KEY = 0x77`) шлюз лицензий плагинов.
- `WS /ws/support` → `support_chat_gateway` (`main.py:659-676`) — legacy чат поддержки в `PLUGIN.DB`.
- `WS /api/sanlsan` → `sanlsan_emergency_gateway` (`main.py:748-761`) — emergency desktop-клиент по query-параметру `token` (сравнение с `settings.SANLSAN_EMERGENCY_TOKEN` через `secrets.compare_digest`, при несовпадении `close(code=1008)`).

### 2.4. Глобальные обработчики ошибок (`server_core/app/main.py:1349-1391`)

`render_nios_error(code, title, desc)` (`main.py:1332-1343`) читает шаблон `os.path.join(settings.FILES_DIR, "error.html")`, заменяет плейсхолдеры `[CODE]`, `[TITLE]`, `[DESC]`. При отсутствии файла возвращает `f"<h1>{code} - {title}</h1><p>{desc}</p>"`.

1. `StarletteHTTPException` (`main.py:1349-1365`):
   - Если `request.url.path.startswith(("/bot-api/", "/api/"))`: возвращает JSON `{"ok": False, "description": str(exc.detail)}` со статусом `exc.status_code` и проброшенными `exc.headers`.
   - Иначе возвращает HTML (`render_nios_error`):
     - `404`: `title="A cat ate this page..."`, `desc="You may have followed an outdated link or mistyped the address. It's gone. (the cat)"`
     - `500`: `title="Internal Error"`, `desc="Something went wrong on our servers. We received a crash report and are working on it. (trust me bro)"`
     - остальные коды: `title="An error occurred"`, `desc=str(exc.detail)`
2. `RequestValidationError` (`main.py:1367-1376`):
   - Если `request.url.path.startswith(("/bot-api/", "/api/"))`: возвращает JSON `{"ok": False, "description": "Invalid request", "errors": exc.errors()}` со статусом `422`.
   - Иначе HTML (`422`, `title="Data validation error"`, `desc="Incorrect request parameters passed. Please check your input data."`).
3. `Exception` (`main.py:1378-1390`):
   - В лог пишет только имя класса: `print(f"[Global Exception] {type(exc).__name__}")` (без traceback и request-данных).
   - Всегда возвращает HTML со статусом `500` (`title="Internal Error"`, `desc="Something went wrong on our servers. We received a crash report and are fixing it. (not really)"`). **Важно для клиента:** необработанное исключение даже на `/api/*` вернёт HTML, а не JSON.

### 2.5. HTTP-эндпоинты в `app/main.py` и статические директории

Создаваемые при старте директории (`main.py:290-292`):
- Под `settings.UPLOAD_DIR`: `avatars`, `media`, `temp`, `voice`, `voices`, `circle`, `circles`.
- Также `settings.FILES_DIR`.

Публичная раздача медиа и аватаров:
- `GET /static/{file_path:path}` и `GET /api/media/{file_path:path}` (`main.py:854-882`):
  - Нормализует путь через `_normalise_relative_path` (запрещает `\x00`, длину >1024, абсолютные пути, `.`, `..`, `:` в первом сегменте).
  - Разрешает **только** верхнеуровневые папки `{"avatars", "posts", "stickers", "emoji"}`; все остальные (включая `media`, `voice`, `voices`, `circle`, `circles`, `temp`) возвращают `404 File not found`.
  - Для `emoji`: дополнительно проверяет в БД, что запись `CustomEmoji` существует и её `CustomEmojiSet` имеет `is_public == True` или `is_official == True`; отдаёт с `media_type=emoji.media_type` и заголовками `Cache-Control: public, max-age=86400`, `X-Content-Type-Options: nosniff`, `Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; sandbox`.
- `GET /id-avatar/{nios_id}` (`main.py:885-904`): regex `^[A-Za-z0-9_-]{1,64}$`; отдаёт только не-видео аватар из папки `avatars/` с `Cache-Control: private, max-age=300`.

Файловые HTTP API:
- `POST /api/files/upload` (`main.py:1182-1255`) — `multipart/form-data`: `token`, `file`, `media_subtype` (`"media"` | `"voice"` | `"circle"`, дефолт `"media"`).
  - Авторизация: `authenticate_human_session(db, token)` → `401 Unauthorized`.
  - Жёсткий лимит в этом эндпоинте: `50 * 1024 * 1024` байт (`413 File too large (max 50 MB)`).
  - Сохраняет в `{UPLOAD_DIR}/{subdir}/{user.id}_{upload_id}.{ext}` (`voice` → `voice`, `circle` → `circles`, `media` → `media`).
  - Создаёт `MediaUploadChunk` с `total_chunks=1`, `received_chunks=1`.
  - Ответ: `{"status": "success", "upload_id": upload_id, "filename": original_name, "size": total_size}`.
- `POST /api/files/download` (`main.py:1258-1329`) — JSON `{"token": str, "file_path": str}`.
  - Авторизация: `authenticate_human_session(db, payload.token)` → `401 Unauthorized`.
  - Проверяет, что существует `Message` в чате, где пользователь является `ChatMember` с `is_banned == False`, и проходит `available_message_clause()` (media retention). Иначе `404 File not found`.
  - Поддерживает алиасы директорий `voice` ↔ `voices`, `circle` ↔ `circles`, префиксы `/` и `\`, а также суффикс `.enc`.
  - Если `not msg.is_e2ee and msg.media_iv and msg.media_tag`: расшифровывает через `decrypt_file_to_bytes(...)` и отдаёт `Response` с `Content-Disposition: attachment; filename="{msg.media_name}"`, `X-Is-E2EE: false`, `Cache-Control: private, no-store`.
  - Иначе отдаёт `FileResponse` с `X-Is-E2EE: true|false`, `Cache-Control: private, no-store`.

Остальные HTTP-эндпоинты в `app/main.py`:
- `GET /plus/activate` (`main.py:436-439`) → `app.plus_api.activation_page()`.
- `GET /api/public/stats` (`main.py:821-834`) — кэш 600 с; возвращает `{"accounts": int, "messages": int}`, округлённые вниз функцией `_bucket(n)` (`n < 100` → шаг 10, иначе `5 * 10^(len(str(n)) - 2)`).
- `POST /api/validate-token` (`main.py:994-998`) — `{"token": str}` → `{"valid": bool}` (human session ИЛИ bot token).
- `POST /api/ai/generate-flow` (`main.py:1000-1037`), `POST /api/ai/generate-flow/stream` (`main.py:1056-1102`, SSE с событиями `delta`, `complete`, `error`).
- `POST /api/ai/rewrite/stream` (`main.py:1104-1176`, SSE; `text` длиной `11..12000`, `mode` ∈ `{"formalize", "correct", "translate"}`, поддерживаемые `target_language`: `ru`, `en`, `de`, `fr`, `es`, `it`, `pt`, `tr`, `uk`, `pl`, `zh`, `ja`, `ko`, `ar`).
- `GET /niosgram?page=1` (`main.py:1694-1742`, лимит 20 постов, `page` ∈ `[1..1000]`).
- `GET /u/{username}`, `GET /g/{username}`, `GET /stickers/{set_id}` (`main.py:1745-1767`) — отдают `files/index.html`.
- `GET /w/{code}` (`main.py:1770-2092`) — HTML-превью процедурных обоев Nios Weave (`nwv1:...`), deep link `niosmess://w/{raw}`.
- HTML/файловые маршруты (`main.py:1396-1486`): `/` (`index_dwn.html`), `/dox` (`dox.html`), `/ul`, `/UL` (`site.html`), `/cr`, `/constructor` (`constructor.html`), `/nioscraft` (`nioscraft.html`), `/WEB`, `/web` (`index.html`), `/niosbot` (`niosbot.html`), `/apk` (`niosmess.apk`), `/avatar` (`niosmess.png`), `/exe` (`niosmess.exe`).
- SPA catch-all `GET /{full_path:path}` (`main.py:2109-2130`): для `static/*` отдаёт `404` HTML; пытается найти файл в `settings.FILES_DIR`; иначе отдаёт `files/index_dwn.html` или JSON `{"message": "Messenger API v3.0", "docs": "WebSocket only"}`.
- PayPalych вебхуки (`main.py:2137-2222`): `POST /reply`, `POST /refund`, `POST /charge` (принимают JSON или form-data, возвращают `text/plain`).
- PayPalych landing pages (`main.py:2225-2272`): `GET /ok`, `GET /plus/ok`, `GET /err`, `GET /plus/err`.
  - **Известный дефект маршрутизации:** эти 4 `GET`-маршрута объявлены **после** catch-all `GET /{full_path:path}` (`main.py:2109`), поэтому FastAPI перехватывает `GET /ok`, `/plus/ok`, `/err`, `/plus/err` в `serve_spa(...)` и не доходит до `paypalych_success_landing` / `paypalych_fail_landing`. (`POST /reply`, `/refund`, `/charge` не затронуты, так как используют метод `POST`.)
- Legacy non-messenger маршруты:
  - `POST /decocraft`, `POST /decocraft/get` (`main.py:442-463`).
  - `POST /api/createinvoice`, `POST /api/checkinvoice` (`main.py:465-567`) — YooMoney QuickPay для `TIERS` (`shield`, `lightbolt`, `67`, `fire`, `cat`).
  - `GET /api/admin/chats`, `POST /api/admin/reply`, `GET /api/admin/licenses`, `POST /api/admin/licenses/generate`, `DELETE /api/admin/licenses/{key}` (`main.py:678-744`) — защищены заголовком `X-Admin-Key` (`settings.LEGACY_ADMIN_API_KEY`).
  - `GET /api/download-core` (`main.py:775-808`) — отдаёт `core.enc` по `license_key`.
  - `GET /api/stats`, `GET /api/stats_extended_or_database` (`main.py:837-848`) — `SERVERS.db`.
  - `POST /velox/presence` (`main.py:1497-1511`), `POST /api/velox/generate` (`main.py:1645-1677`).
  - `POST /send`, `POST /velox/get` (`main.py:1682-1690`) — возвращают `410 Legacy plaintext storage has been retired`.
- Примечание по `main.py:1396` и `main.py:1405`: обе функции-обработчики `/` и `/dox` называются `serve_index` (вторая перезаписывает имя в модуле, но оба декоратора регистрируют свои маршруты).

---

## 3. Полная таблица конфигурации `Settings` (`server_core/app/config.py`)

Класс `Settings(BaseSettings)` использует `model_config = SettingsConfigDict(env_file=".env", extra="ignore")` (`config.py:9`) и кешируется через `@lru_cache()` в `get_settings()` / синглтоне `settings` (`config.py:137-143`).

### 3.1. Feature flags

| Переменная | Тип | Дефолт | Строка | Назначение |
|---|---|---|---|---|
| `MESH_RELAY_ENABLED` | `bool` | `False` | `config.py:6` | Включение mesh-relay |
| `AUTO_KEY_ENROLLMENT_ENABLED` | `bool` | `False` | `config.py:7` | Автоматический key enrollment и его очистка в `ephemeral_messages_worker` |
| `CHAT_MEDIA_RETENTION_ENABLED` | `bool` | `False` | `config.py:8` | Политика обязательного срока хранения медиа вложений в чатах (`media_retention.py`) |

### 3.2. База данных, JWT и шифрование

| Переменная | Тип | Дефолт | Строка | Назначение |
|---|---|---|---|---|
| `DATABASE_URL` | `str` | `"sqlite+aiosqlite:///./messenger.db"` | `config.py:11` | Строка подключения SQLAlchemy Async |
| `SECRET_KEY` | `str` | `""` | `config.py:12` | Секрет подписи токенов |
| `ALGORITHM` | `str` | `"HS256"` | `config.py:13` | Алгоритм JWT |
| `ACCESS_TOKEN_EXPIRE_MINUTES` | `int` | `1440` | `config.py:14` | Время жизни сессии (мин); используется и в миграции `sessions.expires_at` |
| `ENCRYPTION_KEY` | `str` | `""` | `config.py:16` | Основной ключ AES-256-GCM at-rest |
| `ENCRYPTION_KEY_PREVIOUS` | `str` | `""` | `config.py:17` | Предыдущий ключ для ротации (только расшифровка) |

### 3.3. SMTP

| Переменная | Тип | Дефолт | Строка | Назначение |
|---|---|---|---|---|
| `SMTP_HOST` | `str` | `"smtp.gmail.com"` | `config.py:19` | SMTP-хост |
| `SMTP_PORT` | `int` | `587` | `config.py:20` | SMTP-порт (используется `start_tls=True`) |
| `SMTP_USER` | `str` | `""` | `config.py:21` | Логин SMTP; если пуст — письма печатаются в stdout с `[DEV EMAIL]` |
| `SMTP_PASSWORD` | `str` | `""` | `config.py:22` | Пароль SMTP |
| `SMTP_FROM` | `str` | `""` | `config.py:23` | Адрес отправителя |

### 3.4. Сервер, пути, CORS, TLS

| Переменная | Тип | Дефолт | Строка | Назначение |
|---|---|---|---|---|
| `APP_HOST` | `str` | `"127.0.0.1"` | `config.py:25` | Bind-адрес Uvicorn |
| `APP_PORT` | `int` | `8443` | `config.py:26` | Порт Uvicorn |
| `BASE_URL` | `str` | `"https://localhost:8443"` | `config.py:27` | Базовый URL приложения |
| `CORS_ALLOWED_ORIGINS` | `str` | `"https://ni-os.ru"` | `config.py:28` | CSV-список разрешённых origin'ов CORS |
| `UPLOAD_DIR` | `str` | `"static/uploads"` | `config.py:29` | Корень загружаемых медиа (`avatars`, `posts`, `stickers`, `emoji`, `media`, `voice`, `voices`, `circle`, `circles`, `temp`) |
| `FILES_DIR` | `str` | `"files"` | `config.py:30` | Корень HTML-шаблонов (`error.html`, `index_dwn.html`, `index.html`, `niosgram.html` и др.) и бинарников (`/apk`, `/exe`, `/avatar`) |
| `SSL_CERTFILE` | `str` | `"certs/cert.pem"` | `config.py:32` | Путь к TLS-сертификату для `run.py` |
| `SSL_KEYFILE` | `str` | `"certs/key.pem"` | `config.py:33` | Путь к TLS-ключу для `run.py` |

### 3.5. Администрирование и legacy-интеграции

| Переменная | Тип | Дефолт | Строка | Назначение |
|---|---|---|---|---|
| `SYSTEM_BOT_OWNER_ID` | `int` | `0` | `config.py:35` | ID владельца системных ботов |
| `ADMIN_PASSWORD` | `str` | `""` | `config.py:36` | Пароль администратора |
| `LEGACY_ADMIN_API_KEY` | `str` | `""` | `config.py:37` | Ключ заголовка `X-Admin-Key` для legacy admin API |
| `SANLSAN_EMERGENCY_TOKEN` | `str` | `""` | `config.py:38` | Токен для `WS /api/sanlsan` |
| `YOOMONEY_WALLET` | `str` | `""` | `config.py:40` | Кошелёк YooMoney (DecoCraft) |
| `YOOMONEY_TOKEN` | `str` | `""` | `config.py:41` | OAuth-токен YooMoney |
| `DECOCRAFT_SECRET_KEY` | `str` | `""` | `config.py:67` | Секрет для `POST /decocraft/get` |
| `GOOGLE_SEARCH_API_KEY` | `str` | `""` | `config.py:63` | API-ключ Google Custom Search |
| `GOOGLE_SEARCH_CSE_ID` | `str` | `""` | `config.py:64` | ID поискового движка Google CSE |
| `OPENROUTER_API_KEY` | `str` | `""` | `config.py:65` | Ключ OpenRouter (генератор цитат Velox) |
| `DEEPSEEK_API_KEY` | `str` | `""` | `config.py:66` | Ключ DeepSeek (генератор цитат Velox) |

### 3.6. ИИ-модели, квоты и коэффициенты стоимости

| Переменная | Тип | Дефолт | Строка | Назначение |
|---|---|---|---|---|
| `POLZA_API_KEY` | `str` | `""` | `config.py:42` | API-ключ провайдера Polza |
| `POLZA_API_URL` | `str` | `"https://polza.ai/api/v1"` | `config.py:43` | Базовый URL Polza API |
| `POLZA_GEMINI_MODEL` | `str` | `"google/gemini-2.5-flash-lite"` | `config.py:44` | Модель Gemini (базовый референс цены 1.0x) |
| `POLZA_LITE_MODEL` | `str` | `"google/gemini-2.5-flash-lite"` | `config.py:48` | Lite-модель |
| `POLZA_FREE_MODEL` | `str` | `"qwen/qwen3-14b"` | `config.py:49` | Free-модель |
| `POLZA_PLUS_MODEL` | `str` | `"anthropic/claude-haiku-5.5"` | `config.py:50` | Plus-модель |
| `POLZA_STRONG_MODEL` | `str` | `"mistralai/mistral-small-3.2-24b-instruct"` | `config.py:51` | Strong-модель |
| `STRONG_COST_MULT` | `float` | `0.65` | `config.py:52` | Множитель списания символов для Strong |
| `LITE_COST_MULT` | `float` | `1.0` | `config.py:53` | Множитель списания символов для Lite |
| `QWEN_COST_MULT` | `float` | `0.3` | `config.py:54` | Множитель списания символов для Qwen |
| `PLUS_COST_MULT` | `float` | `1.25` | `config.py:55` | Множитель списания символов для Plus |
| `POLZA_PRO_MODEL` | `str` | `"google/gemini-3.7-flash"` | `config.py:58` | Pro-модель (Luna Pro) |
| `PRO_COST_MULT` | `float` | `4.0` | `config.py:59` | Множитель списания символов для Pro |
| `POLZA_NEPTUN_MODEL` | `str` | `"disabled/nios-neptun"` | `config.py:60` | Neptun-модель (по умолчанию выключена) |
| `NEPTUN_COST_MULT` | `float` | `25.0` | `config.py:61` | Множитель списания символов для Neptun |
| `PLUS_MAX_TOKENS` | `int` | `10000` | `config.py:62` | Макс. токенов ответа для Plus |
| `AI_CHAR_LIMIT` | `int` | `50000` | `config.py:63` | Лимит символов ИИ на окно (Free) |
| `AI_CHAR_LIMIT_PLUS` | `int` | `300000` | `config.py:64` | Лимит символов ИИ на окно (Nios+) |
| `AI_CHAR_WINDOW_HOURS` | `int` | `168` | `config.py:65` | Длительность окна квоты ИИ (часы, 7 суток) |
| `AI_MENTION_MAX_CHARS` | `int` | `10000` | `config.py:66` | Макс. длина промпта при @упоминании ИИ |

### 3.7. Удаление аккаунта, NiosID и платежи Nios+

| Переменная | Тип | Дефолт | Строка | Назначение |
|---|---|---|---|---|
| `ACCOUNT_DELETION_GRACE_DAYS` | `int` | `31` | `config.py:69` | Длительность отменяемого grace-периода удаления (дни) |
| `NIOS_ID_BASE_URL` | `str` | `"http://127.0.0.1:8010"` | `config.py:71` | URL сервиса NiosID |
| `NIOS_ID_SERVICE_TOKEN` | `str` | `""` | `config.py:72` | Сервисный токен для NiosID |
| `NIOS_APPS_SERVICE_TOKEN` | `str` | `""` | `config.py:73` | Сервисный токен для `internal_apps` |
| `NIOS_ID_CLIENT_ID` | `str` | `"niosmess_web"` | `config.py:74` | OAuth client_id для web (также дефолт при миграции `sessions.oauth_client_id`) |
| `NIOS_ID_NATIVE_CLIENT_ID` | `str` | `"niosmess_native"` | `config.py:75` | OAuth client_id для нативных клиентов |
| `PLUS_LINK_ORIGIN` | `str` | `"https://ni-os.ru"` | `config.py:76` | Origin ссылок активации Nios+ |
| `PLUS_PROMO_PEPPER` | `str` | `""` | `config.py:77` | Pepper для промокодов/ваучеров Nios+ |
| `PLUS_MARKETPLACE_URLS` | `dict[str, str]` | `{}` | `config.py:78` | Карта ссылок маркетплейсов (пример: `"30d:ru": URL`) |
| `PAYPALYCH_SHOP_ID` | `str` | `"QX2XlxZ25a"` | `config.py:79` | ID магазина PayPalych |
| `PAYPALYCH_API_TOKEN` | `str` | `""` | `config.py:80` | Токен API PayPalych |
| `PAYPALYCH_API_URL` | `str` | `"https://pally.info"` | `config.py:81` | Базовый URL API PayPalych |
| `PAYPALYCH_SUCCESS_URL` | `str` | `"https://ni-os.ru/ok"` | `config.py:82` | URL редиректа при успешной оплате |
| `PAYPALYCH_FAIL_URL` | `str` | `"https://ni-os.ru/err"` | `config.py:83` | URL редиректа при ошибке оплаты |
| `PAYPALYCH_MOCK_MODE` | `bool` | `False` | `config.py:84` | Режим мока платежей PayPalych |
| `NIOS_ID_REGION_HEADER` | `str` | `"X-Nios-Country"` | `config.py:85` | Заголовок с кодом страны от прокси |
| `NIOS_ID_UNSUPPORTED_COUNTRIES` | `str` | `"IR"` | `config.py:86` | CSV-список неподдерживаемых стран |

### 3.8. Звонки / TURN

| Переменная | Тип | Дефолт | Строка | Назначение |
|---|---|---|---|---|
| `CALLS_SIGNING_SECRET` | `str` | `""` | `config.py:88` | Секрет подписи токенов звонков |
| `CALLS_SIGNAL_URL` | `str` | `"wss://c.ni-os.ru/signal"` | `config.py:89` | URL сигнального WS-сервера звонков |
| `TURN_SHARED_SECRET` | `str` | `""` | `config.py:90` | Общий секрет TURN-сервера |
| `TURN_URLS` | `str` | `"turn:c.ni-os.ru:3478?transport=udp,turn:c.ni-os.ru:3478?transport=tcp"` | `config.py:91` | CSV-список TURN URL |

### 3.9. Firebase (клиентский конфиг)

| Переменная | Тип | Дефолт | Строка |
|---|---|---|---|
| `FIREBASE_API_KEY` | `str` | `""` | `config.py:93` |
| `FIREBASE_APP_ID` | `str` | `""` | `config.py:94` |
| `FIREBASE_PROJECT_ID` | `str` | `""` | `config.py:95` |
| `FIREBASE_MESSAGING_SENDER_ID` | `str` | `""` | `config.py:96` |
| `FIREBASE_AUTH_DOMAIN` | `str` | `""` | `config.py:97` |
| `FIREBASE_STORAGE_BUCKET` | `str` | `""` | `config.py:98` |
| `FIREBASE_MEASUREMENT_ID` | `str` | `""` | `config.py:99` |

### 3.10. Лимиты Free vs Nios+ и загрузка медиа

| Переменная | Тип | Дефолт | Строка | Назначение |
|---|---|---|---|---|
| `CHUNK_SIZE` | `int` | `262144` (256 KiB) | `config.py:101` | Размер чанка загрузки |
| `CIRCLE_MAX_SECONDS` | `int` | `30` | `config.py:102` | Макс. длительность видео-кружка (сек) |
| `FILE_SIZE_LIMIT` | `int` | `30 * 1024 * 1024` (30 MiB) | `config.py:104` | Лимит файла (Free) |
| `FILE_SIZE_LIMIT_PLUS` | `int` | `100 * 1024 * 1024` (100 MiB) | `config.py:105` | Лимит файла (Nios+) |
| `MEDIA_LIMIT_OVERRIDES` | `dict[str, int]` | `{"hello_sanlsan": 500 * 1024 * 1024}` | `config.py:106` | Индивидуальные лимиты загрузки по `username` (500 MiB) |
| `CUSTOM_EMOJI_MAX_BYTES` | `int` | `512 * 1024` (512 KiB) | `config.py:107` | Макс. размер кастомного эмодзи |
| `CUSTOM_EMOJI_MAX_SECONDS` | `int` | `8` | `config.py:108` | Макс. длительность анимированного эмодзи (сек) |
| `EMOJI_PACKS_LIMIT` | `int` | `50` | `config.py:110` | Лимит паков кастомных эмодзи (Free) |
| `EMOJI_PACKS_LIMIT_PLUS` | `int` | `100` | `config.py:111` | Лимит паков кастомных эмодзи (Nios+) |
| `PUBLIC_CHANNELS_LIMIT` | `int` | `110` | `config.py:112` | Лимит публичных каналов (Free) |
| `PUBLIC_CHANNELS_LIMIT_PLUS` | `int` | `220` | `config.py:113` | Лимит публичных каналов (Nios+) |
| `PUBLIC_GROUPS_LIMIT` | `int` | `110` | `config.py:114` | Лимит публичных групп (Free) |
| `PUBLIC_GROUPS_LIMIT_PLUS` | `int` | `220` | `config.py:115` | Лимит публичных групп (Nios+) |

### 3.11. Вычисляемые `@property` (`config.py:117-134`)

- `nios_id_unsupported_country_set -> frozenset[str]`: разбивает `NIOS_ID_UNSUPPORTED_COUNTRIES` по `,`, выполняет `strip().upper()` и отбрасывает пустые элементы.
- `nios_id_official_client_ids -> tuple[str, ...]`: возвращает уникальные непустые `strip()`-значения `(NIOS_ID_CLIENT_ID, NIOS_ID_NATIVE_CLIENT_ID)` с сохранением порядка.

---

## 4. База данных

### 4.1. Настройки SQLAlchemy / SQLite (`server_core/app/database.py:1-31`)

- Engine создаётся без `StaticPool` (одно соединение на сессию; комментарий `database.py:5-7` поясняет, что старый `StaticPool` при закрытии любой WS-сессии откатывал незакоммиченные данные соседних сессий):
  ```python
  engine = create_async_engine(
      settings.DATABASE_URL,
      connect_args={"check_same_thread": False, "timeout": 30},
      echo=False,
  )
  ```
- На событии `"connect"` выполняются PRAGMA (`database.py:15-21`):
  - `PRAGMA journal_mode=WAL`
  - `PRAGMA synchronous=NORMAL`
  - `PRAGMA busy_timeout=30000`
- Фабрика сессий `AsyncSessionLocal` (`database.py:24-30`):
  - `class_=AsyncSession`
  - `expire_on_commit=False`
  - `autoflush=False`
  - `autocommit=False`
- Dependency `get_db()` (`database.py:64-75`): открывает сессию, после `yield` вызывает `await session.commit()`, затем `from app.services.secret_chat_v2 import after_commit; await after_commit(session)`. При исключении делает `rollback()`.

### 4.2. Перечисления (`enum`) из `server_core/app/models/models.py:14-42`

Все enum'ы наследуются от `(str, enum.Enum)`:

| Enum | Значения | Строки |
|---|---|---|
| `ChatType` | `DIRECT = "direct"`, `GROUP = "group"`, `CHANNEL = "channel"` | `models.py:14-17` |
| `MemberRole` | `OWNER = "owner"`, `ADMIN = "admin"`, `MEMBER = "member"` | `models.py:20-23` |
| `MessageType` | `TEXT = "text"`, `MEDIA = "media"`, `VOICE = "voice"`, `CIRCLE = "circle"`, `CALL_LOG = "call_log"`, `STICKER = "sticker"` | `models.py:26-32` |
| `CallStatus` | `RINGING = "ringing"`, `ACTIVE = "active"`, `ENDED = "ended"`, `MISSED = "missed"`, `DECLINED = "declined"` | `models.py:35-40` |

### 4.3. SQLAlchemy-модели (`server_core/app/models/models.py` и `app/services/media_retention.py`)

Ниже перечислены все таблицы, колонки, типы, ограничения, FK и связи (`relationship`).

#### `users_fcm_tokens` (`UserFCMToken`, `models.py:43-52`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `user_id` | `Integer` | `FK(users.id, ondelete="CASCADE")`, `nullable=False` |
| `fcm_token` | `String` | `unique=True`, `nullable=False`, `index=True` |
| `platform` | `String` | `default="unknown"` |
| `session_id` | `Integer` | `nullable=True` |
| `notification_preferences` | `Text` | `nullable=True` (JSON-строка настроек уведомлений) |
| `updated_at` | `DateTime(timezone=True)` | `default=lambda: datetime.now(timezone.utc)` |

#### `subscriptions` (`Subscription`, `models.py:55-61`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `follower_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `followed_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

*(В raw-SQL миграции `migrations.py:385-397` таблица создаётся с `UNIQUE(follower_id, followed_id)`.)*

#### `posts` (`Post`, `models.py:64-78`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `author_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `content` | `String` | `nullable=True` |
| `media_path` | `String` | `nullable=True` |
| `media_json` | `Text` | `nullable=True` |
| `ai_tags_json` | `Text` | `nullable=True` |
| `interactive_json` | `Text` | `nullable=True` |
| `likes_count` | `Integer` | `default=0` |
| `dislikes_count` | `Integer` | `default=0` |
| `comments_count` | `Integer` | `default=0` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

#### `post_reactions` (`PostReaction`, `models.py:81-88`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `post_id` | `Integer` | `FK(posts.id)`, `nullable=False` |
| `user_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `is_like` | `Boolean` | `nullable=False` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

*(В raw-SQL миграции `migrations.py:356-368` таблица создаётся с `UNIQUE(post_id, user_id)`.)*

#### `post_comment_reactions` (`PostCommentReaction`, `models.py:91-95`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `comment_id` | `Integer` | `FK(post_comments.id)`, `PK` |
| `user_id` | `Integer` | `FK(users.id)`, `PK` |
| `emoji` | `String(32)` | `nullable=False` |

#### `post_comments` (`PostComment`, `models.py:98-109`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `post_id` | `Integer` | `FK(posts.id)`, `nullable=False` |
| `author_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `content` | `String` | `nullable=False` |
| `reply_to_id` | `Integer` | `FK(post_comments.id)`, `nullable=True` |
| `edited_at` | `DateTime(timezone=True)` | `nullable=True` |
| `is_deleted` | `Boolean` | `nullable=False`, `default=False` |
| `ai_source` | `String(96)` | `nullable=True`, `unique=True` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

#### `users` (`User`, `models.py:112-158`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `nios_id` | `String(64)` | `unique=True`, `index=True`, `nullable=True` |
| `email` | `String(255)` | `unique=True`, `index=True`, `nullable=False` |
| `username` | `String(64)` | `unique=True`, `index=True`, `nullable=False` |
| `display_name` | `String(128)` | `nullable=False` |
| `bio` | `Text` | `default=""` |
| `avatar_path` | `String(512)` | `nullable=True` |
| `avatar_is_video` | `Boolean` | `default=False` |
| `avatar_duration` | `Integer` | `nullable=True` |
| `phone_number` | `String(32)` | `nullable=True` |
| `birthday` | `Date` | `nullable=True` |
| `working_hours_json` | `Text` | `nullable=True` |
| `ai_chars_used` | `Integer` | `nullable=False`, `default=0` |
| `ai_window_started_at` | `DateTime(timezone=True)` | `nullable=True` |
| `niosai_greeted` | `Boolean` | `nullable=False`, `default=False` |
| `ai_model` | `String(16)` | `nullable=True` (`'qwen'` \| `'luna'`; `None` = дефолт тарифа) |
| `is_pending_deletion` | `Boolean` | `nullable=False`, `default=False` |
| `deletion_requested_at` | `DateTime(timezone=True)` | `nullable=True` |
| `deletion_scheduled_at` | `DateTime(timezone=True)` | `nullable=True` |
| `hashed_password` | `String(256)` | `nullable=False` |
| `is_active` | `Boolean` | `default=False` |
| `is_verified` | `Boolean` | `default=False` |
| `is_frozen` | `Boolean` | `default=False` |
| `is_banned` | `Boolean` | `default=False` |
| `spam_block` | `Boolean` | `default=False` |
| `spam_block_until` | `DateTime(timezone=True)` | `nullable=True` |
| `spam_block_reason` | `String(512)` | `nullable=True` |
| `two_fa_enabled` | `Boolean` | `default=False` |
| `is_bot` | `Boolean` | `default=False` |
| `is_nios_plus` | `Boolean` | `nullable=False`, `default=False` |
| `nios_plus_expires_at` | `DateTime(timezone=True)` | `nullable=True` |
| `nios_plus_trial_used` | `Boolean` | `nullable=False`, `default=False` |
| `nios_plus_grace_until` | `DateTime(timezone=True)` | `nullable=True` |
| `status_emoji_shortcode` | `String(64)` | `nullable=True` |
| `public_key` | `Text` | `nullable=True` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |
| `updated_at` | `DateTime(timezone=True)` | `onupdate=func.now()` |

Relationships: `sessions` (`all, delete-orphan`), `sent_messages` (`Message.sender_id`), `memberships` (`all, delete-orphan`), `verification_codes` (`all, delete-orphan`), `badges` (`all, delete-orphan`), `bot` (`uselist=False`, `all, delete-orphan`, `Bot.user_id`).

#### `sessions` (`Session`, `models.py:161-176`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `user_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `token_hash` | `String(256)` | `unique=True`, `index=True`, `nullable=False` |
| `device_info` | `String(512)` | `nullable=True` |
| `ip_address` | `String(64)` | `nullable=True` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |
| `last_active` | `DateTime(timezone=True)` | `server_default=func.now()` |
| `expires_at` | `DateTime(timezone=True)` | `nullable=True` |
| `oauth_client_id` | `String(64)` | `nullable=True` |
| `is_active` | `Boolean` | `default=True` |
| `public_key` | `Text` | `nullable=True` |

Relationship: `user` → `User.sessions`.

#### `verification_codes` (`VerificationCode`, `models.py:179-190`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `user_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `code` | `String(8)` | `nullable=False` |
| `purpose` | `String(32)` | `nullable=False` |
| `expires_at` | `DateTime(timezone=True)` | `nullable=False` |
| `used` | `Boolean` | `default=False` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

Relationship: `user` → `User.verification_codes`.

#### `badges` (`Badge`, `models.py:193-203`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `name` | `String(64)` | `unique=True`, `nullable=False` |
| `description` | `Text` | `default=""` |
| `icon` | `String(256)` | `nullable=True` |
| `color` | `String(16)` | `default="#4f46e5"` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

Relationship: `user_badges` (`all, delete-orphan`).

#### `user_badges` (`UserBadge`, `models.py:206-217`)
UniqueConstraint: `(user_id, badge_id)`.
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `user_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `badge_id` | `Integer` | `FK(badges.id)`, `nullable=False` |
| `awarded_at` | `DateTime(timezone=True)` | `server_default=func.now()` |
| `show_on_profile` | `Boolean` | `nullable=False`, `default=True` |

Relationships: `user`, `badge`.

#### `privacy_rules` (`PrivacyRule`, `models.py:220-231`)
UniqueConstraint: `(user_id, rule_key)`.
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK` |
| `user_id` | `Integer` | `FK(users.id, ondelete="CASCADE")`, `nullable=False` |
| `rule_key` | `String(32)` | `nullable=False` |
| `default_policy` | `String(16)` | `nullable=False`, `default="everyone"` |
| `allow_user_ids_json` | `Text` | `nullable=False`, `default="[]"` |
| `deny_user_ids_json` | `Text` | `nullable=False`, `default="[]"` |
| `updated_at` | `DateTime(timezone=True)` | `server_default=func.now()`, `onupdate=func.now()` |

#### `user_blocks` (`UserBlock`, `models.py:234-242`)
UniqueConstraint: `(blocker_id, blocked_id)`.
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK` |
| `blocker_id` | `Integer` | `FK(users.id, ondelete="CASCADE")`, `nullable=False` |
| `blocked_id` | `Integer` | `FK(users.id, ondelete="CASCADE")`, `nullable=False` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

#### `chats` (`Chat`, `models.py:245-282`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `productivity_kind` | `String(16)` | `nullable=True` |
| `topic_parent_id` | `Integer` | `FK(chats.id)`, `nullable=True` |
| `topic_closed` | `Boolean` | `default=False` |
| `topics_enabled` | `Boolean` | `default=False` |
| `chat_type` | `SAEnum(ChatType)` | `nullable=False` |
| `name` | `String(128)` | `nullable=True` |
| `description` | `Text` | `nullable=True` |
| `username` | `String(64)` | `unique=True`, `index=True`, `nullable=True` |
| `avatar_path` | `String(512)` | `nullable=True` |
| `created_by` | `Integer` | `FK(users.id)`, `nullable=True` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |
| `updated_at` | `DateTime(timezone=True)` | `onupdate=func.now()` |
| `is_banned` | `Boolean` | `default=False` |
| `comments_enabled` | `Boolean` | `default=True` |
| `is_private` | `Boolean` | `default=False` |
| `invite_token` | `String(64)` | `unique=True`, `nullable=True` |
| `auto_delete_seconds` | `Integer` | `nullable=True` |
| `is_secret` | `Boolean` | `default=False` |
| `user1_public_key` | `Text` | `nullable=True` |
| `user2_public_key` | `Text` | `nullable=True` |
| `comments_chat_id` | `Integer` | `FK(chats.id)`, `nullable=True` |
| `has_active_space` | `Boolean` | `default=False` |
| `ai_bot_enabled` | `Boolean` | `nullable=False`, `default=False` |
| `user1_id` | `Integer` | `FK(users.id)`, `nullable=True` |
| `user2_id` | `Integer` | `FK(users.id)`, `nullable=True` |
| `pinned_message_id` | `Integer` | `FK(messages.id)`, `nullable=True` |

Relationships: `members` (`all, delete-orphan`), `messages` (`all, delete-orphan`), `creator`, `user1`, `user2`, `pinned_message` (`post_update=True`).

#### `chat_members` (`ChatMember`, `models.py:285-305`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `chat_id` | `Integer` | `FK(chats.id)`, `nullable=False` |
| `user_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `role` | `SAEnum(MemberRole)` | `default=MemberRole.MEMBER` |
| `is_muted` | `Boolean` | `default=False` |
| `is_banned` | `Boolean` | `default=False` |
| `muted_until` | `DateTime(timezone=True)` | `nullable=True` |
| `moderation_reason` | `String(512)` | `nullable=True` |
| `banned_at` | `DateTime(timezone=True)` | `nullable=True` |
| `joined_at` | `DateTime(timezone=True)` | `server_default=func.now()` |
| `pinned_at` | `DateTime(timezone=True)` | `nullable=True` |
| `is_archived` | `Boolean` | `nullable=False`, `default=False`, `server_default=0` |
| `notifications_muted` | `Boolean` | `nullable=False`, `default=False`, `server_default=0` |
| `marked_unread` | `Boolean` | `nullable=False`, `default=False`, `server_default=0` |

Relationships: `chat`, `user`.

#### `messages` (`Message`, `models.py:308-342`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `comment_post_id` | `Integer` | `nullable=True`, `index=True` |
| `chat_id` | `Integer` | `FK(chats.id)`, `nullable=False` |
| `sender_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `reply_to_id` | `Integer` | `FK(messages.id)`, `nullable=True` |
| `msg_type` | `SAEnum(MessageType)` | `default=MessageType.TEXT` |
| `encrypted_content` | `Text` | `nullable=True` |
| `content_iv` | `String(64)` | `nullable=True` |
| `content_tag` | `String(64)` | `nullable=True` |
| `client_message_id` | `String(36)` | `nullable=True` |
| `e2ee_content` | `Text` | `nullable=True` |
| `is_e2ee` | `Boolean` | `default=False` |
| `media_path` | `String(512)` | `nullable=True` |
| `media_type` | `String(64)` | `nullable=True` |
| `media_name` | `String(256)` | `nullable=True` |
| `media_size` | `BigInteger` | `nullable=True` |
| `media_duration` | `Integer` | `nullable=True` |
| `media_iv` | `String(64)` | `nullable=True` |
| `media_tag` | `String(64)` | `nullable=True` |
| `comments_count` | `Integer` | `default=0` |
| `is_deleted` | `Boolean` | `default=False` |
| `reply_markup` | `Text` | `nullable=True` |
| `parse_mode` | `String(16)` | `nullable=True` |
| `system_event_type` | `String(32)` | `nullable=True` |
| `system_event_json` | `Text` | `nullable=True` |
| `sent_at` | `DateTime(timezone=True)` | `server_default=func.now()` |
| `edited_at` | `DateTime(timezone=True)` | `nullable=True` |
| `expires_at` | `DateTime(timezone=True)` | `nullable=True`, `index=True` |

Relationships: `sender`, `chat`, `reply_to` (`remote_side=[id]`), `reactions` (`all, delete-orphan`).

#### `message_reactions` (`MessageReaction`, `models.py:345-356`)
UniqueConstraint: `(message_id, user_id, emoji)`.
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `message_id` | `Integer` | `FK(messages.id)`, `nullable=False` |
| `user_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `emoji` | `String(16)` | `nullable=False` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

Relationship: `message`.

#### `unread_counters` (`UnreadCounter`, `models.py:359-368`)
UniqueConstraint: `(chat_id, user_id)`.
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `chat_id` | `Integer` | `FK(chats.id)`, `nullable=False` |
| `user_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `count` | `Integer` | `default=0` |
| `last_message_id` | `Integer` | `FK(messages.id)`, `nullable=True` |

#### `media_upload_chunks` (`MediaUploadChunk`, `models.py:371-383`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `upload_id` | `String(64)` | `unique=True`, `index=True`, `nullable=False` |
| `user_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `filename` | `String(256)` | `nullable=False` |
| `total_chunks` | `Integer` | `nullable=False` |
| `received_chunks` | `Integer` | `default=0` |
| `received_bytes` | `Integer` | `nullable=False`, `default=0` |
| `max_bytes` | `Integer` | `nullable=False`, `default=30 * 1024 * 1024` |
| `temp_path` | `String(512)` | `nullable=False` |
| `media_subtype` | `String(32)` | `default="media"` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

#### `calls` (`Call`, `models.py:386-398`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `chat_id` | `Integer` | `FK(chats.id)`, `nullable=False` |
| `initiator_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `is_video` | `Boolean` | `default=False` |
| `status` | `SAEnum(CallStatus)` | `default=CallStatus.RINGING` |
| `started_at` | `DateTime(timezone=True)` | `server_default=func.now()` |
| `ended_at` | `DateTime(timezone=True)` | `nullable=True` |
| `duration_seconds` | `Integer` | `nullable=True` |

Relationship: `participants` (`all, delete-orphan`).

#### `call_participants` (`CallParticipant`, `models.py:401-411`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `call_id` | `Integer` | `FK(calls.id)`, `nullable=False` |
| `user_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `joined_at` | `DateTime(timezone=True)` | `server_default=func.now()` |
| `left_at` | `DateTime(timezone=True)` | `nullable=True` |
| `is_active` | `Boolean` | `default=True` |

Relationship: `call`.

#### `bots` (`Bot`, `models.py:414-429`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `user_id` | `Integer` | `FK(users.id)`, `nullable=False`, `unique=True` |
| `owner_id` | `Integer` | `FK(users.id)`, `nullable=True` |
| `token` | `String(64)` | `unique=True`, `index=True`, `nullable=False` (хранит SHA-256 hex-дайджест токена) |
| `name` | `String(128)` | `nullable=False` |
| `username` | `String(64)` | `unique=True`, `nullable=False` |
| `description` | `Text` | `default=""` |
| `is_active` | `Boolean` | `default=True` |
| `supports_inline` | `Boolean` | `default=False` |
| `commands_json` | `Text` | `nullable=True` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

Relationship: `user` (`Bot.user_id` → `User.bot`).

#### `sticker_sets` (`StickerSet`, `models.py:432-440`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK` |
| `owner_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `name` | `String(64)` | `unique=True`, `nullable=False` |
| `title` | `String(128)` | `nullable=False` |
| `is_public` | `Boolean` | `default=True` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

#### `stickers` (`Sticker`, `models.py:443-455`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK` |
| `set_id` | `Integer` | `FK(sticker_sets.id, ondelete="CASCADE")`, `nullable=False` |
| `file_path` | `String(512)` | `nullable=False` |
| `emoji` | `String(32)` | `nullable=True` |
| `width` | `Integer` | `nullable=False` |
| `height` | `Integer` | `nullable=False` |
| `media_type` | `String(80)` | `nullable=False`, `default="image/webp"` |
| `duration_seconds` | `Integer` | `nullable=True` |
| `file_size` | `Integer` | `nullable=False`, `default=0` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

#### `user_sticker_sets` (`UserStickerSet`, `models.py:458-465`)
UniqueConstraint: `(user_id, set_id)`.
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK` |
| `user_id` | `Integer` | `FK(users.id, ondelete="CASCADE")`, `nullable=False` |
| `set_id` | `Integer` | `FK(sticker_sets.id, ondelete="CASCADE")`, `nullable=False` |
| `added_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

#### `custom_emoji_sets` (`CustomEmojiSet`, `models.py:468-480`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK` |
| `owner_id` | `Integer` | `FK(users.id)`, `nullable=False` |
| `name` | `String(64)` | `unique=True`, `nullable=False` |
| `title` | `String(128)` | `nullable=False` |
| `is_public` | `Boolean` | `default=True` |
| `is_official` | `Boolean` | `nullable=False`, `default=False` (официальные паки бесплатны и не тратят квоту) |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

#### `custom_emojis` (`CustomEmoji`, `models.py:483-499`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK` |
| `set_id` | `Integer` | `FK(custom_emoji_sets.id, ondelete="CASCADE")`, `nullable=False` |
| `shortcode` | `String(64)` | `unique=True`, `nullable=False` |
| `file_path` | `String(512)` | `nullable=False` |
| `media_type` | `String(80)` | `nullable=False`, `default="image/webp"` |
| `is_animated` | `Boolean` | `nullable=False`, `default=False` |
| `is_adaptive` | `Boolean` | `nullable=False`, `default=False` |
| `duration_seconds` | `Integer` | `nullable=True` |
| `width` | `Integer` | `nullable=False` |
| `height` | `Integer` | `nullable=False` |
| `file_size` | `Integer` | `nullable=False`, `default=0` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

#### `user_custom_emoji_sets` (`UserCustomEmojiSet`, `models.py:502-509`)
UniqueConstraint: `(user_id, set_id)`.
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK` |
| `user_id` | `Integer` | `FK(users.id, ondelete="CASCADE")`, `nullable=False` |
| `set_id` | `Integer` | `FK(custom_emoji_sets.id, ondelete="CASCADE")`, `nullable=False` |
| `added_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

#### `bot_updates` (`BotUpdate`, `models.py:512-520`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `bot_id` | `Integer` | `FK(bots.id)`, `nullable=False` |
| `update_type` | `String(32)` | `nullable=False` |
| `payload` | `Text` | `nullable=False` |
| `is_delivered` | `Boolean` | `default=False` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

#### `bot_inline_queries` (`BotInlineQuery`, `models.py:523-534`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `String(64)` | `PK` |
| `bot_id` | `Integer` | `FK(bots.id, ondelete="CASCADE")`, `nullable=False` |
| `requester_id` | `Integer` | `FK(users.id, ondelete="CASCADE")`, `nullable=False` |
| `chat_id` | `Integer` | `FK(chats.id, ondelete="CASCADE")`, `nullable=False` |
| `query` | `String(256)` | `nullable=False` |
| `results_json` | `Text` | `nullable=True` |
| `answered` | `Boolean` | `default=False` |
| `expires_at` | `DateTime(timezone=True)` | `nullable=False` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |

#### `reports` (`Report`, `models.py:537-547`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK`, `index=True` |
| `reporter_id` | `Integer` | `FK(users.id)` |
| `reported_id` | `Integer` | `FK(users.id)` |
| `chat_id` | `Integer` | `FK(chats.id)` |
| `reason` | `String` | — |
| `status` | `String` | `default="pending"` |
| `automod_verdict` | `String` | — |
| `reported_messages_json` | `Text` | — |
| `created_at` | `DateTime` | `default=func.now()` |

#### `support_tickets` (`SupportTicket`, `models.py:550-560`)
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `id` | `Integer` | `PK` |
| `user_id` | `Integer` | `FK(users.id, ondelete="CASCADE")`, `nullable=False` |
| `ticket_type` | `String(32)` | `nullable=False`, `default="support"` |
| `subject` | `String(160)` | `nullable=False` |
| `body` | `Text` | `nullable=False` |
| `status` | `String(24)` | `nullable=False`, `default="open"` |
| `assigned_admin_id` | `Integer` | `FK(users.id)`, `nullable=True` |
| `resolution` | `Text` | `nullable=True` |
| `created_at` | `DateTime(timezone=True)` | `server_default=func.now()` |
| `updated_at` | `DateTime(timezone=True)` | `server_default=func.now()`, `onupdate=func.now()` |

#### `chat_media_retention` (`ChatMediaRetention`, `app/services/media_retention.py:17-28`)
Модель регистрируется в `Base.metadata` импортом в `app/migrations.py:12`.
| Колонка | Тип | Ограничения / Default |
|---|---|---|
| `message_id` | `Integer` | `PK` (запись сохраняется даже после ручного удаления сообщения) |
| `path` | `String(512)` | `nullable=False`, `index=True` |
| `plus_at_send` | `Boolean` | `nullable=False` |
| `first_read_at` | `DateTime(timezone=True)` | `nullable=True` |
| `deadline` | `DateTime(timezone=True)` | `nullable=False`, `index=True` |
| `deleted_at` | `DateTime(timezone=True)` | `nullable=True` |
| `content_hash` | `String(64)` | `nullable=True` |
| `raw_size` | `Integer` | `nullable=True` |

### 4.4. Модули, регистрирующие дополнительные таблицы через импорт в `app/migrations.py:10-14`

В начале `app/migrations.py` импортируются модули, чтобы `Base.metadata.create_all` создал их таблицы:
- `ordinary_e2ee`
- `automatic_enrollment`
- `media_retention` (`chat_media_retention`)
- `secret_chat_v2`
- `plus_vouchers`, `ai_credits`, `ai_queue`, `ai_cache`, `ai_moderation`, `plus_notifications`, `pally_payments`

И в конце `run_migrations()` (`migrations.py:571-585`) вызываются их миграции:
- `app.services.feed_comments.migrate_comments(db)`
- `app.services.feed_polls.migrate(db)`
- `app.services.feed_post_search.migrate(db)`
- `app.services.chat_productivity.migrate(db)`
- `app.services.neptun_access.migrate(db)`
- `app.services.ai_budget.migrate_legacy_budget(db)`
- `app.services.performance_migrations.upgrade(db)`

### 4.5. Raw-SQL таблицы, `ALTER TABLE` и индексы (`server_core/app/migrations.py`)

Raw-SQL таблицы, создаваемые в `run_migrations()`:
1. `migration_flags` (`migrations.py:534-540`):
   - `name VARCHAR(64) PRIMARY KEY`
   - Используется для одноразового флага `'ai_bot_enabled_default_off'` (сбрасывает `chats.ai_bot_enabled = 0`).
2. `payment_orders` (`migrations.py:543-569`):
   - `id VARCHAR(64) PRIMARY KEY`
   - `user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE`
   - `provider VARCHAR(32) NOT NULL DEFAULT 'paypalych'`
   - `provider_order_id VARCHAR(64) NOT NULL UNIQUE`
   - `provider_bill_id VARCHAR(64)`
   - `plan VARCHAR(16) NOT NULL`
   - `amount INTEGER NOT NULL`
   - `currency VARCHAR(8) NOT NULL DEFAULT 'RUB'`
   - `status VARCHAR(32) NOT NULL DEFAULT 'pending'`
   - `payment_url VARCHAR(512)`
   - `custom VARCHAR(512)`
   - `created_at TIMESTAMP NOT NULL`
   - `updated_at TIMESTAMP NOT NULL`
   - `paid_at TIMESTAMP`
   - `processed_at TIMESTAMP`
   - `error_message VARCHAR(512)`
   - Индексы: `ix_payment_orders_user_id`, `ix_payment_orders_provider_order_id`, `ix_payment_orders_provider_bill_id`, `ix_payment_orders_status`.
3. Fallback `CREATE TABLE IF NOT EXISTS` для старых БД: `bots`, `bot_updates`, `posts`, `post_reactions` (`UNIQUE(post_id, user_id)`), `post_comments`, `subscriptions` (`UNIQUE(follower_id, followed_id)`), `custom_emoji_sets`, `custom_emojis`, `user_custom_emoji_sets` (`UNIQUE(user_id, set_id)`).

Raw-SQL индексы в `migrations.py`:
- `ix_messages_media_retention_path` ON `messages(media_path)` (`migrations.py:86`)
- `ix_ai_credit_user_created` ON `ai_credit_requests(user_id, created_at)` (`migrations.py:106`)
- `ix_users_nios_id` UNIQUE ON `users(nios_id)` (`migrations.py:130`)
- `ix_secret_message_client_id` UNIQUE ON `messages(chat_id, sender_id, client_message_id)` (`migrations.py:155`)
- `ix_messages_expires_at` ON `messages(expires_at)` (`migrations.py:166`)
- `ix_chats_invite_token` UNIQUE ON `chats(invite_token)` (`migrations.py:182`)
- `ix_custom_emojis_set_id` ON `custom_emojis(set_id)` (`migrations.py:488`)

Основные `ALTER TABLE` миграции в `migrations.py`:
- `ai_credit_requests`: `provider_usage_json TEXT NOT NULL DEFAULT '[]'`, `quota_context_json TEXT NOT NULL DEFAULT '{}'`, `cost_rub_micro INTEGER` (с бэкфиллом через `estimate_usage_micro`).
- `users`: `is_bot`, `nios_id`, `avatar_is_video`, `avatar_duration`, `phone_number`, `birthday`, `working_hours_json`, `spam_block_until`, `spam_block_reason`, `ai_tokens_used` → переименована в `ai_chars_used`, `ai_window_started_at`, `ai_model`, `niosai_greeted`, `public_key`, `is_nios_plus`, `nios_plus_expires_at`, `nios_plus_trial_used`, `nios_plus_grace_until`, `status_emoji_shortcode`, `is_pending_deletion`, `deletion_requested_at`, `deletion_scheduled_at`.
- `user_badges`: `show_on_profile INTEGER NOT NULL DEFAULT 1`.
- `users_fcm_tokens`: `session_id INTEGER`.
- `messages`: `client_message_id`, `reply_markup`, `parse_mode`, `expires_at`, `system_event_type`, `system_event_json`, `e2ee_content`, `is_e2ee`.
- `chats`: `is_private`, `invite_token`, `auto_delete_seconds`, `pinned_message_id`, `is_secret`, `user1_id`, `user2_id`, `user1_public_key`, `user2_public_key`, `has_active_space`, `ai_bot_enabled` (при первом создании добавляется с `DEFAULT 1`, затем флаг `ai_bot_enabled_default_off` сбрасывает все строки в `0`).
- `chat_members`: `muted_until`, `moderation_reason`, `banned_at`, `pinned_at`, `is_archived`, `notifications_muted`, `marked_unread`.
- `bots`: `owner_id`, `supports_inline`, `commands_json`.
- `stickers`: `media_type`, `duration_seconds`, `file_size`.
- `sessions`: `public_key`, `expires_at` (бэкфилл: `created_at + max(1, ACCESS_TOKEN_EXPIRE_MINUTES) minutes`), `oauth_client_id` (бэкфилл: `settings.NIOS_ID_CLIENT_ID`).
- `posts`: `media_json`, `ai_tags_json`.
- `custom_emoji_sets`: `is_official`.
- `custom_emojis`: `is_adaptive`.
- `media_upload_chunks`: `received_bytes`, `max_bytes` (`DEFAULT 31457280`).
- Данные: сброс `chats.comments_enabled = 0` для `GROUP`/`group`; сброс `chats.username = NULL` для приватных групп (`is_private = 1`).
- Конвертация legacy plain-text `bots.token` в SHA-256 hex-дайджест (`migrations.py:240-258`).
  - **Нюанс:** этот блок вложен внутрь `if await table_exists("stickers"):` (`migrations.py:224`), поэтому он выполняется только если таблица `stickers` уже существует.
- Сидирование официального пака эмодзи `niosmess_official` (`_seed_official_emoji_pack`, `migrations.py:31-81`): создаёт пак с `title="NiosMess"`, `is_public=1`, `is_official=1` и 2 SVG-эмодзи (`nios_check`, `nios_star`) в `{UPLOAD_DIR}/emoji/official/{shortcode}.svg` с `media_type='image/svg+xml'`, `is_animated=0`, `is_adaptive=1`, `512x512`. Пропускается, если в `users` ещё нет ни одного пользователя.

### 4.6. Индексы производительности (`server_core/app/services/performance_migrations.py:4-22`)

| Индекс | Таблица | Колонки |
|---|---|---|
| `ix_perf_messages_replies` | `messages` | `chat_id, reply_to_id, id` |
| `ix_perf_messages_chat_id` | `messages` | `chat_id, id` |
| `ix_perf_messages_chat_latest` | `messages` | `chat_id, is_deleted, sent_at DESC, id ASC` |
| `ix_perf_members_user_chat` | `chat_members` | `user_id, is_banned, chat_id` |
| `ix_perf_members_chat_user` | `chat_members` | `chat_id, is_banned, user_id` |
| `ix_perf_badges_user_visible` | `user_badges` | `user_id, show_on_profile, awarded_at, id` |
| `ix_perf_reactions_message` | `message_reactions` | `message_id, id` |

Функция `downgrade(connection)` удаляет только эти 7 индексов в обратном порядке.

### 4.7. Legacy non-messenger БД в `app/main.py`

1. **`PLUGIN.DB`** (`main.py:72, 102-122`) — **legacy non-messenger** (плагины Minecraft / лицензирование):
   - `licenses`: `key TEXT PRIMARY KEY`, `bound_address TEXT`, `expires_at TEXT`, `created_at TEXT`.
   - `support_history`: `id INTEGER PRIMARY KEY AUTOINCREMENT`, `client_ip TEXT`, `text TEXT`, `sender TEXT`, `created_at TEXT`.
   - RSA-ключ для подписи ответов `/ws/gateway` грузится из `private_key.pem` (PKCS1v15 + SHA256); формат подписываемой строки: `f"status:{status}|address:{server_address}"`.
   - `seed_licenses()` (`main.py:124-129`) — no-op (выдача лицензий из исходников удалена).
2. **`SERVERS.db`** (`main.py:187-202`) — **legacy non-messenger** (метрики игровых серверов):
   - `servers`: `server_address TEXT PRIMARY KEY`, `accounts INTEGER`, `usernames TEXT` (JSON), `last_seen TEXT`.

---

## 5. Startup bootstrap (`init_db`) и фоновые задачи `lifespan`

### 5.1. `init_db()` (`server_core/app/database.py:33-61`)

1. Вызывает `await run_migrations()`.
2. Создаёт/проверяет 4 системных аккаунта из `app.services.bot_svc`:
   - `ensure_botcreator(session)` (`botcreator`)
   - `ensure_adminbot(session)` (`adminbot`)
   - `support = await ensure_supportbot(session)` (`supportbot`)
   - `ensure_niosai(session)` (`niosai`)
3. Выполняет бэкфилл приветственного сообщения техподдержки: `await backfill_support_welcome(session, support)`.
4. Создаёт бейдж `"Calls Tester"` (`description="Calls testing participant"`, `icon="phone"`, `color="#2ea6ff"`), если его нет, и выдаёт его (`show_on_profile=True`) всем пользователям, отправлявшим сообщения с `MessageType.CALL_LOG` в окне `[2026-09-04T00:00:00Z, 2026-10-01T00:00:00Z)`.
5. Коммитит транзакцию.

### 5.2. `lifespan(app)` и фоновые задачи (`server_core/app/main.py:282-383`)

Порядок запуска:
1. `await init_db()`, `init_plugin_db()`, `init_servers_db()`, `seed_licenses()`.
2. Создание поддиректорий в `UPLOAD_DIR` и `FILES_DIR`.
3. Запуск Telegram-бота `emergency_bot` (`dp.start_polling(bot)`) — ошибки ловятся и не валят сервер.
4. Запуск фоновых задач:

| Задача | Корутина | Интервал / назначение |
|---|---|---|
| `productivity_task` | `app.services.chat_productivity.worker()` | Воркер продуктивности чатов |
| `watcher_task` | `packets_file_watcher()` (`main.py:249-277`) | Каждые `1.0` с читает `packets.json` и шлёт в `WS /api/sanlsan` |
| `deletion_task` | `account_deletion_worker()` (`account_deletion_svc.py:121-142`) | Каждые `3600` с (1 час) финализирует удаление аккаунтов с истекшим `deletion_scheduled_at` |
| `ephemeral_task` | `ephemeral_messages_worker()` (`ephemeral_svc.py:72-90`) | Каждые `10` с: `purge_expired_messages()`, опционально `automatic_enrollment.cleanup()` (если `AUTO_KEY_ENROLLMENT_ENABLED`) и `media_retention.purge_chat_media()` (если `CHAT_MEDIA_RETENTION_ENABLED`) |
| `niosai_greet_task` | `app.ws.handlers.bot_handler.niosai_greeting_worker()` | Приветствия NiosAI |

5. `await start_nios_http_clients()` (подготовка HTTP-клиентов NiosID).
6. **Нюанс shutdown (`main.py:322-383`):** внутри `try: yield finally:` отменяются только `productivity_task` и вызывается `close_nios_http_clients()`. Задачи `watcher_task`, `deletion_task`, `niosai_greet_task`, `ephemeral_task` и `bot_task` останавливаются уже после блока `finally`.

---

## 6. Шифрование at-rest и per-connection (`server_core/app/services/encryption.py`)

Алгоритм везде: **AES-256-GCM** (`cryptography.hazmat.primitives.ciphers.aead.AESGCM`), случайный 12-байтный IV (`os.urandom(12)`), 16-байтный GCM tag (последние 16 байт вывода `AESGCM.encrypt`).

### 6.1. Деривация ключа и ротация (`encryption.py:6-34`)

- `_key(value)`:
  - Берёт `value` (или `settings.ENCRYPTION_KEY`) с `.strip()`. Если пусто — `RuntimeError("ENCRYPTION_KEY is not configured")`.
  - Пытается декодировать как `urlsafe_b64decode` (с авто-паддингом `=`). Если получилось ровно 32 байта — использует напрямую.
  - Иначе возвращает `hashlib.sha256(raw.encode("utf-8")).digest()`.
- `_legacy_key(value)`: `value.encode("utf-8")` дополняется нулями или обрезается до 32 байт (`(raw + b"\x00" * 32)[:32]`).
- `_decrypt_keys()` (порядок попыток при расшифровке, с дедупликацией):
  1. `_key(settings.ENCRYPTION_KEY)`
  2. `_legacy_key(settings.ENCRYPTION_KEY)`
  3. Если задан `settings.ENCRYPTION_KEY_PREVIOUS`: `_key(ENCRYPTION_KEY_PREVIOUS)`
  4. `_legacy_key(ENCRYPTION_KEY_PREVIOUS)`
- Шифрование всегда выполняется только текущим `_key()` (`ENCRYPTION_KEY`).

### 6.2. Функции и форматы

- `encrypt_text(plaintext: str) -> dict` → `{"ciphertext": base64, "iv": base64, "tag": base64}` (стандартный base64).
- `decrypt_text(ciphertext_b64, iv_b64, tag_b64) -> str`.
- `encrypt_bytes(data: bytes) -> tuple[bytes, bytes, bytes]` → `(ciphertext, iv, tag)`.
- `decrypt_bytes(ciphertext, iv, tag) -> bytes`.
- **Файлы на диске:** `encrypt_file(input_path, output_path) -> {"iv": base64, "tag": base64}`, `decrypt_file(...)`, `decrypt_file_to_bytes(file_path, iv_b64, tag_b64) -> bytes`.
- **Per-connection WS transport encryption (`encryption.py:61-94`):**
  - `generate_connection_key() -> str`: `base64(os.urandom(32))` (ASCII).
  - `encrypt_with_key(plaintext, key_b64) -> {"ciphertext", "iv", "tag"}`.
  - `decrypt_with_key(ciphertext_b64, iv_b64, tag_b64, key_b64) -> str`.
  - `encrypt_payload_with_key(payload: dict, key_b64) -> dict`: `json.dumps(payload)` → UTF-8 → base64 → `encrypt_with_key`.
  - `decrypt_payload_with_key(encrypted: dict, key_b64) -> dict`: обратная операция.

---

## 7. Сервисы ядра

### 7.1. `server_core/app/services/utils.py`

- **Реакции:**
  - `REACTION_ALIASES` (`utils.py:11-18`): `"thumbs_up" → "👍"`, `"heart" → "❤️"`, `"fire" → "🔥"`, `"joy" → "😂"`, `"wow" → "😮"`, `"sad" → "😢"`.
  - `ALLOWED_MESSAGE_REACTIONS` (`utils.py:20-30`): 6 алиасов + 25 эмодзи (`👍`, `👎`, `❤️`, `🔥`, `😂`, `🎉`, `😮`, `😢`, `😍`, `🤔`, `😎`, `🫡`, `🙏`, `👏`, `💪`, `🤝`, `💯`, `✨`, `⭐`, `⚡`, `☕`, `🍕`, `🎮`, `❌`, `✅`).
  - `is_valid_reaction(emoji)` (`utils.py:33-42`): непустая строка длиной ≤16 без `<`, `>`, `&`, `"`, `'`, `\n`, `\r`, `\t`, `\x00`. (Не ограничивает строго набором `ALLOWED_MESSAGE_REACTIONS`.)
  - `normalize_reaction(raw)` (`utils.py:45-49`): `strip()` + подстановка из `REACTION_ALIASES`.
- **URL-хелперы (домен `https://ni-os.ru` захардкожен, `utils.py:52-59`):**
  - `static_url(path)` → `https://ni-os.ru/static/{path}`
  - `chat_link(username)` → `https://ni-os.ru/join/{username}`
  - `share_link(username)` → `https://ni-os.ru/{username}`
- **`_guess_mime(filename)` (`utils.py:61-65`):** `jpg`/`jpeg`, `png`, `gif`, `webp`, `svg`, `mp4`, `mov`, `webm`, `mp3`, `ogg`, `wav`, `m4a`, `pdf`, `zip`, дефолт `application/octet-stream`.
- **Бейджи и статус-эмодзи (`utils.py:67-129`):**
  - `get_user_badges(db, user_id, include_hidden=False)`: при `include_hidden=False` возвращает до `2` видимых бейджей (`show_on_profile=True`), отсортированных по `awarded_at ASC`. Формат элемента: `{"id", "name", "icon", "color", "show_on_profile"}`.
  - `get_status_emoji(db, user)`: возвращается **только** если `is_plus_active(user)` == `True` (при истечении Nios+ скрывается автоматически). Формат: `{"shortcode", "url", "media_type", "is_animated", "is_adaptive", "width", "height"}`.
  - `load_user_presentation(db, user_ids)`: батчевая загрузка (до 400 ID на страницу во избежание лимита bind-переменных SQLite).
- **Сериализация сообщений (`utils.py:132-279`):**
  - `serialise_messages(messages, db)`: обрабатывает пачками по 400.
  - `serialise_message(msg, db, context=None)` возвращает полный контракт сообщения:
    - `id`, `client_message_id`, `chat_id`, `sender_id`, `sender_username`, `sender_display_name`, `sender_avatar_url`, `sender_badges`, `sender_status_emoji`, `msg_type` (`.value`), `content` (`None` для `is_e2ee` или удалённых; при ошибке расшифровки — `"[decryption error]"`), `is_e2ee`, `e2ee_content` (только если `is_e2ee`), `reply_to_id`, `media_url` (`https://ni-os.ru/v1/blobs/{digest}` если `is_e2ee` и `media_path` начинается с `nios-stream:` с валидным 64-hex `HASH`, иначе `https://ni-os.ru/api/media/{media_path}`), `media_type`, `media_name`, `media_size`, `media_duration`, `comments_count` (дефолт `0`), `reactions` (`dict[emoji, count]`), `reply_markup` (распарсенный JSON или `None`), `parse_mode`, `system_event_type`, `system_event` (распарсенный `system_event_json` или `None`), `is_deleted`, `sticker` (`{"id", "set_id", "url", "emoji", "media_type", "duration_seconds", "width", "height"}` или fallback без `set_id`/`width`/`height` с `id: 0`), `sent_at` (ISO 8601), `edited_at` (ISO 8601), `expires_at` (ISO 8601).
- **Счётчики непрочитанных (`utils.py:281-317`):**
  - `increment_unread(db, chat_id, sender_id, message_id)`: инкрементирует всем незабаненным участникам кроме `sender_id`, затем вызывает `unarchive_on_message(db, chat_id, sender_id)`.
  - `reset_unread(db, chat_id, user_id)`: ставит `count = 0`.
  - `get_unread(db, chat_id, user_id) -> int`.

### 7.2. `server_core/app/services/email_svc.py`

- `_code(n=6)`: 6 случайных цифр (`random.choices(string.digits, k=n)`).
- `send_email(to, subject, html)`: если `settings.SMTP_USER` пуст — логирует `[DEV EMAIL]` в stdout и возвращает без отправки. Иначе шлёт HTML-письмо через `aiosmtplib.send(..., start_tls=True)`.
- `create_code(db, user_id, purpose, ttl=15) -> str`: пишет `VerificationCode` со сроком `now(utc) + ttl минут` и делает `await db.flush()`.
- `check_code(db, user_id, code, purpose) -> bool`: ищет неиспользованный (`used == False`) и неистёкший код; при успехе помечает `vc.used = True` (одноразовый).
- Шаблоны: `send_verify_email(email, name, code)` (`"Verify your Messenger account"`, 15 min), `send_2fa_email(email, name, code)` (`"Your Messenger 2FA code"`, 10 min).

### 7.3. `server_core/app/services/notification_delivery.py` (пайплайн FCM push)

- Константа: `MAX_FCM_DATA_BYTES = 3600` (`notification_delivery.py:8`).
- Маппинг категорий сообщений: `_MESSAGE_KIND_KEYS = {'private': 'private', 'group': 'groups', 'channel': 'channels'}`.
- Чувствительные ключи, вырезаемые при `is_secret == 'true'` или `preview == False`:
  `_SENSITIVE_PREVIEW_KEYS = ('e2ee_content', 'e2eeContent', 'packet', 'sender_ed', 'senderEd', 'msg_type', 'media_type', 'media_name', 'upload_id')`.
- `fcm_data_bytes(data) -> int`: сумма UTF-8 байтов всех ключей и значений (учёт лимита FCM 4096 байт).
- `preferences(payload) -> str`: валидирует `payload['notification_preferences']` (dict) и возвращает компактный JSON:
  - bool-флаги (дефолт `True`, выключаются только явным `False`): `enabled`, `messages`, `calls`, `activity`, `preview`, `sound`, `private`, `groups`, `channels`.
  - `muted_chat_ids`: список положительных int, отсортированный и дедуплицированный (макс. `10000` элементов, иначе `ValueError`).
  - `locale`: `'ru'` если начинается с `'ru'`, иначе `'en'`.
  - `protocol`: `2` если `payload.get('notification_protocol') == 2`, иначе `1`.
- `chat_kind_for(chat_type) -> str | None`: `'direct' → 'private'`, `'group' → 'group'`, `'channel' → 'channel'`, иначе `None`.
- `prepare_device_push(user_id, raw_preferences, title, body, data, now=None) -> (title, body, data) | None`:
  - `type` (дефолт `'new_message'`).
  - `call = (type == 'incoming_call')`; `cancel = type in ('call_ended', 'chat_read')`.
  - Категория: `'calls'` если `call`, `'messages'` если задан `chat_id`, иначе `'activity'`.
  - **Отмены (`call_ended`, `chat_read`) всегда обходят все переключатели** (включая `enabled=False`, `messages=False`, `calls=False`, `muted_chat_ids`), чтобы гарантированно снять уже показанное уведомление.
  - Для остальных событий возвращает `None`, если выключен `enabled`, выключена `category`, выключен соответствующий `private`/`groups`/`channels` (только если в `data` присутствует распознанный `chat_kind`) или `chat_id` находится в `muted_chat_ids`.
  - Поля, которые проставляются автоматически:
    - Для `incoming_call` / `call_ended`: `event_id = f"call:{room_id}:{kind}"`, `expires_at = (now + 60s).isoformat()`. Текст `body` локализуется на RU/EN (`"Входящий видеозвонок"` / `"Incoming video call"` / `"Входящий звонок"` / `"Incoming call"`).
    - Для `chat_read`: `event_id = f"read:{chat_id}:{user_id}:{now.isoformat()}"`.
    - Для прочих: `event_id = f"message:{chat_id}:{message_id}"`.
      - Если `is_secret == 'true'`: `body` → `"Зашифрованное сообщение"` / `"Encrypted message"`, удаляются все `_SENSITIVE_PREVIEW_KEYS` плюс `sender_id`, `senderId`, `from_user_id`.
      - Если `preview is False`: `body` → `"Новое сообщение"` / `"New message"`, удаляются `_SENSITIVE_PREVIEW_KEYS` (при этом `sender_id` остаётся).
      - Если `type in ('post_like', 'post_comment')`: формируется `{actor_name} {оценил/прокомментировал вашу публикацию | liked/commented on your post}`.
  - Если задан `expires_at` и `expiry <= now` → возвращает `None`.
  - Добавляет обязательные поля для клиента: `account_id` (str), `title`, `body`, `locale`, `notification_protocol` (`'1'` или `'2'`), `notification_sound` (`'true'`/`'false'`), `created_at` (ISO 8601).
  - Если `fcm_data_bytes(data) > 3950`: удаляет крупные поля `e2ee_content`, `e2eeContent`, `packet`, `sender_ed`, `senderEd`, сохраняя метаданные (включая `sender_id`).
- Буферизация и отправка:
  - `queue_push(db, tokens, title, body, data)` складывает кортежи в `db.info['notification_pushes']` (при откате транзакции очищается).
  - `flush_notification_pushes(db)` сначала шлёт WS-события `{"action": "notification", "payload": data}` из `db.info['notification_activity']`, затем создаёт фоновые задачи `asyncio.create_task(send_push_and_prune(tokens, title, body, data))`. (Очистка невалидных FCM-токенов делегируется в `app.ws.connection_manager.send_push_and_prune`.)
  - `queue_activity(db, post, actor, kind, event_id)`: игнорирует self-action (`post.author_id == actor.id`); формирует `route = f'/niosgram/post/{post.id}/comments'`, кладёт событие в `notification_activity` и `notification_pushes`.
  - `queue_call_cancellation(db, chat_id, room_id)`: ставит `type='call_ended'` всем токенам незабаненных участников чата.

### 7.4. `server_core/app/services/account_deletion_svc.py`

- `deletion_status(user) -> dict`:
  `{"is_pending_deletion": bool, "deletion_requested_at": iso|None, "deletion_scheduled_at": iso|None, "grace_days": settings.ACCOUNT_DELETION_GRACE_DAYS}`.
- `start_deletion(db, user) -> dict`:
  - Если `is_plus_active(user)`: возвращает `{"error": "Cancel your Nios+ subscription before deleting the account"}`.
  - Если уже `user.is_pending_deletion`: возвращает `{"error": "Account deletion is already scheduled"}`.
  - Ставит `is_pending_deletion = True`, `deletion_requested_at = now`, `deletion_scheduled_at = now + timedelta(days=ACCOUNT_DELETION_GRACE_DAYS)`.
- `cancel_deletion(db, user) -> dict`:
  - Если не `user.is_pending_deletion`: возвращает `{"error": "No pending deletion to cancel"}`.
  - Сбрасывает все 3 поля и возвращает `{"message": "Account deletion cancelled"}`.
- `permanently_delete_user(db, user_id)`: каскадно удаляет записи из `AutomaticEnrollment`, `OrdinaryDraft`, `OrdinaryDelivery`, `OrdinaryIdentity`, `OrdinaryPreference`, `OrdinaryPairing`, `MessageReaction`, файлы медиа сообщений на диске, `Message`, `ChatMember`, `Session`, `UserFCMToken`, `UserBadge`, `VerificationCode`, `PrivacyRule`, `UserBlock`, `Report`, `Subscription`, `PostComment`, `PostReaction`, `Post`, direct-чаты (`user1_id`/`user2_id`), обнуляет `chats.created_by`, удаляет `User` и делает `commit()`.
- `account_deletion_worker()`: запускается раз в `3600` секунд.

### 7.5. `server_core/app/services/media_retention.py`

Активируется **только** при `CHAT_MEDIA_RETENTION_ENABLED = True`.
- Политика сроков хранения (`record_attachment`):
  - Пропускает стикеры, сообщения ботов, `avatars/` и `posts/`.
  - Для обычных пользователей (`plus_at_send=False`): `deadline = now + 3 дня`.
  - Для пользователей с активным Nios+ (`plus_at_send=True`): `deadline = now + 14 дней`.
- Сокращение срока после первого прочтения (`mark_attachment_read`): для записей с `plus_at_send=True` и `first_read_at IS NULL` при прочтении другим участником устанавливает `first_read_at = now` и пересчитывает `deadline = now + 3 дня`.
- Доступность (`available_message_clause`, `media_available`, `stream_access`): после `deleted_at IS NOT NULL` или `deadline <= now` файл считается недоступным (`404 File storage period has expired` для `nios-stream:`). Для свежих ещё не прикреплённых stream-upload'ов владельцу разрешён доступ в течение 3 дней от `manifest['created_at']`.
- Сборка мусора (`purge_chat_media`): работает под `BEGIN IMMEDIATE`, берёт батчи по `25` записей, защищает пути, на которые ссылаются `User.avatar_path`, `Chat.avatar_path`, `Post.media_path`, `Post.media_json`, `Sticker.file_path`, `CustomEmoji.file_path`, и другие живые сообщения без истёкшей политики. Отдельно обрабатывает `nios-stream:` (чистит `stream_grants`, `stream_manifests`, файл и делает `_sync_directory`) и обычные файлы (включая `.enc`), с защитой от symlink и path traversal.

### 7.6. `server_core/app/services/ephemeral_svc.py`

- `purge_expired_messages()`: выбирает до `100` сообщений с `Message.expires_at != None` и `expires_at <= now`, удаляет медиафайл с диска (если есть), удаляет `MessageReaction`, удаляет `Message`, пушит WS-событие:
  ```json
  {"action": "message_deleted", "payload": {"chat_id": 123, "message_id": 456}}
  ```
- `ephemeral_messages_worker()`: запускается каждые `10` секунд. Вызывает `purge_expired_messages()`, затем при `AUTO_KEY_ENROLLMENT_ENABLED` — `automatic_enrollment.cleanup()`, при `CHAT_MEDIA_RETENTION_ENABLED` — `media_retention.purge_chat_media()`.

### 7.7. `server_core/tools/migrate_niosav_sessions.py`

Явная идемпотентная CLI-миграция схемы сессий NiosAV (`0001`):
- Вызывает `app.niosav_api.migrate_session_schema` внутри транзакции.
- Аргументы (взаимоисключающие обязательные): `--database-url <URL>` либо `--service-config` (требует `--expected-database-path <PATH>`).
- При `--expected-database-path` требует драйвер `sqlite+aiosqlite` и строгое совпадение `resolve(strict=True)` с ожидаемым путём. Никогда не угадывает prod/dev БД.

---

## 8. Подтверждённые тестами контракты

### 8.1. `server_core/tests/test_account_deletion.py`

- `handle_request_account_deletion`: отправляет email с кодом, **не** ставит `is_pending_deletion=True`.
- Отказ при активном Nios+: ошибка содержит `"subscription"` (регистронезависимо), письмо не отправляется.
- `handle_confirm_account_deletion`:
  - без кода → `error == "code is required"`;
  - с неверным или повторно использованным кодом → `error == "Invalid or expired code"`;
  - с валидным кодом → `is_pending_deletion == True`, `grace_days == settings.ACCOUNT_DELETION_GRACE_DAYS`, `deletion_scheduled_at - deletion_requested_at == timedelta(days=grace_days)`, **все** сессии пользователя деактивируются (`is_active=False`), чужие сессии не затрагиваются.
- Повторный запрос при уже запланированном удалении → ошибка содержит `"already scheduled"`.
- `handle_cancel_account_deletion` сбрасывает флаг и `deletion_scheduled_at`; повторная отмена → ошибка содержит `"no pending deletion"`.
- `handle_me_info` возвращает `is_pending_deletion`, `deletion_scheduled_at` и `email` (только для владельца).
- `handle_get_profile` **никогда** не включает поле `email` (даже при запросе собственного профиля).

### 8.2. `server_core/tests/test_notification_delivery.py`

- `preferences`: новые ключи `private`, `groups`, `channels` по умолчанию `True`; явное `False` не задевает legacy-ключ `messages`.
- `prepare_device_push`:
  - при наличии `chat_kind` (`'private'`/`'group'`/`'channel'`) проверяется соответствующий ключ;
  - без `chat_kind` или с неизвестным значением проверяется только legacy `messages`;
  - `messages=False` блокирует все виды сообщений;
  - `chat_read` и `call_ended` обходят **все** выключатели;
  - `incoming_call` относится к категории `calls` и игнорирует `private`/`groups`/`channels`;
  - для обычного E2EE (`is_secret='false'`) при `preview=True` сохраняются `e2ee_content`, `sender_id`, `sender_ed`, а при `preview=False` удаляются `e2ee_content`, `sender_ed`, `msg_type`;
  - для секретного чата (`is_secret='true'`) всегда удаляются `e2ee_content`, `sender_id`, `sender_ed`, `msg_type`, `media_type`, `body` заменяется на `"Зашифрованное сообщение"` / `"Encrypted message"`;
  - при превышении `3950` байт удаляются `e2ee_content`, `sender_ed` (и аналогичные крупные ключи), но сохраняется `sender_id`.
- `chat_kind_for`: `'direct' → 'private'`, `'group' → 'group'`, `'channel' → 'channel'`, прочее → `None`.
