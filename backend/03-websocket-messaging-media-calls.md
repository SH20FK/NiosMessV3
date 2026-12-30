# 03. WebSocket-протокол, чаты, сообщения, медиа, звонки и Spaces

> Источник истины: исходный код Python в `server_core/`. Все ссылки вида `server_core/...:line` указывают на фактические строки в текущем репозитории.

---

## 1. Транспортный протокол WebSocket (`router.py`, `connection_manager.py`, `encryption.py`, `auth_handler.py`)

### 1.1. Endpoint URL и подключение

- Основной WebSocket-маршрут: `/ws` (`server_core/app/main.py:563-565`). Делегирует управление функции `ws_endpoint(websocket)` из `server_core/app/ws/router.py:205`.
- Вспомогательные сокет-маршруты (не относятся к основному протоколу `ws_endpoint`): `/ws/gateway` (`server_core/app/main.py:590`), `/ws/support` (`server_core/app/main.py:658`), `/api/sanlsan` (`server_core/app/main.py:749`).
- После `websocket.accept()` сокет добавляется в `anonymous_connections` (`server_core/app/ws/router.py:206-207`).

### 1.2. Начальный обмен ключами и транспортное шифрование

Протокол использует двухуровневый обмен ключами с единым алгоритмом транспортного шифрования **AES-256-GCM** (`server_core/app/services/encryption.py:62-97`):

1. **Серверный первичный ключ (при подключении)**:
   - Сразу после `accept()` сервер генерирует случайный 32-байтовый ключ `generate_connection_key()` (base64 ASCII, `server_core/app/services/encryption.py:63-65`), сохраняет его в `connection_keys[id(websocket)]` (`server_core/app/ws/router.py:212-213`).
   - Отправляет открытый JSON-кадр (`encrypt=False`, `server_core/app/ws/router.py:214`):
     ```json
     {"action": "key_exchange", "key": "<base64 32 bytes>"}
     ```

2. **Асимметричный handshake `secure_key_exchange` (X25519 + HKDF-SHA256)**:
   - Клиент может (и должен для защиты от перехвата первичного ключа в транзите поверх TLS) выполнить `action: "secure_key_exchange"` (`server_core/app/ws/router.py:236-243`, `server_core/app/ws/handlers/auth_handler.py:22-52`).
   - Входящий `payload`:
     - `client_public_key` (`str`, обязательный): base64-кодированный сырой 32-байтовый публичный ключ X25519.
   - Серверная логика:
     - Генерирует эфемерную пару `x25519.X25519PrivateKey.generate()`.
     - Вычисляет `shared_secret = server_private.exchange(client_public)`.
     - Пропускает через `HKDF(algorithm=SHA256, length=32, salt=None, info=b"niosmess-secure-transport")`.
     - Кодирует полученный 32-байтовый ключ в base64 и перезаписывает `connection_keys[ws_id]`.
   - Ответ отправляется **незашифрованным** (`encrypt=False`, `server_core/app/ws/router.py:242`):
     ```json
     {
       "action": "secure_key_exchange",
       "payload": {"status": "success", "server_public_key": "<base64 32 bytes>"},
       "request_id": "<req_id|null>",
       "error": null
     }
     ```
   - Ошибки:
     - `"Missing client_public_key"` (`auth_handler.py:25`)
     - `"Handshake failed: <str(exc)>"` (`auth_handler.py:52`)

3. **Формат зашифрованного кадра на проводе**:
   - `_send(..., encrypt=True)` (`server_core/app/ws/connection_manager.py:209-227`):
     1. Сериализует `data` через `json.dumps(data).encode("utf-8")`.
     2. Кодирует в `base64` (`json_str`, `encryption.py:89`).
     3. Шифрует `json_str` через `AESGCM(key).encrypt(iv, plaintext, None)` с 12-байтовым случайным `iv`, отделяя последние 16 байт как `tag` (`encryption.py:67-76`).
     4. Оборачивает в JSON:
        ```json
        {
          "encrypted": true,
          "data": {
            "ciphertext": "<base64>",
            "iv": "<base64 12 bytes>",
            "tag": "<base64 16 bytes>"
          }
        }
        ```
   - `_decrypt_received(ws, raw, require_encryption=False)` (`connection_manager.py:230-241`):
     - Если `data.get("encrypted")` истинно и есть ключ в `connection_keys` — расшифровывает `data["data"]` (`encryption.py:92-95`).
     - Если `data.get("encrypted")` ложно и `require_encryption=False` (значение по умолчанию в `router.py:219`) — **принимает открытый JSON**.
     - При ошибке расшифровки или невалидном JSON возвращает `None` → сервер логирует `DECRYPTION_FAILED` и отвечает зашифрованным `{"action": "error", "error": "Invalid message", "payload": {}}` (`router.py:220-223`).
   - Таймаут отправки: `SOCKET_SEND_TIMEOUT_SECONDS = 10.0` (`connection_manager.py:206`). При `asyncio.TimeoutError` сервер закрывает сокет с кодом `1013` (`connection_manager.py:221-225`). Отправка защищена per-socket `asyncio.Lock` через `WeakKeyDictionary`.

### 1.3. Формат конверта запроса и ответа

**Запрос клиента** (`server_core/app/ws/router.py:225-229`):
| Ключ | Тип | Обязательный | Ограничения / поведение |
|---|---|---|---|
| `action` | `str` | да | Непустая строка, `len(action) <= 64`. Иначе `INVALID_ACTION` и ошибка `"Invalid action"`. |
| `payload` | `dict` | нет | По умолчанию `{}`. |
| `request_id` | `any` (`str` / `int` / `null`) | нет | Эхом возвращается в ответе. |
| `token` | `str` | для защищённых действий | Токен локальной сессии (`Session`) либо токен бота (`Bot`). |
| `message_id` | `str` | нет | Используется для защиты от replay-атак. |

**Стандартный ответ сервера** (`server_core/app/ws/router.py:768-772`):
```json
{
  "action": "<имя action>",
  "payload": {},
  "request_id": "<req_id|null>",
  "error": "<строка ошибки или null>"
}
```
При наличии `err` (`result.get("error")`) сервер делает `await db.rollback()`, очищает `db.info` и отправляет `payload: {}` с `error: err` (`router.py:746-749`).

### 1.4. Защита от Replay-атак, Rate Limits и логирование подозрительной активности

- **Replay protection** (`connection_manager.py:190-201`, `router.py:231-234`):
  - `seen_message_ids: Dict[str, datetime]`, TTL = `MESSAGE_ID_TTL = 300` секунд.
  - Если `message_id` пуст / отсутствует — проверка пропускается (возвращает `True`).
  - Если `message_id` уже встречался и не истёк — логируется `REPLAY_ATTACK`, отправляется `{"action": "error", "error": "Replay detected", "payload": {}}` (`encrypt=True`).
- **Rate limits** (`connection_manager.py:178-187`):
  - Sliding-window счётчик `rate_limit_tracker[ws_id]` (`deque(maxlen=100)`), окно 60 секунд.
  - **Внимание (ограничение реализации)**: из-за `maxlen=100` вызов с `max_per_minute=120` в `handle_send_message` фактически ограничивается длиной `deque` (не более 100 записей в окне).
  - Точки применения:
    - `login_nios_id`: `max_per_minute=20` (`router.py:284`) → `"Rate limit exceeded"`.
    - `ordinary_e2ee` при `op in ('mesh_permit', 'mesh_submit')`: `max_per_minute=30` (`router.py:327-328`) → `ValueError('MESH_RATE_LIMIT')`.
    - `send_message`: `max_per_minute=120` (`chat_handler.py:1004-1005`) → `"Too many messages. Please slow down."`.
- **Лог подозрительной активности**: `suspicious_activity_log = deque(maxlen=1000)` (`connection_manager.py:67, 155-163`), пишет события `DECRYPTION_FAILED`, `INVALID_ACTION`, `REPLAY_ATTACK`, `RATE_LIMIT_EXCEEDED`.

### 1.5. Аутентификация, сессии и региональные ограничения

- `_get_user_and_session(db, token)` (`connection_manager.py:338-357`):
  1. Пытается `authenticate_human_session(db, token)`. Если срок `user.spam_block_until` истёк — автоматически снимает `spam_block`, `spam_block_until`, `spam_block_reason`. Обновляет `session.last_active`.
  2. Иначе ищет бота `get_bot_by_token(db, token)` → проверяет `user.is_active and not user.is_banned and not user.is_frozen` → возвращает `(user, None)`.
- `ws_session_keys[ws_id]` (`connection_manager.py:48-55`): хранит `session.public_key` каждого живого сокета. Обновляется при каждом запросе с сессией (`router.py:249-250`) и после `set_public_key` (`router.py:385-386`). Используется для фильтрации рассылки секретных чатов в `push_to_chat`.
- **IP клиента**: `_extract_ws_ip` (`router.py:189-202`) — если peer `127.0.0.1`/`::1`/`""`, читает `x-real-ip` или первый элемент `x-forwarded-for`, валидируя через `ipaddress.ip_address`.
- **Локальные ошибки доступа к сессии** (`_local_session_access_error`, `connection_manager.py:360-377`, вызывается на `set_public_key`):
  - `"NiosID authorization required"`
  - `"Session not found. Please log in again."`
  - `"Account temporarily frozen pending moderator review."`
  - `"Account is banned."`
  - `"Account is inactive."`
  - `"Session expired. Please log in again."`
- **Региональная блокировка** (`connection_manager.py:380-405`, `router.py:253-254`):
  - Заголовок `settings.NIOS_ID_REGION_HEADER` (по умолчанию `"X-Nios-Country"`).
  - Неподдерживаемые страны: `settings.NIOS_ID_UNSUPPORTED_COUNTRIES` (по умолчанию `"IR"`).
  - Для пользователей с `user.nios_id` сервер вызывает `record_niosmess_regional_access(user.nios_id)`, отправляет push-событие:
    ```json
    {
      "action": "region_unavailable",
      "payload": {"account_suspended": false, "appeal_url": "https://ni-os.ru/id/appeal"},
      "request_id": "<req_id|null>",
      "error": "Service is unavailable in your jurisdiction."
    }
    ```
    и закрывает WebSocket с кодом **`4403`**.

