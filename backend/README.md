# Документация бэкенда NiosMess (`server_core`)

Полная техническая спецификация бэкенда NiosMess, собранная **исключительно по исходному коду** из `server_core/` (все старые `.md`-файлы внутри `server_core/` удалены и не использовались). Назначение: переписывание клиентского приложения на другом языке программирования с полным сохранением совместимости по протоколам, шифрованию, форматам данных и краевым случаям.

> **Актуальность снимка:** локальный каталог `server_core/` (последние изменения от `07.12.2026`). Попытка забрать свежий бэкенд с `ssh nioscraft` отклонена сервером (`Permission denied (publickey)`).

---

## Архитектура бэкенда

```mermaid
flowchart TD
    Client["Клиент (новый язык)"]
    FCM["Firebase Cloud Messaging"]
    NiosID["Nios ID (OAuth/SSO)"]
    Pally["PayPalych (pally.info)"]
    Polza["LLM Providers (Polza/OpenRouter/DeepSeek)"]
    Calls["Calls Signaling / TURN (c.ni-os.ru)"]

    subgraph Backend["server_core (FastAPI + Uvicorn)"]
        Main["app/main.py<br/>HTTP REST, Static, Files, Range"]
        WS["app/ws/router.py<br/>/ws (X25519 + AES-GCM)"]
        Handlers["WS Handlers<br/>auth, profile, chat, media,<br/>call, post, bot, admin, space"]
        Routers["HTTP Routers<br/>plus_api, bot_api,<br/>niosav_api, internal_apps"]
        Services["app/services/*<br/>secret_chat_v2, ordinary_e2ee,<br/>chat_inbox_state, chat_productivity,<br/>ai_*, bot_svc, notification_delivery"]
        NiosProto["nios_protocol/<br/>devices, mls, blobs, mailbox,<br/>transparency, iroh"]
        DB[("messenger.db<br/>SQLite WAL")]
        ProtoDB[("protocol.sqlite3<br/>SQLite WAL (FULL)")]
        LegacyDB[("PLUGIN.DB / SERVERS.db<br/>Legacy non-messenger")]
    end

    Client -->|"HTTPS REST"| Main
    Client -->|"WSS /ws"| WS
    Client -->|"HTTPS /v1/*"| NiosProto
    Client <-->|"WSS / TURN"| Calls
    WS --> Handlers
    Handlers --> Services
    Main --> Routers
    Routers --> Services
    Main -->|"install_production()"| NiosProto
    Services --> DB
    NiosProto --> ProtoDB
    Main --> LegacyDB
    Services -->|"push"| FCM
    Services --> NiosID
    Routers --> Pally
    Services --> Polza
```

---

## Навигация по документам

