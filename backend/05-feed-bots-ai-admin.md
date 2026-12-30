# 05. NiosGram (Лента), Боты и Миры, AI-платформа, Админка и Модерация

Документация составлена напрямую по исходному коду `server_core/` для переписывания клиентского приложения с нуля. Все пути к файлам указаны относительно корня репозитория (`server_core/...:line`), все идентификаторы, WS `action`, ключи JSON, имена таблиц/колонок SQL, значения enum и тексты ошибок приведены дословно.

> Маршрутизация всех WS `action` описана по `server_core/app/ws/router.py:602-760`. Общее правило коммита/отката в `router.py:752-759`: если обработчик вернул `dict` с ключом `"error"`, транзакция откатывается (`db.rollback()`) и `db.info.clear()`; иначе выполняется `db.commit()`, `after_commit(db)` и `flush_notification_pushes(db)`.

---

## 1. NiosGram / Лента

Исходные файлы:
- `server_core/app/ws/handlers/post_handler.py`
- `server_core/app/services/feed_comments.py`
- `server_core/app/services/feed_polls.py`
- `server_core/app/services/feed_post_search.py`
- `server_core/app/services/feed_ai_cache.py`
- `server_core/app/ws/router.py:602-648`

### 1.1. Сводная таблица WS-действий ленты

Все действия требуют авторизованного пользователя (`if not user: raise ValueError("Unauthorized")`).

| `action` | Обработчик | Назначение |
|---|---|---|
| `create_post` | `post_handler.handle_create_post` (`router.py:602-604`) | Создать пост (текст, до 5 фото или 1 видео, опциональный опрос/викторина) |
| `get_feed` | `post_handler.handle_get_feed` (`router.py:617-619`) | Получить ранжированную ленту NiosGram (страница по 15 постов) |
| `get_feed_post` | inline в `router.py:609-616` | Получить один пост по `post_id` в формате ленты |
| `edit_post` | `post_handler.handle_edit_post` (`router.py:637-639`) | Изменить текст своего поста и пересчитать AI-теги |
| `delete_post` | `post_handler.handle_delete_post` (`router.py:640-642`) | Удалить свой пост, реакции, комментарии и медиафайлы |
| `react_post` | `post_handler.handle_react_post` (`router.py:620-622`) | Поставить/сменить/снять лайк или дизлайк |
| `vote_feed_poll` | `feed_polls.vote` (`router.py:605-608`) | Проголосовать в анонимном опросе или викторине |
| `comment_post` | `post_handler.handle_comment_post` → `feed_comments.create_comment` (`router.py:623-625`) | Создать комментарий к посту NiosGram |
| `get_post_comments` | `post_handler.handle_get_post_comments` → `feed_comments.get_comments` (`router.py:634-636`) | Получить комментарии к посту NiosGram |
| `post_comment` | `post_handler.handle_post_comment` → `feed_comments.create_channel_comment` (`router.py:643-645`) | Создать комментарий к посту канала (через привязанный `comments_chat_id`) |
| `get_comments` | `post_handler.handle_get_comments` → `feed_comments.get_channel_comments` (`router.py:646-648`) | Получить комментарии к посту канала |
| `edit_post_comment` | `feed_comments.mutate_comment` (`router.py:626-629`) | Редактировать свой комментарий (в ленте или канале) |
| `delete_post_comment` | `feed_comments.mutate_comment` (`router.py:626-629`) | Мягко удалить свой комментарий (в ленте или канале) |
| `react_post_comment` | `feed_comments.mutate_comment` (`router.py:626-629`) | Поставить/сменить/снять реакцию на комментарий (в ленте или канале) |
| `report_ai_comment_quality` | `feed_comments.report_ai_quality` (`router.py:630-633`) | Пожаловаться на качество ответа `@niosai` (создаёт `SupportTicket` с `ticket_type='ai_quality'`) |

### 1.2. Push-событие изменений комментариев и опросов

- Событие: `{"action": "feed_comment_changed", "payload": {"channel_id": int, "post_id": int}}` (`feed_comments.py:60-61`).
- Подписка (`watch`, `feed_comments.py:30-37`): вызывается автоматически внутри `get_comments` (с `channel_id=0`) и `get_channel_comments` (с `channel_id=channel.id`).
- TTL подписки в памяти процесса: `90` секунд (`now - stamp < 90`).
- Максимум отслеживаемых пар `(channel_id, post_id)`: `4096`.
- Для канальных постов перед отправкой проверяется `ChatMember` с `is_banned == False` (`feed_comments.py:55-58`).
- Триггер `changed(db, channel_id, post_id)` срабатывает после коммита (`@event.listens_for(Session, 'after_commit')`, `feed_comments.py:345-351`) при создании/редактировании/удалении/реакции на комментарий, публикации ответа NiosAI и голосовании в опросе (`feed_polls.py:123`).

### 1.3. Формат поста в ответах (`_format_posts_for_feed`)

`server_core/app/ws/handlers/post_handler.py:104-149`.

Ответ `get_feed` и `get_feed_post`:
```json
{
  "posts": [
    {
      "id": 123,
      "content": "Текст поста",
      "poll": null,
      "media_url": "https://.../uploads/posts/...",
      "media": [
        {
          "path": "posts/1_abc.jpg",
          "type": "image",
          "size": 12345,
          "duration_seconds": null,
          "url": "https://.../uploads/posts/1_abc.jpg"
        }
      ],
      "likes": 5,
      "dislikes": 0,
      "comments_count": 2,
      "created_at": "2026-10-01T12:00:00",
      "my_reaction": "like",
      "author": {
        "id": 1,
        "username": "alice",
        "display_name": "Alice",
        "avatar_url": "https://.../...",
        "badges": [],
        "status_emoji": "nios_check",
        "is_followed": true
      }
    }
  ],
  "page": 1,
  "limit": 15
}
```

Примечания к полям:
- `my_reaction`: `"like"`, `"dislike"` или `null` (`post_handler.py:118`).
- `author`: `null`, если автор не найден; `display_name` в `_format_posts_for_feed` возвращается как есть (`author.display_name`, без fallback на `username`).
- `media`: массив объектов из `Post.media_json`, отфильтрованных по `isinstance(item, dict) and item.get("path")`, с добавленным полем `"url": static_url(item.get("path"))`. Для видео `type: "video"` и `duration_seconds: float`, для изображений `type: "image"` и `duration_seconds: null` (`post_handler.py:201-206`).
- `poll`: результат `feed_polls.payload(db, p, user.id)` или `null` (см. раздел 1.6).
- `get_feed_post` возвращает ту же обёртку с `page=1`, `limit=1` и пустым `followed_ids=set()` (`router.py:616`), поэтому `author.is_followed` в ответе `get_feed_post` всегда `false`.

### 1.4. Создание, редактирование, удаление и реакции на посты

#### `create_post` (`post_handler.py:152-227`)
Запрос:
- `content`: `str`, по умолчанию `""`.
- `upload_ids`: `list[str]` (необязательно). Если не передан (`None`), берётся `[payload.get("upload_id")]` при наличии `upload_id`.
- `media_durations`: `list[int|float]` (необязательно) — длительности по индексу в `upload_ids`.
- `duration_seconds`: `int|float` (необязательно) — fallback для видео.
- `poll`: `dict | None` — валидируется через `feed_polls.validate(...)` (при невалидном опросе бросается `ValueError`).

Проверки и лимиты:
- Запрещено ботам: `if user.is_bot` → `{"error": "Bots do not have NiosGram profiles"}`.
- Медиа: максимум `5` уникальных `upload_id` (`{"error": "A post supports one video or up to five photos"}`).
- Каждая сессия `MediaUploadChunk` должна принадлежать `user.id` (`{"error": "Upload session not found"}`) и быть завершена (`received_chunks >= total_chunks`, иначе `{"error": "Upload incomplete (X/Y chunks)"}`).
- Видео (`ext in {"mp4", "webm", "mov"}`): только 1 файл, нельзя смешивать с фото (`{"error": "A video cannot be combined with other post media"}`); длительность `0 < duration <= 10` (`{"error": "Post video duration must be 1-10 seconds"}`).
- Изображения: только `{"jpg", "jpeg", "png", "webp", "gif"}` (`{"error": "Unsupported post media format"}`).
- Размер файла: `media_limit_override(user) or (25 * 1024 * 1024 if is_video else 5 * 1024 * 1024)` (`{"error": "Post media is too large"}`).
- Файлы сохраняются в `UPLOAD_DIR/posts/{user.id}_{uuid4().hex}.{ext}`; записи `MediaUploadChunk` удаляются.
- Контент: если нет ни `content`, ни `media_path`, ни `poll` → `{"error": "Post must have content or media"}`.
- Если нет ни `media_path`, ни `poll` и `len(content.strip()) < 10` → `{"error": "A text-only post must contain at least 10 characters"}`.

AI-теги (`_generate_tags_for_post`, `post_handler.py:32-89`):
- Вызывается, если `content` непустой (после `strip()`).
- При наличии изображения (`.jpg`, `.jpeg`, `.png`, `.webp`, размер `<= 5 MB`) кодируется в base64 data URL.
- **Нюанс исходника**: на `post_handler.py:56` задаётся `model = "pixtral-12b-2409"`, но переменная не используется — запрос к `settings.POLZA_API_URL` (добавляется `/chat/completions`, если отсутствует) всегда отправляется с `"model": settings.POLZA_FREE_MODEL` и `"temperature": 0.1`, таймаут `25.0` с.
- Из ответа регуляркой `r"#\w+"` извлекаются теги в нижнем регистре, дополнительно нормализуются в `ai_tags` (до `20` уникальных тегов через `r"#?[\w-]+"`).
- При отсутствии `settings.POLZA_API_KEY` или ошибке сети возвращается `""`.

После `db.flush()` вызывается `queue_feed_ai(db, user.id, post.id, None, content, 0)` — если в тексте поста упомянут `@niosai`/`@ai`, после коммита запустится фоновый ответ NiosAI.