### 1.6. Обработка исключений и ошибки `SECRET_*`

Блок `except Exception as e` в `router.py:774-784`:
- Откатывает транзакцию `await db.rollback()`.
- Для действий `action in ('secret_control', 'secret_sync')` ИЛИ при наличии `payload.get('client_message_id')` ИЛИ `payload.get('client_operation_id')`:
  - Если `isinstance(e, ValueError)` и `str(e).startswith('SECRET_')` → возвращает точный код `str(e)`.
  - Любое другое исключение маскируется как **`"SECRET_TRANSIENT_ERROR"`**.
- Для всех остальных действий возвращается `str(e)`.

### 1.7. Жизненный цикл соединения и Presence

- **Подключение/авторизация** (`router.py:256-265`):
  - Обновляется `active_online_users[user.id] = now + 60s`.
  - Если это первый сокет пользователя (`is_first`), сокет переносится из `anonymous_connections` в `user_connections[user.id]`, запускается фоновая задача `_presence_in_own_session(user.id, True)` (`router.py:183-186`).
- **Heartbeat**: `action` в `("im_online", "heartbeat", "ping")` (`router.py:466-469`) продлевает `active_online_users[user.id]` на 60 секунд и возвращает `{"status": "pong", "time": "<ISO-8601 UTC>"}`.
- **Отключение** (`router.py:801-820`):
  - Удаляет сокет из `anonymous_connections` / `user_connections[current_user_id]`.
  - Если у пользователя не осталось открытых сокетов: удаляет из `user_connections` и `active_online_users`, запускает `_notify_user_presence(off_db, uid, False)`.
  - Удаляет `connection_keys[_ws_id(websocket)]`.
  - **Примечание**: `ws_session_keys` не очищается явно в `finally` (ключ — `id(websocket)`).
- **`is_user_online(user_id)`** (`connection_manager.py:326-335`): `True`, если есть открытые сокеты в `user_connections[user_id]` или `now < active_online_users[user_id]`.
- **FCM-пуши** (`connection_manager.py:84-152`):
  - `send_push` отправляет data-only сообщения (для web push `notification` не задаётся, чтобы сработал `onBackgroundMessage`).
  - `_STALE_TOKEN_ERRORS = {"UNREGISTERED", "INVALID_ARGUMENT", "NOT_FOUND", "SENDER_ID_MISMATCH"}`.
  - `send_push_and_prune` перепроверяет `UserFCMToken.notification_preferences` и активность `Session` в новой транзакции, шлёт батчами по 500 токенов и удаляет протухшие токены.

---

## 2. Пост-коммитные широковещательные и push-события

### 2.1. Пост-коммитные события в `router.py:750-766`

Выполняются строго **после** успешного `await db.commit()`:
1. `await after_commit(db)` — пост-коммит секретных чатов (`app.services.secret_chat_v2`).
2. `await flush_notification_pushes(db)` — сброс накопленных FCM-пушей (`app.services.notification_delivery`).
3. **`productivity_changed` (пользователю)**: если `db.info.pop('productivity_changed_user', None)` задан (любое действие из `PRODUCTIVITY_ACTIONS`, не начинающееся с `list_`, `router.py:479-480`) → `_push_to_user(db, uid, {"action": "productivity_changed", "payload": {}})`.
4. **`chat_state_changed` (другим устройствам пользователя)**: если `db.info.pop('inbox_state_changed', None)` задан → `_push_to_user(db, user_id, {"action": "chat_state_changed", "payload": result}, exclude_ws=websocket)`. Ошибки проглатываются (состояние придёт в `list_chats` после реконнекта).
5. **`productivity_changed` (всем участникам группы)**: если `db.info.pop('productivity_topic_chat', None)` задан → `push_to_chat(db, chat_id, {"action": "productivity_changed", "payload": {"chat_id": chat_id}}, skip_offline_fcm=True)`.
6. **`interactive_changed`**: для каждой пары `(cid, root_id)` из `db.info.pop('interactive_changes', set())` → `push_to_chat(db, cid, {"action": "interactive_changed", "payload": {"chat_id": cid, "message_id": root_id}}, skip_offline_fcm=True)`.

### 2.2. Дополнительно: события из воркера `chat_productivity.process_due` (`chat_productivity.py:310-322`)

- `productivity_changed` (`{"job_id": "<uuid>"}`) — пользователю-автору задания.
- `chat_reminder_due` (`{"id": "<uuid>", "chat_id": int, "message_id": int}`) — при успешной отправке напоминания (`kind == "reminder"`).

### 2.3. Фильтрация доставки в `push_to_chat` (`connection_manager.py:244-295`)

- Получает всех незабаненных участников `ChatMember` (`is_banned == False`).
- Фильтрует по `user.is_active`, `not user.is_banned`, `not user.is_frozen`, `central_identity_allows_user(db, member, deactivate_sessions=False)`.
- **Для секретных чатов (`chat.is_secret == True`)**: сокет получает шифротекст **только если** `ws_session_keys.get(ws_id)` точно равен `chat.user1_public_key` (для `user1_id`) или `chat.user2_public_key` (для `user2_id`). Остальные сессии того же аккаунта отсекаются.
- При наличии `db.info['productivity_deferred_pushes']` (внутри `process_due`) пуши буферизуются и отправляются только после коммита.

### 2.4. Сводный каталог всех серверных push-событий

| `action` | Получатели | Поля `payload` | Источник |
|---|---|---|---|
| `key_exchange` | Текущий сокет (открыто) | `{"action": "key_exchange", "key": str}` (на верхнем уровне!) | `router.py:214` |
| `error` | Текущий сокет | `{"action": "error", "error": str, "payload": {}}` | `router.py:222,229,233,287` |
| `region_unavailable` | Текущий сокет перед close(4403) | `account_suspended: bool`, `appeal_url: str` | `connection_manager.py:391-403` |
| `user_status` | Собеседники в `direct` чатах | `user_id: int`, `chat_id: int`, `is_online: bool` (для `is_online=True` проверяется privacy `last_seen`) | `connection_manager.py:312-324` |
| `who_writing` | Участники чата кроме отправителя | `chat_id`, `user_id`, `sender_id`, `display_name`, `username` | `chat_handler.py:182-192` |
| `chat_updated` | Все участники чата | `chat_id: int`, `auto_delete_seconds: int\|null` | `chat_handler.py:806-816` |
| `chat_read` | Все участники чата | `chat_id: int`, `user_id: int` | `chat_handler.py:988-993` |
| `new_message` | Все участники чата кроме `sender_ws` | Сериализованное сообщение (`serialise_message`) [+ `sticker` при `send_sticker`] | `chat_handler.py:1196`, `media_handler.py:693`, `call_handler.py:293` |
| `message_edited` | Все участники чата | Сериализованное сообщение | `chat_handler.py:1399-1404` |
| `edit_message` | Все участники чата | Сериализованное сообщение (используется `call_handler` при обновлении статуса звонка!) | `call_handler.py:136, 421` |
| `message_deleted` | Все участники чата | `chat_id: int`, `message_id: int` | `chat_handler.py:1443-1448` |
| `message_reaction` | Участники чата кроме автора | `chat_id: int`, `message_id: int`, `emoji: str`, `action: "added"\|"removed"` | `chat_handler.py:1497-1527` |
| `message_pinned` | Все участники чата | `chat_id: int`, `message_id: int`, `pinned_by: int`, `message: dict` | `chat_handler.py:1767-1776` |
| `message_unpinned` | Все участники чата | `chat_id: int`, `unpinned_by: int` | `chat_handler.py:1432-1437, 1805-1812` |
| `message` | Пользователь бота | Bot API update payload (`message_id`, `from`, `chat`, `date`, `text`) | `chat_handler.py:1294` |
| `productivity_changed` | Пользователь / участники группы | `{}` или `{"chat_id": int}` или `{"job_id": str}` | `router.py:752-761`, `chat_productivity.py:317` |
| `chat_state_changed` | Другие сокеты пользователя | `{"chats": [{chat_id, is_pinned, pinned_at, is_archived, notifications_muted, marked_unread}, ...]}` | `router.py:754-758`, `chat_inbox_state.py:130` |
| `interactive_changed` | Все участники чата | `chat_id: int`, `message_id: int` (`root_id`) | `router.py:762-766` |
| `chat_reminder_due` | Пользователь | `id: str`, `chat_id: int`, `message_id: int` | `chat_productivity.py:319` |
| `new_call` | Участники чата кроме звонящего | `chat_id`, `room_id`, `message_id`, `caller_id`, `caller_nickname`, `is_video`, `message` | `call_handler.py:279-290` |
| `call_joined` | Участники чата кроме присоединившегося | `chat_id`, `room_id`, `message_id`, `user_id`, `display_name`, `message` (`dict\|null`) | `call_handler.py:410-423, 437-443` |
| `end_call` | Все участники чата | `chat_id`, `room_id`, `message_id`, `was_missed: bool`, `duration: int`, `message` | `call_handler.py:125-137` |
| `space_update` | Все участники чата (не подключено в `router.py`) | `chat_id: int`, `active_count: int` | `space_handler.py:24-31` |
| `space_signal` | Конкретный peer (не подключено в `router.py`) | `chat_id`, `type: "peer_joined"\|"peer_left"`, `from_id`, `name` или форвард сигнала | `space_handler.py:52-60, 88-95, 115-118` |

---

## 3. Полная таблица диспетчеризации (Master Dispatch Table)

Источник: `server_core/app/ws/router.py:236-744`.

