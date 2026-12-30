# 04. E2EE, секретные чаты v2 и подсистема `nios_protocol`

Исчерпывающая техническая спецификация криптографического слоя, секретных чатов, обычного E2EE, автоматической регистрации ключей, Mesh Relay и аддитивной HTTP-подсистемы `nios_protocol` бэкенда NiosMess (`server_core/`). Документ составлен исключительно по исходному коду Python и предназначен для переписывания клиента с нуля на другом языке программирования.

---

## 1. Обзор архитектуры и карта исходников

В бэкенде сосуществуют **три независимых уровня шифрования**:

1. **Секретные чаты v2** (`app/services/secret_chat_v2.py`) — device-bound E2EE-протокол поверх WebSocket (`secret_control`, `secret_sync`, мутации с `client_message_id`/`client_operation_id`). Сервер хранит только шифротекст и журнал событий `secret_events`.
2. **Обычное E2EE для direct-чатов** (`app/services/ordinary_e2ee.py`, `app/services/encrypted_drafts.py`, `app/services/automatic_enrollment.py`, `app/services/mesh_relay.py`) — account-scoped ключи (с `epoch` UUID), шифротекст в `Message.e2ee_content`, сопряжение устройств, NiosID-автоэнроллмент, офлайн-backfill через Mesh Relay и зашифрованные черновики.
3. **Аддитивная HTTP-подсистема `nios_protocol/`** — отдельная база SQLite (`protocol.sqlite3`, `server_core/nios_protocol/production_adapter.py:242`) с Bearer-аутентификацией через NiosID. Реализует реестр устройств, durable mailbox (Link v1), потоковые зашифрованные блобы (NiosStream v1), MLS 1.0 delivery, Key Transparency (RFC 6962) и signed rendezvous-адреса Iroh.

### Проверенные файлы

| Файл | Назначение |
|---|---|
| `server_core/app/services/secret_chat_v2.py` | Протокол секретных чатов v2, таблицы, идемпотентность, `after_commit`, ошибки `SECRET_*` |
| `server_core/app/services/ordinary_e2ee.py` | Обычное E2EE для DM, таблицы, `op`-диспетчер, валидация подписанных конвертов |
| `server_core/app/services/encrypted_drafts.py` | Аккаунт-скоупнутые зашифрованные черновики (`draft_get`, `draft_put`) |
| `server_core/app/services/automatic_enrollment.py` | Автоэнроллмент устройств через RS256 ID token NiosID |
| `server_core/app/services/mesh_relay.py` | Offline/BLE backfill обычных DM-конвертов с HMAC-permit и PoW |
| `server_core/app/services/notification_delivery.py` | Политики push, редакция метаданных, лимиты FCM (`3600` / `3950` байт) |
| `server_core/nios_protocol/app.py` | Регистрация роутеров `/v1/*`, middleware заголовков, `GET /v1/protocols` |
| `server_core/nios_protocol/auth.py` | `Principal`, канонический JSON, строгий base64, проверка привязки устройства |
| `server_core/nios_protocol/store.py` | Асинхронный SQLite-движок (`WAL`, `synchronous=FULL`, 4 слота), базовая схема |
| `server_core/nios_protocol/devices.py` | Challenge-response регистрация, повторная привязка, отзыв устройств |
| `server_core/nios_protocol/mailbox.py` | Durable per-device inbox, `operation`/`ack`, подтверждения |
| `server_core/nios_protocol/blobs.py` | NiosStream v1: манифесты, сегментированная загрузка A256GCM, grants, Range |
| `server_core/nios_protocol/mls.py` | MLS 1.0: KeyPackages, группы, reservations, commits/welcomes, gate |
| `server_core/nios_protocol/transparency.py` | RFC 6962 Key Transparency: statements v1/v2, checkpoints, proofs |
| `server_core/nios_protocol/iroh.py` | Подписанный обмен EndpointAddr для Iroh (`nios.link/1`) |
| `server_core/nios_protocol/production_adapter.py` | Монтирование в FastAPI, ленивые ACL-адаптеры, связь с `secret_chat_v2` |
| `server_core/app/ws/router.py` | Диспетчеризация WS `action`, хуки `guard_*`, `after_commit`, маскировка ошибок |
| `server_core/app/ws/handlers/profile_handler.py` | `set_public_key` → `register_capability` + `registered_stream_versions` |
| `server_core/app/ws/handlers/chat_handler.py` | `_secret_handshake_ok`, `open_direct`, ordinary E2EE send/edit/push |
| `server_core/app/main.py` | Вызов `install_production(app)` (`:381-384`), привязка `retention_check` |
| `server_core/tests/test_secret_chat_hardening.py` | Регрессионные контракты секретных чатов |
| `server_core/tests/test_ordinary_e2ee_push.py` | Контракты FCM-пейлоадов обычного E2EE vs секретных чатов |

---

## 2. Секретные чаты v2 (`app/services/secret_chat_v2.py`)

Константа версии протокола: `PROTOCOL_VERSION = 2` (`server_core/app/services/secret_chat_v2.py:13`).

### 2.1. SQL-схема (основная БД SQLAlchemy)

| Таблица | Колонки | Ограничения / индексы | Строки |
|---|---|---|---|
| `secret_device_capabilities` | `user_id` (`Integer`, PK), `public_key` (`String(128)`, PK), `protocol_version` (`Integer NOT NULL DEFAULT 0`) | Составной PK `(user_id, public_key)` | `secret_chat_v2.py:16-20` |
| `secret_operations` | `chat_id` (`Integer`, PK), `sender_id` (`Integer`, PK), `client_id` (`String(36)`, PK), `request_hash` (`String(64) NOT NULL`), `response_json` (`Text NOT NULL`) | Составной PK `(chat_id, sender_id, client_id)` | `secret_chat_v2.py:23-29` |
| `secret_events` | `id` (`Integer`, PK, autoincrement), `chat_id` (`Integer NOT NULL`, index), `sender_id` (`Integer NOT NULL`), `client_id` (`String(36) NOT NULL`), `kind` (`String(16) NOT NULL`), `payload_json` (`Text NOT NULL`) | `UniqueConstraint('chat_id', 'sender_id', 'client_id')`, `sqlite_autoincrement=True` | `secret_chat_v2.py:32-41` |
| `secret_legacy_cursors` | `chat_id` (`Integer`, PK), `message_id` (`Integer NOT NULL DEFAULT 0`) | PK `chat_id` | `secret_chat_v2.py:44-47` |

Допустимые значения `secret_events.kind`: `'control'`, `'message'`, `'edit'`, `'delete'`, `'read'`, `'reaction'`.

### 2.2. Привязка к устройству и возможности протокола

- **`require_bound_device(db, chat_id, user, session)`** (`secret_chat_v2.py:57-68`):
  - Загружает `Chat` и активную (не забаненную) запись `ChatMember`.
  - Если чат не существует, `not chat.is_secret`, нет участника или `chat.is_banned` → `ValueError('SECRET_CHAT_UNAVAILABLE')`.
  - Выбирает ожидаемый ключ `key = chat.user1_public_key if chat.user1_id == user.id else chat.user2_public_key`.
  - Проверяет: `session is not None`, `session.user_id == user.id`, `session.is_active`, `key` непустой, `session.public_key == key`. Иначе → `ValueError('SECRET_DEVICE_MISMATCH')`.
- **`register_capability(db, user, session, version)`** (`secret_chat_v2.py:71-80`):
  - Вызывается из `handle_set_public_key` (`server_core/app/ws/handlers/profile_handler.py:360-361`) при WS `action: "set_public_key"`.
  - Входное поле WS: `secret_protocol_version` (по умолчанию `0`).
  - Если `version == 2` — сохраняет `2`, иначе `0`.
  - Одновременно `handle_set_public_key` вызывает `registered_stream_versions(user, session, payload.get('stream_protocol_versions'))` (`profile_handler.py:362-364`) и возвращает `stream_protocol_versions` в ответе.
- **`require_protocol(db, chat, user, session)`** (`secret_chat_v2.py:394-401`):
  - Проверяет ОБЕ стороны — `(user.id, session.public_key)` и `(peer_id, peer_key)` — в `secret_device_capabilities`.
  - Если у любой из сторон нет записи или `protocol_version != 2` → `ValueError('SECRET_PROTOCOL_UPGRADE_REQUIRED')`.

### 2.3. Идемпотентность операций

Функции `_existing` (`secret_chat_v2.py:92-106`) и `_remember` (`secret_chat_v2.py:109-112`):

- `client_id` валидируется как канонический UUIDv4/UUID (`_uuid`, `secret_chat_v2.py:50-54`), иначе `SECRET_INVALID_CLIENT_ID`.
- Для `send_message` используется `payload['client_message_id']`; для `secret_control`, `edit_message`, `delete_message` — `payload['client_operation_id']`.
- Вычисляется `digest = sha256(json.dumps(payload, sort_keys=True, separators=(',', ':')).encode()).hexdigest()`.
- Для мутаций в хешируемый словарь добавляется `{'action': action, **payload}` (`secret_chat_v2.py:216`).
- Если `(chat_id, user_id, client_id)` уже есть в `secret_operations`:
  - `request_hash != digest` → `ValueError('SECRET_ID_REUSED_WITH_DIFFERENT_CONTENT')`.
  - Иначе возвращается сохранённый `json.loads(old.response_json)` без повторного выполнения побочных эффектов.
- Если записи нет — **сразу вставляется строка с `response_json='null'`** и делается `db.flush()` до работы с файлами и счётчиками, чтобы конкурентные ретраи сериализовались по PK. После выполнения операции `_remember` обновляет `response_json`.

### 2.4. WS-команды и диспетчеризация (`app/ws/router.py`)

