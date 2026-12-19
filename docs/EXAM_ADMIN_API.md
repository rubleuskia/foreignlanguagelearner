# Админ-API экзаменов

Контракт административного режима сайта экзаменов (план: `docs/EXAM_ADMIN_WEB_PLAN.md`).
Одни и те же обработчики работают в локальном хосте (`Exams.Admin local … serve`, SQLite)
и в Lambda стека сайта (`Exams.Aws`, DynamoDB + S3).

## Доступ

- Все маршруты начинаются с `/v1/admin/`. Ответы — JSON, `Cache-Control: no-store`.
- Локально: `Authorization: Bearer <token>` из `<storage-root>/.local-api-token`. Страница
  `/admin/` локального хоста получает токен из фрагмента ссылки, которую печатает `serve`
  (`http://127.0.0.1:8774/admin/#token=…`), и держит его в `sessionStorage`.
  Запросы со своего origin разрешены, с чужого — `403 ORIGIN_NOT_ALLOWED`.
- В AWS: access token Cognito пула сайта; Lambda проверяет `token_use=access`, `client_id`
  и наличие группы из `EXAMS_ADMIN_GROUP` (по умолчанию `exam-admins`) в `cognito:groups`.
  Аутентифицированный пользователь вне группы получает `403 EXAM_ADMIN_REQUIRED`;
  сайт показывает ему «Экзамены скоро будут доступны» без данных.
- Ошибки: `{"error":{"code":"…","details":{…}}}`.

## Идентификаторы и цели пометок

- Пакет адресуется парой `exam_id` + `revision` (SHA-256 содержания). У экзамена несколько
  вариантов пакета (`variant`: `v1`, `native-20261125`, `admin-1`, …); вариант — метка
  происхождения revision.
- `id` всех элементов внутри `sections` уникальны в пакете (проверяет валидация).
- Цель пометки (`target`): `exam`, `section:<id>`, `task:<id>`, `item:<id>`, `block:<id>`,
  `option:<id>`, `audio:<task_label>`; к цели можно добавить поле: `item:reading-I-1#prompt`.
  Цель опирается на стабильный id и не зависит от revision: при новой revision пометки
  остаются на месте; если элемента больше нет, пометка показывается как «без элемента».

## Маршруты

| Метод и путь | Что делает |
|---|---|
| `GET /v1/admin/session` | `{admin:true, user}` — проверка входа и роли |
| `GET /v1/admin/flags` | словарь кодов флагов: `{flags:{code:{title,description,severity}}, severities:[…]}` |
| `GET /v1/admin/exams` | индекс; фильтры `level`, `audience`, `q`, `has_questions`, `ready`, `published`, `deferred` (`true`/`false`) |
| `GET /v1/admin/exams/{id}` | запись индекса одного экзамена |
| `GET /v1/admin/exams/{id}/revisions/{rev}` | полный пакет с ключами: `{exam_id, revision, variant, origin, exam, audio, system_notes, summary}` |
| `GET /v1/admin/exams/{id}/revisions/{rev}/student` | проекция без ключей: `{exam, audio}` («как увидит студент») |
| `GET /v1/admin/exams/{id}/revisions/{rev}/assets?path=P` | подписанная ссылка на файл пакета: `{url, media_type, bytes, expires_in}`; `path` — путь из `artifact-manifest.json` или `sources[].path` (PDF, MP3, страницы `evidence/…png`) |
| `GET /v1/admin/exams/{id}/revisions/{rev}/export` | экспорт: JSON-архив `{format:"exam-admin-export/1", exam, audio, artifact_manifest, notes, canonical, exported_at}` с `Content-Disposition: attachment` |
| `GET /v1/admin/exams/{id}/notes` | `{notes:[…]}` — все пометки экзамена |
| `POST /v1/admin/exams/{id}/notes` | `{revision, target, kind, text}` → пометка |
| `PATCH /v1/admin/exams/{id}/notes/{noteId}` | `{status?, text?}` → пометка |
| `PUT /v1/admin/exams/{id}/canonical` | `{revision}` — закрепить вариант → запись индекса |
| `DELETE /v1/admin/exams/{id}/canonical` | вернуть автоматический выбор → запись индекса |
| `GET /v1/admin/exams/{id}/drafts` | `{drafts:[…]}` без содержимого |
| `POST /v1/admin/exams/{id}/drafts` | `{base_revision}` → черновик |
| `GET /v1/admin/exams/{id}/drafts/{draftId}` | черновик с содержимым |
| `PUT /v1/admin/exams/{id}/drafts/{draftId}` | `{expected_version, operations:[…]}` → черновик; `409 DRAFT_VERSION_CONFLICT` |
| `DELETE /v1/admin/exams/{id}/drafts/{draftId}` | отказаться от черновика |
| `POST /v1/admin/exams/{id}/drafts/{draftId}/publish` | `{}` → отчёт dry-run; `{import_id, manifest_digest, transaction_id}` → commit |
| `GET /v1/admin/exams/{id}/audit` | `{events:[{at, actor, action, target, details}]}` |