| `action` | Auth | Хендлер / поведение | Домен | Строка `router.py` |
|---|---|---|---|---|
| `secure_key_exchange` | нет | `handle_secure_key_exchange` (`encrypt=False`) | Транспорт | 236 |
| `check_version` | нет | `handle_check_version` | Auth / система | 270 |
| `register`, `verify_email`, `login`, `verify_2fa`, `reset_password_request`, `reset_password_confirm` | нет | Ошибка `"Use NiosID for account authentication"` | Auth (отключено) | 273 |
| `login_nios_id` | нет | `handle_nios_id_login` (rate limit 20/мин) | Auth | 283 |
| `logout` | нет* | `handle_logout` (если есть `current_token` и `current_user_id` — удаляет сокет) | Auth | 304 |
| `forgot_password` | нет | `handle_forgot_password` | Auth | 315 |
| `reset_password` | нет | `handle_reset_password` | Auth | 317 |
| `resend_code` | нет | `handle_resend_code` | Auth | 319 |
| `me_info` | да | `handle_me_info` | Профиль | 322 |
| `ordinary_e2ee` | да | `app.services.ordinary_e2ee.handle` (rate limit 30/мин для `mesh_permit`/`mesh_submit`) | E2EE | 325 |
| `get_profile` | да | `handle_get_profile` | Профиль | 331 |
| `get_profile_encrypted` | да | `handle_get_profile_encrypted` | Профиль | 334 |
| `update_profile` | да | `handle_update_profile` | Профиль | 337 |
| `get_privacy` | да | `handle_get_privacy` | Профиль | 340 |
| `set_privacy` | да | `handle_set_privacy` | Профиль | 343 |
| `block_user` | да | `handle_block_user` | Профиль | 346 |
| `unblock_user` | да | `handle_unblock_user` | Профиль | 349 |
| `list_blocked`, `list_blocked_users` | да | `handle_list_blocked` | Профиль | 352 |
| `upload_avatar` | да | `handle_upload_avatar` | Профиль | 355 |
| `toggle_2fa` | да | `handle_toggle_2fa` | Профиль | 358 |
| `list_sessions` | да | `handle_list_sessions` | Профиль | 361 |
| `kick_session` | да | `handle_kick_session` | Профиль | 364 |
| `register_fcm_token` | да | `handle_register_fcm_token` + `bind_fcm_session` | Профиль / Push | 367 |
| `unregister_fcm_token` | да | `handle_unregister_fcm_token` | Профиль / Push | 372 |
| `follow_user` | да | `handle_follow_user` | Профиль | 375 |
| `unfollow_user` | да | `handle_unfollow_user` | Профиль | 378 |
| `set_public_key` | да* | `handle_set_public_key` + `remember_ws_session` (`_local_session_access_error`) | E2EE / Профиль | 381 |
| `get_public_key` | да | `handle_get_public_key` | E2EE / Профиль | 387 |
| `erase_secret` | да | `handle_erase_secret` | E2EE / Профиль | 390 |
| `get_my_badges` | да | `handle_get_my_badges` | Профиль | 393 |
| `set_visible_badges` | да | `handle_set_visible_badges` | Профиль | 396 |
| `set_status_emoji` | да | `handle_set_status_emoji` | Профиль | 399 |
| `get_my_limits` | да | `handle_get_my_limits` | Профиль | 402 |
| `claim_nios_plus_trial` | да | `handle_claim_nios_plus_trial` | Профиль | 405 |
| `request_account_deletion` | да | `handle_request_account_deletion` | Аккаунт | 408 |
| `confirm_account_deletion` | да | `handle_confirm_account_deletion` | Аккаунт | 411 |
| `cancel_account_deletion` | да | `handle_cancel_account_deletion` | Аккаунт | 414 |
| `get_account_deletion_status` | да | `handle_get_account_deletion_status` | Аккаунт | 417 |
| `list_chats` | да | `handle_list_chats` | Чаты | 421 |
| `open_direct` | да | `handle_open_direct` | Чаты | 424 |
| `create_group` | да | `handle_create_group` | Чаты | 427 |
| `get_chat` | да | `handle_get_chat` | Чаты | 430 |
| `get_members` | да | `handle_get_members` | Чаты | 433 |
| `update_chat` | да | `handle_update_chat` | Чаты | 436 |
| `chat_avatar_upload` | да | `handle_chat_avatar_upload` | Чаты | 439 |
| `invite_user` | да | `handle_invite_user` | Чаты | 442 |
| `ban_member` | да | `handle_ban_member` | Чаты | 445 |
| `mute_member` | да | `handle_mute_member` | Чаты | 448 |
| `promote_member` | да | `handle_promote_member` | Чаты | 451 |
| `leave_chat` | да | `handle_leave_chat` | Чаты | 454 |
| `mark_read` | да | `guard_secret_access` → `handle_mark_read` → `record_secret_metadata` | Чаты | 457 |
| `im_writing`, `typing` | да | `guard_secret_access` → `handle_im_writing` | Чаты | 462 |
| `im_online`, `heartbeat`, `ping` | нет | Продлевает `active_online_users` (если `user`), отвечает `pong` | Presence | 466 |
| `secret_control` | да | `handle_secret_control` | Secret Chat v2 | 470 |
| `secret_sync` | да | `handle_secret_sync` | Secret Chat v2 | 473 |
| `open_saved_messages`, `list_chat_folders`, `save_chat_folder`, `delete_chat_folder`, `list_group_topics`, `create_group_topic`, `update_group_topic`, `schedule_chat_message`, `list_scheduled_messages`, `update_scheduled_message`, `cancel_scheduled_message` | да | `chat_productivity.dispatch` (`PRODUCTIVITY_ACTIONS`) | Продуктивность | 476 |
| `set_chat_state` | да | `chat_inbox_state.dispatch` (`INBOX_STATE_ACTIONS`) | Инбокс | 481 |
| `send_message` | да | `guard_secret_access` → `handle_secret_mutation` (если `client_message_id`) или `guard_legacy_secret_send` → `handle_send_message` | Сообщения | 485 |
| `interactive_update` | да | `handle_send_message({**payload, 'interactive_update': True})` | Сообщения | 493 |
| `message_replies` | да | `handle_message_replies` | Сообщения | 496 |
| `history` | да | `guard_secret_access` → `handle_history` | Сообщения | 499 |
| `edit_message` | да | `guard_secret_access` → `handle_secret_mutation` (если `client_operation_id`) или `handle_edit_message` | Сообщения | 503 |
| `delete_message` | да | `guard_secret_access` → `handle_secret_mutation` (если `client_operation_id`) или `handle_delete_message` | Сообщения | 510 |
| `react` | да | `guard_secret_access` → `handle_react` → `record_secret_metadata` | Сообщения | 517 |
| `pin_message` | да | `guard_secret_access` → `handle_pin_message` | Сообщения | 522 |
| `unpin_message` | да | `guard_secret_access` → `handle_unpin_message` | Сообщения | 526 |
| `search` | да | `handle_search` | Поиск | 530 |
| `get_invite_info` | нет | `handle_get_invite_info` | Инвайты | 533 |
| `join_chat` | да | `handle_join_chat` | Чаты | 535 |
| `init_upload` | да | `handle_init_upload` | Медиа | 539 |
| `upload_chunk` | да | `handle_upload_chunk` | Медиа | 542 |
| `get_file` | да | `handle_get_file` | Медиа | 545 |
| `create_sticker_set` | да | `handle_create_sticker_set` | Стикеры | 548 |
| `add_sticker` | да | `handle_add_sticker` | Стикеры | 551 |
| `save_sticker_set` | да | `handle_save_sticker_set` | Стикеры | 554 |
| `remove_sticker_set` | да | `handle_remove_sticker_set` | Стикеры | 557 |
| `delete_sticker` | да | `handle_delete_sticker` | Стикеры | 560 |
| `list_sticker_sets` | да | `handle_list_sticker_sets` | Стикеры | 563 |
| `get_sticker_set` | да | `handle_get_sticker_set` | Стикеры | 566 |
| `send_sticker` | да | `handle_send_sticker` | Стикеры | 569 |
| `create_emoji_set` | да | `handle_create_emoji_set` | Эмодзи | 572 |
| `add_custom_emoji` | да | `handle_add_custom_emoji` | Эмодзи | 575 |
| `save_emoji_set` | да | `handle_save_emoji_set` | Эмодзи | 578 |
| `remove_emoji_set` | да | `handle_remove_emoji_set` | Эмодзи | 581 |
| `delete_custom_emoji` | да | `handle_delete_custom_emoji` | Эмодзи | 584 |
| `resolve_custom_emojis` | да | `custom_emojis.resolve_emojis` | Эмодзи | 587 |
| `get_emoji_set` | да | `custom_emojis.get_emoji_set` | Эмодзи | 587 |
| `list_emoji_sets` | да | `handle_list_emoji_sets` | Эмодзи | 591 |
| `create_post` | да | `handle_create_post` | NiosGram | 595 |
| `vote_feed_poll` | да | `feed_polls.vote` | NiosGram | 598 |
| `get_feed_post` | да | `_format_posts_for_feed` | NiosGram | 602 |
| `get_feed` | да | `handle_get_feed` | NiosGram | 610 |
| `react_post` | да | `handle_react_post` | NiosGram | 613 |
| `comment_post` | да | `handle_comment_post` | NiosGram | 616 |
| `edit_post_comment`, `delete_post_comment`, `react_post_comment` | да | `feed_comments.mutate_comment` | NiosGram | 619 |
| `report_ai_comment_quality` | да | `feed_comments.report_ai_quality` | NiosGram | 623 |
| `get_post_comments` | да | `handle_get_post_comments` | NiosGram | 627 |
| `edit_post` | да | `handle_edit_post` | NiosGram | 630 |
| `delete_post` | да | `handle_delete_post` | NiosGram | 633 |
| `post_comment` | да | `handle_post_comment` | NiosGram | 636 |
| `get_comments` | да | `handle_get_comments` | NiosGram | 639 |
| `start_call` | да | `handle_start_call` | Звонки | 643 |
| `join_call` | да | `handle_join_call` | Звонки | 646 |
| `decline_call` | да | `handle_decline_call` | Звонки | 649 |
| `end_call` | да | `handle_end_call_signaling` | Звонки | 652 |
| `initiate_call` | да | `handle_initiate_call` | Звонки (legacy) | 655 |
| `answer_call` | да | `handle_answer_call` | Звонки (legacy) | 658 |
| `get_call` | да | `handle_get_call` | Звонки (legacy) | 661 |
| `end_call_legacy` | да | `handle_end_call` | Звонки (legacy) | 664 |
| `start_bot` | да | `handle_start_bot` | Боты | 668 |
| `inline_query` | да | `handle_inline_query` | Боты | 671 |
| `callback_query` | да | `handle_callback_query` | Боты | 674 |
| `get_bot_commands` | да | `handle_get_bot_commands` | Боты | 677 |
| `set_bot_commands` | да | `handle_set_bot_commands` | Боты | 680 |
| `ai_process_text` | да | `handle_ai_process_text` | ИИ | 683 |
| `world_save` | да | `handle_world_save` | Мир | 686 |
| `world_load` | да | `handle_world_load` | Мир | 689 |
| `create_support_ticket` | да | `handle_create_support_ticket` | Поддержка | 692 |
| `list_support_tickets` | да | `handle_list_support_tickets` | Поддержка | 695 |
| `report` | да | `handle_report` | Модерация | 699 |
| `admin_list_reports` | пароль в payload | `handle_admin_list_reports` | Админ | 702 |
| `admin_resolve_report` | пароль в payload | `handle_admin_resolve_report` | Админ | 704 |
| `admin_get_reported_chat_history` | пароль в payload | `handle_admin_get_reported_chat_history` | Админ | 706 |
| `admin_list_users` | пароль в payload | `handle_admin_list_users` | Админ | 708 |
| `admin_get_user` | пароль в payload | `handle_admin_get_user` | Админ | 710 |
| `ban_user` | пароль в payload | `handle_ban_user` | Админ | 712 |
| `unban_user` | пароль в payload | `handle_unban_user` | Админ | 714 |
| `freeze_user` | пароль в payload | `handle_freeze_user` | Админ | 716 |
| `spam_block` | пароль в payload | `handle_spam_block` | Админ | 718 |
| `set_nios_plus` | пароль в payload | `handle_set_nios_plus` | Админ | 720 |
| `admin_clear_bio` | пароль в payload | `handle_admin_clear_bio` | Админ | 722 |
| `admin_list_chats` | пароль в payload | `handle_admin_list_chats` | Админ | 724 |
| `ban_chat` | пароль в payload | `handle_ban_chat` | Админ | 726 |
| `admin_delete_post` | пароль в payload | `handle_admin_delete_post` | Админ | 728 |
| `admin_list_posts` | пароль в payload | `handle_admin_list_posts` | Админ | 730 |
| `list_badges` | пароль в payload | `handle_list_badges` | Админ | 732 |
| `create_badge` | пароль в payload | `handle_create_badge` | Админ | 734 |
| `delete_badge` | пароль в payload | `handle_delete_badge` | Админ | 736 |
| `award_badge` | пароль в payload | `handle_award_badge` | Админ | 738 |
| `revoke_badge` | пароль в payload | `handle_revoke_badge` | Админ | 740 |