| WS `action` | Условие маршрутизации | Обработчик |
|---|---|---|
| `secret_control` | всегда | `handle_secret_control` (`router.py:477-479`) |
| `secret_sync` | всегда | `handle_secret_sync` (`router.py:480-482`) |
| `send_message` | если `payload.get('client_message_id')` truthy | `guard_secret_access` → `handle_secret_mutation('send_message', ...)` (`router.py:492-496`) |
| `send_message` | иначе | `guard_secret_access` → `guard_legacy_secret_send` → `handle_send_message` (`router.py:497-499`) |
| `edit_message` | если `payload.get('client_operation_id')` truthy | `guard_secret_access` → `handle_secret_mutation('edit_message', ...)` (`router.py:510-514`) |
| `delete_message` | если `payload.get('client_operation_id')` truthy | `guard_secret_access` → `handle_secret_mutation('delete_message', ...)` (`router.py:517-521`) |
| `mark_read` | для секретного чата | `guard_secret_access` → `handle_mark_read` → `record_secret_metadata('mark_read', ...)` (`router.py:464-468`) |
| `react` | для секретного чата | `guard_secret_access` → `handle_react` → `record_secret_metadata('react', ...)` (`router.py:524-528`) |
| `im_writing`, `typing` | для секретного чата | `guard_secret_access` → `handle_im_writing` (`router.py:469-472`) |
| `history`, `pin_message`, `unpin_message` | для секретного чата | `guard_secret_access` → соответствующий хендлер (`router.py:506-536`) |
| `register_fcm_token` | при успехе (`not result.get('error')`) | `bind_fcm_session` (`router.py:374-378`) |

> [!IMPORTANT]
> В `app/ws/router.py:786-795` включена маскировка ошибок: если `action in ('secret_control', 'secret_sync')` ИЛИ присутствует `payload.get('client_message_id')` ИЛИ `payload.get('client_operation_id')`, клиент получает текст исключения **только** если это `ValueError`, начинающийся с `'SECRET_'`. Любая другая ошибка заменяется на `'SECRET_TRANSIENT_ERROR'`.

#### `secret_control` (`secret_chat_v2.py:131-147`)

Запрос:
```json
{
  "chat_id": 42,
  "client_operation_id": "<uuid>",
  "control": {
    "v": 2,
    "kind": "init | ack | reset",
    "session_id": "<uuid>",
    "chat_id": 42,
    "from_key": "<base64 32 bytes>",
    "to_key": "<base64 32 bytes>",
    "dh": "<base64 32 bytes>",
    "ed": "<base64 32 bytes>",
    "sig": "<base64 64 bytes>"
  }
}
```

Проверки (`_valid_control`, `secret_chat_v2.py:115-128`):
- `control` — `dict`, сериализованный JSON не длиннее `8192` байт.
- Точный набор ключей: `{'v', 'kind', 'session_id', 'chat_id', 'from_key', 'to_key', 'dh', 'ed', 'sig'}`.
- `v == 2`, `kind in ('init', 'ack', 'reset')`, `control['chat_id'] == chat.id`.
- `session_id` — валидный UUID.
- Строгий `base64.b64decode(..., validate=True)`: `from_key`, `to_key`, `dh`, `ed` ровно `32` байта; `sig` ровно `64` байта.
- `from_key == session.public_key` и `to_key == peer_key` (иначе `SECRET_DEVICE_MISMATCH`).
- Требуется `require_protocol` (обе стороны на v2).

Ответ: `{"event_id": <int>, "client_operation_id": "<uuid>"}`. Создаётся событие `kind='control'`.

#### `secret_sync` (`secret_chat_v2.py:150-200`)

Запрос: `{"chat_id": <int>, "after_event_id": <int=0>, "limit": <int=100>}` (`limit` зажат в `[1, 200]`, `after_event_id >= 0`).

Поведение:
1. **Миграция legacy-сообщений**: по `SecretLegacyCursor(chat_id)` выбираются до `200` сообщений с `Message.id > cursor` и `client_message_id IS NULL`. Содержимое пропускается через `_secret_handshake_ok(data.get('content', ''))` — старые handshake-конверты пропускаются, остальные дописываются в `secret_events` с `client_id=f'legacy:{old.id}'`, `kind='message'`.
2. **Tombstones**: для каждого события с `kind in ('message', 'edit')` перечитывается строка `Message`. Если она удалена, отсутствует или `expires_at <= now(UTC)`, вместо оригинального payload отдаётся:
   ```json
   {
     "id": 123,
     "chat_id": 42,
     "sender_id": 10,
     "client_message_id": "<uuid or null>",
     "is_deleted": true,
     "discard_e2ee_content": "<original e2ee_content>"
   }
   ```
   Это не даёт воспроизвести удалённую или истёкшую историю после переустановки клиента.
3. Дополнительно запрашивается `peer_stream_protocol_versions(db, peer_id, peer_key)` из `nios_protocol.production_adapter` (`secret_chat_v2.py:193-194`).

Ответ:
```json
{
  "peer_stream_protocol_versions": [1],
  "events": [
    {"event_id": 1, "sender_id": 10, "kind": "control | message | edit | delete | read | reaction", "payload": {}}
  ],
  "has_more": false,
  "cursor": 1,
  "secret_protocol_version": 2,
  "peer_protocol_version": 2,
  "peer_public_key": "<peer session public_key>"
}
```

#### Мутации `send_message` / `edit_message` / `delete_message` (`secret_chat_v2.py:203-295`)

Обязательные проверки:
- `require_bound_device`, затем `_uuid` и `_existing` (идемпотентность).
- `require_protocol`, `_can_send(db, chat_id, user.id)`.
- `blocked_between(db, user.id, peer_id)` или `not privacy_allows(db, peer_id, user.id, 'messages')` → `SECRET_RECIPIENT_RESTRICTED`.
- Запрещён открытый текст и сторонние поля: если truthy `content`, `reply_markup` или `blob_id` → `SECRET_CIPHERTEXT_REQUIRED`.

По действиям:
- `delete_message`: требует `message_id`, проверяет `msg.chat_id == chat_id` и `msg.sender_id == user.id` (иначе `SECRET_MESSAGE_UNAVAILABLE`). Ставит `is_deleted=True`, обнуляет `e2ee_content` и `encrypted_content`. `result = {'id': msg.id, 'chat_id': chat_id, 'is_deleted': True}`, `kind='delete'`.
- `send_message` / `edit_message`:
  - `e2ee_content` — непустая строка длиной `<= 2_000_000` символов, иначе `SECRET_CIPHERTEXT_REQUIRED`.
  - Для `send_message`: опциональный `reply_to_id` обязан принадлежать тому же `chat_id` (иначе `SECRET_INVALID_REPLY`). Если задан `chat.auto_delete_seconds`, ставится `msg.expires_at`.
  - Загрузка медиа (`upload_id`):
    - Если строка начинается с `'nios-stream:'` → вызывается `nios_protocol.production_adapter.apply_stream_upload(msg, upload_id, payload.get('media_subtype'), chat, user, session, db)`.
    - Иначе проверяется `MediaUploadChunk` (принадлежит `user.id`, `received_chunks >= total_chunks`, иначе `SECRET_UPLOAD_UNAVAILABLE`). Для `media_subtype in ('voice', 'circle')` проверяется `privacy_allows(..., 'voice_messages')` (иначе `SECRET_RECIPIENT_RESTRICTED`). Файл шифруется на сервере (`encrypt_file(source, source + '.enc')`), записываются `media_path`, `media_iv`, `media_tag`, `media_name='encrypted.bin'`, `media_type='application/octet-stream'`, `media_size`. Исходник добавляется в `db.info['secret_cleanup']` и удаляется **после `COMMIT`**.
  - Для `edit_message`: проверяет владение и `not msg.is_deleted` (иначе `SECRET_MESSAGE_UNAVAILABLE`), ставит `edited_at = now(UTC)`.
  - Всегда ставит `msg.is_e2ee = True`, `msg.e2ee_content = ciphertext`, `msg.encrypted_content = None`.
  - Для `send_message` дополнительно вызываются `record_attachment(db, msg, user)` и `increment_unread(db, chat_id, user.id, msg.id)`.
- В ответ дописываются `client_operation_id` и `secret_event_id`.
- Для `send_message` событие кладётся в `db.info['secret_messages']` (для рассылки и push в `after_commit`).

### 2.5. Перехватчики и `after_commit`

- **`guard_secret_access(payload, db, user, session)`** (`secret_chat_v2.py:356-362`): для любого `chat_id` с `chat.is_secret == True` требует `require_bound_device`.
- **`guard_legacy_secret_send(payload, db)`** (`secret_chat_v2.py:404-408`): блокирует отправку в секретный чат без `client_message_id` с `SECRET_PROTOCOL_UPGRADE_REQUIRED`.
- **`record_secret_metadata(action, payload, result, db, user)`** (`secret_chat_v2.py:365-378`): при отсутствии `result.get('error')` пишет в `secret_events`:
  - `mark_read` → `kind='read'`, `payload={'user_id': user.id}`;
  - `react` → `kind='reaction'`, `payload={'message_id': message.id, 'reactions': data['reactions']}`.
- **`bind_fcm_session(payload, db, user, session)`** (`secret_chat_v2.py:383-391`): привязывает `UserFCMToken.session_id = session.id` по `fcm_token` или `token`.
- **`after_commit(db)`** (`secret_chat_v2.py:298-353`) — best-effort после `db.commit()` (источник истины — `secret_sync`):
  1. `db.info['ordinary_auto_wake']`: WS-пуш `{'action': 'ordinary_auto_enrollment', 'payload': {}}` пользователю.
  2. `db.info['voucher_messages']`: WS-пуш `new_message` в чат.
  3. `db.info['secret_wake']`: WS-пуш `{'action': 'secret_changed', 'payload': {'chat_id': chat_id}}` в чат.
  4. `db.info['secret_messages']`: WS-пуш `new_message` всем кроме `sender_id` + FCM-пуш **только на токены активной неистёкшей сессии получателя с `Session.public_key == peer_key`** (если не `is_banned` и не `notifications_muted`). Payload намеренно лишён метаданных:
     ```json
     {
       "type": "new_message",
       "is_secret": "true",
       "chat_id": "<chat_id>",
       "message_id": "<msg_id>",
       "title": "NiosMess",
       "body": "New secret message",
       "chat_kind": "private"
     }
     ```
  5. `db.info['secret_cleanup']`: `unlink(missing_ok=True)` для временных файлов загрузок.