Ответ: `{"message": "Post created successfully", "post_id": post.id, **rendered['posts'][0]}`.

#### `edit_post` (`post_handler.py:424-436`)
- Запрос: `post_id`, `content`.
- Проверяет `Post.id == post_id` и `Post.author_id == user.id`, иначе `{"error": "Post not found or not yours"}`.
- Пересчитывает `ai_tags_json` через `_generate_tags_for_post(content or "", post.media_path)` (если `content` truthy).
- Ответ: `{"message": "Post edited successfully", "post_id": post.id}`.

#### `delete_post` (`post_handler.py:439-466`)
- Запрос: `post_id`.
- Проверяет владельца (`Post.author_id == user.id`), иначе `{"error": "Post not found or not yours"}`.
- Удаляет `PostReaction`, `PostCommentReaction` (по `comment_id` комментариев поста), `PostComment`, физические файлы с диска (из `media_json` или `media_path`), и саму строку `Post`.
- Ответ: `{"message": "Post deleted successfully"}`.

#### `react_post` (`post_handler.py:362-411`)
- Запрос: `post_id`, `is_like` (`bool`, default `True`).
- Если поста нет → `{"error": "Post not found"}`.
- Переключение:
  - Та же реакция уже стоит → удаление (`action = "removed"`).
  - Противоположная реакция → замена (`action = "switched"`).
  - Реакции не было → добавление (`action = "added"`).
- При `is_like and action != 'removed'` вызывает `queue_activity(db, post, user, 'post_like', f'post-like:{post.id}:{user.id}')`.
- Ответ: `{"post_id": int, "action": "added"|"switched"|"removed", "likes": int, "dislikes": int, "my_reaction": "like"|"dislike"|null}`.

### 1.5. Алгоритм ранжирования и пагинации ленты (`get_feed`)

`server_core/app/ws/handlers/post_handler.py:230-359`.

- Запрос: `{"page": int}` (по умолчанию `1`).
- Фиксированный размер страницы: `limit = 15`, `offset = (page - 1) * limit`.
- **Fallback при `offset >= 500`** (`post_handler.py:238-248`): возвращаются последние посты по `Post.created_at.desc()`. **Нюанс**: в этой ветке фильтруется только `User.is_bot == False`, а проверки `User.is_active == True` и `User.is_banned == False` отсутствуют (в отличие от основного пула на строке 271).
- **Основной режим (`offset < 500`)**:
  1. Загружаются подписки `followed_ids` из `Subscription`.
  2. Загружаются последние `50` лайкнутых пользователем постов (`PostReaction.is_like == True`).
     - `top_authors`: до `10` самых частых авторов среди лайкнутых постов.
     - `top_keywords`: если в текстах лайкнутых постов есть хэштеги (`r"#\w+"`), берутся топ-`10` хэштегов; иначе топ-`15` слов `r"\b[a-zа-я]{5,}\b"`.
  3. Загружается пул из `500` свежих постов авторов с `is_bot == False, is_active == True, is_banned == False`.
  4. Из пула **исключаются** все посты, которым пользователь поставил дизлайк (`PostReaction.is_like == False`, `post_handler.py:275-281`).
  5. Подсчитываются `unique_other_commenters` (уникальные комментаторы, кроме автора поста) и `self_comment_counts` (число комментариев самого автора к своему посту).
  6. Для каждого поста считается `points`:
     - `test_interactions = likes + unique_other_commenters`
     - `age_hours = max((now - p_time).total_seconds() / 3600.0, 0.0)`
     - `has_interest_match`: вхождение любого `kw` из `top_keywords` в `f"{p.content or ''} {p.ai_tags_json or ''}".lower()`.
     - Если `test_interactions < 5 and age_hours < 24.0`:
       - При `is_follower or has_interest_match or is_favorite_author`: `points = 8.0` (+ `4.0`, если `is_follower`).
       - Иначе: `points = 1.0`.
     - Если `test_interactions < 5 and age_hours >= 24.0`:
       - `points = 1.5` если `is_follower`, иначе `0.2`.
     - Если `test_interactions >= 5`:
       - `points = 1.5 + likes * 2.0 + unique_other_commenters * 3.0 - dislikes * 2.5`
       - + `8.0` если `is_follower`
       - + `4.0` если `has_interest_match`
     - Штраф за самокомментирование: если `self_comment_counts[p.id] >= 10`, то `points *= 0.1`.
     - Нижняя граница: `points = max(points, 0.1)`.
     - Итоговый скор (гравитация `1.6`):
       $$\text{final\_score} = \frac{\text{points}}{(\text{age\_hours} + 2.0)^{1.6}}$$
  7. Сортировка по `final_score` убыванию, срез `[offset : offset + limit]`.

### 1.6. Анонимные опросы и викторины (`feed_polls.py`)

Хранение (`feed_polls.py:27-35`):
- Колонка `posts.interactive_json TEXT`.
- Таблица `feed_poll_votes(post_id, user_id, choices_json, created_at)`, первичный ключ `(post_id, user_id)`.
- Длина текста считается через `text_length(value)` (`feed_polls.py:9-10`): каждый кастомный эмодзи `:shortcode:` (`r':([a-z0-9_]{2,64}):'`) считается за `1` символ (`'\ufffc'`).

Валидация `poll` при `create_post` (`feed_polls.py:38-67`):
- `kind`: строго `"poll"` или `"quiz"` (`"Invalid anonymous ballot"`).
- `title`: строка, `len <= 12000`, `1 <= text_length(strip) <= 180` (`"Question must contain 1–180 characters"`).
- `items`: список из `2..10` строк, каждая `len <= 6600`, `1 <= text_length(strip) <= 100` (`"A poll needs 2–10 nonempty options"`). Без дубликатов после `strip()` (`"Duplicate poll options"`).
- `multiple`: `bool` для `poll`, всегда `False` для `quiz`.
- `closes_at` (опционально): `int` (Unix ms), строго в будущем и не более чем на `366` дней вперёд (`"Выберите будущее время завершения опроса"`).
- Только для `kind == "quiz"`:
  - `correct`: `int`, `0 <= correct < len(items)` (`"Invalid correct answer"`).
  - `explanation` (опционально): `str`, `len <= 33000`, `text_length <= 500` (`"Invalid quiz explanation"`).

Формат `poll` в ответе поста (`feed_polls.py:70-92`):
```json
{
  "kind": "poll",
  "title": "Вопрос",
  "items": ["Вариант A", "Вариант B"],
  "multiple": false,
  "anonymous": true,
  "counts": [3, 7],
  "total_voters": 10,
  "my_choices": [1],
  "closed": false,
  "closes_at": 1790000000000
}
```
- `closes_at` включается только если задан в определении.
- Поля `correct` и `explanation` для викторины (`kind == "quiz"`) раскрываются **только** если пользователь уже проголосовал (`mine`) или опрос закрыт (`result['closed']`).
- `ai_text(post)` (`feed_polls.py:13-24`) никогда не передаёт `correct` и `explanation` в AI.

Голосование `vote_feed_poll` (`feed_polls.py:95-124`):
- Запрос: `{"post_id": int, "choices": list[int]}`.
- Проверки: пост существует и имеет `interactive_json` (`"Poll not found"`); не истёк `closes_at` (`"Голосование завершено"`); `choices` — от `1` до `10` уникальных `int` в `[0, len(items))` (`"Invalid choices"`); при `multiple == False` ровно `1` вариант (`"Choose one option"`).
- Дедлайн проверяется повторно прямо внутри SQLite-запроса (`(julianday('now')-2440587.5)*86400000`).
- Для `quiz`: `INSERT OR IGNORE` (переголосовать нельзя).
- Для `poll`: `INSERT ... ON CONFLICT(post_id, user_id) DO UPDATE SET choices_json=excluded.choices_json` (можно изменить выбор).
- Ответ: `{"poll": <payload>}`. Вызывает `changed(db, 0, post.id)`.

### 1.7. Комментарии к постам NiosGram и каналам (`feed_comments.py`)

Миграции и таблицы (`feed_comments.py:122-145`):
- В `post_comments` добавлены: `reply_to_id`, `edited_at`, `is_deleted` (`BOOLEAN NOT NULL DEFAULT 0`), `ai_source` (`VARCHAR(96)`, уникальный индекс `ux_feed_comments_ai_source`).
- Таблица `post_comment_reactions(comment_id, user_id, emoji)` с PK `(comment_id, user_id)`.
- В `messages` добавлена колонка `comment_post_id` (индекс `ix_feed_channel_comments` по `(chat_id, comment_post_id, id)`).
- Таблица `ai_quality_submissions(user_id, channel_id, post_id, comment_id, ticket_id, created_at)` с PK `(user_id, channel_id, post_id, comment_id)`.

Допустимые реакции на комментарий (`feed_comments.py:27`):
`REACTIONS = {'like': '👍', 'heart': '❤️', 'laugh': '😂', 'surprise': '😮', 'sad': '😢'}`.

Валидация текста (`comment_text`, `feed_comments.py:72-76`): непустая строка, `len <= 660000` и `text_length(value) <= 10000` (`"Comment must contain 1–10000 characters"`).

#### Формат комментария NiosGram (`payloads`, `feed_comments.py:148-174`)
```json
{
  "id": 45,
  "post_id": 123,
  "chat_id": 0,
  "sender_id": 7,
  "author_id": 7,
  "author": {
    "id": 7,
    "username": "bob",
    "display_name": "Bob",
    "avatar_url": "https://.../..."
  },
  "sender_username": "bob",
  "sender_display_name": "Bob",
  "sender_avatar_url": "https://.../...",
  "sender_badges": [],
  "sender_status_emoji": null,
  "content": "Текст комментария",
  "reply_to_id": null,
  "sent_at": "2026-10-01T12:05:00",
  "created_at": "2026-10-01T12:05:00",
  "edited_at": null,
  "is_deleted": false,
  "msg_type": "text",
  "reactions": {"👍": 2},
  "my_reaction": "👍",
  "system_event": {"is_niosai_reply": false}
}
```
Если `is_deleted == true`, поле `content` возвращается как `""`. Если автор удалён, `display_name` = `"Удалённый аккаунт"`.