> **Находка**: `handle_join_space`, `handle_leave_space`, `handle_space_signal` импортированы в `server_core/app/ws/router.py:82`, но ветки `elif action == ...` для них **отсутствуют** — запросы вернут `{"error": "Unknown action"}` (`router.py:743-744`).

---

## 4. Чаты, сообщения и сериализация (`chat_handler.py`, `utils.py`)

### 4.1. Формат сериализованного сообщения (`serialise_message`, `server_core/app/services/utils.py:160-285`)

| Поле | Тип | Описание |
|---|---|---|
| `id` | `int` | PK сообщения |
| `client_message_id` | `str\|null` | Клиентский ID (для secret v2) |
| `chat_id` | `int` | ID чата |
| `sender_id` | `int` | ID отправителя |
| `sender_username` | `str` | Username отправителя или `""` |
| `sender_display_name` | `str` | Отображаемое имя или `""` |
| `sender_avatar_url` | `str\|null` | `https://ni-os.ru/static/<path>` или `null` |
| `sender_badges` | `list[dict]` | До 2 видимых бейджей: `{id, name, icon, color, show_on_profile}` |
| `sender_status_emoji` | `dict\|null` | Только при активном Nios+: `{shortcode, url, media_type, is_animated, is_adaptive, width, height}` |
| `msg_type` | `str` | Значение `MessageType`: `"text"`, `"media"`, `"voice"`, `"circle"`, `"sticker"`, `"call_log"` и т.д. |
| `content` | `str\|null` | Расшифрованный текст; `null` для `is_e2ee=true` и удалённых; `"[decryption error]"` при сбое расшифровки |
| `is_e2ee` | `bool` | Флаг клиентского шифрования |
| `e2ee_content` | `str\|null` | Шифротекст клиента (только если `is_e2ee=true`) |
| `reply_to_id` | `int\|null` | ID сообщения, на которое ответ |
| `media_url` | `str\|null` | Для `is_e2ee` + `nios-stream:<digest>` → `https://ni-os.ru/v1/blobs/<digest>`; иначе `https://ni-os.ru/api/media/<media_path>` |
| `media_type` | `str\|null` | MIME-тип |
| `media_name` | `str\|null` | Имя файла |
| `media_size` | `int\|null` | Размер зашифрованного файла на диске |
| `media_duration` | `int\|float\|null` | Длительность медиа |
| `comments_count` | `int` | `msg.comments_count or 0` |
| `reactions` | `dict[str, int]` | Агрегация валидных нормализованных эмодзи → количество |
| `reply_markup` | `dict\|null` | JSON-объект inline-клавиатуры |
| `parse_mode` | `str\|null` | Режим парсинга |
| `system_event_type` | `str\|null` | Например, `"call"`, `"ai_mention"`, `"interactive_update"` |
| `system_event` | `dict\|null` | Распарсенный `system_event_json` |
| `is_deleted` | `bool` | Флаг удаления |
| `sticker` | `dict\|null` | При `msg_type == "sticker"`: `{id, set_id?, url, emoji, media_type, duration_seconds, width?, height?}` |
| `sent_at` | `str\|null` | ISO-8601 |
| `edited_at` | `str\|null` | ISO-8601 |
| `expires_at` | `str\|null` | ISO-8601 (auto-delete) |

> **Расхождение с legacy-тестом**: `test_ws_security.py:134-138` (который импортирует устаревший `app.ws_manager`) проверяет поля верхнего уровня `is_sticker` и `sticker_set_id`. В активном `server_core/app/services/utils.py:255-285` этих полей **нет** — вместо них используется `msg_type == "sticker"` и `sticker.set_id`.

### 4.2. Хелперы доступа в `chat_handler.py`

- `assert_admin(db, chat_id, user_id)` (`chat_handler.py:81-95`): вызывает `guard_topic(..., writing=False)`, требует `ChatMember` с `is_banned == False` и `role in (OWNER, ADMIN)`. Ошибка: `"Admin access required"`.
- `assert_member(db, chat_id, user_id)` (`chat_handler.py:98-111`): `guard_topic(..., writing=False)`, ошибка `"Not a member of this chat"`.
- `_require_member(db, chat_id, user_id)` (`chat_handler.py:114-125`): `guard_topic(..., writing=False)`, ошибка `"Not a member"`.
- `_can_send(db, chat_id, user_id)` (`chat_handler.py:128-154`): `guard_topic(..., writing=True)`, проверяет членство (`"Cannot post here (not member or banned)"`), авто-снимает истёкший `muted_until`, проверяет `is_muted` (`"Cannot post here while muted"`), `chat.is_banned` (`"Chat is banned by admins"`), в каналах разрешает писать только не-`MEMBER` (`"Only admins can post in channels"`).

### 4.3. Спецификация действий чатов и сообщений

#### `list_chats` (`chat_handler.py:196-360`)
- Запрос: `include_topics` (`bool`, опц., дефолт `false`). Если `false`, темы скрываются, а их `unread_count` и более свежий `last_message` агрегируются в родительскую группу.
- Использует request-local батч-загрузчик `load_chat_list` (`chat_list_snapshot.py:48-90`, чанки по 400 ID для обхода лимитов SQLite bind-переменных).
- Секретные чаты возвращаются даже при несовпадении `session.public_key` с привязанным ключом (с флагом `key_mismatch: true` и `partner_public_key` при валидном 32-байтовом X25519), но скрываются если `session.public_key` отсутствует (`chat_handler.py:224-243`).
- Для `direct` чатов при отсутствии аватара подставляется `"https://ni-os.ru/static/avatars/default.jpg"`, если разрешено privacy `profile_photos` и не заблокирован. Для `productivity_kind == 'saved'`: `name='Избранное'`, `avatar_url=null`, `partner_badges=[]`, `partner_status_emoji=null`.
- Поля каждого элемента ответа (`list[dict]`):
  `id`, `is_saved`, `topics_enabled`, `topic_parent_id`, `topic_closed`, `chat_type`, `name`, `username`, `avatar_url`, `invite_link`, `share_link`, `last_message`, `unread_count`, `members_count`, `partner_badges`, `partner_status_emoji`, `is_secret`, `pinned_message_id`, `has_active_space`, `ai_bot_enabled`, `partner_user_id`, `is_blocked_by_me`, `is_blocked_by_user`, `is_blocked`, плюс поля инбокса (`is_pinned`, `pinned_at`, `is_archived`, `notifications_muted`, `marked_unread`).
  Для `direct`: дополнительно `is_online`, `with_user_id`, `with_user` (`{id, username, display_name, avatar_url, is_online, is_blocked_by_me, is_blocked_by_user, is_blocked, [public_key, key_mismatch]}`).
  При несовпадении ключа: `key_mismatch: true`, `partner_public_key`.
- Сортировка (стабильная): сначала по `last_message.sent_at` desc, затем по `pinned_at` desc (`chat_handler.py:356-359`).