### 2.6. Legacy-проверка handshake и открытия чата (`chat_handler.py`)

- `_secret_handshake_ok(content)` (`server_core/app/ws/handlers/chat_handler.py:364-384`): принимает только JSON-объект длиной `<= 4096`, начинающийся с `'{'`, в котором есть строковые ключи `dh`, `ed`, `sig`.
- `handle_open_direct` (`chat_handler.py:394-559`): для `is_secret=True` требует, чтобы `target_public_key` принадлежал реальной активной (не устаревшей) сессии собеседника. Иначе возвращает ошибку (см. раздел 8).

### 2.7. Полный список кодов ошибок `SECRET_*`

| Код ошибки | Где возникает | Причина |
|---|---|---|
| `SECRET_INVALID_CLIENT_ID` | `secret_chat_v2.py:54` | `client_message_id`, `client_operation_id` или `control.session_id` не является UUID |
| `SECRET_CHAT_UNAVAILABLE` | `secret_chat_v2.py:62` | Чат не найден, не `is_secret`, пользователь не участник или бан |
| `SECRET_DEVICE_MISMATCH` | `secret_chat_v2.py:67, 140` | Нет активной сессии, `session.public_key` не совпадает с ключом чата или `control.from_key`/`to_key` |
| `SECRET_ID_REUSED_WITH_DIFFERENT_CONTENT` | `secret_chat_v2.py:98` | Повторное использование `client_id` с другим SHA-256 телом запроса |
| `SECRET_INVALID_CONTROL` | `secret_chat_v2.py:117, 120, 122, 128` | Неверная структура, размер `> 8192`, версия `!= 2`, `kind`, `chat_id` или длина base64-полей |
| `SECRET_RECIPIENT_RESTRICTED` | `secret_chat_v2.py:221, 255`, `production_adapter.py:289` | Блокировка между пользователями или запрет приватности (`messages`/`voice_messages`) |
| `SECRET_CIPHERTEXT_REQUIRED` | `secret_chat_v2.py:223, 236` | Передан `content`/`reply_markup`/`blob_id` либо пустой/`> 2_000_000` `e2ee_content` |
| `SECRET_MESSAGE_UNAVAILABLE` | `secret_chat_v2.py:228, 271` | Сообщение отсутствует, чужое, из другого чата или уже удалено (для edit) |
| `SECRET_INVALID_REPLY` | `secret_chat_v2.py:242` | `reply_to_id` отсутствует или принадлежит другому чату |
| `SECRET_UPLOAD_UNAVAILABLE` | `secret_chat_v2.py:253`, `production_adapter.py:279` | Загрузка не найдена, не принадлежит пользователю или не завершена |
| `SECRET_PROTOCOL_UPGRADE_REQUIRED` | `secret_chat_v2.py:401, 408` | Одна из сторон не зарегистрировала `secret_protocol_version=2` или legacy send без `client_message_id` |
| `SECRET_INVALID_STREAM_VERSION` | `production_adapter.py:268` | В `set_public_key` передано `stream_protocol_versions` не из `(None, [], [1])` |
| `SECRET_INVALID_STREAM_UPLOAD` | `production_adapter.py:282` | Невалидный SHA-256 `digest` или `media_subtype` вне `("media", "image", "file", "video", "voice", "circle")` |
| `SECRET_STREAM_RECIPIENT_NOT_READY` | `production_adapter.py:293` | `blobs.validate_message` вернул `HTTPException` (нет ready-блоба или гранта) |
| `SECRET_TRANSIENT_ERROR` | `router.py:792` | Любое неожиданное исключение (не `ValueError('SECRET_*')`) в v2-командах |

---

## 3. Обычное E2EE (`app/services/ordinary_e2ee.py`)

Обычное E2EE защищает **direct-чаты (`ChatType.DIRECT`, `is_secret=False`)** между двумя людьми (включая Saved Messages, где `peer.id == user.id and chat.productivity_kind == 'saved'`). Боты исключены (`ordinary_e2ee.py:78-85`).

### 3.1. SQL-схема (основная БД SQLAlchemy)

| Таблица | Колонки | Ограничения / индексы | Строки |
|---|---|---|---|
| `ordinary_e2ee_identities` | `user_id` (FK `users.id` CASCADE, PK), `epoch` (`String(36)`, PK), `dh` (`String(44)`), `ed` (`String(44)`), `backup` (`Text`), `active` (`Boolean DEFAULT True`) | Partial unique index `uq_ordinary_e2ee_active(user_id) WHERE active=True` | `ordinary_e2ee.py:10-18` |
| `ordinary_e2ee_preferences` | `user_id` (FK `users.id` CASCADE, PK), `enabled` (`Boolean DEFAULT True`) | PK `user_id` | `ordinary_e2ee.py:19-22` |
| `ordinary_e2ee_pairings` | `user_id` (FK `users.id` CASCADE, PK), `request_id` (`String(36)`, PK), `target_key` (`String(44)`), `expires_at` (`String(40)`), `packet` (`Text NULL`) | PK `(user_id, request_id)` | `ordinary_e2ee.py:23-29` |
| `ordinary_e2ee_deliveries` | `chat_id` (`Integer`, PK), `sender_id` (FK `users.id` CASCADE, PK), `operation_id` (`String(36)`, PK), `digest` (`String(64)`), `message_id` (`Integer NULL`) | PK `(chat_id, sender_id, operation_id)` | `ordinary_e2ee.py:31-37` |
| `ordinary_e2ee_drafts` | `user_id` (FK `users.id` CASCADE, PK), `chat_id` (FK `chats.id` CASCADE, PK), `epoch` (`String(36)`), `revision` (`Integer`), `packet` (`Text`) | PK `(user_id, chat_id)` | `ordinary_e2ee.py:39-46` |

### 3.2. Когда шифрование обязательно (`required`)

`required(db, chat, user)` (`ordinary_e2ee.py:86-88`) возвращает `True`, если:
- чат подходит под `peer_for` (`DIRECT`, не `is_secret`, не бот, не бан, участник), **И**
- у отправителя ИЛИ у получателя одновременно есть активный `OrdinaryIdentity` и `enabled == True` (по умолчанию при отсутствии строки в `ordinary_e2ee_preferences` считается `True`, `ordinary_e2ee.py:75-77`).

### 3.3. WS `action: "ordinary_e2ee"` (`router.py:332-337`)

Требует не-бота и активную человеческую сессию (`user.is_bot` или несовпадение `session.user_id` → `E2E_HUMAN_SESSION_REQUIRED`). Для `op in ('mesh_permit', 'mesh_submit')` действует rate-limit `30` запросов/мин (`router.py:334-335`).

| `op` | Входные поля | Ответ | Ключевые правила и подписи |
|---|---|---|---|
| `status` | `{op}` | `{account_subject, enabled, identity, backup, auto_enrollment, mesh_relay}` | `account_subject = "{nios_id or id}:{created_at ISO or 'unknown'}"`; флаги возвращаются как `1`/`0` (`ordinary_e2ee.py:102-104`) |
| `preference` | `{op, enabled: bool}` | `{enabled}` | Строгая проверка `type(value) is bool`, иначе `E2E_INVALID_PREFERENCE` (`ordinary_e2ee.py:113-119`) |
| `register` | `{op, epoch, dh, ed, backup, signature}` | `{identity}` | `dh`/`ed`: 32B base64; `backup`: 28..32768B base64; Ed25519 по `niosmess-register-v1:{user.id}:{epoch}:{dh}:{ed}:{backup}`. Если `own` уже есть — обязан совпасть `(epoch, dh, ed, backup)`, иначе `E2E_RESTORE_REQUIRED` (`ordinary_e2ee.py:120-128`) |
| `reset` | `{op, epoch, dh, ed, backup, signature, confirm}` | `{identity}` | Требует `confirm == 'RESET_ENCRYPTED_HISTORY'`, свежего входа (`session.created_at` не старше 15 минут → `E2E_FRESH_LOGIN_REQUIRED`), нового `epoch != own.epoch`. Деактивирует старую identity, удаляет все `AutomaticEnrollment` пользователя и отзывает **все остальные сессии** (`ordinary_e2ee.py:129-137`) |
| `chat` | `{op, chat_id}` | `{eligible, required, own?, peer?}` | Для неподходящего чата `{eligible: false, required: false}` (`ordinary_e2ee.py:139-143`) |
| `ask_ai` | `{op, chat_id, source_id, question}` | `{answer}` | Строгий набор ключей `{'op','chat_id','source_id','question'}`. `source` должен быть E2EE-сообщением отправителя в этом чате; длина `question <= settings.AI_MENTION_MAX_CHARS`. Поддерживает локальные команды `/limit`, `/help`, `/start`, `/model`, `/clear` и вызывает `call_glm` **после `db.commit()`** (не держит write-lock SQLite) (`ordinary_e2ee.py:144-174`) |
| `identity` | `{op, user_id, epoch}` | `{user_id, epoch, dh, ed}` | Доступно только для себя или собеседника по общему несекретному `DIRECT`-чату, иначе `E2E_IDENTITY_UNAVAILABLE` (`ordinary_e2ee.py:175-180`) |
| `pair_start` | `{op, request_id, target_key}` | `{request_id}` | `target_key`: 32B base64. Требует `own`. Чистит истёкшие. Максимум `5` активных заявок на пользователя (`E2E_TOO_MANY_PAIR_REQUESTS`). TTL `10` минут (`ordinary_e2ee.py:181-194`) |
| `pair_get` | `{op, request_id}` | `{packet, target_key}` | Если нет или истекло → `E2E_PAIR_EXPIRED` (`ordinary_e2ee.py:195-197, 205`) |
| `pair_approve` | `{op, request_id, target_key, packet, signature}` | `{packet, target_key}` | `packet`: до 32768B base64. Подпись `own.ed` по `niosmess-pair-v1:{user.id}:{request_id}:{target_key}:{packet}`. Нельзя перезаписать другим `packet` (`E2E_ID_REUSED`) (`ordinary_e2ee.py:198-205`) |
| `draft_get` / `draft_put` | см. 3.6 | см. 3.6 | Делегируется в `app.services.encrypted_drafts.handle` (`ordinary_e2ee.py:99-101`) |
| `auto_start` / `auto_list` / `auto_get` / `auto_approve` | см. раздел 4 | см. раздел 4 | Делегируется в `app.services.automatic_enrollment.handle` (`ordinary_e2ee.py:105-107`) |
| `mesh_permit` / `mesh_submit` | см. раздел 5 | см. раздел 5 | Проверяет `settings.MESH_RELAY_ENABLED` (иначе `MESH_UNAVAILABLE`), делегирует в `app.services.mesh_relay` (`ordinary_e2ee.py:108-112`) |