#### `comment_post` (`feed_comments.py:177-196`)
- Запрос: `post_id`, `content`, `reply_to_id` (опционально, должен принадлежать тому же посту: `"Reply must belong to this post"`).
- Инкрементирует `Post.comments_count`, вызывает `queue_activity(db, post, user, 'post_comment', f'post-comment:{comment.id}')`, проверяет `queue_feed_ai(..., implicit=await ai_in_thread(...))` и `changed(db, 0, post.id)`.
- Ответ: объект комментария в формате выше.

#### `get_post_comments` (`feed_comments.py:199-212`)
- Запрос: `post_id`, `page_size` (default `50`, max `200`), `page` (default `1`, max `1000000`), `after_id` (default `0`, min `0`).
- Вызывает `watch(0, post_id, user.id)`.
- Ответ: `{"comments": [...], "page": int, "total_count": int, "has_more": bool, "next_id": int|null}`.

#### Канальные комментарии: `post_comment` и `get_comments` (`feed_comments.py:215-261`)
- Требуют `channel_id` и `post_id`. Проверка `channel_context`: чат должен быть `ChatType.CHANNEL`, иметь `comments_chat_id` и `comments_enabled == True` (`"Channel comments unavailable"`); вызывающий — не забаненный участник канала (`"Channel membership required"`); пост — не удалённое сообщение этого канала (`"Post not found"`).
- `post_comment`: дополнительно проверяет `reply_to_id` (принадлежит `comments_chat_id` и `comment_post_id == post.id`), добавляет пользователя в `ChatMember` чата комментариев при необходимости (если забанен — `"Comments access denied"`), шифрует текст через `encrypt_text`, инкрементирует `Message.comments_count`, запускает `queue_feed_ai(..., channel.id, implicit=...)` и `changed(db, channel.id, post.id)`. Возвращает `serialise_message(comment, db)`.
- `get_comments`: те же `page_size`/`page`/`after_id`, вызывает `watch(channel.id, post.id, user.id)`. Для старых комментариев первого уровня, где `reply_to_id == post.id`, нормализует `reply_to_id` в `None`. Ответ: `{"comments": [...], "page": int, "total_count": int, "has_more": bool}` (без `next_id`).

#### Мутации комментариев: `edit_post_comment`, `delete_post_comment`, `react_post_comment` (`feed_comments.py:264-316`)
- Запрос: `post_id`, `comment_id`, `channel_id` (default `0` — для NiosGram; `>0` — для канала), `content` (для edit), `reaction` (ключ из `REACTIONS` для react).
- Для канала (`channel_id != 0`):
  - `delete_post_comment`: только автор (`"Only the author can delete this comment"`), очищает `encrypted_content`/`content_iv`/`content_tag`, ставит `is_deleted = True`, декрементирует `Message.comments_count`.
  - `edit_post_comment` → делегирует в `chat_handler.handle_edit_message` (после `comment_text`).
  - `react_post_comment` → делегирует в `chat_handler.handle_react` с `emoji = REACTIONS.get(data.get('reaction'), '👍')`.
- Для NiosGram (`channel_id == 0`):
  - `edit_post_comment` / `delete_post_comment`: только автор (`"Only the author can change this comment"`). При удалении ставит `is_deleted = True, content = ''` и декрементирует `Post.comments_count`.
  - `react_post_comment`: неизвестная реакция → `ValueError('Unsupported reaction')`. Повторный выбор той же реакции удаляет её, другой — обновляет.
  - Возвращает объект комментария.

#### `report_ai_comment_quality` (`feed_comments.py:456-496`)
- Запрос: `channel_id` (default `0`), `post_id`, `comment_id`.
- Доступно только для неудалённых комментариев, автор которых бот с `email == 'niosai@nios.mess'` (`"Only NiosAI answers can be reported here"`).
- Дедупликация по PK `(user_id, channel_id, post_id, comment_id)`: если уже отправлялось, возвращает `{"ok": true, "ticket_id": existing, "already_reported": true}`.
- Дневной лимит на пользователя: `20` жалоб за последние 24 часа (`"Достигнут дневной лимит жалоб на качество"`).
- Создаёт `SupportTicket(ticket_type='ai_quality', subject=f'Качество NiosAI · пост {channel_id}:{post_id} · ответ {comment_id}', body=...)` с усечёнными постом (`[:3000]`), родительским запросом (`[:3000]`) и ответом NiosAI (`[:1000]`).
- Ответ: `{"ok": true, "ticket_id": int}`.

### 1.8. Поиск по постам для AI (`feed_post_search.py`)

`server_core/app/services/feed_post_search.py:1-98`.

- Используется **только** как read-only инструмент `search_sources` внутри фонового ответа NiosAI в ленте (`feed_comments.py:394-410`), не является прямым WS `action`.
- SQLite FTS5 с токенизатором `unicode61`:
  - `feed_posts_search` (v1) — только `content`.
  - `feed_posts_search_v2` (v2) — `content` + `interactive_json.$.title` + `interactive_json.$.items` (решение и пояснение викторины **никогда не индексируются**).
  - Автоматически поддерживается триггерами `feed_search_v2_insert`, `feed_search_v2_delete`, `feed_search_v2_update`.
- Параметры `search_posts(db, author_id, query, context='', source_post_id=None)`:
  - `query`: строка `1..200` символов.
  - Извлекаются до `6` значимых слов длиной `>= 3` за вычетом `_GENERIC` (если после фильтрации пусто, берутся слова из `context`).
  - Область видимости: посты того же автора (`Post.author_id == author_id`) **или** верифицированных авторов (`User.is_verified == True` или бейдж `Badge.name == 'Verified'`), только `is_active == True, is_banned == False`.
  - Выборка до `32` кандидатов, исключая `source_post_id`, фильтрация по пересечению 6-символьных префиксов со словами `context`, возвращается до `8` результатов с URL вида `https://ni-os.ru/web/#/niosgram/post/{id}`.
- Инструмент `search_sources` запускает `search_posts` и `search_svc.web_search(query)[:5]` параллельно (`asyncio.gather`), кэширует до `8` запросов внутри одного прогона.

### 1.9. AI-ответы в ленте и кэш (`feed_comments.py:319-515`, `feed_ai_cache.py`)

- Триггер упоминания в ленте (`feed_comments.py:19`): `MENTION = re.compile(r'(?<![\w@])@(?:niosai|ai)(?![\w])', re.I)` — **отличается** от чатов (`bot_handler.py:986`), где используется `@ai` / `@nios_ai`!
- Неявный триггер (`implicit=True`): ответ в ветке, где выше по цепочке `reply_to_id` (глубина до `50`) уже есть неудалённый ответ от `niosai@nios.mess` (`ai_in_thread`, `feed_comments.py:84-94`).
- История ветки (`thread_history`, `feed_comments.py:97-119`): до `10` сообщений вверх по `reply_to_id`, каждое усечено до `1500` символов, суммарно до `6000`.
- Ограничения выполнения: глобальный семафор `_slots = asyncio.Semaphore(4)`, таймаут `180` с, сериализация по ключу `(channel_id, post_id, comment_id, replace_id)` и `('request', digest_key)` через `WeakValueDictionary` (`job_lock` в `feed_ai_cache.py:16-17`).
- Модель: принудительно `model_key='nios_lite_strong'`, `allow_fallback=False`, `strict_max_tokens=True`, `max_tokens=512`, `use_tools=True`, `tool_names=('search_sources', 'read_website', 'calculator')`, `replace_system=True`, `system=FEED_SYSTEM`.
- Постобработка `public_answer` (`feed_comments.py:499-515`): убирает ведущие `@niosai`/`@ai`, заменяет внутренние упоминания на `NiosAI`, вырезает любые ссылки `https://ni-os.ru/web/#/niosgram/post/<id>(/comments)?`, которых не было в `evidence_links` (максимум 1 подтверждённая ссылка в конце отдельной строкой), обрезает ответ до `300` символов с `…`.
- Кэш `feed_ai_cache.ReplyCache` (`feed_ai_cache.py:20-48`):
  - In-memory `OrderedDict`, `ttl = 3600` с (1 час), `maximum = 512` записей, ответы длиной `> 300` не кэшируются.
  - Ключ — SHA-256 от JSON с `[user_id, channel_id, post_id, FEED_SYSTEM, prompt, history, SEARCH_SPEC, POLZA_STRONG_MODEL, STRONG_COST_MULT, bool(user.is_nios_plus), str(user.nios_plus_expires_at), 'strong-low-512-v1']`.
  - Если во время генерации вызывался любой инструмент (`tool_used == True`), ответ **не кэшируется**.
- Защита от дублей в БД: для NiosGram пишется `ai_source = f'{post_id}:{comment_id or 0}'` (уникальный индекс); для канала проверяется наличие неудалённого ответа `niosai@nios.mess` с `reply_to_id == comment_id`.

---

## 2. Платформа ботов и Миры

Исходные файлы:
- `server_core/app/ws/handlers/bot_handler.py`
- `server_core/app/services/bot_svc.py`
- `server_core/app/services/bot_jobs.py`
- `server_core/app/ws/router.py:674-704`

### 2.1. Сводная таблица WS-действий ботов, миров и поддержки

Все действия требуют авторизованного пользователя (`if not user: raise ValueError("Unauthorized")`).