#### `open_direct` (`chat_handler.py:385-545`)
- Запрос: `username` (`str`), `user_id` / `target_user_id` (`int`), `is_secret` (`bool`, дефолт `false`), `target_public_key` (`str`, обязателен для `is_secret=true`).
- Ошибки: `"User not found"`, `"Cannot DM yourself"`, `"Direct messages are unavailable between these users"`, `"This user does not accept direct messages from you"`, `"Spam-blocked accounts cannot initiate DMs."`, `"Generate a public key on this device first (Settings -> Privacy)"`, `"Target device public_key is required for secret chats"`, `"Peer has no E2EE key yet. Ask them to open NiosMess and retry."`, либо ответ с перепривязкой `{"error": "Peer device key changed. Reopening the chat with the fresh key.", "peer_public_key": "<latest_valid_x25519>", "rebind": true}`.
- При создании нового обычного диалога с NiosAI вызывает `send_niosai_greeting`.
- Ответ: `{"chat_id": int, "chat_type": "direct", "is_secret": bool, "with_user": dict}`.

#### `create_group` (`chat_handler.py:548-634`)
- Запрос: `name` (`str`), `chat_type` (`"group"|"channel"`), `description` (`str|null`), `username` (`str|null`, автогенерируется `uuid4().hex[:12]`, разрешены `isalnum()` или `_-`), `comments_enabled` (`bool`, дефолт `true`), `is_private` (`bool`, дефолт `false`), `is_secret` (`bool`, дефолт `false` — **читается, но не записывается в `Chat`**, `chat_handler.py:556, 583-591`), `member_user_ids` (`list[int]`, только для `group`).
- Лимит публичных чатов проверяется по `plan_svc.user_limits(user)` (`public_groups_limit` / `public_channels_limit`: 110 / 220 с Nios+, `config.py:116-119`).
- Для канала с `comments_enabled=true` автоматически создаётся группа `"{name} — Comments"` (`comments_chat_id`).
- Ответ: `chat_id`, `name`, `username`, `is_private`, `invite_link`, `share_link`, `comments_chat_id`, `invited_user_ids`, `failed_user_ids`.
- Ошибки: `"Spam-blocked accounts cannot create public chats."`, `"group or channel only"`, `"Достигнут лимит публичных ..."`, `"Username may contain letters, digits, underscores, hyphens"`, `"Username/slug already taken"`.

#### `get_chat` (`chat_handler.py:637-710`)
- Запрос: `chat_id` (`int`). Требует `assert_member`.
- Ответ: `id`, `is_saved`, `topics_enabled`, `topic_parent_id`, `topic_closed`, `chat_type`, `name`, `username`, `description`, `avatar_url`, `members_count`, `comments_enabled`, `is_private`, `auto_delete_seconds`, `comments_chat_id`, `invite_link`, `share_link`, `unread_count`, `last_message`, `partner`, `pinned_message_id`, `pinned_message` (+ поля `direct`: `is_online`, `with_user_id`, `with_user`, `partner_user_id`, `is_blocked_by_me`, `is_blocked_by_user`, `is_blocked`).
- Для `saved` ссылки пустые `""`; для топика: `https://ni-os.ru/web/#/chat/{chat.id}`.

#### `get_members` (`chat_handler.py:713-737`)
- Запрос: `chat_id` (`int`). Требует `assert_member`.
- Ответ: список `{user_id, username, display_name, avatar_url, badges, status_emoji, role, is_muted, is_banned, is_online}`.

#### `update_chat` (`chat_handler.py:740-826`)
- Запрещено для топиков и `saved`: `ValueError('Управляйте участниками и настройками в основной группе')`.
- Для `direct`/`is_secret` проверяет `user.id in (user1_id, user2_id)`; иначе `assert_admin`.
- Опциональные поля: `name`, `description`, `comments_enabled`, `ai_bot_enabled` (`bool`), `is_private` (`bool`, генерирует/сбрасывает `invite_token`), `auto_delete_seconds` (`int` в `1..31536000` или `null`/`0`), `username`.
- Рассылает `chat_updated`.
- Ответ: `{"message": "Updated", "chat_id", "invite_link", "share_link", "is_private", "auto_delete_seconds", "ai_bot_enabled"}`.

#### `chat_avatar_upload` (`chat_handler.py:829-841`)
- Запрос: `chat_id` + параметры `save_public_media` (лимит `8 МБ`, `max_seconds=5`, `square=True`). Требует `assert_admin`.
- Ответ: `{"avatar_url": str}` или `{"error": str}`.

#### `invite_user` (`chat_handler.py:844-874`)
- Запрещено для топиков и `saved`. Требует `assert_admin`.
- Запрос: `chat_id`, `user_id` или `username`.
- Проверяет `target.spam_block`, `blocked_between`, `privacy_allows(..., "invites")`, отсутствие дубля.
- Ответ: `{"message": "User invited"}`.

#### `ban_member` (`chat_handler.py:877-898`)
- Запрещено для топиков и `saved`. Требует `assert_admin`.
- Запрос: `chat_id`, `user_id`, `ban` (`bool`, дефолт `true`), `reason` (`str`, обрезается до 512 символов).
- Нельзя модерировать `get_supportbot_id()`, `OWNER`, а `ADMIN` не может модерировать другого `ADMIN`.
- Ответ: `{"message": "User banned|unbanned from chat", "reason": str|null}`.

#### `mute_member` (`chat_handler.py:901-929`)
- Запрещено для топиков и `saved`. Требует `assert_admin`.
- Запрос: `chat_id`, `user_id`, `mute` (`bool`, дефолт `true`), `duration_seconds` (`int`, `1..31536000`), `reason` (до 512).
- Устанавливает `ChatMember.is_muted` (запрет писать), не путать с `notifications_muted` (тишина пушей).
- Ответ: `{"message": "User muted|unmuted", "muted_until": ISO|null, "reason": str|null}`.

#### `promote_member` (`chat_handler.py:932-949`)
- Запрещено для топиков и `saved`. Требует `assert_admin`.
- Запрос: `chat_id`, `user_id`, `role` (`"admin"|"member"`).
- Ответ: `{"message": "Role set to <role>"}`.

#### `leave_chat` (`chat_handler.py:952-964`)
- Запрещено для топиков и `saved`. Запрос: `chat_id`. Ответ: `{"message": "Left chat"}` или `{"error": "Not in this chat"}`.

#### `mark_read` (`chat_handler.py:967-997`)
- Запрос: `chat_id`. Требует `assert_member`.
- Сбрасывает `UnreadCounter`, снимает `member.marked_unread = False`, вызывает `mark_attachment_read`, пушит `chat_read` в чат и ставит FCM `type="chat_read"` на устройства пользователя.
- Ответ: `{"message": "Marked as read", "unread_count": 0}`.

#### `im_writing` / `typing` (`chat_handler.py:165-193`)
- Запрос: `chat_id` (`int`). Требует `assert_member`. Пушит `who_writing` всем участникам кроме автора (`skip_offline_fcm=True`).
- Ответ: `{"status": "sent"}`.

#### `send_message` и `interactive_update` (`chat_handler.py:1003-1315`)
- Rate limit: `120/мин` (фактически ограничено `deque(maxlen=100)`).
- Запрос:
  - `chat_id` (`int`, обяз.)
  - `content` (`str|null`)
  - `e2ee_content` (`str|null`)
  - `reply_to_id` (`int|null`)
  - `upload_id` (`str|null`) — ID завершённой чанковой загрузки
  - `reply_markup` (`dict|null`) — валидируется `validate_reply_markup`
  - `with_bot` (`bool|str|null`) — для детекта `@ai`
  - `client_message_id` (`str|null`) — перенаправляет в `secret_chat_v2.handle_secret_mutation` (`router.py:488-489`)
  - `interactive_update` (`bool`, принудительно `true` для `action="interactive_update"`).
- Правила безопасности:
  - В `saved`: требует `e2ee_content`.
  - В `is_secret`: `content` разрешён **только** если это JSON handshake `{"dh": str, "ed": str, "sig": str}` (`<= 4096` байт, `_secret_handshake_ok`, `chat_handler.py:363-382`). Иначе отказ.
  - В обычных чатах с `e2ee_content`: запрещён одновременный `content` или `reply_markup` (`"E2E_PLAINTEXT_NOT_ALLOWED"`), проверяется `ordinary_e2ee.validate` и `reserve_delivery`. При повторной доставке возвращается существующее сообщение (идемпотентность).
  - Если `ordinary_e2ee.required(...)` истинно, но `e2ee_content` нет → `"E2E_REQUIRED: Обновите NiosMess и подключите шифрование в настройках."`.
  - Для `interactive_update`: запрещён в `is_secret`, только `direct`/`group`, нужен целочисленный `reply_to_id`, без `upload_id`/`reply_markup`; в не-E2E формате должен содержать маркер `\n\u2063nios-interactive-v1:` с `{"kind": "update", "root": reply_to_id, "v": 1}`. Не инкрементирует `unread`, добавляет `(chat_id, reply_to_id)` в `db.info['interactive_changes']`.
  - Упоминание `@ai` (или любое сообщение в DM с NiosAI): максимум `settings.AI_MENTION_MAX_CHARS = 10000`, проверяется квота символов, ответ ставится в фон `queue_ai_reply`.
  - Вложение (`upload_id`): требует `up.received_chunks >= up.total_chunks`; для `ordinary_encrypted` перемещается без серверного перешифрования (`iv=None, tag=None`); иначе шифруется на диске `encrypt_file`. Для `voice`/`circle` в `direct` проверяется privacy `voice_messages`.
- После сохранения: инкрементирует unread, пушит `new_message` (`exclude_ws=sender_ws`), ставит FCM (`push_uids` без `muted_user_ids`; для `ordinary_encrypted` пытается вложить `e2ee_content` и `sender_ed`, если размер ≤ `MAX_FCM_DATA_BYTES`), уведомляет ботов в чате, запускает встроенных ботов (`BotCreator`, `AdminBot`, `SupportBot`) с задержкой `0.35s`.
- Ответ: сериализованное сообщение (`serialise_message`).

#### `history` (`chat_handler.py:1318-1350`)
- Запрос: `chat_id`, `page` (дефолт `1`), `page_size` (дефолт `1000`), `before_id` (опц. курсор `Message.id < before_id`).
- Требует `_require_member`. Исключает `system_event_type == 'interactive_update'` и истёкшие (`expires_at <= now`).
- Возвращает сообщения в хронологическом порядке (desc limit/offset + `reversed`).
- Ответ: `{"messages": list[dict], "total": int, "page": int, "page_size": int}`.