## Объекты

**Запись индекса** (`GET /v1/admin/exams`):

```json
{
  "exam_id": "pl-b1-2021-01-adults", "title": "…", "level": "B1", "audience": "adults",
  "session": {"year": 2021, "label": "…", "start_date": "2021-01-30", "end_date": "2021-01-31"},
  "deferred": false,
  "variants": [{"variant": "native-20261125", "revision": "…", "origin": "sources", "date": "2026-11-25",
                "modified_at": "…", "review_state": "…", "published": false, "based_on": null}],
  "canonical": {"variant": "…", "revision": "…", "mode": "auto", "pinned_by": null, "pinned_at": null,
                "newer": null, "auto_variant": "…"},
  "published_revision": "…", "receipt_revision": "…", "progress_divergence": false,
  "review": {"state": "…", "ready_for_import": false, "human_listening_review_performed": false,
             "flags": [{"code": "oral_source_missing", "severity": "warning", "title": "…"}]},
  "sections": [{"id": "listening", "title": "…", "status": null, "note": null, "max_score_source_status": null,
                "interactive": true, "task_count": 5, "item_count": 30, "blockers": 0, "warnings": 2}],
  "counts": {"items": 137, "manual": 6, "ai": 10, "ambiguous": 2, "unresolved_source_notes": 0,
             "open_questions": 0, "open_info": 0, "open_issues": 0, "system_blockers": 0, "system_warnings": 3},
  "audio": {"review_status": "requires_listening_review", "human_listening_review_performed": false},
  "open_drafts": 0
}
```

- `canonical.mode`: `auto` — самый свежий вариант (решение 7), `pinned` — закреплён вручную.
  `newer` — более свежий вариант, чем закреплённый или чем основа опубликованной из
  админки revision: UI предлагает переключиться.
- `progress_divergence`: самый свежий вариант — промежуточный `native-progress`, а
  опубликован другой.

**Системная пометка** (`system_notes[]`): `{target, code, severity, title, description, source}`,
`source` — откуда флаг (`review.quality_flags`, `review.pending`, `section.status`,
`grading.rubric.interpretation_status`, `ai_assessment.prompt_verification`, `audio.review_status`,
`session.date_provenance_note`). Системные пометки не хранятся: их выводит сервер из пакета.

**Пометка человека**: `{id, exam_id, revision, target, kind: question|info|issue, text,
status: open|resolved, author, created_at, updated_at}`.

**Черновик**: `{id, exam_id, base_revision, version, state: open|published|discarded,
content: {exam, audio}, validation: {valid, errors: [{path, message}]}, published_revision,
created_by, created_at, updated_at}`. Черновик сохраняется и при ошибках валидации;
публикация возможна только при `valid: true`.