| № | Файл | Строк | Размер | Что внутри |
|---|---|---|---|---|
| 01 | [01-architecture-database-config.md](./01-architecture-database-config.md) | 1 004 | ~91 КБ | Стек (`requirements.txt`), `run.py` / `run_dev.py`, middleware/CORS/обработка ошибок, полная таблица `Settings` (`config.py`), вся схема БД (`models.py`, `migrations.py`, `performance_migrations.py`, `PLUGIN.DB`), `init_db()` и фоновые циклы `lifespan`, at-rest шифрование (`encryption.py`), `utils.py`, `email_svc.py`, FCM-пайплайн (`notification_delivery.py`), `account_deletion_svc.py`, `media_retention.py`, `ephemeral_svc.py`, контракты тестов |
| 02 | [02-http-rest-auth-plus-payments.md](./02-http-rest-auth-plus-payments.md) | 532 | ~71 КБ | Все HTTP REST эндпоинты (`main.py`, `plus_api.py`, `niosav_api.py`, `internal_apps.py`, `bot_api.py`), аутентификация/сессии/NiosID (`auth_svc.py`, `nios_id_svc.py`, `auth_handler.py`), все WS-действия профиля (`profile_handler.py`, `profile_svc.py`), Nios Plus/PayPalych/ваучеры/уведомления, публичная загрузка медиа, Firebase web config и Service Worker, Приложение A с legacy non-messenger роутами |
| 03 | [03-websocket-messaging-media-calls.md](./03-websocket-messaging-media-calls.md) | 686 | ~83 КБ | Протокол `/ws` (`router.py`, `connection_manager.py`): X25519/HKDF/AES-GCM, `secure_key_exchange`, replay-защита, rate limits, пост-коммитные события, полная Master Dispatch Table всех WS `action`, чаты/сообщения/реакции/ответы/поиск (`chat_handler.py`, `utils.py`), инбокс (`chat_inbox_state.py`, `chat_list_snapshot.py`), продуктивность (`chat_productivity.py`), черновики (`encrypted_drafts.py`), чанковая загрузка медиа, стикеры и кастомные эмодзи (`media_handler.py`, `custom_emojis.py`), звонки (`call_handler.py`), статус `Spaces` и legacy `ws_manager.py` |
| 04 | [04-e2ee-secret-chats-nios-protocol.md](./04-e2ee-secret-chats-nios-protocol.md) | 577 | ~78 КБ | Секретные чаты v2 (`secret_chat_v2.py`, все `SECRET_*` коды, идемпотентность, redaction пушей), обычное E2EE (`ordinary_e2ee.py`), авторегистрация ключей (`automatic_enrollment.py`), Mesh Relay (`mesh_relay.py`), вся подсистема `nios_protocol/` (`app`, `auth`, `devices`, `mls`, `blobs`, `mailbox`, `transparency`, `iroh`, `store`, `production_adapter`), пошаговый алгоритм переписывания E2EE-слоя, контракты тестов |
| 05 | [05-feed-bots-ai-admin.md](./05-feed-bots-ai-admin.md) | 678 | ~84 КБ | NiosGram/Лента (`post_handler.py`, `feed_comments.py`, `feed_polls.py`, `feed_post_search.py`, `feed_ai_cache.py`), платформа ботов и Миры (`bot_handler.py`, `bot_svc.py`, `bot_jobs.py`), AI-платформа (`ai_svc.py`, `ai_models.py`, `ai_budget.py`, `ai_credits.py`, `ai_cache.py`, `ai_fallback.py`, `ai_metering.py`, `ai_moderation.py`, `ai_identity_guard.py`, `ai_queue.py`, `ai_tools.py`, `ai_web_reader.py`, `flow_prompt.py`, `neptun_access.py`, `neptun-farewell.txt`), админка и модерация (`admin_handler.py`, `report_evidence.py`) |

---

## Чек-лист запуска нового клиента (порядок протоколов)

1. **Конфигурация и транспорт:** подключиться к HTTPS API и WSS `/ws` (конверт `{"action", "payload", "request_id", "error"}`). См. [01](./01-architecture-database-config.md), [03 §1](./03-websocket-messaging-media-calls.md).
2. **Транспортное рукопожатие:** выполнить `secure_key_exchange` (X25519 + HKDF → AES-GCM ключ сессии). См. [03 §1](./03-websocket-messaging-media-calls.md), [02 §3](./02-http-rest-auth-plus-payments.md).
3. **Проверка версии:** вызвать `check_version`. См. [02 §3](./02-http-rest-auth-plus-payments.md).
4. **Аутентификация:** использовать **NiosID** (`login_nios_id`). Legacy WS-действия `register`, `verify_email`, `login`, `verify_2fa`, `reset_password_request`, `reset_password_confirm` заблокированы роутером (`"Use NiosID for account authentication"`). См. [02 §3](./02-http-rest-auth-plus-payments.md).
5. **Публикация ключей устройства:** вызвать `set_public_key` (регистрирует `secret_protocol_version` и при необходимости `stream_protocol_versions`). См. [04 §2–§6](./04-e2ee-secret-chats-nios-protocol.md).
6. **Первичная синхронизация:** запросить `list_chats` (с поддержкой снапшота и состояния инбокса), подписаться на пост-коммитные push-события (`chat_state_changed`, `productivity_changed`, `interactive_changed`, и др.). См. [03 §2–§6](./03-websocket-messaging-media-calls.md).
7. **Отправка/получение сообщений и медиа:**
   - Обычные и E2EE-сообщения: `send_message`, `history`, `edit_message`, `delete_message`, `react`, `mark_read`.
   - Секретные чаты v2: `secret_control`, `secret_sync`, мутации с `client_message_id` / `client_operation_id`.
   - Загрузка файлов: `init_upload` → `upload_chunk` (WS) или публичные/потоковые эндпоинты (`POST /api/files/download`, `/v1/blobs/*`). См. [03 §9](./03-websocket-messaging-media-calls.md), [04 §6](./04-e2ee-secret-chats-nios-protocol.md).