Объект `public(row)`: `{'user_id': row.user_id, 'epoch': row.epoch, 'dh': row.dh, 'ed': row.ed}` (`ordinary_e2ee.py:73`).

### 3.4. Формат подписанного пакета (`validate`) и доставка (`reserve_delivery`)

`e2ee_content` — base64-кодированный JSON (лимит `binary(..., maximum=2097152)` байт строки, `ordinary_e2ee.py:66, 208-235`):

```json
{
  "body": "<UTF-8 JSON string>",
  "signature": "<base64 Ed25519 64 bytes over exact body string>"
}
```

Содержимое `json.loads(packet['body'])` (точный набор ключей):
```json
{
  "v": 1,
  "chat": 55,
  "sender": 101,
  "epoch": "<sender epoch UUID>",
  "id": "<operation UUID>",
  "reply": null,
  "edit": null,
  "ephemeral": "<base64 32 bytes>",
  "boxes": {
    "101": {"epoch": "<sender epoch UUID>", "box": "<base64 60 bytes>"},
    "102": {"epoch": "<recipient epoch UUID>", "box": "<base64 60 bytes>"}
  },
  "cipher": "<base64 >= 28 bytes>"
}
```

Проверки:
- В обычном режиме (`historical=False`) `own` и `remote` берутся как **текущие активные** `OrdinaryIdentity`. В режиме `historical=True` (отложенные сообщения) допускаются неактивные `epoch` по `(user_id, epoch)`.
- `body['v'] == 1`, `body['chat'] == chat.id`, `body['sender'] == user.id`, `body['reply'] == reply`, `body['edit'] == edit`.
- `set(boxes) == {str(user.id), str(peer.id)}`, каждый `box` ровно `60` байт.
- `len(decode(cipher)) >= 28`.
- Ed25519-подпись `own.ed` по точной строке `packet['body']`.
- Любое нарушение → `ValueError('E2E_INVALID_MESSAGE')`.

`reserve_delivery(db, chat, user, body, encoded)` (`ordinary_e2ee.py:48-60`):
- `digest = sha256(encoded.encode()).hexdigest()`.
- Повтор `(chat.id, user.id, body['id'])` с другим `digest` → `E2E_OPERATION_ID_REUSED`.
- Если `message_id is None` → `E2E_OPERATION_PENDING`.
- Если сообщение удалено → `E2E_MESSAGE_REMOVED`.
- Иначе возвращает `(old, message)` и `handle_send_message` отдаёт сериализованное сообщение идемпотентно (`chat_handler.py:1053-1055`).

### 3.5. Редактирование и отправка в `chat_handler.py`

- **Отправка** (`chat_handler.py:1047-1058`): если передан `e2ee_content` и одновременно `content` или `reply_markup` → `{'error': 'E2E_PLAINTEXT_NOT_ALLOWED'}`. Если `e2ee_content` не передан, но `ordinary_e2ee.required` вернул `True` → `{'error': 'E2E_REQUIRED: Обновите NiosMess и подключите шифрование в настройках.'}`.
- **Редактирование** (`chat_handler.py:1409-1429`): при `e2ee_content` запрещён `content` (`E2E_PLAINTEXT_NOT_ALLOWED`), валидируется `edit=msg.id`. Если сообщение уже `is_e2ee` или чат требует E2EE, а `e2ee_content` пуст → `E2E_REQUIRED: Изменение сообщения должно быть зашифровано.`. При успешном E2EE-редактировании очищаются `encrypted_content`, `content_iv`, `content_tag`.

### 3.6. Зашифрованные черновики (`app/services/encrypted_drafts.py`)

Лимиты: `MAX_DRAFTS = 500`, `MAX_PACKET_BYTES = 32768` (сырые байты после base64-декодирования; минимум `28` байт, максимум строки `45000`) (`encrypted_drafts.py:7-8, 37-39`). Требует активный `own` (`E2E_RESTORE_REQUIRED`).

- `draft_get`: `{op}` → `{'drafts': [{'chat_id', 'epoch', 'revision', 'packet'}]}`. Отдаёт только несекретные незабаненные чаты, где пользователь активный участник (`encrypted_drafts.py:14-27`).
- `draft_put`: точные ключи `{'op', 'chat_id', 'epoch', 'revision', 'packet'}`. `epoch == own.epoch` (иначе `DRAFT_IDENTITY_CHANGED`). Оптимистичная блокировка: при `revision == 0` делает `INSERT ... ON CONFLICT DO NOTHING` с `revision=1` (проверяя лимит `500`); при `revision > 0` делает `UPDATE ... WHERE revision = :revision` с `revision + 1`. Если `rowcount != 1` → `DRAFT_REVISION_CONFLICT`. Возвращает `{'revision': revision + 1}` (`encrypted_drafts.py:29-61`).

### 3.7. Push-уведомления обычного E2EE vs секретных чатов (`notification_delivery.py`, `chat_handler.py`)

- В `handle_send_message` (`chat_handler.py:1238-1261`) для несекретного чата в `data_payload` добавляются `sender_id`, `sender_name`, `msg_type`, опционально `media_type`, `media_name`. Если `ordinary_encrypted and e2ee_content`, дополнительно формируется кандидат с `e2ee_content` и `sender_ed` (берётся из `OrdinaryIdentity(user.id, ordinary_body['epoch'])`). Они включаются **только если** `fcm_data_bytes(candidate_payload) <= MAX_FCM_DATA_BYTES` (`3600` байт, `notification_delivery.py:8`).
- `prepare_device_push` (`notification_delivery.py:55-120`):
  - `notification_protocol == 2` использует локаль (`ru`/`en`), переключатели `enabled`, `messages`, `calls`, `activity`, `preview`, `sound`, `private`, `groups`, `channels`, `muted_chat_ids`.
  - Для `is_secret == 'true'`: `body` заменяется на `'Зашифрованное сообщение'` / `'Encrypted message'`, и **вырезаются** все ключи из `_SENSITIVE_PREVIEW_KEYS` (`e2ee_content`, `e2eeContent`, `packet`, `sender_ed`, `senderEd`, `msg_type`, `media_type`, `media_name`, `upload_id`) **плюс** `sender_id`, `senderId`, `from_user_id` (`notification_delivery.py:92-95`).
  - Для `options.get('preview') is False`: `body` заменяется на `'Новое сообщение'` / `'New message'`, вырезаются `_SENSITIVE_PREVIEW_KEYS` (но `sender_id` остаётся).
  - Жёсткий страховочный порог: если `fcm_data_bytes(data) > 3950`, удаляются `e2ee_content`, `e2eeContent`, `packet`, `sender_ed`, `senderEd` (`notification_delivery.py:116-118`).
- В `connection_manager.send_push` (подтверждено тестом `test_ordinary_e2ee_push.py:173-204`): для `notification_protocol == "2"` Android-уведомление отправляется как **data-only** (`android.notification is None`), чтобы клиент сам расшифровал `e2ee_content` перед показом; для протокола `"1"` — с `android.notification` и каналом `"niosmess_messages"`.

### 3.8. Ошибки `E2E_*` и `DRAFT_*`

- `E2E_HUMAN_SESSION_REQUIRED`, `E2E_INVALID_ID`, `E2E_INVALID_PACKET`, `E2E_INVALID_SIGNATURE`, `E2E_CHAT_UNAVAILABLE`, `E2E_INVALID_PREFERENCE`, `E2E_RESTORE_REQUIRED`, `E2E_RESET_CONFIRMATION_REQUIRED`, `E2E_FRESH_LOGIN_REQUIRED`, `E2E_NEW_IDENTITY_REQUIRED`, `E2E_INVALID_AI_REQUEST`, `E2E_IDENTITY_UNAVAILABLE`, `E2E_ID_REUSED`, `E2E_TOO_MANY_PAIR_REQUESTS`, `E2E_PAIR_EXPIRED`, `E2E_PAIR_MISMATCH`, `E2E_UNKNOWN_OPERATION`, `E2E_INVALID_MESSAGE`, `E2E_OPERATION_ID_REUSED`, `E2E_OPERATION_PENDING`, `E2E_MESSAGE_REMOVED`, `E2E_PLAINTEXT_NOT_ALLOWED`, `E2E_REQUIRED`.
- Черновики: `DRAFT_INVALID_REQUEST`, `DRAFT_IDENTITY_CHANGED`, `DRAFT_INVALID_PACKET`, `DRAFT_CHAT_UNAVAILABLE`, `DRAFT_LIMIT_REACHED`, `DRAFT_REVISION_CONFLICT`.

---

## 4. Автоматическая регистрация ключей (`app/services/automatic_enrollment.py`)