| `action` | Обработчик | Назначение |
|---|---|---|
| `start_bot` | `bot_handler.handle_start_bot` (`router.py:674-676`) | Открыть/создать личный (не секретный) чат с ботом по `username` |
| `inline_query` | `bot_handler.handle_inline_query` (`router.py:677-679`) | Отправить inline-запрос боту с `supports_inline == True` |
| `callback_query` | `bot_handler.handle_callback_query` (`router.py:680-682`) | Нажать inline-кнопку сообщения (системного или стороннего бота) |
| `get_bot_commands` | `bot_handler.handle_get_bot_commands` (`router.py:683-685`) | Получить список команд бота по `username` |
| `set_bot_commands` | `bot_handler.handle_set_bot_commands` (`router.py:686-688`) | Установить команды своего бота по `bot_id` |
| `ai_process_text` | `bot_handler.handle_ai_process_text` (`router.py:689-691`) | Обработка текста ИИ (`translate`, `correct`, `formalize`) |
| `world_save` | `bot_handler.handle_world_save` (`router.py:692-694`) | Сохранить мир (полностью или чанк `chunkPos`) |
| `world_load` | `bot_handler.handle_world_load` (`router.py:695-697`) | Загрузить JSON-сохранение мира владельца |
| `create_support_ticket` | `bot_handler.handle_create_support_ticket` (`router.py:698-700`) | Создать тикет поддержки / жалобу на авторские права |
| `list_support_tickets` | `bot_handler.handle_list_support_tickets` (`router.py:701-704`) | Получить до `50` последних тикетов текущего пользователя |

### 2.2. Детальные контракты WS-действий

#### `start_bot` (`bot_handler.py:211-233`)
- Запрос: `{"username": str}` (проходит через `resolve_username_alias`: `"ai"` → `"nios_ai"`).
- Ошибка: `{"error": "Bot not found"}`.
- Создаёт/переиспользует `Chat(chat_type=ChatType.DIRECT, user1_id=u1, user2_id=u2, is_secret=False)` с двумя `ChatMember(role=MemberRole.MEMBER)`.
- Ответ: `{"chat_id": int, "bot": {"id": bot.user_id, "username": bot.username, "name": bot.name}}`.

#### `get_bot_commands` (`bot_handler.py:236-242`, `bot_svc.py:293-312`)
- Запрос: `{"username": str}` (или `"bot_username"`).
- Ошибки: `"username is required"`, `"Bot not found"`.
- Ответ:
  ```json
  {
    "bot_id": 10,
    "username": "nios_ai",
    "name": "NiosAI",
    "supports_inline": true,
    "commands": [{"command": "help", "description": "..."}]
  }
  ```

#### `set_bot_commands` (`bot_handler.py:245-253`, `bot_svc.py:315-333`)
- Запрос: `{"bot_id": int, "commands": [{"command": str, "description": str}]}`.
- Ограничения: только владелец (`Bot.owner_id == user.id`), максимум `64` команды; `command` после `lower().lstrip("/")` длиной `1..32`, только буквы/цифры/`_`; `description` длиной `<= 256`.
- Ошибки: `"bot_id is required"`, `"Bot not found or you are not its owner"`, `"commands must be a list of at most 64 items"`, `"each command must be an object with command/description"`, `"invalid command name: ..."`, `"description must be at most 256 characters"`.
- Ответ: `{"commands": normalized}`.

#### `inline_query` (`bot_handler.py:256-263`, `bot_svc.py:801-835`)
- Запрос: `{"chat_id": int, "bot_username": str, "query": str}`.
- Ошибки: `"Invalid chat_id"`, `"Inline bot not found"`, `"Not a member of this chat"`.
- Создаёт `BotInlineQuery` с TTL `60` с и кладёт `BotUpdate(update_type="inline_query", payload={"inline_query": {"id", "from": {"id", "username", "display_name"}, "chat_id", "query": query[:256]}})`.
- Ответ: `{"inline_query_id": str, "expires_in": 60}`.
- Когда бот отвечает (`answer_inline_query`, `bot_svc.py:838-872`), пользователю пушится WS-событие:
  `{"action": "inline_query_results", "payload": {"inline_query_id": str, "chat_id": int, "results": [{"id", "title", "description", "message_text", "parse_mode", "reply_markup"}]}}` (до `50` элементов, `message_text` `1..4096` символов).

#### `callback_query` (`bot_handler.py:825-979`)
- Запрос: `{"message_id": int, "chat_id": int, "data": str}`.
- Жёсткая проверка безопасности: `data` (1..256 символов) **обязана присутствовать** среди `callback_data` кнопок в `msg.reply_markup` (`"Callback data is not present on this message"`).
- Проверяет членство пользователя в чате (`is_banned == False`).
- Ошибки валидации: `"Invalid format for message_id or chat_id"`, `"message_id and chat_id required"`, `"message_id and data required"`, `"Not a member"`, `"Message or inline keyboard not found"`, `"Invalid inline keyboard"`, `"Unable to process callback query"`.
- Маршрутизация по `msg.sender_id`:
  1. `get_adminbot_id()` (`@niosadmin`) — требует `_is_platform_admin(db, user)` (`"Administrator access required"`), возвращает `{"ok": true}` (либо `{"error": ...}`).
  2. `get_supportbot_id()` (`@support`) — `support:home`, `support:tickets`, возвращает `{"ok": true}`.
  3. `get_niosai_id()` (`@nios_ai`) **или** ответ NiosAI от имени пользователя (`system_event_json` с `kind == 'ai_reply'`, `requested_by == msg.sender_id`, `source_message_id == msg.reply_to_id`) — нажимать может только автор исходного вопроса (`"Only the person who asked NiosAI can use this button"`). Действия: `niosai:clear`, `niosai:limit`, `niosai:model`, `niosai:setmodel:<key>`.
  4. `get_botcreator_id()` (`@botcreator`) — меню создания/управления ботами (`newbot`, `mybots`, `help`, `bc:...`).
  5. Сторонний бот: проверяет `bot.is_active` и что бот — не забаненный участник чата; ставит `BotUpdate("callback_query", update_payload)` и пушит боту WS `{"action": "callback_query", "payload": update_payload}`. Ответ: `{"ok": true, "description": "Callback query sent to bot"}`.

#### `ai_process_text` (`bot_handler.py:109-128`)
- Запрос: `{"text": str, "action": "translate"|"correct"|"formalize", "target_language": str (для translate)}`.
- Ошибки: `"target_language required for translate"`, `"Unknown action"`, либо текст `ValueError` из `call_glm`.
- Вызывает `call_glm(prompt, user=user, max_tokens=2048)` (списывает AI-квоту вызывающего пользователя).
- Ответ: `{"original_text": str, "result_text": str, "action": str}`.

#### `world_save` / `world_load` (`bot_handler.py:131-208`)
- Хранилище: директория `SAVES_DIR = "world_saves"` (относительно рабочей директории процесса), файл `{user_id}.json`. Атомарная запись через временный файл + `os.fsync` + `os.replace`.
- Проверка владельца (`_validate_world_owner`): `owner_id` обязан быть целым числом (не `bool`) и совпадать с `user.id` (`"Missing or invalid owner_id"` / `"World saves can only be accessed by their owner"`).
- `world_save`:
  - Если есть ключ `"chunkPos"`: частичный режим (`{"p": payload["chunkPos"], "s": payload["vSize"], "d": payload["data"]}` обновляется/добавляется в JSON-массив `world_data["data"]`), ответ `{"status": "success", "mode": "partial"}`.
  - Иначе: полный режим (весь `payload` сохраняется с принудительным `owner_id = user.id`), ответ `{"status": "success", "mode": "full"}`.
- `world_load`: возвращает распарсенный JSON из `{user_id}.json`, либо `{"error": "Not Found"}` / `{"error": "Failed to load world"}`.

#### `create_support_ticket` / `list_support_tickets` (`bot_handler.py:782-805`)
- `create_support_ticket`:
  - Запрос: `ticket_type` (`"support"` или `"copyright"`, default `"support"`), `subject` (`1..160` символов, default `"Support Request"`), `body` (`1..8000` символов).
  - Ошибки: `"Invalid ticket type"`, `"Subject or message length is invalid"`.
  - Отправляет пользователю сообщение от `@support`: `f"Ticket #{ticket.id} received. We will reply shortly."`.
  - Ответ: `{"ticket_id": int, "status": str}`.
- `list_support_tickets`: возвращает JSON-массив (до `50` шт., сортировка `id desc`):
  `[{"id", "ticket_type", "subject", "status", "resolution", "created_at"}]`.

### 2.3. Системные боты

Идентификаторы определяются по стабильному внутреннему `User.email` (`_find_builtin_user`, `bot_svc.py:118-123`). Владелец системных ботов задаётся `settings.SYSTEM_BOT_OWNER_ID` (`bot_svc.py:126-142`).

1. **`@botcreator` (`botcreator@nios.mess`)** (`bot_svc.py:145-160`, `bot_handler.py:293-520`, `1091-1160`):
   - Текстовые команды (в личном чате с ботом):
     - `/start` (или `start`) — приветствие и кнопки `Create a new bot` (`newbot`), `My bots` (`mybots`), `Help` (`help`).
     - `/newbot` (или `newbot`) — запускает FSM в памяти процесса `botcreator_states`: шаг `name` → шаг `username` (должен оканчиваться на `bot`, 3–32 символа, `a-z0-9_`). При создании выдаёт сырой токен один раз (`Bot.token` в БД хранит SHA-256).
     - `/mybots` (или `mybots`) — список активных ботов владельца (`bc:bot:<bot_id>`).
     - `/help` (или `help`) — `HELP_TEXT`.
     - `/token <username>` — сообщает, что токен не хранится в открытом виде и предлагает `/reset_token`.
     - `/reset_token <username>` — ротирует токен (`rotate_bot_token`).
     - `/deletebot <username>` — жёстко удаляет бота, его сообщения, реакции, файлы, сессии, FCM-токены, бейджи, жалобы, `BotUpdate`, подписки, посты/комментарии и строку `User`.
   - Callback-действия: `newbot`, `mybots`, `help`, `bc:bot:<id>`, `bc:name:<id>`, `bc:username:<id>`, `bc:bio:<id>`, `bc:avatar:<id>`, `bc:commands:<id>`, `bc:toggle-inline:<id>`, `bc:token:<id>`, `bc:delete:<id>`, `bc:confirm-delete:<id>` (мягкое удаление: `bot_row.is_active = False`, `bot_user.is_active = False`, `bot_user.is_banned = True`).
   - При редактировании команд (`step == "edit_commands"`) принимает строки формата `command - описание`, либо `/empty` для очистки.
   - Пользовательские сообщения со слешем (`/`) удаляются (`is_deleted = True`) с push `message_deleted`. Панель бота редактируется in-place (`edit_message`), если последнее видимое сообщение чата — текстовое сообщение этого же бота (`_latest_bot_panel`, `bot_handler.py:415-422`).