8. **Пуши и звонки:** зарегистрировать FCM-токен (и привязать к сессии для секретных чатов), реализовать обработку data-payload с учётом лимита 3600/3950 байт для E2EE и redaction для секретных чатов. Для звонков использовать `start_call`/`join_call`/`decline_call`/`end_call` + внешний signaling/TURN (`c.ni-os.ru`). См. [01 §7](./01-architecture-database-config.md), [03 §10](./03-websocket-messaging-media-calls.md), [04 §2–§3](./04-e2ee-secret-chats-nios-protocol.md).
9. **Опциональные модули:** NiosGram лента, боты/Миры, AI-ассистент (`@niosai` / `ai_process_text`), Nios Plus/платежи, NiosAV, `nios_protocol` MLS/mailbox/transparency/iroh.

---

## Матрица «Фича клиента → Документ»

| Фича | Документ |
|---|---|
| Env-переменные, feature flags, Plus vs Free лимиты | [01 §3](./01-architecture-database-config.md) |
| Схема SQLite (`messenger.db`), индексы, enum'ы | [01 §4](./01-architecture-database-config.md) |
| FCM Push-доставка, удаление аккаунта, retention медиа, TTL | [01 §7](./01-architecture-database-config.md) |
| HTTP-роуты, файлы (Range/stream), ошибки | [02 §1–§2](./02-http-rest-auth-plus-payments.md) |
| Логин, NiosID SSO, региональные блоки, сессии | [02 §3](./02-http-rest-auth-plus-payments.md) |
| Профиль, приватность, блокировки, FCM-токены (WS) | [02 §4](./02-http-rest-auth-plus-payments.md) |
| Nios Plus, PayPalych, промо/ваучеры | [02 §5](./02-http-rest-auth-plus-payments.md) |
| Bot HTTP API (`/bot-api/*`), NiosAV, Internal Apps | [02 §6–§8](./02-http-rest-auth-plus-payments.md) |
| WebSocket транспорт, шифрование, Master Dispatch Table | [03 §1–§3](./03-websocket-messaging-media-calls.md) |
| Чаты, сообщения, реакции, ответы, поиск | [03 §4, §8](./03-websocket-messaging-media-calls.md) |
| Папки, закреп, архив, mute, топики, отложенные, черновики | [03 §5–§7](./03-websocket-messaging-media-calls.md) |
| Чанковая загрузка, стикеры, кастомные эмодзи | [03 §9](./03-websocket-messaging-media-calls.md) |
| Звонки (современные + legacy) и TURN | [03 §10](./03-websocket-messaging-media-calls.md) |
| Секретные чаты v2, `SECRET_*` ошибки | [04 §2](./04-e2ee-secret-chats-nios-protocol.md) |
| Обычное E2EE, авто-enrollment, Mesh Relay | [04 §3–§5](./04-e2ee-secret-chats-nios-protocol.md) |
| `nios_protocol`: MLS, Devices, Blobs, Mailbox, Transparency, Iroh | [04 §6](./04-e2ee-secret-chats-nios-protocol.md) |
| NiosGram: лента, посты, комментарии, опросы, поиск | [05 §1](./05-feed-bots-ai-admin.md) |
| Системные боты (`@botcreator`, `@adminbot`, `@supportbot`, `@niosai`), Миры | [05 §2](./05-feed-bots-ai-admin.md) |
| AI-модели, квоты, кредиты, бюджет, fallback, модерация, Neptun | [05 §3](./05-feed-bots-ai-admin.md) |
| Жалобы, `report_evidence`, админские WS-действия, бейджи | [05 §4](./05-feed-bots-ai-admin.md) |