**Операции черновика** — JSON Patch (RFC 6902: `add`, `remove`, `replace`, `move`, `test`)
над документом `{exam, audio}`. Сегмент пути `@<id>` выбирает элемент массива по `id`
(для `audio.tasks` — по `task_label`), `-` — добавление в конец:
`/exam/sections/@reading/tasks/@reading-I/items/@reading-I-2/prompt`. Новые id не могут
совпадать с удалёнными ранее id этого экзамена (`409 EXAM_ID_RETIRED`). Сервер сам
пересобирает производные данные: `ai_assessment` (из текста задания и рубрики) и `revision`.

**Публикация**: сервер собирает новый пакет (оригиналы PDF/MP3 и остальные файлы базового
пакета без изменений, новые `exam.json`/`audio.json`, пересчитанный `artifact-manifest.json`),
выполняет существующий dry-run и возвращает отчёт. Commit — только по явному второму запросу
с `import_id` и `manifest_digest` из отчёта. Новая revision регистрируется как вариант
`admin-<n>` с `based_on` = базовая revision и становится канонической автоматически, если
экзамен не закреплён вручную.

## Хранение

Данные админки живут только в базе сайта (решение 9); `ExamSources` и опубликованные
объекты не меняются.

- Локально — таблицы `admin_*` в `<storage-root>/exams.sqlite3`: закрепления, пометки,
  черновики, удалённые id, варианты `admin-<n>`, аудит. Новые пакеты админ-публикации
  собираются во временном `<storage-root>/admin-builds/` и проходят тот же `Prepare`/`Commit`,
  что и `import`.
- В AWS — та же таблица DynamoDB экзаменов: `ADMIN_PINS`, `ADMIN_NOTES`, `ADMIN_DRAFTS`,
  `ADMIN_RETIRED#<exam>`, `ADMIN_VARIANTS`/`ADMIN_VARIANT_REVISIONS`, `ADMIN_AUDIT#<exam>`.
  Содержимое черновика хранится в самой записи сжатым gzip (`content_gz`, до 350 КБ) —
  отступление от плана (там S3): версия черновика и содержимое меняются одной условной
  записью, а самый большой пакет (≈1,7 МБ JSON) сжимается до ≈70 КБ.
- Публикация в AWS копирует неизменные файлы базовой revision на стороне S3 (`CopyObject`,
  проверка SHA-256), загружает новые `exam.json`, `audio.json`, `artifact-manifest.json` и
  регистрирует revision той же транзакцией, что и импорт из CLI. Первичная публикация пакетов
  по-прежнему идёт из CLI (`Exams.Admin cloud … import`).

## Развёртывание

Код стека — `ExamWebStack` (`infra/dotnet`). Он ничего не создаёт сам: деплой идёт
по общему процессу из CI `main`. После развёртывания:

1. Единственного администратора создают вручную (самостоятельная регистрация выключена)
   в пуле из выхода `UserPoolId`: пользователь с подтверждённым email, затем членство
   в группе `exam-admins`. Например, `aws cognito-idp admin-create-user` с
   `email_verified=true` и `aws cognito-idp admin-add-user-to-group --group-name exam-admins`.
   Пользователь вне группы после входа видит «Экзамены скоро будут доступны».
2. Адрес админки — выход `AdminUrl` (`https://<раздача>/admin/`). Его же ставят в
   `EXAM_WEB_BASE_URL` сборки iOS (без `/admin/`).
3. Каталог наполняется через существующий dry-run/commit; админка публикует новые
   revision тем же путём.

Ограничения CloudFront:

- `/admin` без завершающего слеша не перенаправляется (ключа `admin` в бакете нет,
  ответ 403). Ссылки приложения и выход `AdminUrl` всегда ведут на `/admin/…`.
- Маршруты SPA без расширения (`/admin/exams/<id>`) функция `AdminSpaRewrite`
  отдаёт как `/admin/index.html`; файлы админки не кэшируются.