Управляется флагом `settings.AUTO_KEY_ENROLLMENT_ENABLED` (по умолчанию `False`, `server_core/app/config.py:7`). Также очистка истёкших записей вызывается из `app/services/ephemeral_svc.py:78`.

### 4.1. Константы и SQL-схема

- `ISSUER = 'https://ni-os.ru'`, `CLIENTS = ('niosmess_native', 'niosmess_web')` (`automatic_enrollment.py:16-17`).
- JWKS загружается из `settings.NIOS_ID_BASE_URL.rstrip('/') + '/oauth/jwks'` (timeout `5s`, `follow_redirects=False`, ответ `<= 32768` байт, `1..8` ключей) и кэшируется в памяти на `300` секунд (`automatic_enrollment.py:84-102`).
- Таблица `ordinary_auto_enrollments` (`automatic_enrollment.py:23-35`):
  `user_id` (FK `users.id` CASCADE, PK), `request_id` (`String(36)`, PK), `session_id` (FK `sessions.id` CASCADE), `target_key` (`String(44)`), `salt` (`String(44)`), `proof` (`Text`), `expires_at` (`String(40)`, indexed), `epoch` (`String(36)`), `packet` (`Text NULL`), `signature` (`String(88) NULL`).

### 4.2. Проверка `proof` (RS256 ID token) и `nonce`

- `binding(nonce)` (`automatic_enrollment.py:38-53`): строка `<= 256` символов формата `nios-e2e1:{request_uuid}:{target_key_b64url}:{salt_b64url}`, где оба ключа — канонический unpadded base64url ровно на `32` байта. Возвращаются стандартным base64.
- `verify_proof(proof, subject, keys, now)` (`automatic_enrollment.py:56-81`):
  - `len(proof) <= 16384`, заголовок `alg == 'RS256'`, строковый `kid`, ровно 1 подходящий RSA-ключ в JWKS.
  - Обязательные claims: `iss`, `sub`, `aud`, `iat`, `exp`, `nonce`; `leeway=30`.
  - `sub == user.nios_id`, `aud in CLIENTS`, `iat` и `exp` — `int`, `-30 <= now - iat <= 600`, `exp > now`.
  - `expires_at = min(exp, iat + 600)`. Любая ошибка → `E2E_AUTO_INVALID_PROOF`.

### 4.3. Операции (через WS `action: "ordinary_e2ee"`)

При выключенном флаге или `own is None` → `E2E_AUTO_UNAVAILABLE`. Лишние поля в `payload` → `E2E_AUTO_INVALID_REQUEST`. Сессия должна быть активна и не истекла → иначе `E2E_HUMAN_SESSION_REQUIRED`.

| `op` | Точный набор полей | Логика |
|---|---|---|
| `auto_start` | `op, proof` | Чистит истёкшие. Верифицирует `proof`. При конфликте `(session_id, proof, epoch)` → `E2E_ID_REUSED`. Лимит `5` активных заявок на пользователя (`E2E_TOO_MANY_PAIR_REQUESTS`). Будит устройства через `db.info['ordinary_auto_wake']`. Возвращает `{request_id, expires_at}`. |
| `auto_list` | `op, request_nonce, signature` | `signature` от `own.ed` по `niosmess-auto-list-v1:{user.id}:{request_nonce}`. Возвращает до `5` ожидающих (`packet IS NULL`) заявок активных сессий: `{requests: [{request_id, proof, epoch}]}`. |
| `auto_get` | `op, request_id` | Доступен только из сессии-инициатора (`row.session_id == session.id`, иначе `E2E_AUTO_WRONG_SESSION`). Возвращает `{packet, signature, epoch}`. |
| `auto_approve` | `op, request_id, packet, signature` | `packet`: до `262144` байт base64. Подпись `own.ed` по `niosmess-auto-approve-v1:{user.id}:{request_id}:{row.target_key}:{sha256(row.proof)}:{packet}`. Атомарный `UPDATE ... WHERE packet IS NULL`; если записано, добавляет `user.id` в `ordinary_auto_wake`. Возвращает `{accepted: true}`. |

Ошибки: `E2E_AUTO_UNAVAILABLE`, `E2E_AUTO_INVALID_REQUEST`, `E2E_AUTO_INVALID_PROOF`, `E2E_AUTO_WRONG_SESSION`, `E2E_ID_REUSED`, `E2E_TOO_MANY_PAIR_REQUESTS`, `E2E_PAIR_EXPIRED`.

---

## 5. Mesh Relay (`app/services/mesh_relay.py`)

Ограниченный backfill непрочитанных зашифрованных обычных DM-конвертов (например, прошедших через BLE mesh). Флаг: `settings.MESH_RELAY_ENABLED` (по умолчанию `False`, `server_core/app/config.py:6`). Rate-limit в `router.py:334-335`: `30` запросов/мин (`MESH_RATE_LIMIT`).

Константы: `LIFETIME = 72 * 3600` (72 ч), `MAX_WIRE = 24576` байт (`mesh_relay.py:11-12`).

### 5.1. Permit (`op: "mesh_permit"`)

- Требует `own` и `session.expires_at` (иначе `MESH_ONLINE_ENROLLMENT_REQUIRED`).
- Вход: `device` (32B base64), `nonce` (UUID), `signature` (`own.ed` по `niosmess-mesh-permit-v1:{user.id}:{device}:{nonce}`).
- Ключ подписи токена выводится как `HMAC-SHA256(settings.ENCRYPTION_KEY, b'niosmess-mesh-permit-signing-v1')` (`mesh_relay.py:25-30`).
- Поля JSON-тела permit: `v=1`, `user`, `epoch`, `author` (`own.ed`), `device`, `session`, `iat`, `exp` (`min(now+72h, session.expires_at)`), `nonce`.
- Формат: `<base64url_no_pad(body)>.<base64url_no_pad(hmac_sha256)>`.
- Ответ: `{'permit': token, 'expires': expires * 1000}`.

### 5.2. Отправка (`op: "mesh_submit"`)

Вход: `wire` — JSON-строка размером `<= 24576` байт UTF-8.

Структура `wire`:
```json
{
  "v": 1,
  "body": "<JSON string>",
  "signature": "<base64 Ed25519(device) over 'niosmess-ble-v1:' + body>",
  "work": 12345,
  "hops": 1
}
```
Ограничения внешнего конверта:
- `0 <= hops <= 8`, `0 <= work <= 0x7fffffff`.
- **Proof-of-Work**: `packet_id = base64url_no_pad(sha256(body))`; первые **2 байта** `sha256(f'niosmess-ble-work-v1:{packet_id}:{work}')` обязаны быть `b'\x00\x00'` (`mesh_relay.py:85-87`).
- Внутренний `body` (точные ключи `v, created, expires, author, device, permit, packet, purpose`):
  - `v == 1`, `purpose == 'message'`.
  - `created` в пределах `[now - 30d, now + 5min]`; `0 < expires - created <= 72h` (в мс).
  - `permit` проходит HMAC-проверку; `permit.device == data.device`, `permit.author == data.author`, `created >= permit.iat*1000 - 300_000`, `expires <= permit.exp*1000`.
  - `packet` — стандартный подписанный ordinary-E2EE конверт: `sender == permit.user`, `epoch == permit.epoch`, `edit is None`, `chat` — `int`, `reply` — `None` или положительный `int`, подпись `data.author`.
- Проверки актуальности отправителя: пользователь активен (не бот, не бан, не заморожен), сессия активна и не истекла, текущая `OrdinaryIdentity` совпадает с `(permit.epoch, permit.author)`, `central_identity_allows_user` вернул `True` (иначе `MESH_ORIGIN_REVOKED` / `MESH_IDENTITY_REVOKED`).
- Затем вызывается стандартный `handle_send_message({'chat_id', 'e2ee_content', 'reply_to_id'}, db, user, trusted_sent_at=created)` (`mesh_relay.py:128-129`).

Ошибки: `MESH_UNAVAILABLE`, `MESH_RATE_LIMIT`, `MESH_INVALID_PERMIT`, `MESH_ONLINE_ENROLLMENT_REQUIRED`, `MESH_SESSION_EXPIRED`, `MESH_INVALID_PACKET`, `MESH_ORIGIN_REVOKED`, `MESH_IDENTITY_REVOKED`.

---

## 6. Аддитивная подсистема `nios_protocol/`

### 6.1. Монтирование и возможности (`app.py`, `production_adapter.py`, `main.py`)

`server_core/app/main.py:381-384`:
```python
from nios_protocol.production_adapter import install_production
_protocol_services = install_production(app)
from app.services.media_retention import stream_access
_protocol_services.blobs.retention_check = stream_access
```

- Каталог данных: `os.environ.get("NIOS_PROTOCOL_DATA", "/var/lib/niosmess/protocol-v1")` (`production_adapter.py:241`).
- База: `<data_root>/protocol.sqlite3`.
- Ключ подписи Key Transparency: `<data_root>/key-log.seed` (если файл существует, ровно `32` байта Ed25519 seed; иначе KT-роуты **не монтируются**, `production_adapter.py:243-246`).
- Middleware `private_protocol_responses` (`app.py:29-35`): для всех путей `/v1/*` выставляет `Cache-Control: private, no-store` и `X-Content-Type-Options: nosniff`.
- **`GET /v1/protocols`** (`app.py:37-45`, требует Bearer): в продакшен-конфигурации возвращает:
  ```json
  {
    "link": [1],
    "stream": [1],
    "mls": {"versions": ["1.0"], "suites": ["0x0001"]},
    "ktStatements": [1, 2],
    "irohAlpn": ["nios.link/1"],
    "irohRelay": false,
    "independentWitnesses": false,
    "limits": {
      "envelopeBytes": 1500000,
      "inboxPage": 100,
      "streamFileBytes": 268435456,
      "streamRangeBytes": 1048592
    }
  }
  ```
  (`ktStatements` пуст `[]`, если `key-log.seed` отсутствует.)