---

## Важные баги и нюансы текущего бэкенда (учесть при реализации клиента)

Собрано из исходников во время анализа (подробности с `файл:строка` — в соответствующих документах):

1. **Заблокированная legacy-аутентификация (`ws/router.py:274-282`):** `register`, `verify_email`, `login`, `verify_2fa`, `reset_password_request`, `reset_password_confirm` отклоняются (`"Use NiosID for account authentication"`).
2. **Catch-all в `app/main.py`:** `GET /ok`, `/plus/ok`, `/err`, `/plus/err` (`main.py:2225-2272`) объявлены *после* `GET /{full_path:path}` (`main.py:2109-2130`) и перехватываются SPA.
3. **HTML `500` на API-путях:** `global_error_handler` для необработанных `Exception` (`main.py:1378-1390`) возвращает HTML даже для `/api/*` и `/bot-api/*`.
4. **Два события редактирования сообщения:** `chat_handler.py` шлёт `message_edited`, а `call_handler.py` при обновлении статуса звонка шлёт `edit_message` — клиент должен слушать оба.
5. **Spaces не подключены в роутере:** `handle_join_space`, `handle_leave_space`, `handle_space_signal` импортированы в `router.py:82`, но не имеют веток диспетчеризации (вернётся `"Unknown action"`).
6. **Legacy `app/ws_manager.py`:** не используется рабочим сервером (`main.py` подключает `app.ws.router`). Единственный импорт — тест `tests/test_ws_security.py`.
7. **Нестрогое транспортное шифрование WS:** `_decrypt_received` в `router.py:219` вызывается с `require_encryption=False` (новый клиент всё равно должен шифровать трафик после `secure_key_exchange`).
8. **Ограничение `rate_limit_tracker`:** `deque(maxlen=100)` фактически ограничивает `send_message` до 100 сообщений в минуту, несмотря на аргумент `max_per_minute=120`.
9. **Маскирование ошибок в секретных чатах:** любые исключения в `secret_control`, `secret_sync` или мутациях с `client_message_id` / `client_operation_id`, кроме `ValueError('SECRET_*')`, возвращаются как `SECRET_TRANSIENT_ERROR`.
10. **Подпапка `circle` в `init_upload`:** проверка `media_subtype in ("voice", "circles")` (`media_handler.py:68`) не совпадает с `"circle"`, поэтому кружки попадают в `media/`.
11. **Bot HTTP API:** `POST /bot-api/getChat` и `POST /bot-api/getChatMember` ждут `chat_id`/`user_id` в **query-параметрах**, а не в JSON-теле; одновременные `Authorization: Bearer` и `X-Nios-Bot-Token` дают `401`.
12. **Опечатка в `validate_password` при сбросе пароля:** в `auth_handler.py:209-212` результат `bool` проверяется через `try/except ValueError`.
13. **Разные триггеры `@niosai`:** в ленте — `@niosai` / `@ai` (`feed_comments.py:19`), в чатах — `@ai` / `@nios_ai` (`bot_handler.py:986`).
14. **Необратимый `display_name` при бане/заморозке:** `handle_ban_user` и `handle_freeze_user` перезаписывают `display_name` без восстановления при `unban`/`unfreeze`.
15. **Флаги по умолчанию:** `MESH_RELAY_ENABLED=False`, `AUTO_KEY_ENROLLMENT_ENABLED=False`, `CHAT_MEDIA_RETENTION_ENABLED=False` (`config.py:6-8`).
16. **Neptun:** `nios_neptun` убран из каталога `ai_models.catalogue()`, но остаётся в политиках/тарифах и `neptun_access.py`.