#### `message_replies` (`chat_handler.py:1353-1371`)
- Запрос: `chat_id` (`int > 0`), `message_id` (`int > 0`), `after_id` (`int >= 0`, дефолт `0`). Строгая проверка `type(v) is int`.
- Запрещено в `is_secret`. Возвращает `interactive_update` ответы (`limit 201`, страница 200).
- Ответ: `{"messages": list[dict], "has_more": bool, "next_cursor": int}`.

#### `edit_message` (`chat_handler.py:1374-1425`)
- Запрос: `chat_id`, `message_id`, `content`, `e2ee_content`, опц. `client_operation_id` (роутит в `handle_secret_mutation`).
- Только автор (`sender_id == user.id`), не удалённое сообщение.
- В `is_secret` или при `ordinary_e2ee.required` требует `e2ee_content` (запрещая `content`).
- Для `interactive_update` добавляет в `db.info['interactive_changes']`; иначе пушит `message_edited`.
- Ответ: сериализованное сообщение.

#### `delete_message` (`chat_handler.py:1428-1465`)
- Запрос: `chat_id`, `message_id`, опц. `client_operation_id` (роутит в `handle_secret_mutation`).
- Права: автор, либо автор исходного сообщения для ответа NiosAI (`msg.sender_id == get_niosai_id()`), либо участник с ролью не `MEMBER`.
- Если удаляется `pinned_message_id` — сбрасывает и пушит `message_unpinned`. Удаляет реакции, пушит `message_deleted`, удаляет файл с диска, удаляет строку `Message`.
- Ответ: `{"message": "Deleted"}`.

#### `react` (`chat_handler.py:1468-1531`)
- Запрос: `chat_id` (`int > 0`), `message_id` (`int > 0`), `emoji` (`str`).
- Валидация: `normalize_reaction` (алиасы `thumbs_up`→`👍`, `heart`→`❤️`, `fire`→`🔥`, `joy`→`😂`, `wow`→`😮`, `sad`→`😢`) и `is_valid_reaction` (`len <= 16`, запрет `< > & " ' \n \r \t \x00`, `utils.py:12-43`).
- Toggle-поведение: если реакция уже стоит — удаляет и возвращает `{"action": "removed", "emoji": emoji}`, иначе добавляет и возвращает `{"action": "added", "emoji": emoji}`. Пушит `message_reaction` (`exclude_user_id=user.id`).
- **Примечание**: `ALLOWED_MESSAGE_REACTIONS` объявлен в `utils.py:21-31`, но `is_valid_reaction` его фактически не проверяет (только длину и отсутствие спецсимволов).

#### `pin_message` / `unpin_message` (`chat_handler.py:1735-1829`)
- Для `direct` требуется `assert_member`; для остальных — `assert_admin`.
- `pin_message`: `chat_id`, `message_id` → пушит `message_pinned`, ответ `{"status": "pinned", "chat_id", "message_id", "message"}`.
- `unpin_message`: `chat_id` → пушит `message_unpinned`, ответ `{"status": "unpinned", "chat_id"}`.

#### `search` (`chat_handler.py:1534-1665`)
- Запрос: `q` (`str`). Если `strip()` пустой → `{"users": [], "chats": [], "messages": [], "posts": []}`.
- Ищет:
  - `users`: до 20 активных незабаненных по `username`/`display_name` (`ilike`).
  - `chats`: до 30 не-`direct` незабаненных чатов, скрывая приватные (если не участник) и недоступные топики (`accessible_chat_ids`).
  - `posts`: до 20 постов по `content`/`ai_tags_json` от активных не-ботов.
  - `messages`: просматривает до 500 последних зашифрованных сервером (`encrypted_content != None`, не `interactive_update`) сообщений в доступных чатах, расшифровывает в памяти и возвращает до 20 совпадений. E2EE-сообщения сервером не ищутся.

#### `get_invite_info` / `join_chat` (`chat_handler.py:1668-1732`)
- Запрос: `slug` (`str`, для публичных) или `invite_token` (`str`, для приватных).
- `get_invite_info` (auth не требуется): возвращает `{name, chat_type, description, avatar_url, members_count, slug, is_private}`.
- `join_chat` (auth обязателен, проверка `user.spam_block`): добавляет в чат и в `comments_chat_id` (если есть). Ответ: `{message, chat_id, name, invite_link, share_link}` (или `{"message": "Already a member", "chat_id": int}`).

---

## 5. Состояние инбокса (`chat_inbox_state.py`)

`ACTIONS = {'set_chat_state'}` (`server_core/app/services/chat_inbox_state.py:15`).

- Константы: `MAX_PINNED = 10`, `MAX_BATCH = 100`, `FLAGS = ('pinned', 'archived', 'muted', 'unread')`.
- Поля состояния на `ChatMember` (`state_of`, строки 23-33): `is_pinned` (`bool`), `pinned_at` (`ISO|null`), `is_archived` (`bool`), `notifications_muted` (`bool`), `marked_unread` (`bool`).
- **Важно**: `notifications_muted` — личный флаг тишины пушей; `ChatMember.is_muted` — бан на отправку сообщений от админа.
- Топик наследует `notifications_muted` родительской группы (`muted_user_ids`, строки 36-43).
- При новом сообщении `unarchive_on_message` (`chat_inbox_state.py:46-57`) автоматически вытаскивает чат (или родительскую группу топика) из архива для всех участников кроме отправителя, **если `notifications_muted == False`**. Чат с `is_archived=True` и `notifications_muted=True` остаётся в архиве.
- Запрос `set_chat_state`:
  - `chat_id` (`int > 0`) **или** `chat_ids` (`list[int]`, `1..100`). Строгая проверка `type(v) is int`.
  - Один или несколько булевых флагов из `pinned`, `archived`, `muted`, `unread`. Запрещены неизвестные ключи? Проверка читает только флаги из `FLAGS` (`_changes`, строки 71-77), но `test_chat_inbox_state.py` проверяет, что `{"chat_id": 1, "unknown": True}` отклоняется, т.к. `changes` пуст!
  - `pinned: true` и `archived: true` одновременно запрещены (`'Чат нельзя закрепить и убрать в архив одновременно'`).
  - `pinned: true` снимает `is_archived`; `archived: true` снимает `pinned_at`.
  - Для батч-закрепления первому чату списка даётся наибольший `pinned_at` (`now + timedelta(microseconds=len(fresh)-index)`), поэтому он оказывается сверху.
  - Запрещено для топиков (`topic_parent_id`) и `saved` (`'Для этого чата состояние не настраивается'`).
- Ответ: `{"chats": [{"chat_id": int, "is_pinned": bool, "pinned_at": str|null, "is_archived": bool, "notifications_muted": bool, "marked_unread": bool}, ...]}`.
- Ставит `db.info['inbox_state_changed'] = (user.id, result)` для рассылки `chat_state_changed` остальным устройствам пользователя.

---

## 6. Продуктивность: Избранное, папки, топики и отложенные сообщения (`chat_productivity.py`)

`ACTIONS` (`server_core/app/services/chat_productivity.py:13-15`):
`open_saved_messages`, `list_chat_folders`, `save_chat_folder`, `delete_chat_folder`, `list_group_topics`, `create_group_topic`, `update_group_topic`, `schedule_chat_message`, `list_scheduled_messages`, `update_scheduled_message`, `cancel_scheduled_message`.

Для всех действий запрещены неактивные/забаненные/замороженные пользователи и боты (`'Действие недоступно'`).

### 6.1. Схема БД и триггеры (`chat_productivity.py:44-80`)
- Колонки в `chats`: `productivity_kind TEXT`, `topic_parent_id INTEGER REFERENCES chats(id)`, `topic_closed BOOLEAN NOT NULL DEFAULT 0`, `topics_enabled BOOLEAN NOT NULL DEFAULT 0`.
- Индексы: `uq_saved_owner` (`UNIQUE` на `user1_id` где `productivity_kind='saved'`), `ix_topics_parent`.
- Таблицы:
  - `chat_folders(id TEXT PK, user_id, title, rules_json, position, version, updated_at)`
  - `scheduled_chat_jobs(id TEXT PK, user_id, chat_id, kind, due_at, state, ciphertext, iv, tag, source_chat_id, source_message_id, message_id, created_at, error, attempts)`
  - `chat_topic_operations(id TEXT PK, user_id, parent_id, topic_id)` — идемпотентность создания топиков.
- Триггеры SQLite: `topic_member_insert`, `topic_member_update`, `topic_member_delete` автоматически зеркалируют состав/роли/баны/муты основной группы во все её топики; `productivity_chat_delete` и `productivity_user_delete` подчищают задания, папки и операции.

### 6.2. Действия
- **`open_saved_messages`**: идемпотентно создаёт `Chat(chat_type=DIRECT, productivity_kind='saved', user1_id=user.id, user2_id=user.id, is_private=True, is_secret=False, ai_bot_enabled=False)` и возвращает результат `handle_get_chat`.
- **`list_chat_folders`**: возвращает `{"folders": [{id, title, rules, position, version}, ...]}`.
- **`save_chat_folder`**:
  - `id` (UUID), `title` (1..40 графем/символов по `text_length`), `rules` (`{chat_ids: list[int] (<=500), types: list["direct"|"group"|"channel"|"bot"] (<=4), unread_only: bool}`), `position` (`int 0..1000`, дефолт `0`), `version` (оптимистическая блокировка при обновлении).
  - Лимит: 30 папок на пользователя.