### 6.2. Аутентификация и сериализация (`auth.py`, `production_adapter.py`)

- `authenticate(request)` (`production_adapter.py:42-62`): читает `Authorization: Bearer <token>` (длина `1..4096`), вызывает `authenticate_human_session(db, token)`. Ошибки: `401 bearer_required`, `401 invalid_session`, `503 identity_service_unavailable`.
- `Principal` (`auth.py:17-24`): `account_id = str(user.id)`, `user_id`, `session_id`, `device_id`, `legacy_public_key = session.public_key`, `session_fingerprint = session.token_hash`.
- `canonical(value)` (`auth.py:30-31`): UTF-8 JSON без пробелов (`separators=(",", ":")`), `ensure_ascii=False`, `allow_nan=False`.
- `base64_bytes(value, size=None, maximum=4_194_304)` (`auth.py:34-44`): строгий base64 (требует канонического обратного кодирования `b64encode(result) == value`, иначе `422 noncanonical_base64`).
- `json_body(request, limit=1_500_000, timeout=15)` (`auth.py:55-82`): запрещает дубликаты ключей (`duplicate_json_key`), `NaN`/`Infinity` (`nonfinite_json`), не-объекты (`422 json_object_required`). Ошибки: `400 invalid_length`, `413 body_too_large`, `408 body_timeout`, `400 invalid_json`.
- `require_registered` / `registered_in_transaction` (`auth.py:85-110`): проверяют наличие активной (`revoked=0`) записи в `devices` с полным совпадением `session_id`, `account_id`, `user_id`, `session_fingerprint` и `legacy_key` (если задан). Иначе `403 registered_device_required`.

### 6.3. Хранилище и полная SQL-схема `protocol.sqlite3` (`store.py`, `blobs.py`, `mls.py`, `iroh.py`)

`ProtocolStore` (`store.py:85-177`):
- `PRAGMA foreign_keys=ON`, `busy_timeout=30000`, `synchronous=FULL`, `journal_mode=WAL`.
- Параллелизм ограничен `asyncio.Semaphore(4)`. Транзакции `BEGIN IMMEDIATE` **никогда не ретраятся автоматически** и доводятся до конца под `asyncio.shield` даже при отмене HTTP-запроса.

#### Базовая схема (`store.py:12-82`)

- `identities(account_id TEXT PK, identity_key TEXT NOT NULL, created_at INTEGER NOT NULL)`
- `devices(device_id TEXT PK, account_id TEXT NOT NULL FK identities, user_id INTEGER NOT NULL, session_id INTEGER UNIQUE, session_fingerprint TEXT, identity_key TEXT NOT NULL, mls_key TEXT, link_key TEXT NOT NULL, endpoint_key TEXT, legacy_key TEXT, capabilities TEXT NOT NULL, revoked INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 1, statement_hash TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)` + `INDEX devices_account(account_id, revoked)`
- `enrollment_challenges(challenge TEXT PK, account_id TEXT NOT NULL, session_id INTEGER NOT NULL, session_fingerprint TEXT, device_id TEXT NOT NULL, expires_at INTEGER NOT NULL, consumed INTEGER NOT NULL DEFAULT 0)`
- `device_history(id INTEGER PK AUTOINCREMENT, account_id TEXT NOT NULL, device_id TEXT NOT NULL, action TEXT NOT NULL, registration TEXT NOT NULL, signature TEXT NOT NULL, created_at INTEGER NOT NULL)`
- `envelopes(ordinal INTEGER PK AUTOINCREMENT, digest TEXT NOT NULL UNIQUE, sender TEXT NOT NULL, recipient TEXT NOT NULL, session TEXT NOT NULL, operation_id TEXT NOT NULL, kind TEXT NOT NULL, envelope TEXT NOT NULL, size INTEGER NOT NULL, pending INTEGER NOT NULL DEFAULT 1, created_at INTEGER NOT NULL)` + `UNIQUE INDEX unique_link_operation(sender, recipient, session, operation_id) WHERE kind='operation'` + `INDEX inbox_pending(recipient, pending, ordinal)`
- `mailbox_usage(device_id TEXT PK, record_count INTEGER NOT NULL, byte_count INTEGER NOT NULL)`
- `protocol_outbox(id INTEGER PK AUTOINCREMENT, device_id TEXT NOT NULL, category TEXT NOT NULL, object_id TEXT NOT NULL, created_at INTEGER NOT NULL, notified INTEGER NOT NULL DEFAULT 0, UNIQUE(device_id, category, object_id))`
- `kt_accounts(account_id TEXT PK, revision INTEGER NOT NULL, head_hash TEXT NOT NULL)`
- `kt_identity_pins(account_id TEXT PK, identity_key TEXT NOT NULL, created_at INTEGER NOT NULL)`
- `kt_leaves(leaf_index INTEGER PK, account_id TEXT NOT NULL, revision INTEGER NOT NULL, statement TEXT NOT NULL, signature TEXT NOT NULL, encoded_entry BLOB NOT NULL, leaf_hash TEXT NOT NULL UNIQUE, created_at INTEGER NOT NULL, UNIQUE(account_id, revision))`
- `kt_nodes(start_index INTEGER NOT NULL, node_size INTEGER NOT NULL, hash BLOB NOT NULL, PK(start_index, node_size))`
- `kt_checkpoints(tree_size INTEGER PK, checkpoint TEXT NOT NULL, signature TEXT NOT NULL)`

#### Ленивые схемы модулей

- **Blobs** (`blobs.py:30-44`):
  - `stream_manifests(hash TEXT PK, owner_device TEXT NOT NULL FK devices, owner_user INTEGER NOT NULL, manifest BLOB NOT NULL, ciphertext_length INTEGER NOT NULL, ready INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)` + `INDEX stream_owner(owner_user)`
  - `stream_grants(hash TEXT NOT NULL FK stream_manifests, device_id TEXT NOT NULL FK devices, chat_id INTEGER NOT NULL, PK(hash, device_id, chat_id))`
- **MLS** (`mls.py:29-72`):
  - `mls_groups(group_id TEXT PK, chat_id TEXT NOT NULL, coordinator TEXT NOT NULL FK devices, epoch INTEGER NOT NULL, head TEXT NOT NULL, created_at INTEGER NOT NULL)`
  - `mls_members(group_id TEXT NOT NULL FK mls_groups, device_id TEXT NOT NULL FK devices, active INTEGER NOT NULL, joined_epoch INTEGER NOT NULL, removed_epoch INTEGER, PK(group_id, device_id))`
  - `mls_keypackages(digest TEXT PK, device_id TEXT NOT NULL FK devices, package BLOB NOT NULL, expires_at INTEGER NOT NULL, signature BLOB NOT NULL, claimed_group TEXT, claimed_operation TEXT, created_at INTEGER NOT NULL)` + `INDEX mls_keypackages_available(device_id, claimed_group, expires_at, created_at)`
  - `mls_reservations(group_id TEXT NOT NULL FK mls_groups, operation_id TEXT NOT NULL, token TEXT NOT NULL, coordinator TEXT NOT NULL, base_epoch INTEGER NOT NULL, base_head TEXT NOT NULL, intent TEXT NOT NULL, state TEXT NOT NULL, created_at INTEGER NOT NULL, PK(group_id, operation_id))` + `UNIQUE INDEX mls_one_reservation(group_id) WHERE state='reserved'`
  - `mls_commits(group_id TEXT NOT NULL, operation_id TEXT NOT NULL, digest TEXT NOT NULL, epoch INTEGER NOT NULL, head TEXT NOT NULL, commit_bytes BLOB NOT NULL, welcome_bytes BLOB, created_at INTEGER NOT NULL, PK(group_id, operation_id), FK (group_id, operation_id) REFERENCES mls_reservations)`
  - `mls_events(id INTEGER PK AUTOINCREMENT, group_id TEXT NOT NULL, operation_id TEXT NOT NULL, recipient TEXT NOT NULL FK devices, epoch INTEGER NOT NULL, kind TEXT NOT NULL, payload BLOB NOT NULL, head TEXT NOT NULL, confirmed INTEGER NOT NULL DEFAULT 0, UNIQUE(group_id, operation_id, recipient, kind))` + `INDEX mls_pending_events(recipient, confirmed, id)`
- **Iroh** (`iroh.py:23-28`):
  - `iroh_addresses(device_id TEXT PK FK devices, revision INTEGER NOT NULL, address TEXT NOT NULL, digest TEXT NOT NULL, expires_at INTEGER NOT NULL)`

### 6.4. Устройства (`devices.py`)

Идентификаторы `account`/`device`: regex `^[A-Za-z0-9._:@/-]{1,160}$`. Лимиты: `20` активных challenges на сессию (TTL `300_000` мс = 5 мин), `100` неотозванных устройств на аккаунт.

Подписываемые сообщения (Ed25519 над `canonical([...])`):
- Регистрация (подписывается `identity_key`):
  `["nios-device-registration", 1, account, device, identity_key, link_key, mls_key, endpoint_key, legacy_key, sha256_hex(canonical(protocols))]`
- Подтверждение привязки (подписывается `link_key`):
  `["nios-device-enrollment", 1, account_id, device, session_id, challenge, sha256_hex(registration_bytes)]`
- Отзыв (подписывается `identity_key` устройства):
  `["nios-device-revocation", 1, account_id, device, session_id, challenge]`