2. **`@niosadmin` (`niosadmin@nios.mess`)** (`bot_svc.py:163-188`, `bot_handler.py:397-755`, `900-1035`):
   - **Проверка прав** (`_is_platform_admin`, `bot_handler.py:397-412`): не бот, и либо `user.id` в `{1, 2, 20, botcreator_id, adminbot_id}`, либо у пользователя есть бейдж с `func.lower(Badge.name).in_({"developer", "developer"})`.
   - **Расхождение документации в коде**: docstring `ensure_adminbot` (`bot_svc.py:165-167`) утверждает, что отображаемый бейдж не даёт доступ к модерации, но `_is_platform_admin` фактически проверяет бейдж `developer`.
   - Текстовые команды: `/plus` / `/niosplus` открывает `admin_vouchers.handle_stock_callback(db, user, chat_id, 'na:plus')`; любой другой текст открывает главную панель `_adminbot_home` (если нет pending-ответа на тикет в `_ADMINBOT_PENDING_TICKET_REPLIES`).
   - Callback-действия:
     - `na:home` — счётчики открытых `Report` (`status == "pending"`) и `SupportTicket` (`status == "open"`).
     - `na:reports` — последние `12` pending-жалоб.
     - `na:report:<report_id>` / `na:report:<report_id>:<page>` — карточка жалобы с постраничными доказательствами из `report_evidence.evidence_pages`.
     - `na:dismiss:<report_id>` — переводит жалобу в `status = "resolved"`.
     - `na:users` — последние `12` аккаунтов (`is_bot == False`).
     - `na:user:<user_id>` — карточка аккаунта. **Опечатки в исходнике**: кнопка бана подписана `"text NiosMess"` (`bot_handler.py:546`), подтверждение действия — `"text: @{target.username} — {action}."` (`bot_handler.py:579`).
     - `na:ban:<uid>`, `na:unban:<uid>`, `na:freeze:<uid>`, `na:unfreeze:<uid>` — локальное изменение `is_banned`/`is_frozen`, выдача/снятие бейджей `Banned` (`🚫`, `#ef4444`) / `Frozen` (`❄️`, `#3b82f6`), закрытие всех `Session` при `ban`/`freeze`.
     - `na:tickets` — последние `12` открытых тикетов (`ticket_type != "ai_quality"`).
     - `na:aiquality` — последние `12` открытых тикетов с `ticket_type == "ai_quality"`.
     - `na:ticket:<id>` — просмотр тикета (отправитель скрыт: `From: [Hidden for Privacy]`).
     - `na:reply-ticket:<id>` — запоминает `ticket.id` в `_ADMINBOT_PENDING_TICKET_REPLIES[user.id]`; следующее сообщение админа уходит пользователю через `@support` и дописывается в `ticket.resolution`.
     - `na:cancel-reply` — отмена ожидания ответа.
     - `na:close-ticket:<id>` — `status = "resolved"`, `assigned_admin_id = user.id`.
     - `na:aireview:*` — делегирует в `ai_moderation.review_callback` (см. раздел 3.9).
     - `na:plus` / `na:plus:*` — делегирует в `admin_vouchers.handle_stock_callback`.

3. **`@support` (`support@nios.mess`)** (`bot_svc.py:191-265`, `bot_handler.py:758-822`, `1037-1054`):
   - Любое входящее сообщение в DM с `@support` автоматически создаёт `SupportTicket`: если текст начинается с `/copyright` или `copyright` (case-insensitive) → `ticket_type = "copyright"`, `subject = "Copyright Violation"`; иначе `ticket_type = "support"`, `subject = "Support Request"`.
   - Callback-действия: `support:home`, `support:tickets` (до `20` тикетов).
   - `backfill_support_welcome` создаёт DM и отправляет приветствие всем активным пользователям, у которых ещё нет чата с `@support`.
   - Исключение из блокировки: при отправке через `verified_bot_private_chat` (`bot_svc.py:772`) `@support` игнорирует `UserBlock`.

4. **`@nios_ai` (`niosai@nios.mess`, алиас `@ai`)** (`bot_svc.py:875-928`, `bot_handler.py:981-1368`):
   - `USERNAME_ALIASES = {"ai": "nios_ai"}` (`bot_svc.py:878`).
   - Старые установки с `NiosAI_bot` мигрируются на месте через `_find_builtin_user`.
   - Автоматически получает бейдж `Verified` (`bot_svc.py:893-900`) и `supports_inline=True`.
   - Триггер в чатах (`detect_ai_mention`, `bot_handler.py:1012-1020`): явное поле `with_bot` в `{"ai", "nios_ai", "niosai", "true", "1"}` либо `@ai`/`@nios_ai` (`_AI_TRIGGER_RE = r"(?<![\w@])@(?:ai|nios_ai)\b"`).
   - В секретных чатах запрещено (`ai_mention_allowed`, `bot_handler.py:1023-1028`). В не-DM чатах проверяется `getattr(chat, "ai_bot_enabled", True)`.
   - В DM с `@nios_ai` ответ отправляется от `niosai_id`. В групповых/чужих чатах ответ отправляется **от имени спросившего пользователя** (`sender_id = user.id`) с префиксом `**NiosAI**\n\n` и маркером `system_event_json = {"kind": "ai_reply", "requested_by": user.id, "source_message_id": source_msg.id}` (`bot_handler.py:1322-1326`).
   - Память чата (`_niosai_history`, `bot_handler.py:1038-1052`): in-memory `dict[int, list[tuple[str, str]]]`, до `_NIOSAI_HISTORY_TURNS = 6` пар (12 сообщений) на чат, теряется при рестарте.
   - Команды (перехватываются до вызова LLM, `bot_handler.py:1272-1282`):
     - `/limit` (`лимит`, `/лимит`) — проценты из `ai_budget.spend_percentages`.
     - `/help` (`/start`, `помощь`, `/помощь`) — справка.
     - `/model [arg]` (`/модель [arg]`) — просмотр/переключение модели аккаунта (`_MODEL_ALIASES`: `qwen`/`квен`, `lite`/`лайт`/`gemini`/`gemini-lite`/`flash-lite`, `luna`/`луна`/`gpt6`/`gpt-6`/`gpt-6-luna`, `pro`/`про`/`luna-pro`/`lunapro`/`gpt-6-luna-pro`).
     - `/clear` (`clear`, `очистить`, `очисти`, `забудь`) — очистка `_niosai_history` для чата.
   - Inline-клавиатура (`_niosai_keyboard`, `bot_handler.py:1063-1070`):
     - `niosai:clear` (`"🧹 Очистить историю"`, `style: "warning"`)
     - `niosai:limit` (`"📊 Лимит"`)
     - `niosai:model` (`"🔄 Сменить модель"`)
   - Фоновый воркер приветствий `niosai_greeting_worker` (`bot_handler.py:1110-1143`): каждые `60` с приветствует до `50` активных пользователей с `User.niosai_greeted == False`.
   - Запуск фоновых ответов после коммита (`server_core/app/services/bot_jobs.py:1-27`): `queue_ai_reply(db, user_id, chat_id, message_id, question)` складывает задачи в `db.info['committed_ai_replies']`; listener `after_commit` создаёт `asyncio.create_task(answer_ai_mention_background(...))`, а `after_rollback` отбрасывает очередь.

### 2.4. Платформа сторонних ботов (`bot_svc.py`)

- Валидация `reply_markup` (`bot_svc.py:67-115`): только ключ `"inline_keyboard"`, максимум `20` рядов, `1..8` кнопок в ряду, максимум `100` кнопок всего. Кнопка поддерживает `text` (`1..64` символов), ровно одно из `callback_data` (`1..256` UTF-8 байт) или `url` (`http://`/`https://`, `<= 2048`), опционально `style` из `{"default", "primary", "success", "warning", "danger"}`.
- Очередь обновлений `BotUpdate` (`bot_svc.py:553-591`): доставка **at-least-once**. `get_bot_updates(db, bot_id, offset=0, limit=100)` помечает `is_delivered=True` только строки с `id <= offset` (подтверждение предыдущей пачки) и возвращает неподтверждённые с `id > offset`. Формат элемента: `{"update_id": u.id, "type": u.update_type, "payload": event_payload, u.update_type: event_payload}`.
- Отправка текста (`send_bot_message`, `bot_svc.py:422-463`): пауза `asyncio.sleep(0.35)` против гонок одинакового timestamp, проверка членства бота, шифрование через `encrypt_text`, push `new_message`.
- Отправка файлов (`send_bot_file`, `bot_svc.py:499-534`): base64, размер `1 B .. 12 MiB`, шифруется на диске (`encrypt_file`) в `UPLOAD_DIR/bots/{bot.id}/{uuid}_{safe_name}.enc`, push `new_message`.
- Аватар бота (`set_bot_profile_photo`, `bot_svc.py:652-682`): base64, до `8 MiB`, форматы `jpg/jpeg/png/webp/gif/mp4/webm/mov`; для видео `duration_seconds` целое `1..5`.
- Модерация участников (`moderate_chat_member`, `bot_svc.py:685-749`): действия `ban`, `unban`, `mute` (`duration_seconds` `1..31536000`), `unmute`. Нельзя модерировать `@support`, владельца чата (`OWNER`) и других `ADMIN` (если бот сам не `OWNER`).
- Инициация DM ботом (`verified_bot_private_chat`, `bot_svc.py:752-798`): разрешена только ботам с бейджем `Verified`.