- **`delete_chat_folder`**: `id` (UUID) → возвращает актуальный `list_chat_folders`.
- **`list_group_topics`**: `chat_id` (группа или её топик) → `{"chat_id": root_id, "enabled": bool, "can_manage": bool, "topics": [{id, title, closed, unread_count}, ...]}`. Первым идёт сама группа с заголовком `"Общее"`.
- **`create_group_topic`**: требует admin основной группы; `id` (UUID, идемпотентность), `chat_id`, `title` (1..80). Лимит: 100 топиков. Включает `topics_enabled=True`, копирует участников, ставит `db.info['productivity_topic_chat'] = chat.id`.
- **`update_group_topic`**: требует admin; `chat_id`, `topic_id`, опц. `title` (1..80), `closed` (`bool`).
- **`list_scheduled_messages`**: опц. `chat_id` → до 200 заданий в состоянии `'pending'` или `'failed'`: `{jobs: [{id, chat_id, kind, due_at, state, error, payload, source_chat_id, source_message_id}, ...]}`.
- **`schedule_chat_message`**:
  - `id` (UUID, идемпотентность), `due_at` (ISO-8601 с tz, от `+5 сек` до `+366 дней`), `kind` (`"message"|"reminder"`, дефолт `"message"`), `payload` (только ключи `chat_id`, `content`, `e2ee_content`, `reply_to_id`).
  - Запрещено в `is_secret`. Для `reminder` нужны `source_chat_id`, `source_message_id`, а целевым чатом должно быть своё `saved`.
  - Для `saved` или E2E-чата обязателен `e2ee_content`; иначе `content` длиной 1..10000. JSON-размер `<= 200000`.
  - Лимит: 200 активных (`pending`/`failed`) заданий на пользователя. Тело шифруется `encrypt_text`.
- **`update_scheduled_message`**: `id` (UUID), `due_at` → переводит в `pending`, сбрасывает `error`.
- **`cancel_scheduled_message`**: `id` (UUID) → удаляет задание.
- **Фоновый воркер `worker()`**: каждые 2 секунды вызывает `process_due(..., limit=20)` с `BEGIN IMMEDIATE`, отправляет через `handle_send_message(..., trusted_scheduled=True)`, очищает шифротекст после отправки, удаляет отправленные метаданные старше 7 дней.

---

## 7. Зашифрованные черновики (`encrypted_drafts.py`)

Вызываются через `ordinary_e2ee` (`op: "draft_get"` / запись). Требует активную `own` E2E-идентичность (`'E2E_RESTORE_REQUIRED'`).
- Лимиты: `MAX_DRAFTS = 500`, `MAX_PACKET_BYTES = 32768` (`28 <= len(raw) <= 32768`, base64 `maximum=45000`).
- **`draft_get`**: `set(payload) == {'op'}` → `{"drafts": [{chat_id, epoch, revision, packet}, ...]}` (только незабаненные, не-секретные чаты пользователя).
- **Сохранение черновика**: `set(payload) == {'op', 'chat_id', 'epoch', 'revision', 'packet'}`.
  - `epoch` должен совпадать с `own.epoch` (`'DRAFT_IDENTITY_CHANGED'`).
  - При `revision == 0` вставляет с `revision=1` (`on_conflict_do_nothing`). При `revision > 0` обновляет с проверкой `WHERE revision == revision` (`revision = revision + 1`).
  - Ответ: `{"revision": revision + 1}`.
  - Ошибки: `'DRAFT_INVALID_REQUEST'`, `'DRAFT_IDENTITY_CHANGED'`, `'DRAFT_INVALID_PACKET'`, `'DRAFT_CHAT_UNAVAILABLE'`, `'DRAFT_LIMIT_REACHED'`, `'DRAFT_REVISION_CONFLICT'`.

---

## 8. Веб-поиск и протокол поиска для ИИ (`search_svc.py`, `text_search_tools.py`)

- `search_svc.py`: внутренний сервис, используемый `@ai`-ботом.
  - `google_search(query, num=5)`: Google Custom Search JSON API (`timeout=8.0`, `query[:512]`, `1 <= num <= 10`).
  - `_ddg_search(query, num)`: fallback через `https://html.duckduckgo.com/html/` с парсингом `uddg`.
  - `web_search(query, num=5)`: Google CSE, при пустом ответе/неконфигурации — DuckDuckGo.
- `text_search_tools.py`: текстовый протокол команд от модели (regex `\s*<(search|niosgram)>([^<>]{1,200})</\1>\s*`):
  - `<search>...</search>` → `run_tool('web_search', ...)` (таймаут 25с, обрезка до 10000 символов).
  - `<niosgram>...</niosgram>` → `feed_post_search.search_posts` (таймаут 15с, до 5 постов, обрезка до 16000 символов).

---

## 9. Чанковая загрузка/скачивание медиа, стикеры и кастомные эмодзи (`media_handler.py`, `custom_emojis.py`)

### 9.1. Чанковая загрузка и скачивание файлов

Константы (`server_core/app/config.py:107-112`):
- `CHUNK_SIZE = 262144` (256 КБ)
- `FILE_SIZE_LIMIT = 31457280` (30 МБ)
- `FILE_SIZE_LIMIT_PLUS = 104857600` (100 МБ)
- `MEDIA_LIMIT_OVERRIDES = {"hello_sanlsan": 524288000}` (500 МБ)

1. **`init_upload`** (`media_handler.py:45-88`):
   - Запрос: `filename` (`str`), `total_chunks` (`int > 0`), `file_size` (`int > 0`, `<= max_file_size`), `media_subtype` (`"media"|"voice"|"circle"`, дефолт `"media"`).
   - Проверка `total_chunks <= ceil(file_size / CHUNK_SIZE) + 1`.
   - **Мелкая особенность**: в строке 68 условие `subdir = media_subtype if media_subtype in ("voice", "circles") else "media"` — для `"circle"` (в единственном числе) файл сохраняется в `media/`.
   - Ответ: `{"upload_id": "<hex32>", "chunk_size": 262144}`.
2. **`upload_chunk`** (`media_handler.py:91-127`):
   - Запрос: `upload_id`, `chunk_index` (`int`), `chunk_base64` (`str`).
   - Пишет по смещению `chunk_index * CHUNK_SIZE`. При превышении `up.max_bytes` удаляет временный файл и запись `MediaUploadChunk`.
   - Ответ: `{"upload_id", "chunk_index", "received", "total", "complete"}`.
3. **`get_file`** (`media_handler.py:130-179`):
   - Запрос: `file_path` (`str`). Защита от path traversal (`full_path.startswith(base_dir + os.sep)`).
   - Проверяет доступность через `Message.media_path`, `available_message_clause()`, членство пользователя в чате (`is_banned == False`).
   - Если файл не `is_e2ee` и есть `media_iv`/`media_tag` — расшифровывает на сервере (`decrypt_file_to_bytes`).
   - Ответ: `{"file_path", "filename", "mime_type", "is_e2ee", "data_base64"}`.

### 9.2. Стикеры (`media_handler.py:182-360, 626-694`)

- **`create_sticker_set`**: `name` (`[a-z0-9_]{3,64}`), `title` (1..128), `is_public` (`bool`, дефолт `true`). Автоматически сохраняет в `UserStickerSet`. Ответ: `{id, name, title, is_public}`.
- **`add_sticker`**: `set_id` (владелец), `emoji` (до 32 символов) + параметры `save_public_media` (лимит `25 МБ`, для фото `5 МБ`, `max_seconds=10`, `max_dimension=2048`). Ответ: `{id, set_id, url, media_type, duration_seconds, width, height}`.
- **`save_sticker_set`**: `set_id` (только `is_public == True`) → `{"saved": true, "set_id": int}`.
- **`remove_sticker_set`**: `set_id`, `delete_permanently` (`bool`). Для владельца с `delete_permanently=true` удаляет набор и файлы → `{"deleted": true, "set_id": int}`; иначе открепляет → `{"saved": false, "set_id": int}`.
- **`delete_sticker`**: `sticker_id` (владелец) → `{"deleted": true, "sticker_id": int}`.
- **`list_sticker_sets`**: возвращает сохранённые наборы `{"sets": [{id, name, title, is_public, stickers: [{id, url, emoji, media_type, duration_seconds, width, height, file_size}]}, ...]}`.
- **`get_sticker_set`**: `set_id` или `sticker_id` (приватный доступен владельцу или сохранившему). Ответ включает `is_saved`, `is_owner`, `share_url: "https://ni-os.ru/stickers/{id}"`, `stickers`.
- **`send_sticker`**: `chat_id`, `sticker_id`. Проверяет `_can_send`, запрещает при `ordinary_e2ee.required` (`'E2E_REQUIRED: Обновите приложение для отправки защищённых стикеров.'`) и в `is_secret` (`"SECRET_CIPHERTEXT_REQUIRED"`). Создаёт `Message(msg_type=STICKER)`, пушит `new_message`, возвращает сериализованное сообщение + объект `sticker`.

### 9.3. Кастомные эмодзи (`media_handler.py:366-623`, `custom_emojis.py`)

Константы (`config.py:111-115`):
- `CUSTOM_EMOJI_MAX_BYTES = 524288` (512 КБ)
- `CUSTOM_EMOJI_MAX_SECONDS = 8`
- `EMOJI_PACKS_LIMIT = 50` (с Nios+ `100`). Официальные наборы (`is_official == True`) доступны всем и не считаются в лимит.

- **`create_emoji_set`**: `name` (`[a-z0-9_]{3,64}`), `title` (1..128), `is_public` (дефолт `true`). Проверяет `emoji_packs_limit`. Ответ: `{id, name, title, is_public}`.
- **`add_custom_emoji`**: `set_id` (владелец), `shortcode` (`[a-z0-9_]{2,64}`, глобально уникален), `width`, `height` (пропорции до 2:1), `filename`, `data_base64`, `is_adaptive` (`bool`).
  - Форматы: `png`, `webp`, `gif` (через Pillow `validate_image`: до `2048×2048`, до `300` кадров, анимация `<= 8s`), `mp4`, `webm` (через `save_public_media`, `require_video=True`), `svg` (белый список тегов, запрещены `<!`, `javascript:`, `https?:`, `data:`, `file:`, `on*`, внешние `href`/`url()`, всегда `is_adaptive=True`).
  - Ответ: `{id, set_id, shortcode, url, media_type, is_animated, is_adaptive, duration_seconds, width, height}`.