| Метод и путь | Тело / лимит | Ответ | Основные ошибки |
|---|---|---|---|
| `POST /v1/devices/{device}/challenge` | JSON `<= 1024B` | `{challenge, account, device, session, expires}` | `429 challenge_limit` |
| `PUT /v1/devices/{device}` | JSON `<= 16384B`: `challenge, identity_key, link_key, mls_key?, endpoint_key?, protocols, legacy_key?, identity_signature, device_proof` | `{account, device, identity_key, link_key, mls_key, endpoint_key, protocols, revision, revoked}` | `403 legacy_device_binding_mismatch`, `403 challenge_expired_or_replayed`, `403 invalid_device_signature`, `409 account_identity_changed`, `409 session_already_bound`, `409 device_owned_by_another_account`, `409 device_revoked`, `409 device_key_changed`, `429 device_limit` |
| `GET /v1/devices/{device}/protocols` | — | публичный объект устройства (только свой аккаунт) | `404 device_not_found` |
| `POST /v1/devices/{device}/revoke` | JSON `<= 4096B`: `challenge, signature` | `{revoked: true, device}` | `404 device_not_found`, `403 challenge_expired_or_replayed`, `403 invalid_device_signature` |

Особенности:
- `ktStatements` в `protocols` требует **оба** ключа `mls_key` и `endpoint_key` (`422 complete_key_bundle_required`) и пиннит общий `identity_key` аккаунта в `kt_identity_pins`.
- Если legacy БД переиспользовала удалённый integer `Session.id`, старое устройство с другим `session_fingerprint` автоматически отзывается (`devices.py:165-169`).
- Повторная регистрация неизменённого устройства лишь гасит challenge без инкремента `revision` (`devices.py:187-194`).

### 6.5. Зашифрованные блобы NiosStream (`blobs.py`)

Файлы хранятся в `<data_root>/ciphertext/<digest>.nsc`.
Квоты по умолчанию: `maximum_file_bytes = 256 MiB`, `maximum_total_bytes = 1 GiB`, `maximum_user_bytes = 512 MiB`, `4096` объектов всего, `128` на пользователя, `request_timeout = 300s`, максимум `2` одновременные загрузки.

#### Формат манифеста (`parse_manifest`, `blobs.py:51-82`)

Точный набор полей (ключ `digest` = SHA-256 от `canonical(manifest)` в lowercase hex):
```json
{
  "version": 1,
  "algorithm": "A256GCM",
  "objectId": "<32 hex lowercase>",
  "plaintextLength": 1024,
  "segmentSize": 65536,
  "noncePrefix": "<canonical base64 8 bytes>",
  "segmentHashes": ["<sha256 hex of ciphertext segment + 16B tag>"]
}
```
Ограничения: `0 <= plaintextLength <= 2^40`, `1 <= segmentSize <= 1_048_576`, `count <= 65_536`, `ciphertext_length = plaintextLength + count * 16`.

#### Эндпоинты

| Метод и путь | Назначение | Ключевые детали |
|---|---|---|
| `PUT /v1/manifests/{digest}` | Резервирование манифеста и квоты | JSON `<= 4.5 MB`. `201` при создании, `200` при идемпотентном повторе, `409 stream_manifest_conflict`, `507 stream_storage_quota`. |
| `PUT /v1/blobs/{digest}` | Загрузка шифротекста | Требует точный `Content-Length == ciphertext_length`. Берёт OS file lease (`flock`/`msvcrt`), пишет в `<hash>.<hex32>.partial`, проверяет SHA-256 каждого сегмента, затем `fsync` → `os.replace` → `dir fsync` → `UPDATE ready=1`. `201`/`200` с заголовками receipt. При занятом lock — `503 stream_upload_busy` (`Retry-After: 5`). |
| `POST /v1/blobs/{digest}/grants` | Выдача прав устройствам собеседника | JSON `<= 16384B`: `{chat_id, recipient_device_ids?}`. В продакшене `resolve_grants` сверяет активные `stream`-устройства собеседника по `peer_key`. |
| `GET /v1/manifests/{digest}` | Получение манифеста | Требует владение или grant + `authorize_chat` + `retention_check`. |
| `GET`/`HEAD /v1/blobs/{digest}` | Скачивание шифротекста | `GET` **обязательно** требует заголовок `Range: bytes=start-end` с окном `<= 1_048_592` байт (`416 stream_range_required` / `stream_invalid_range`), возвращает `206 Partial Content`. |

Receipt-заголовки: `X-Nios-Manifest-Hash`, `X-Nios-Ciphertext-Length`, `Accept-Ranges: bytes`, `Cache-Control: private, no-store`, `X-Content-Type-Options: nosniff`, `Content-Encoding: identity`.

При отправке секретного сообщения с `upload_id = "nios-stream:<digest>"` (`production_adapter.py:277-297`) сервер вызывает `blobs.validate_message(...)`, проверяя `ready=1`, владение и наличие grant для **всех** активных `stream`-устройств собеседника.

### 6.6. Mailbox — Link v1 (`mailbox.py`)

Лимиты: `MAXIMUM_ENVELOPE_BYTES = 1_500_000`, `MAXIMUM_MAILBOX_BYTES = 128 MiB` на отправителя, `MAXIMUM_MAILBOX_RECORDS = 100_000` записей на отправителя, страница `GET /v1/inbox` до `100` конвертов и `<= 1_800_000` байт.

#### Формат конверта (`parse_envelope`, `mailbox.py:23-47`)

Точный набор полей:
```json
{
  "v": 1,
  "kind": "operation | ack",
  "sender": "<device_id>",
  "recipient": "<device_id>",
  "session": "chat:<chat_id> | mls:<group_id>:<epoch>",
  "id": "<operation_id>",
  "sequence": 1,
  "nonce": "<base64 12 bytes>",
  "ciphertext": "<base64 <= 1 MiB>",
  "mac": "<base64 16 bytes>",
  "signature": "<base64 64 bytes>"
}
```
Подпись Ed25519 ключом `link_key` отправителя над:
`b"nios-link-device-envelope-signature-v1\x00" + canonical(unsigned)` (все поля кроме `signature`).
`digest = sha256(canonical(envelope)).hexdigest()`.

#### Эндпоинты

| Метод и путь | Назначение | Ключевые детали |
|---|---|---|
| `POST /v1/messages` | Отправка `kind="operation"` | Проверяет `sender == principal.device_id`, `authorize_delivery` (до и после дедупликации по `digest`), `link: [1]` у обеих сторон, уникальность `(sender, recipient, session, operation_id)` (`409 operation_collision`). Если `session` начинается с `'mls:'` — вызывает `validate_mls_delivery`. Пишет в `envelopes` + `protocol_outbox` + обновляет `mailbox_usage`. Ответ: `{stored: true, digest}`. |
| `POST /v1/acks` | Отправка `kind="ack"` | Не проходит MLS-гейт. В `production_adapter.authorize_delivery` (`:205-212`) проверяет, что существует исходная `operation` с зеркальными `sender`/`recipient`, тем же `session`, `id` и `sequence`. |
| `GET /v1/inbox?after=<digest>` | Чтение неподтверждённых конвертов | Порядок по `ordinal ASC`. Неизвестный курсор → `400 unknown_cursor`. Ответ: `{envelopes: [...], next: "<digest>|null"}`. |
| `POST /v1/confirm` | Подтверждение получения | `{digest}` → ставит `pending=0`. Ответ: `{confirmed: true}` (`404 envelope_not_found`). |

### 6.7. MLS 1.0 (`mls.py`)

Константа: версия `"1.0"`, ciphersuite `"0x0001"`. `group_id` — unpadded base64url на `1..128` байт.
Лимиты: KeyPackage `<= 64 KiB` (TTL `<= 604800s` = 7 дней, квота `100` неподхваченных/устройство), `1024` групп на координатора, `256` активных устройств на группу, `<= 64` добавлений/удалений в одной операции, commit/welcome `<= 4 MiB`, лимит хранилища группы `256 MiB - 8 MiB` (`507 mls_group_storage_full`).

> [!WARNING]
> **Резервации (`mls_reservations`) намеренно НЕ истекают по TTL** (`mls.py:3-5`), потому что клиент сливает собственный MLS commit до отправки байтов на сервер — передача резервации другому писателю разветвила бы группу.

| Метод и путь | Тело / параметры | Логика и ответ |
|---|---|---|
| `PUT /v1/mls/keypackages/{device}/{digest}` | `{package, signature, expires_at}` (`<= 100 KB`) | `digest == sha256(package)`. `signature` от `link_key` по `["nios-mls-keypackage", 1, device, digest, expires]`. Ответ: `{stored: true, hash}`. |
| `PUT /v1/mls/groups/{group_id}` | `{chat_id, ciphersuite: "0x0001"}` (`<= 4 KB`) | Только `owner`/`admin` несекретной группы (`production_adapter.authorize_mls`). Начальный `epoch=0`, `head = sha256(canonical(["nios-mls-group", 1, group_id, coordinator]))`. |
| `GET /v1/mls/groups/{group_id}` | — | Только активный участник группы. Возвращает `{group_id, chat_id, epoch, head, coordinator, members, pending_operation}`. |
| `POST /v1/mls/groups/{group_id}/reservations` | `{operation_id, base_epoch, base_head, add_devices[], remove_devices[]}` | Только координатор. Ровно одно из `add_devices`/`remove_devices` непустое. Забирает по 1 KeyPackage на каждое добавляемое устройство (FIFO по `created_at, digest`). Возвращает `{operation_id, token, base_epoch, base_head, state, intent, keypackages}`. |
| `PUT /v1/mls/groups/{group_id}/commits/{operation}` | `{token, commit, welcome?, base_epoch, epoch}` (`<= 12 MB`) | `epoch == base_epoch + 1`, `welcome` обязан присутствовать iff есть `add_devices`. Новый `head = sha256(canonical(["nios-mls-head", 1, old_head, digest, new_epoch]))`. Рассылает `commit` всем прежним участникам (кроме координатора) и `welcome` новым; байты хранятся единожды в `mls_commits` (`mls_events.payload = b""`). |
| `GET /v1/mls/inbox?after=0` | `after: int` | До `32` событий и `<= 6 MiB` на страницу. Ответ: `{events: [{id, group_id, operation_id, epoch, kind, payload, head}], next}`. |
| `POST /v1/mls/confirm` | `{id}` | **Строго последовательное подтверждение внутри группы**: при наличии более раннего неподтверждённого события той же группы → `409 mls_previous_event_pending`. |
| `POST /v1/mls/groups/{group_id}/gate` | `{epoch, recipients[]}` | Проверяет, что отправитель и получатели активны, `epoch` актуален, нет `reserved`-операции и у отправителя нет неподтверждённых `mls_events` по группе. Ответ: `{allowed: true, epoch, head}`. |