---

## 3. AI-платформа

Исходные файлы: `ai_svc.py`, `ai_models.py`, `ai_budget.py`, `ai_cache.py`, `ai_credits.py`, `ai_fallback.py`, `ai_identity_guard.py`, `ai_metering.py`, `ai_moderation.py`, `ai_queue.py`, `ai_tools.py`, `ai_web_reader.py`, `flow_prompt.py`, `neptun_access.py`, `neptun-farewell.txt`.

### 3.1. Каталог моделей (`ai_models.py`)

`LEGACY_END = datetime(2026, 10, 26, tzinfo=timezone(timedelta(hours=3)))` (`ai_models.py:7`).

| Ключ `key` | Имя `name` | Настройка провайдера | Множитель | `plus_only` | `legacy` | `separate_web_budget` |
|---|---|---|---|---|---|---|
| `nios_lite` | `NiosAI Lite · Лёгкий` | `settings.POLZA_FREE_MODEL` | `settings.QWEN_COST_MULT` | `False` | `False` | `True` |
| `nios_lite_strong` | `NiosAI Lite · Сильный` | `settings.POLZA_STRONG_MODEL` | `settings.STRONG_COST_MULT` | `False` | `False` | `False` |
| `nios_prime` | `NiosAI Prime` | `settings.POLZA_PLUS_MODEL` | `settings.PLUS_COST_MULT` | `True` | `False` | `False` |
| `nios_sprime` | `NiosAI SPrime` | `settings.POLZA_PRO_MODEL` | `settings.PRO_COST_MULT` | `True` | `False` | `False` |
| `lite` | `Gemini Flash Lite` | `settings.POLZA_LITE_MODEL` | `settings.LITE_COST_MULT` | `False` | `False` | `False` |
| `qwen` *(до `LEGACY_END`)* | `Qwen · прежний режим` | `settings.POLZA_FREE_MODEL` | `settings.QWEN_COST_MULT` | `False` | `True` | `True` |
| `luna` *(до `LEGACY_END`)* | `Luna · прежний режим` | `settings.POLZA_PLUS_MODEL` | `settings.PLUS_COST_MULT` | `True` | `True` | `False` |

Алиасы в `resolve_model(key, plus)` (`ai_models.py:36-45`): `pro` → `nios_sprime`; после `LEGACY_END` добавляются `qwen` → `nios_lite`, `luna` → `nios_prime`. Неизвестный ключ или `plus_only` без подписки сбрасываются на `'nios_prime'` (если `plus`) или `'nios_lite'`.

Профили генерации (`ai_models.py:67-94`):
- `sampling_temperature`: `0.7` для `legacy`, `0.2` для остальных.
- `legacy_output_limit`: `max(1, int(requested * 0.8))` для `legacy`, иначе `requested`.
- `provider_policy` (максимум ₽ за 1 млн токенов, `sort: 'price'`):
  - `POLZA_FREE_MODEL`: `(13, 29)`
  - `POLZA_STRONG_MODEL`: `(10, 26)`
  - `POLZA_LITE_MODEL`: `(7, 27)`
  - `POLZA_PLUS_MODEL`: `(67, 334)`
  - `POLZA_PRO_MODEL`: `(50, 250)`
  - `POLZA_NEPTUN_MODEL`: `{'only': ['openai/flex'], 'allow_fallbacks': False, 'sort': 'price', 'max_price': {'prompt': 120, 'completion': 600}}`
- `reasoning_policy`: для `POLZA_NEPTUN_MODEL` — `{'effort': 'medium', 'exclude': True}`; для остальных — `{'effort': 'none', 'enabled': False}`. (В `_post_chat` для `POLZA_STRONG_MODEL` ключ `reasoning` вообще удаляется, `ai_svc.py:224-225`.)

### 3.2. Neptun: права и вывод из эксплуатации (`neptun_access.py`, `neptun-farewell.txt`)

- `MODEL_KEY = 'nios_neptun'`, `PROVIDER_MODEL = 'openai/gpt-6.1-sol'`, `CAMPAIGN = 'neptun-v1'` (`neptun_access.py:6-8`).
- Таблица `plus_neptun_access(user_id PRIMARY KEY, eligible_until REAL, permanent INTEGER, source TEXT, trial_days INTEGER)` (`neptun_access.py:17-23`).
- Пробные подписки (1 или 14 дней) никогда не включают `nios_neptun`; `require(db, user, key)` бросает: `'NiosAI Neptun доступен с обычным NiosPlus. Пробные подписки на 1 и 14 дней его не включают. AI-лимит не изменён.'`.
- **Вывод из эксплуатации**: `nios_neptun` **уже удалён** из `ai_models.catalogue()`, хотя остался в `model_prompt`, `provider_policy`, `reasoning_policy` и `ai_budget._PRICES`. Прощальное сообщение (`server_core/app/neptun-farewell.txt:1-9`) объясняет вывод модели навсегда из-за высокой стоимости (лимит пользователя сгорал за один ответ).

### 3.3. Контракты квот и потребления (`ai_usage_payload`, `current_ai_usage`)

`server_core/app/services/ai_svc.py:48-84`.

Единица измерения — `niosik` (`1 credit = 1000 units`).
`ai_usage_payload(user)` возвращает:
```json
{
  "unit": "niosik",
  "units_per_credit": 1000,
  "limit_units": 100000,
  "used_units": 12000,
  "remaining_units": 88000,
  "limit_chars": 100000,
  "used_chars": 12000,
  "remaining_chars": 88000,
  "used_percent": 12,
  "window_hours": 24,
  "resets_at": "2026-10-02T12:00:00+00:00"
}
```
`current_ai_usage(user, db=None)` дополняет объект полем `"budget"` из `ai_budget.spend_percentages(...)` и перезаписывает `"used_percent": budget['weekly_used_percent']`.

Веб-квоты (`ai_credits.web_quota_payload`, `ai_credits.py:66-123`):
- Общий бакет: `five_hour` (окно 5 ч, лимит `(limit + 2) // 3`).
- Для Nios Plus при `separate_light_budget == True` добавляются: `five_light` (5 ч, `20000` niosik) и `daily_light` (24 ч по UTC+3, `100000` niosik).
- Совместимость со старым фронтендом: `_daily_compat` добавляет поле `daily_qwen` в единицах `character` (`units_per_credit: 1`), деля значения `daily_light` на `QWEN_COST_MULT`.

### 3.4. Резервирование кредитов (`ai_credits.py`)

Таблицы SQL:
- `ai_credit_requests(id, user_id, period_started_at, reserved_units, spent_units, outcome, created_at, cost_rub_micro, provider_usage_json, quota_context_json)`. Значения `outcome`: `'reserved'`, `'settled'`, `'partial'`, `'unknown'`.
- `ai_credit_leases(user_id PRIMARY KEY, request_id, expires_at)` — межпроцессный замок на 1 одновременный запрос на пользователя (TTL аренды `15` минут, автоосвобождение если PID владельца из формата `p<pid>.<birth>.<hex>` умер — `_lease_owner_gone`, `ai_credits.py:249-258`).
- `ai_web_quotas(user_id, kind, started_at, used)` с PK `(user_id, kind)`.

Поведение `credit_request(...)`:
- Если на пользователя уже висит активная аренда → `ValueError('Для этого аккаунта уже выполняется запрос NiosAI. Дождитесь ответа.')`.
- Таймаут контекстного менеджера: `600` с (`ValueError('NiosAI request timed out')`).
- Сеть никогда не держит открытую DB-транзакцию. По завершении (`finally`) фиксируются `spent_units`, `cost_rub_micro`, `provider_usage_json`, `outcome`, списывается `User.ai_chars_used` и обновляется `AiWebQuota.used`, после чего аренда освобождается.

### 3.5. Приватный бюджет Nios Plus (`ai_budget.py`)

Внутренние суммы в микрорублях (`MICRO_RUB = 1_000_000`) **никогда не отправляются клиенту** — наружу уходят только целые проценты (`spend_percentages`, `ai_budget.py:157-198`):
```json
{
  "weekly_used_percent": 12,
  "four_week_used_percent": 4,
  "weekly_limit_enabled": true,
  "is_trial": false,
  "is_plus": true
}
```
Лимиты (`plan_caps`, `ai_budget.py:143-154`):
- **Обычный Plus**: `25 ₽` за 7 дней и `100 ₽` за 28 дней.
- **Пробный Plus (`trial`, 1–14 дней)**: `12.5 ₽ * min(days, 7) / 7` за неделю и `12.5 ₽ * days / 7` за 4 недели.
- **Legacy-исключение (`ai_budget_legacy`)**: без недельного лимита (`weekly_limit_enabled: false`), `40 ₽` за 28 дней (действует до первого продления/изменения `is_nios_plus` или `nios_plus_expires_at`, что отслеживается триггером `ai_budget_legacy_renewal`).
- При исчерпании бюджета `projected_max_tokens` бросает `ValueError('AI-лимит исчерпан. Лимит обновляется автоматически.')`.

Публичные fallback-тарифы `_PRICES` (₽ за 1 млн токенов: `input, output, cache_read, cache_write`):
- `POLZA_FREE_MODEL`: `(11.91, 26.2, None, None)`
- `POLZA_STRONG_MODEL`: `(8.72, 23.25, None, None)`
- `POLZA_LITE_MODEL`: `(5.84785, 23.3914, 0.584785, None)`
- `POLZA_PLUS_MODEL`: `(60.66, 303.3, None, None)`
- `POLZA_PRO_MODEL`: `(45.02, 225.12, None, None)`
- `POLZA_NEPTUN_MODEL`: `(116.957, 584.785, 5.84785, 146.19625)`
- TTS (`google/gemini-3.8-flash-lite-tts`): `14.791 ₽` за 1 млн символов (`_CHARACTER_PRICES`).