- **`save_emoji_set`**: `set_id` (публичный, проверяет лимит) → `{"saved": true, "set_id": int}`.
- **`remove_emoji_set`**: `set_id`, `delete_permanently` (`bool`).
- **`delete_custom_emoji`**: `emoji_id` (владелец) → `{"deleted": true, "emoji_id": int}`.
- **`list_emoji_sets`**: возвращает официальные + сохранённые наборы `{"sets": [{id, name, title, owner_id, is_public, is_official, emojis: [...]}, ...]}`.
- **`resolve_custom_emojis`** (`custom_emojis.py:76-83`): `shortcodes` (`list[str]`, `<= 100`, каждый `[a-z0-9_]{2,64}`) → `{"emojis": [...]}` (доступные публичные, официальные, свои или сохранённые).
- **`get_emoji_set`** (`custom_emojis.py:86-97`): `name` (`[a-z0-9_]{3,64}`) → `{"set": {id, name, title, owner_id, is_public, is_official, emojis: [...]}}`.

---

## 10. Звонки (`call_handler.py`)

### 10.1. Токены доступа и ICE/TURN

- **`_call_access_token`** (`call_handler.py:55-69`):
  - Требует `settings.CALLS_SIGNING_SECRET`.
  - Формат: `<base64url(claims) без '='>.<hex HMAC-SHA256>`.
  - Поля `claims`: `user_id`, `name`, `room_id`, `tester` (`bool`), `video` (`bool`), `max_height` (`720` для `Calls Tester`, иначе `480`), `max_duration` (`0` для тестера, иначе `1800`), `exp` (`now + 300s`).
- **`_call_ice_servers`** (`call_handler.py:72-80`):
  - Всегда возвращает STUN: `["stun:c.ni-os.ru:3478", "stun:stun.l.google.com:19302"]`.
  - При заданном `settings.TURN_SHARED_SECRET` добавляет TURN (HMAC-SHA1, coturn REST-формат):
    - `urls`: `settings.TURN_URLS.split(",")` (дефолт: `turn:c.ni-os.ru:3478?transport=udp`, `turn:c.ni-os.ru:3478?transport=tcp`).
    - `username`: `"{int(now) + 3600}:{user.id}"`.
    - `credential`: `base64(HMAC-SHA1(TURN_SHARED_SECRET, username))`.
- `signal_url`: `settings.CALLS_SIGNAL_URL` (дефолт `"wss://c.ni-os.ru/signal"`).
- Таймаут дозвона: `CALL_RINGING_TIMEOUT_SECONDS = 60` (`connection_manager.py:60`). По истечении `_call_timeout_worker` завершает звонок с `was_missed=True`.

### 10.2. Современный сигналинг

In-memory состояние хранится в `active_calls[room_id]` (не переживает рестарт процесса). Защита от гонок при старте: `_pending_start_rooms`, `_pending_start_users`.

- **`start_call`** (`call_handler.py:173-325`):
  - Запрос: `chat_id` (`int`), `room_id` (`str`, строго `[a-fA-F0-9]{32}`), `is_video` (`bool`, дефолт `false`).
  - Проверки: не бот, свободная комната, пользователь не в другом звонке, `_can_send`, `blocked_between`, `privacy_allows(..., "calls")`, наличие живых собеседников (не-ботов).
  - Создаёт `Message(msg_type=CALL_LOG, system_event_type="call", system_event_json={"status": "ringing", ...})`, **коммитит до уведомления** (чтобы собеседник увидел сообщение в своей транзакции SQLite).
  - Пушит `new_message` + `new_call` (`exclude_user_id=user.id`) и ставит FCM `type="incoming_call"` (`expires_at = now + 60s`).
  - Ответ: `{status: "ringing", room_id, message_id, message, call_access_token, signal_url, max_video_height, max_duration_seconds, ice_servers}`.
- **`join_call`** (`call_handler.py:328-454`):
  - Запрос: `chat_id`, `room_id`, `message_id`. Проверяет `_require_member` и совпадение с `active_calls[room_id]`.
  - Отменяет FCM-уведомление о входящем (`queue_call_cancellation`), отменяет timeout-таймер, переводит в `"active"`, обновляет call-log сообщение, пушит `edit_message` и `call_joined` (`exclude_user_id=user.id`).
  - Ответ: `{status: "active", message, call_access_token, signal_url, max_video_height, max_duration_seconds, ice_servers}`.
- **`decline_call`** (`call_handler.py:457-469`):
  - Запрос: `chat_id`, `room_id`. Проверяет совпадение `chat_id` и `_require_member`. Вызывает `_finish_call(..., was_missed=True, duration=0)`. Ответ: `{"status": "declined"}` (или `{"status": "ended"}`, если звонка уже нет).
- **`end_call`** (`call_handler.py:472-494`):
  - Запрос: `chat_id`, `room_id`, `message_id`, `duration` (дефолт `0`), `was_missed` (дефолт `false`). Проверяет `chat_id` и `message_id` против `active_calls[room_id]`, `_require_member`. Вызывает `_finish_call`, пушит `edit_message` и `end_call`. Ответ: `{"status": "ended"}`.

### 10.3. Legacy-звонки (БД-таблицы `Call`, `CallParticipant`)

- **`initiate_call`** (`call_handler.py:511-528`): `chat_id`, `is_video` (дефолт `false`) → `{call_id, chat_id, status: "ringing", call_type}`.
- **`answer_call`** (`call_handler.py:531-550`): `call_id`, `accept` (`bool`) → `{call_id, status: "active"|"declined"}`.
- **`get_call`** (`call_handler.py:579-602`): `call_id` → `{call_id, chat_id, initiator_id, is_video, status, started_at, ended_at, duration_seconds, participants: [{user_id, joined_at}]}`.
- **`end_call_legacy`** (`call_handler.py:553-576`): `call_id` → `{call_id, status: "missed"|"ended", duration_seconds}`.

---

## 11. Spaces (`space_handler.py`)

> **Важно**: хендлеры `handle_join_space`, `handle_leave_space`, `handle_space_signal` реализованы в `server_core/app/ws/handlers/space_handler.py` и импортированы в `server_core/app/ws/router.py:82`, но **НЕ подключены** в диспетчер `ws_endpoint`. В текущей версии сервера отправка этих `action` возвращает `{"error": "Unknown action"}`.

Описанный в `space_handler.py` контракт (для полноты спецификации):
- In-memory состояние: `spaces_state[chat_id] = set[int]` (`user_id`), синхронизирует флаг БД `Chat.has_active_space`.
- `join_space` (`space_handler.py:36-71`): `chat_id` → проверяет членство, добавляет в `spaces_state`, пушит `space_signal` (`type="peer_joined"`) и `space_update`, возвращает `{"chat_id", "peers": [{user_id, name}]}`.
- `leave_space` (`space_handler.py:74-99`): `chat_id` → удаляет из `spaces_state`, пушит `space_signal` (`type="peer_left"`) и `space_update`, возвращает `{"status": "left"}`.
- `space_signal` (`space_handler.py:102-122`): `chat_id`, `target_id` (+ произвольные поля WebRTC-сигнала) → проверяет присутствие обоих в комнате, форвардит `space_signal` с добавленным `from_id`.

---

## 12. Статус `app/ws_manager.py` (LEGACY)

`server_core/app/ws_manager.py` — **устаревший монолитный модуль, не используемый в рабочем сервере**:
- `server_core/app/main.py:27` импортирует `ws_endpoint` из `app.ws.router`.
- Поиск `ws_manager` по всему `server_core/**/*.py` показывает отсутствие рабочих импортов — модуль встречается только в комментариях (`main.py:1264`, `bot_svc.py:479`) и в тестах `tests/test_ws_security.py:86`.
- В `tests/test_secret_chat_hardening.py:4` прямо указано, что `app.ws_manager` — legacy.
- Новые клиенты должны ориентироваться исключительно на `server_core/app/ws/`.

---

## 13. Контракты безопасности и верификация по тестам

### `tests/test_chat_inbox_state.py`
- Закрепление/открепление меняют только строку `ChatMember` самого пользователя (`test_pin_and_unpin_touch_only_own_membership`).
- Лимит `MAX_PINNED = 10` считает только новые закрепления; повторное закрепление уже закреплённого чата сохраняет его позицию (`test_pin_limit_counts_only_new_pins`).
- При батч-закреплении первый чат запроса получает наибольший `pinned_at` (`test_batch_pin_puts_first_chat_of_request_on_top`).
- `pinned` и `archived` взаимоисключающи (`test_pin_and_archive_exclude_each_other`).
- Некорректные типы (`"1"`, `True`, `0`, пустой список, >100 элементов, неизвестные ключи) отвергаются атомарно (`test_malformed_request_is_rejected`).
- Один недоступный чат, топик или `saved` в батче отвергает весь батч (`test_chat_without_access_rejects_whole_batch`, `test_topics_and_saved_chat_have_no_inbox_state`).
- `muted` не затрагивает админский `is_muted`, наследуется топиками (`test_mute_silences_the_chat_and_its_topics_for_that_member_only`).
- `handle_mark_read` сбрасывает `marked_unread` (`test_mark_read_takes_back_manual_unread`).
- Новое сообщение (в т.ч. в топике) возвращает чат из архива, только если он не замьючен (`test_new_message_returns_chat_from_archive_unless_muted`, `test_message_in_topic_returns_its_group_from_archive`).
- `dispatch` кладёт событие в `db.info['inbox_state_changed']` только при успехе (`test_dispatch_queues_event_for_other_devices`).

### `tests/test_ws_security.py`
> Внимание: файл тестирует legacy `app.ws_manager`, а не модульный `app.ws`.
- `erase_secret` требует точного совпадения `public_key` с активной сессией и идемпотентен.
- `world_save` / `world_load` привязаны к `user.id` и пишут файлы атомарно (без `*.tmp`).
- Реакции проходят валидацию против XSS и привязку `message_id` к `chat_id`.
- `callback_query` проверяет членство и наличие `callback_data` на конкретном сообщении.
- `report` проверяет членство и авторство сообщений, не замораживает аккаунт автоматически.
- Смена `username` сохраняет `user.id` и отклоняет коллизии с именами ботов.
- Региональная блокировка возвращает `4403` и отправляет ровно одно событие в NiosID.
- Токены ботов хранятся в виде 64-символьного хэша, ротация отзывает старый токен.