`validate_mls_delivery(connection, sender, recipient, session)` (`mls.py:173-209`) запускается внутри транзакции `POST /v1/messages` для `session="mls:<group_id>:<epoch>"` и проверяет те же инварианты, что и `/gate`.

### 6.8. Key Transparency — RFC 6962 (`transparency.py`)

Лог подписывается собственным Ed25519-ключом сервера (`log_id="niosmess-key-log-v1"`). `independentWitnesses` всегда `false`, `witnesses` всегда `[]`.

- Хеши дерева: `leaf_hash(entry) = sha256(b"\x00" + entry)`, `node_hash(l, r) = sha256(b"\x01" + l + r)`.
- `statement` v1 (`account, device, revision, action, key, previous, time`) или v2 (+ `linkSigningKey, transportEndpointKey`). Подписывается `kt_identity_pins.identity_key` по `canonical(["nios-device-key-statement", 1|2, ...])`.
- Листья в `kt_leaves`: `encoded = canonical(["nios-authorized-device", 1, b64(statement_bytes), signature])`.
- Лимиты: `revision < 100_000`, `leaf_index < 1_000_000` (`507 key_log_capacity`). При `action="revoke"` устройство сразу помечается `revoked=1`.

| Метод и путь | Параметры / тело | Ответ |
|---|---|---|
| `POST /v1/kt/statements` | `{statement, signature}` (`<= 16 KB`) | `{leafIndex, hash}` (base64) |
| `GET /v1/kt/checkpoint` | — | `{checkpoint: {log, size, root, time}, logSignature, witnesses: [], publicKey, independentWitnesses: false}` (кэш 1 ч) |
| `GET /v1/kt/consistency?from=&to=` | `0 <= from <= to <= size` | `{from, to, proof: [b64...]}` |
| `GET /v1/kt/accounts/{account}/statements?afterRevision=0&atSize=` | до `256` записей | `{atSize, statements: [{statement, signature, leafIndex, inclusionProof}], nextRevision}` |

### 6.9. Iroh Address Rendezvous (`iroh.py`)

> [!NOTE]
> Модуль **не является Iroh relay** (`irohRelay: false`). Сервер никогда не подключается к переданным адресам и хранит их как непрозрачные байты `<= 4096B`.

Подписываемая строка (`address_bytes`, `iroh.py:31-33`):
`canonical(["nios-iroh-address", 1, account, device, endpoint_key, revision, expires, address])`.

| Метод и путь | Назначение | Ключевые детали |
|---|---|---|
| `PUT /v1/iroh/address` | Публикация адреса | Точные ключи: `v=1, endpoint_key (32B), address (1..4096B), revision (>=1), expires (now < exp <= now+5min), signature (endpoint_key), device_signature (link_key)`. Устройство должно иметь `"nios.link/1"` в `irohAlpn`. `revision` строго монотонен при изменении `digest` (`409 iroh_address_revision_conflict`). |
| `GET /v1/iroh/devices/{device}/address?chat_id=<id>` | Получение адреса пира | Требует `authorize_address` (секретный чат или группа). Возвращает `{account, device, v, endpoint_key, address, revision, expires, signature, device_signature}` или `404 iroh_address_unavailable`. |

---

## 7. Пошаговый алгоритм переписывания E2EE-слоя на другом языке

1. **Транспорт и аутентификация**: получить Bearer-токен NiosID; открыть WS, выполнить `secure_key_exchange` и `login_nios_id`; параллельно вызвать `GET /v1/protocols` для получения фактических возможностей сервера и лимитов.
2. **Привязка устройства и секретные чаты v2**:
   - Отправить WS `set_public_key` с `public_key`, `secret_protocol_version: 2` и (если используется NiosStream) `stream_protocol_versions: [1]`.
   - Сразу после `register_fcm_token` убедиться, что токен привязался к текущей сессии (`bind_fcm_session`).
   - При открытии секретного чата (`open_direct`, `is_secret: true`) передать проверенный `target_public_key` активной сессии собеседника.
   - Перед отправкой сообщений провести `secret_control` (`init`/`ack`/`reset`) с UUID `client_operation_id` и строгими base64-полями `32B`/`64B`.
   - На все `send_message` генерировать стабильный UUID `client_message_id`, на `edit_message`/`delete_message` — `client_operation_id`. При сетевом обрыве безопасно повторять **ровно тот же JSON** (гарантированная идемпотентность через `secret_operations`).
   - После реконнекта или события `secret_changed` выполнять пагинацию `secret_sync(after_event_id=cursor, limit<=200)`, обязательно обрабатывая tombstones (`is_deleted: true` с `discard_e2ee_content`).
3. **Обычное E2EE (DM)**:
   - Вызвать `ordinary_e2ee` с `op: "status"`. Если `identity == null`, сгенерировать `(epoch UUID, X25519 dh, Ed25519 ed, backup)` и зарегистрировать через `op: "register"`.
   - При наличии `identity` на другом устройстве использовать либо ручной pairing (`pair_start`/`pair_get`/`pair_approve`), либо (если `auto_enrollment == 1`) NiosID RS256 proof (`auto_start`/`auto_list`/`auto_get`/`auto_approve`).
   - Перед отправкой/редактированием DM проверять `op: "chat"`. Если `required == true`, формировать подписанный Ed25519 конверт `v=1` с двумя 60-байтовыми `boxes` и `cipher >= 28B`.
   - При отображении FCM-пушей с `notification_protocol: "2"` расшифровывать `e2ee_content` с помощью `sender_ed` локально (для секретных чатов пуш приходит без `sender_id` и шифротекста — нужно инициировать `secret_sync`).
4. **Регистрация в `nios_protocol` и стриминг**:
   - `POST /v1/devices/{device}/challenge` → подписать `registration` (`identity_key`) и `enrollment` (`link_key`) → `PUT /v1/devices/{device}` (при `legacy_key == session.public_key`).
   - Для файлов в секретных чатах: разбить на сегменты A256GCM (`<= 1 MiB`), посчитать `digest` манифеста → `PUT /v1/manifests/{digest}` → `PUT /v1/blobs/{digest}` → `POST /v1/blobs/{digest}/grants` → отправить `send_message` с `upload_id: "nios-stream:<digest>"` и `media_subtype`.
   - Для скачивания использовать `GET /v1/blobs/{digest}` строго с `Range` окнами `<= 1_048_592` байт.
5. **Mailbox, MLS, KT, Iroh** (если клиент реализует соответствующий профиль):
   - Строго соблюдать каноническую JSON-сериализацию (без пробелов, `allow_nan=False`, канонический base64).
   - Для MLS: сначала публиковать KeyPackages, перед отправкой group-сообщений проходить `POST /v1/mls/groups/{id}/gate`, подтверждать `mls_events` строго в порядке `id ASC`.
   - Для KT: проверять цепочку `previous`/`revision`, включение и консистентность по RFC 6962; учитывать отсутствие независимых witnesses (`independentWitnesses: false`).

---

## 8. Контракты, зафиксированные тестами

### `server_core/tests/test_secret_chat_hardening.py`
- `_secret_handshake_ok` возвращает `True` для JSON с `{"dh": str, "ed": str, "sig": str}` и `False` для обычного текста, неполного объекта, нестроковых значений, пустой строки и строк `> 4096` байт (`:160-169`).
- `handle_open_direct` с `is_secret=True` и чужим/непроверенным `target_public_key` возвращает ошибку с `"peer device key"` и не создаёт чат в БД (`:172-186`).
- `handle_open_direct` с реальным ключом активной сессии собеседника создаёт `Chat(is_secret=True)` с `{OWNER_KEY, PEER_KEY}` (`:189-201`).
- `handle_send_message` с открытым `content` в секретном чате возвращает ошибку с `"end-to-end"` и ничего не сохраняет (`:204-221`).
- В секретном чате handshake-конверт сохраняется в `encrypted_content` (`e2ee_content is None`), а реальное сообщение — в `e2ee_content` (`is_e2ee=True`, `encrypted_content is None`) (`:224-255`).
- `handle_edit_message` с открытым `content` в секретном чате отвергается и не перезаписывает `e2ee_content`; с новым `e2ee_content` — обновляет (`:258-283`).

### `server_core/tests/test_ordinary_e2ee_push.py`
- `send_push` для `notification_protocol: "2"` отправляет Android data-only сообщение (`android.notification is None`) с `e2ee_content`, заполненным `apns.payload.aps.alert` и `webpush.data["chat_id"]`; для `"1"` оставляет `android.notification` с `channel_id == "niosmess_messages"` (`:173-204`).
- `prepare_device_push`:
  - при `preview: True` и `is_secret: "false"` сохраняет `e2ee_content`, `sender_id`, `sender_ed` и локализует `body` (`"Новое сообщение"`);
  - при `preview: False` удаляет `e2ee_content` и `sender_ed`;
  - при `is_secret: "true"` ставит `"Зашифрованное сообщение"` и удаляет `e2ee_content`, `sender_id`, `sender_ed`, `msg_type`;
  - при превышении `3950` байт удаляет `e2ee_content` (`:206-243`).
- `handle_send_message` для обычного E2EE-чата кладёт в `notification_pushes` `sender_id`, `sender_ed`, `e2ee_content` и `msg_type` при маленьком пакете (`cipher_len=48`), и опускает `e2ee_content` при большом пакете (`cipher_len=3200`, превышающем `MAX_FCM_DATA_BYTES = 3600`) (`:245-321`).