### 3.6. Учёт символов (`ai_metering.py`)

- `image_url`-части биллируются фиксированно как `2000` символов (`ai_metering.py:13-15`).
- `reasoning_tokens` из `completion_tokens_details` учитываются как выход по `4` символа на токен (`ai_metering.py:67-76`).
- `units = base_units + int((input_chars + output_chars) * multiplier)`.
- Если `projected >= credit.available`, бросается `ValueError('AI-лимит исчерпан. Дождитесь его обновления.')`.

### 3.7. Кэш ответов (`ai_cache.py`)

- Таблица `ai_response_cache(key PRIMARY KEY, user_id, payload, expires_at)`.
- TTL: `RESPONSE_CACHE_TTL_SECONDS = 3600` (1 час), не более `100` записей на пользователя (при вставке удаляются старше 99-й).
- Ответ шифруется `encrypt_text`, ключ — HMAC-SHA256 с секретом `settings.ENCRYPTION_KEY`.
- Ответы длиной `> 100000` символов, live-запросы (regex `сейчас|сегодня|актуальн...|курс|погод...|найди|...`), запросы с вызовами инструментов и политические отказы (`political_refusal`) **не кэшируются**.

### 3.8. FIFO-очередь к моделям (`ai_queue.py`)

- Таблица `ai_model_tickets(id PRIMARY KEY, model, state, created_at, expires_at)`.
- Параметры `model_slot(...)`: `capacity = 10` одновременных запросов на модель, `wait_timeout = 120` с, `poll_interval = 1` с, heartbeat каждые `15` с продлевает `expires_at` на `+90` с (для `waiting` — `+180` с).
- Короткая транзакция `BEGIN IMMEDIATE` только на время допуска.
- При постановке в очередь вызывает `on_wait('Модель сейчас загружена, пожалуйста, подождите.')`.
- По истечении `wait_timeout`: `ValueError('Очередь NiosAI переполнена. Повторите запрос позже.')`.

### 3.9. Fallback, Identity Guard и AI-модерация

- **Fallback (`ai_fallback.py`)**: если `POLZA_FREE_MODEL` вернула короткий (`<= 384` символов) отказ от первого лица на политическую/чувствительную тему без `tool_calls`, один раз за ход выполняется повтор на `POLZA_STRONG_MODEL` с сохранением тарифа исходной модели. В стриминге (`routed_stream`) первые `384` символа буферизуются приватно до классификации.
- **Identity Guard (`ai_identity_guard.py`)**: перед отправкой любого ответа модель `POLZA_FREE_MODEL` (`temperature=0`, `max_tokens=64`) проверяет JSON-конверт `{request, answer}` на раскрытие базовой модели/провайдера. При ошибке, таймауте или `safe: false` (после попытки прямой замены `_direct_redaction` на `"Я NiosAI"` / `"I am NiosAI"` и проверки обфускаций base64/hex/rot13/ASCII-кодов/реверса) возвращается `SAFE_REPLY = 'Я NiosAI, помощник в NiosMess. Чем могу помочь?'`.
- **AI-модерация (`ai_moderation.py`)**:
  - Категории: `('fraud', 'doxxing', 'targeted_violence', 'child_exploitation')`.
  - В мессенджере (`source="messenger"`) доступен инструмент `end_dialogue` (бросает `DialogueEnded`, очищает память чата, никого не банит).
  - В вебе (`source="web"`) доступен `flag_for_review` (создаёт зашифрованный `AiModerationReport` со сроком жизни `14` дней, дедуп по `(user_id, category)` за `24` часа и шлёт уведомление админам через `@niosadmin`).
  - Callback-действия `na:aireview:*` в `@niosadmin`: `list`, `view:<rid>`, `dismiss:<rid>`, `ban:<rid>` (экран подтверждения), `confirmban:<rid>` (блокирует центральный NiosID через `suspend_nios_identity_for_moderation`, ставит `is_banned = True`, закрывает сессии).

### 3.10. Основные функции генерации (`call_glm`, `stream_glm`)

`server_core/app/services/ai_svc.py:94-367`.

- **`call_glm(prompt, *, user=None, system=None, history=None, max_tokens=4096, use_tools=False, on_wait=None, model_key=None, allow_fallback=True, strict_max_tokens=False, tool_names=None, replace_system=False, extra_tools=None, local_tool_runner=None, local_tool_names=(), cache_prefix_key=None) -> tuple[str, int]`**:
  - Максимум раундов инструментов: `MAX_TOOL_ROUNDS = 4`.
  - Для `user` с Nios Plus при `use_tools=True` и `strict_max_tokens=False` ставит `max_tokens = settings.PLUS_MAX_TOKENS`.
  - Для `openai/*` добавляет `"prompt_cache_key"`.
  - Для `POLZA_FREE_MODEL` при наличии `web_search` включается текстовый протокол поиска (`text_search_tools`), максимум `2` поиска за запрос.
  - Проходит через `ai_cache`, `model_slot`, `CharacterMeter`, `projected_max_tokens`, `fallback_model`, `check_reply`.
  - Ошибки HTTP: `413` → `'Запрос слишком большой. Сократите сообщение или начните новый диалог.'`; `400/422` → `'Сервис ИИ отклонил параметры запроса. Попробуйте снова или выберите другую модель.'`; `401/402/403/429/5xx` → `'Сервис ИИ временно недоступен (HTTP <code>)'`.
  - Возвращает `(content, spent_units)`.

- **`stream_glm(prompt, *, user=None, system=None, max_tokens=2304)`**:
  - Async generator, таймаут `httpx.Timeout(120.0, connect=15.0)`.
  - Потоково отдаёт события `{"type": "delta", "delta": str}` и в конце `{"type": "usage", "total_chars": int}`.
  - **Важный нюанс**: на `ai_svc.py:356-360` при событии `'done'` из `routed_stream` вызывается `check_reply(event[1], prompt, meter)` и повторно делается `yield {"type": "delta", "delta": checked}`, после чего `yield {"type": "usage", "total_chars": spent}` — клиенту стоит учитывать это поведение стрима.

### 3.11. Инструменты и веб-ридер (`ai_tools.py`, `ai_web_reader.py`, `flow_prompt.py`)

- `tool_specs(plus, source="messenger")` (`ai_tools.py:80-90`):
  - `web_search(query)` — поиск в вебе.
  - `read_website(url)` — безопасное чтение страницы.
  - `calculator(expression)` — AST-вычисление (`+ - * / // % **`, `sqrt`, `sin`, `cos`, `tan`, `asin`, `acos`, `atan`, `log`, `log10`, `log2`, `exp`, `abs`, `round`, `min`, `max`, `floor`, `ceil`, `factorial` до `500`, `pi`, `e`), длина выражения `<= 500`, степень `<= 1000`.
  - `end_dialogue()` (для `source="messenger"`) или `flag_for_review(category, reason)` (для `source="web"`).
  - `run_python(code)` (только при `plus == True`): изолированный systemd-сокет `/run/nios-pysandbox.sock`, глобально максимум `2` одновременных запуска (`asyncio.Semaphore(2)`), код `<= 20000` символов, таймаут `20` с (юнит убивается через `10` с, 192M RAM, read-only FS, без сети), вывод обрезается до `4000` символов.
- `read_website(url)` (`ai_web_reader.py:1-115`):
  - Только `http`/`https`, без userinfo, только порты `80`/`443`, блокировка `localhost`, `.local`, `.internal`, `.localhost` и не-глобальных IP (включая проверку DNS при подключении через `PublicResolver`).
  - До `4` редиректов, `Content-Encoding` только `identity`, `content_type` из `{'text/html', 'text/plain', 'application/xhtml+xml', 'text/markdown'}`.
  - Лимиты: `MAX_BYTES = 512000`, `MAX_TEXT = 24000`, таймаут `12` с.
- `flow_prompt.py`: содержит системный промпт `FLOWBUILDER_SYSTEM_INSTRUCTION` для генерации валидного JSON-графа NiosMess FlowBuilder Ultimate (`{"nodes": [...], "connections": [...], "panOffset": {"x": 0, "y": 0}}`). Ключевые правила: обязательный стартовый узел trigger, связность всех узлов, обе ветки `true_out`/`false_out` у Condition, порты кнопок вида `btn-<id>`, запрет на самовольные `web_request`.

---

## 4. Админка и Модерация

Исходные файлы:
- `server_core/app/ws/handlers/admin_handler.py`
- `server_core/app/services/report_evidence.py`
- `server_core/app/ws/router.py:706-750`

### 4.1. Проверка прав

- **WS `report`**: требует авторизованного пользователя (`if not user: raise ValueError("Unauthorized")`, `router.py:706-708`).
- **Все остальные `admin_*`, `ban_*`, `unban_user`, `freeze_user`, `spam_block`, `set_nios_plus`, `*_badge` действия**: в `router.py:709-748` **не проверяют** сессию `user`! Вся авторизация строится на вызове `_admin_check(payload.get("password"))` (`admin_handler.py:53-55`), который сравнивает строку `password` с `settings.ADMIN_SECRET` (`ValueError("Invalid admin password")`, возвращается клиенту как `{"error": "Invalid admin password"}`).
- В `@niosadmin` права проверяются через `_is_platform_admin` (см. раздел 2.3).

### 4.2. Жалоба `report` и снимки доказательств (`report_evidence.py`)

`server_core/app/ws/handlers/admin_handler.py:206-314`, `server_core/app/services/report_evidence.py:1-103`.

Запрос `report`:
```json
{
  "chat_id": 12,
  "reported_user_id": 34,
  "message_ids": [101, 102],
  "reason": "spam",
  "message_evidence": [
    {"message_id": 101, "content": "Расшифрованная копия E2EE-сообщения"}
  ]
}
```
Ограничения и ошибки:
- `reason`: строго из `("spam", "scam", "illegal", "copyright", "doxing", "swatting")` (`"Invalid report reason"`).
- `chat_id > 0`, `reported_user_id > 0`, `reported_user_id != user.id` (`"Invalid chat or reported user"`).
- `message_ids`: список до `20` уникальных положительных `int` (`"message_ids must be a list of at most 20 messages"`, `"Invalid message_ids"`). Все сообщения должны принадлежать `reported_user_id` в `chat_id` (`"Every reported message must belong to the reported user in this chat"`).
- Временная блокировка отправки жалоб (`reporting_bans` в `connection_manager`): `"You are temporarily blocked from sending reports. Until unblock: Xh Ym."`.
- Защищённые системные аккаунты (`_protected_platform_account_ids()`): `"These system accounts cannot be reported."`.
- Секретные чаты запрещены: `"You are in a secret chat, it is impossible to file a report."`.
- Оба пользователя должны быть не забаненными участниками чата.

Упаковка доказательств (`pack_evidence`, `report_evidence.py:21-56`):
- `message_evidence`: список до `20` объектов `{message_id: int, content: str}`.
- Каждая строка `<= 64000` символов, сумма всех текстов `<= 128000`.
- `message_id` обязан входить в `message_ids` и не дублироваться.
- Для обычных сообщений сервер сам расшифровывает текст (`source: 'server'`). Для `is_e2ee` при наличии копии от заявителя сохраняется `source: 'reporter_copy'`.
- Снимок шифруется `encrypt_text(...)` и кладётся в `Report.reported_messages_json` как `{"version": 1, "message_ids": [...], "evidence": {"ciphertext", "iv", "tag"}}`.
- В `evidence_pages` (для `@niosadmin`) контент разбивается на страницы по `2400` символов.

Автомодерация (`_automod_check`, `admin_handler.py:88-203`):
1. Для `reason == "spam"`: если первое сообщение чата от `reported_user`, а соотношение `reporter_count <= 2 and reported_count >= 3` → `"spam_detected"`.
2. По последним `15` сообщениям чата проверяет зеркалирование (если текст жалобы содержится в сообщениях самого заявителя) → `"provocation_detected"`.
3. Запрос в `_call_gemini` (ожидает `PROVOKER_DETECTED`, `TARGET_DETECTED` или `CLEAN`).
4. Локальный `fasttext` (`automod_model.bin`, если файл существует, порог `> 0.6`).
- **Нюанс исходника** (`admin_handler.py:265-268`): итоговый `verdict` пропускает только `{"spam_detected", "scam_detected", "illegal_detected", "doxing_detected", "swatting_detected", "clean"}`, поэтому `"provocation_detected"` всегда преобразуется в `"needs_review"`.
- Автоматические санкции:
  - `doxing_detected` / `swatting_detected`: вызывает `suspend_nios_identity_for_moderation`, шлёт сообщение от `@support` со ссылкой `https://ni-os.ru/id/appeal`, ставит `is_banned = True, is_frozen = False`, отключает все `Session`. `enforcement`: `"niosmess_banned_identity_suspended"` или `"niosmess_banned_identity_review_required"`.
  - `spam_detected` / `scam_detected` / `illegal_detected`: ставит `is_frozen = True`, отключает все `Session`. `enforcement`: `"frozen_pending_review"`.
  - Остальное: `enforcement = "pending_review"`.

Ответ `report`:
```json
{
  "status": "success",
  "report_id": 15,
  "automod_verdict": "needs_review",
  "enforcement": "pending_review",
  "appeal_url": null,
  "message": "Report queued for moderation"
}
```

### 4.3. Полный справочник Admin WS-действий

Во всех запросах обязательно поле `"password": "<ADMIN_SECRET>"`. При неверном пароле: `{"error": "Invalid admin password"}`.

#### Жалобы и переписка
| `action` | Дополнительные поля запроса | Формат ответа | Возможные ошибки |
|---|---|---|---|
| `admin_list_reports` (`admin_handler.py:317-350`) | — | Массив: `[{"id", "reporter_username", "reported_id", "reported_username", "reported_is_frozen", "reported_spam_block", "reported_is_banned", "chat_id", "chat_name", "chat_is_secret", "reason", "status", "automod_verdict", "created_at"}]` | `Invalid admin password` |
| `admin_resolve_report` (`admin_handler.py:353-398`) | `report_id: int`, `action: "ban" \| "unfreeze" \| "dismiss" \| "keep_spam" \| "remove_spam"` | `{"message": "Report resolved successfully", "status": "resolved"}` | `Report not found`, `User not found`, `Unknown action` |
| `admin_get_reported_chat_history` (`admin_handler.py:401-443`) | `chat_id: int` | Массив (до `100` сообщений, `sent_at asc`): `[{"id", "sender_username", "content", "sent_at"}]` | `Chat not found`, `Secret chats are E2EE. Encryption is done on clients, messages cannot be read by admin.` |

#### Пользователи и санкции
Объект `_admin_user_row` (`admin_handler.py:58-74`):
`{"id", "username", "email", "display_name", "avatar_url", "is_active", "is_banned", "is_frozen", "spam_block", "two_fa_enabled", "created_at", "badges"}`.

| `action` | Дополнительные поля запроса | Формат ответа | Побочные эффекты / ошибки |
|---|---|---|---|
| `admin_list_users` (`admin_handler.py:446-481`) | `page` (`1`), `page_size` (`50`) | `[_admin_user_row, ...]` | Перед выборкой санитайзит строки `LIKE '%None%'` в датах БД; ошибка `Data corruption in DB dates: ...` |
| `admin_get_user` (`admin_handler.py:521-531`) | `user_id: int` | `_admin_user_row` | `User not found` |
| `ban_user` (`admin_handler.py:534-550`) | `user_id: int`, `reason` (опц.) | `{"message": "User @<username> banned", "reason": ...}` | Ставит `is_banned=True`, `display_name="Account banned"`, бейдж `Banned`, гасит все `Session`. Ошибка: `User not found` |
| `unban_user` (`admin_handler.py:553-566`) | `user_id: int` | `{"message": "User @<username> unbanned"}` | Ставит `is_banned=False`, снимает бейдж `Banned` (`display_name` **не восстанавливается**). Ошибка: `User not found` |
| `freeze_user` (`admin_handler.py:569-590`) | `user_id: int`, `frozen: bool` (`True`) | `{"message": "User @<username> frozen\|unfrozen"}` | При `frozen=True` ставит `display_name="Account frozen"`, бейдж `Frozen`, гасит все `Session`. При разморозке снимает бейдж (`display_name` **не восстанавливается**) |
| `spam_block` (`admin_handler.py:624-652`) | `user_id: int`, `blocked: bool` (`True`), `duration_seconds: int` (`86400`, clamp `60..31536000`), `reason: str` (`<= 512`) | `{"message": "User @<username> spam_block=on\|off"}` | При включении уведомляет пользователя через `@support`. Ошибки: `User not found`, `Invalid duration_seconds` |
| `set_nios_plus` (`admin_handler.py:593-621`) | `user_id: int`, `enabled: bool` (`True`), `expires_in_days: int\|float` (опц.) | `{"message": "Nios+ enabled\|disabled for @<username>", "is_nios_plus": bool, "nios_plus_expires_at": iso\|null}` | Обновляет `plus_neptun_access` (`trial` если `not enabled or expires_days in (1, 14)`), при включении ставит `status_emoji_shortcode="nios_check"` и вызывает `announce_plus` |
| `admin_clear_bio` (`admin_handler.py:655-666`) | `user_id: int` | `{"message": "User @<username> bio cleared"}` | Обнуляет `User.bio`. Ошибка: `User not found` |

#### Чаты и посты
| `action` | Дополнительные поля запроса | Формат ответа | Возможные ошибки |
|---|---|---|---|
| `admin_list_chats` (`admin_handler.py:669-699`) | `page` (`1`), `page_size` (`50`) | Массив не-DM чатов: `[{"id", "name", "chat_type", "username", "is_banned", "members_count", "created_at"}]` | `Invalid admin password` |
| `ban_chat` (`admin_handler.py:702-717`) | `chat_id: int`, `banned: bool` (`True`) | `{"message": "Chat '<name>' banned\|unbanned"}` | `Chat not found`, `Cannot ban direct chats` |
| `admin_list_posts` (`admin_handler.py:484-518`) | `page` (`1`), `page_size` (`50`) | Массив (`id desc`): `[{"id", "content" (усечён до 100+"..."), "media_path", "author_id", "author_username", "likes", "comments", "created_at"}]` | `Invalid admin password` |
| `admin_delete_post` (`admin_handler.py:720-742`) | `post_id: int` | `{"message": "Post <post_id> deleted successfully"}` | `Post not found` (удаляет `PostReaction`, `PostComment`, файл `media_path`, сам `Post`) |

#### Бейджи (CRUD, выдача, отзыв)
| `action` | Дополнительные поля запроса | Формат ответа | Возможные ошибки |
|---|---|---|---|
| `list_badges` (`admin_handler.py:745-761`) | — | Массив: `[{"id", "name", "description", "icon", "color", "created_at"}]` | `Invalid admin password` |
| `create_badge` (`admin_handler.py:764-780`) | `name: str`, `description` (`""`), `icon` (`"🏅"`), `color` (`"#4f46e5"`) | `{"id", "name", "icon", "color"}` | `Badge name already exists` |
| `delete_badge` (`admin_handler.py:783-795`) | `badge_id: int` | `{"message": "Badge deleted"}` | `Badge not found` |
| `award_badge` (`admin_handler.py:798-820`) | `user_id: int`, `badge_id: int` | `{"message": "Badge awarded"}` | `User not found`, `Badge not found`, `User already has this badge` |
| `revoke_badge` (`admin_handler.py:823-839`) | `user_id: int`, `badge_id: int` | `{"message": "Badge revoked"}` | `User does not have this badge` |

*(Примечание: `admin_handler.py:842-867` также определяет `_init_system_accounts(db)`, однократно активирующий и разбанивающий системные аккаунты `{1, 2, 20, botcreator_id, support_id, niosai_id}`.)*
