# iOS-1: библиотека, импорт, настройки

- Устройства: `QA-iOS-1 Library` (iPhone, UDID 53419F48…, iOS 26.5), `QA-iOS-1 iPad` (UDID EA4E9A13…, iOS 26.5).
- Сборка: Debug-iphonesimulator, коммит 526033e (origin/main), bundle `com.rubleuskia.foreignlanguagelearner`. Первая QA-сборка была подписана без entitlements (`codesign -d --entitlements` → `<dict/>`) — Keychain возвращал -34018 и встроенная библиотека не открывалась (IOS1-07, окружение). С 01:22 — сборка с entitlements, Keychain работает.
- Сеть: в 00:46–00:50 хост `5h6q49tdi4.execute-api.eu-north-1.amazonaws.com` не резолвился системным резолвером Mac (корпоративный DNS 192.168.179.33/34, `getaddrinfo` → EAI_NONAME при рабочем `dig`); приложение показывало «A server with the specified hostname could not be found» + «Brak dostępnych książek». К 01:22 DNS восстановился — окружение, не дефект приложения.
- Язык симулятора: en-GE (системный), интерфейс приложения по умолчанию — русский (по дизайну, `AppLanguage.resolved` → `ru`).
- Время прогона: 2026-12-23 23:21 — 2026-12-24 00:45, дополнение 01:22 — 01:35 на пересобранной сборке с entitlements (`application-identifier` на месте; переустановлена через `simctl install`, данные сохранены). До 00:22 панель симулятора не имела доступа — сценарии проверялись статически (аргументы запуска через `xcrun simctl launch`, запись `interface.language.v1`, `simctl ui appearance`, скриншоты `simctl io`, чтение кода `App/`). После выдачи доступа все интерактивные сценарии прогнаны на устройстве; статические результаты перепроверены.
- Режимы: реальное хранилище (гость, ru → en → pl) для первого запуска, настроек, встроенной библиотеки и аккаунта; `--uitesting --progressive-books-fixture` для полки, импорта и бэкапа — в реальном хранилище гость не может добавлять книги (решение `knowledgebase/decisions/2026-12-23-free-tier-…`), а вход в Google запрещён условиями прогона. В режиме `--uitesting` интерфейс был польским (сохранённый `pl`), это дало дополнительную проверку локализации.
- Скриншоты: `/private/tmp/claude-501/s/218731386410/scratchpad/qa/shots/ios1/`.

## Покрытие

| # | Сценарий | Результат | Комментарий |
|---|---|---|---|
| 1.1 | Чистый первый запуск: пустое состояние, кнопки, вкладки, нет Exams (iPhone, светлая) | ✅ | «Библиотека», «В библиотеке пока нет книг», кнопки «Открыть библиотеку» и «Добавить свою книгу», вкладки Библиотека/Каталог/Словарь/Активность, Exams нет. `01-first-launch-light.png` |
| 1.1 | То же, тёмная тема | ✅ | `02-first-launch-dark.png`; настройки в тёмной теме — `28-settings-dark.png`, контраст в порядке |
| 1.1 | То же, Dynamic Type XXXL | ⚠️ | Кнопки изначально за нижним краем, но экран прокручивается и обе кнопки достижимы — IOS1-01 (Minor). `04-empty-xxxl.png`, `26-xxxl-empty-after-scroll-foreground.png` |
| 1.1 | То же на iPad (светлая, тёмная, XXXL) | ✅ | `10-ipad-empty.png`, `13-ipad-empty-xxxl.png` |
| 1.2 | «Открыть библиотеку» → встроенная библиотека, Mały Książę, тур | ✅ | На сборке с entitlements: «Wbudowana biblioteka» → карточка «Zacznij tutaj: przewodnik po wszystkich przyciskach», Mały Książę, «Polski · Rozdziały: 27 · 46,5 MB», «O autorze», «Pobierz» → «Pobieranie i weryfikacja…» с «Anuluj» (~60 с) → читалка открывается сама, тур «Krok 1 z 8 · Słuchaj i śledź tekst» → «Dalej» → «Krok 2 z 8 · Przewijanie rozdziału» (Wstecz/Dalej) → «Pomiń samouczek» закрывает тур. Повторный вход в библиотеку: «Już w bibliotece» + «Otwórz książkę». На полке: «POLSKI · ROZDZIAŁY: 27 · 1:43:21», 3443 новых форм слов. На первой сборке сценарий был заблокирован Keychain (IOS1-07). `30-builtin-library-loaded.png`, `31-tour-step1.png`, `32-builtin-already-in-library.png` |
| 1.3–1.5 | Подсказки, «Got it», «Continue reading» | ✅ | Тур проверен (см. 1.2), остальные подсказки читалки — зона другого агента. «Czytaj dalej» открывает читалку с плеером ✅ |
| — | Каталог (вкладка) гостем | ✅ | «Darmowe książki», карточка Mały Książę, «Zaloguj się przez Google w ustawieniach, aby otworzyć cały katalog: 3 książki są za darmo», «Dodaj własną książkę». `33-catalog-free-books.png` |
| 1.6–1.7 | «Добавить книгу» → мастер: источники, TXT, «Проверить файлы», обложка, «Review book», «Book added» | ✅ | Источники: «Audio and text» (облако), «Book text», «Audio file», «Audio or video with SRT / VTT». TXT `book.txt` → проверка → 6 встроенных обложек + «Загрузить обложку» → шаг 2: название «book», язык (Polish по умолчанию, сменён на English), «Text book.txt», «Audio tracks 0», словарь чтения «14 unique words» → «Add book» → «Book added / Text only / Start reading» → книга на полке |
| 1.6 | «Добавить свою книгу» гостем в реальном хранилище | ✅/UX | Сразу лист «Войдите через Google, чтобы добавлять книги…»; после «Готово» мастер под ним остаётся рабочим до самого конца и лишь на «Добавить книгу» показывает тот же лист повторно — по дизайну, но см. UX. `21-add-book-guest-gate.png` |
| 3 | «Try an example» | ❌ (док.) | Кнопки в приложении нет, README её описывает — IOS1-06 |
| 3 | Импорт: пустой TXT | ✅ | «Transkrypcja nie może być pusta i musi mieć mniej niż 10 MB.» |
| 3 | Импорт: не-UTF-8 (cp1251) | ✅ | «Wybierz transkrypcję w UTF-8 mniejszą niż 10 MB.» |
| 3 | Импорт: имя файла 196 символов | ❌ | Сырая системная ошибка «The operation couldn’t be completed. File name too long» — IOS1-09. `24-long-filename-raw-error.png` |
| 3 | Импорт: повторный импорт того же TXT | ⚠️ | Создаётся вторая книга «book» без предупреждения. По `docs/BOOK_LIBRARY.md:24` защита от дублей есть только у книг встроенной библиотеки (по catalog ID) — поведение по документации, но пользователь легко получает дубликаты (UX) |
| 3 | Импорт: аудио + SRT (источник «Audio or video with SRT / VTT subtitles») | ✅/UX | Экран «Add material»: Media → `sample-audio.m4a`, Transcript → `crlf-unicode.srt`, язык, «Split into parts», «Reading vocabulary: Unique words 3» → Import. Книга «sample-audio · English · 0:07» появляется на полке. ZIP в этом пикере недоступен. После Import пользователь возвращается на экран выбора источника «What do you have?» без подтверждения (UX) |
| 3 | Импорт ZIP-пакета | ✅ | Единственный путь для ZIP — ⋮ → «Add synchronization» («Choose ZIP»). `full-package.zip` (фикстура без аудио) → «Check files» → понятная ошибка «Missing audio for track one.» Полноценный пакет с аудио под рукой не было |
| 3 | Отмена мастера | ✅ | «Cancel» на шаге 1 и 2, «Back» из review — возврат без мусора на полке |
| 4 | Полка: список (фикстура) | ⚠️ | «1 chapters» — IOS1-03. `03-shelf-fixture.png` |
| 4 | Полка при XXXL | ⚠️ | Переносы внутри слов в фильтрах — IOS1-02. `05-shelf-xxxl.png` |
| 4 | Поиск | ✅ | «audio» → остаётся только «Audio example» |
| 4 | Фильтры «W toku» / «Przeczytane» | ✅/UX | Пусто с «Nie znaleziono książek»; заголовок секции при этом остаётся «Wszystkie książki» (UX) |
| 4 | Удаление свайпом + предупреждение о фразах | ✅ | «Usuń» → alert «Usunąć „Text example”?» / «W słowniku nie ma fraz z tej książki.» / Anuluj–Usuń. Undo не предусмотрен (по коду, не дефект) |
| 5 | Карточка книги, меню ⋮ | ✅ | Пункты: Strony książki / Przewijanie pionowe, Nowe słowa, Zastąp tekst, Dodaj audio (→ после добавления «Zastąp audio»), Dodaj synchronizację, Pliki książki — подписи меняются по состоянию |
| 5 | ⋮ → Dodaj audio (`sample-audio.m4a`) | ⚠️ | Review показывает «Tekst — Add later» (IOS1-05 подтверждён на устройстве, `23-add-later-untranslated-pl.png`); текст последствий говорит, что все дорожки будут заменены, хотя добавляется первая (UX). «Zapisz zmiany» → «Zaktualizowano książkę / Bez synchronizacji / Zacznij czytać»; на полке появляется карточка «Text example · sample-audio · 0:00» |
| 5 | ⋮ → Pliki książki | ✅ | Лист: «Text example / Bez synchronizacji / Język: Angielski / Tekst książki preserved-text.txt», секция «sample-audio»: «Audio: <uuid>.m4a / Bez synchronizacji / Brak czasów słów». Имя аудиофайла показано как UUID, а не исходное (UX) |
| 5 | ⋮ → Replace text (`sample-text.txt`) | ❌ | Step 2 показывает новый файл и «Unique words: 19», «Save changes» → диалог «Replace existing files?» → «Replace and save» → мастер сбрасывается на «Step 1 of 2 · Choose files», ни ошибки, ни «Book updated»; текст книги не заменён (на полке по-прежнему 11 форм слов, в «Book files» — `text.txt`). 2 из 2 — IOS1-11. `35-replace-text-confirm.png`, `36-replace-text-reset-step1-repro2.png` |
| 5 | ⋮ → Add synchronization | ✅ | См. «Импорт ZIP-пакета»: валидация пакета работает, сообщение понятное |
| 5 | Mark read (читалка → ✓) | ✅ | Меню «Oznacz rozdział jako przeczytany / Oznacz całą książkę jako przeczytaną» → alert с числом форм слов (3443), предупреждением о необратимости и блокировке языка → книга 100 %, попадает в фильтр «Przeczytane» |
| 6 | Бэкап: экспорт библиотеки | ✅ | Файл `library-backup-2026-12-23.json` (schemaVersion 1, 3 книги, interfaceLanguage pl) сохранён в On My iPhone → qa. Дата в имени — UTC (локально уже 24.12 00:33) — UX |
| 6 | Бэкап: импорт библиотеки, предпросмотр | ✅ | `library-backup-v1.json` → «Dopasowane książki 0 / 1», «Przywróć» неактивна, «Rozwiąż problemy przed przywróceniem» — как в `docs/DICTIONARY_BACKUP.md` |
| 6 | Бэкап: невалидный файл | ✅ | `invalid/backup-unsupported-version.json` → alert «Kopia zapasowa biblioteki / Nieobsługiwany format lub wersja kopii zapasowej biblioteki.» |
| 6 | Словарь: режимы импорта и предпросмотр | ❌ | Подменю «Merge dictionary / Restore backup / Update translations only» и строки предпросмотра «Restore backup», «Unchanged», «Skipped» на английском в pl-интерфейсе — IOS1-10. `25-dictionary-import-modes-untranslated-pl.png` |
| 6 | Словарь: импорт `dictionary-v3.json` (Restore backup и Merge dictionary) → вкладка «Словарь» | ❌ | Предпросмотр «New entries 2 … New studied words 3» → Apply без ошибок, но вкладка «Dictionary» показывает «0 PHRASES / No saved phrases», фильтр языка — только «🇬🇧 English» без переключателя. Записи фикстуры на `pl`, книг на польском в фикстуре нет — записи недоступны. Воспроизведено дважды (Restore и Merge) — IOS1-12 |
| 7 | Смена языка ru → en → pl без перезапуска | ⚠️ | Все строки настроек, таб-бар, Quick guide и каталог переключаются сразу; заголовок «Библиотека» и кнопка «Назад» остались русскими — IOS1-08. `22-library-title-stale-after-pl.png` |
| 7 | Непереведённые строки | ❌ | IOS1-04 (статически), IOS1-05, IOS1-09, IOS1-10 (на устройстве) |
| 7 | Help and tutorial: Quick guide, Show tips, Reset tips | ✅ | Quick guide открывается, текст читаем (упоминает «audio tracks in a ZIP» — см. UX); Reset tips → встроенная подпись «Tips will appear next time you open the relevant screens.» без диалога |
| 7 | Настройки перевода без ключей, облачный анализ | ✅ | Полей для API-ключей нет; «Enable cloud analysis» переключается гостем, описание «Sign in with Google at the top of Settings to use it» |
| 7 | Экспорт логов | ✅ | Diagnostics → Export logs → `language-learner-logs.json` в On My iPhone → qa; содержимое `[]` (за сессию ничего не накопилось — ожидаемо?) |
| 8 | iPad: сайдбар, раскладка | ✅/UX | Верхняя панель вкладок + «Toggle sidebar»; сайдбар выезжает слева с Library/Catalog/Dictionary/Activity, «Hide Sidebar» закрывает. Список книг на всю ширину (`NavigationStack`, split нет). Из тулбара виден только «Built-in library», остальные (Backup Library, Settings, Add material) за «More» — UX. `11-ipad-shelf.png` |
| 8 | iPad: поворот | ✅ | Landscape: панель вкладок и тулбар на месте, без обрезок; обратно portrait — ок. `27-ipad-sidebar-overflow-landscape.png` |
| 9 | Свернуть/развернуть | ✅ | HOME → повторный запуск: состояние экрана сохранено (прокрученная пустая библиотека XXXL) |
| 9 | Kill посреди импорта | ⏭ | Импорт TXT занимает <1 с; `simctl terminate` во время ~60-секундной загрузки Mały Książę не делал — не хватило бюджета |
| 9 | Dynamic Type XXXL | ⚠️ | 2 экрана iPhone + 1 iPad: IOS1-01, IOS1-02 |
| — | Аккаунт без входа | ✅ | «Account — Guest», кнопка «Sign in with Google» (не нажималась), пояснение про данные аккаунтов, «Premium and free books». Ключей/паролей не вводилось |
| — | Логи за прогон | ✅ | На первой сборке `[AccountSession] Keychain read failed: -34018`; на сборке с entitlements ошибок приложения нет, крэшей нет |

Подготовленные файлы (On My iPhone → `qa/`, путь `~/Library/Developer/CoreSimulator/Devices/53419F48…/data/Containers/Shared/AppGroup/41053975…/File Provider Storage/qa/`): `sample-text.txt`, `sample-audio.m4a`, `audio-and-text.zip`, `full-package.zip`, `empty.txt`, `cp1251.txt`, файл с именем 196 символов, `book.txt`, `library-backup-v1.json`, `dictionary-v1.json`, `dictionary-v3.json`, `*.srt/*.vtt`, `invalid/` (9 файлов). Приложение добавило туда `language-learner-logs.json` и `library-backup-2026-12-23.json`.

## Дефекты

### IOS1-07. Ошибка чтения Keychain блокирует встроенную библиотеку и каталог вместо деградации в анонимный список
- Серьёзность: Minor (на устройстве воспроизводится только при сбое Keychain; в прогоне причиной была QA-сборка без entitlements — окружение, после пересборки с `application-identifier` сценарий 1.2 проходит)
- Область: встроенная библиотека, каталог, обработка ошибок
- Устройство/настройки: iPhone `QA-iOS-1 Library`, реальное хранилище, гость; сборка без entitlements
- Шаги:
  1. Запустить сборку, в которой `SecItemCopyMatching` возвращает -34018 (errSecMissingEntitlement) — например, подписанную без `application-identifier`.
  2. На пустой библиотеке нажать «Открыть библиотеку» или открыть вкладку «Каталог».
- Ожидалось: гость получает анонимный список бесплатных книг (`v1/library/free-books`); ошибка Keychain в худшем случае лишает входа в аккаунт, но не каталога.
- Фактически: «Не удалось получить доступ к сессии аккаунта в Связке ключей.» + «Книг пока нет. Попробуйте позже.»; Refresh не помогает. В каталоге дополнительно показывается пустое состояние поиска «Nie znaleziono książek / Spróbuj innego zapytania». Лог: `[AccountSession] Keychain read failed: -34018`.
- Воспроизводимость: всегда при сбое Keychain
- Доказательства: `shots/ios1/20-builtin-keychain-error.png`; `codesign -d --entitlements :- …/ForeignLanguageLearner.app` → `<dict/>` на первой сборке
- Предполагаемое место в коде: `App/Services/BuiltinLibraryService.swift:165–171` — `books()`/`download()` сначала вызывают `isOperator()` → `KeychainAccountCredentialStore.load()` (`App/Services/AccountSession.swift:38–55`) бросает при любом статусе кроме success/itemNotFound. Ошибку чтения стоит трактовать как «гость» и идти в `free-books`. Для QA-сборок — подписывать с entitlements.

### IOS1-01. Dynamic Type XXXL: на пустой библиотеке кнопки действий изначально за экраном
- Серьёзность: Minor (экран прокручивается, кнопки достижимы; но при открытии видно только заголовок, и нет подсказки, что ниже есть действия)
- Область: библиотека, первый запуск, accessibility
- Устройство/настройки: iPhone, ru/pl, `UICTContentSizeCategoryAccessibilityXXXL`
- Шаги: запустить с `-UIPreferredContentSizeCategoryName UICTContentSizeCategoryAccessibilityXXXL`, посмотреть вкладку «Библиотека», затем прокрутить вниз.
- Ожидалось: хотя бы первая кнопка действия видна без прокрутки, описание не уходит под таб-бар.
- Фактически: до прокрутки видны заголовок и начало описания; после прокрутки обе кнопки видны (на iPad всё помещается).
- Воспроизводимость: всегда
- Доказательства: `04-empty-xxxl.png`, `26-xxxl-empty-after-scroll-foreground.png`, `13-ipad-empty-xxxl.png`
- Предполагаемое место в коде: `App/ContentView.swift:77` — `ContentUnavailableView`; при accessibility-размерах стоит сокращать описание или ставить действия выше.

### IOS1-02. Dynamic Type XXXL: фильтры полки и сортировка переносятся внутри слов
- Серьёзность: Minor
- Область: библиотека (полка)
- Устройство/настройки: iPhone, en (фикстура), XXXL
- Шаги: `--uitesting --progressive-books-fixture -UIPreferredContentSizeCategoryName UICTContentSizeCategoryAccessibilityXXXL`, посмотреть строку фильтров.
- Ожидалось: фильтры перестраиваются вертикально или переносятся по словам.
- Фактически: «All book / s», «In progr / ess», «Re- / cent».
- Воспроизводимость: всегда
- Доказательства: `05-shelf-xxxl.png`
- Предполагаемое место в коде: `App/Views/BookLibraryViews.swift:155–165` — `HStack` без `ViewThatFits` / проверки `dynamicTypeSize.isAccessibilitySize`.

### IOS1-03. Плюрализация «%d chapters»: «1 chapters», «1 глав»
- Серьёзность: Cosmetic
- Область: библиотека, каталог
- Устройство/настройки: iPhone и iPad, en/ru/pl (pl: «Rozdziały: 1» — обходит проблему формой подписи)
- Шаги: фикстура полки, подзаголовки «Combined example», «Audio example».
- Ожидалось: «1 chapter» / «1 глава».
- Фактически: «English · 1 chapters · 0:02».
- Воспроизводимость: всегда
- Доказательства: `03-shelf-fixture.png`, `11-ipad-shelf.png`; `App/ru.lproj/Localizable.strings:487`, `App/en.lproj/Localizable.strings:26`
- Предполагаемое место в коде: `App/Views/BookLibraryViews.swift:278, 387`, `App/Views/CatalogView.swift:170`; в проекте нет `.stringsdict`.

### IOS1-04. Непереведённые строки в «Audio and text» (CloudAlignmentView): «Book title», «Downloading book…»
- Серьёзность: Minor
- Область: импорт (облачная синхронизация), локализация
- Шаги: интерфейс ru/pl → «+» → «Audio and text».
- Ожидалось: плейсхолдер и индикатор на языке интерфейса.
- Фактически (статически): ключей нет ни в одном `Localizable.strings`.
- Воспроизводимость: всегда (на устройстве не подтверждено — экран требует входа)
- Доказательства: `App/Views/CloudAlignmentView.swift:30, 149`
- Предполагаемое место в коде: там же.

### IOS1-05. Мастер импорта: значение «Add later» в строке «Text» не локализуется
- Серьёзность: Minor
- Область: импорт, локализация
- Устройство/настройки: iPhone, pl (подтверждено на устройстве)
- Шаги: ⋮ у книги без аудио → «Dodaj audio» → выбрать `sample-audio.m4a` → «Sprawdź pliki» → строка «Tekst».
- Ожидалось: «Dodaj później» / «Добавить позже» (переводы есть).
- Фактически: «Add later».
- Воспроизводимость: всегда
- Доказательства: `23-add-later-untranslated-pl.png`
- Предполагаемое место в коде: `App/Views/BookImportWizard.swift:167` — `LabeledContent("Text", value: … ?? "Add later")`, `value:` типа `String` не локализуется.

### IOS1-06. README описывает кнопку «Try an example», которой в приложении нет
- Серьёзность: Minor (документация)
- Шаги: `README.md` «First use» vs пустая библиотека и меню «+».
- Фактически: кнопки нет, `grep -rn "Try an example" App Tests` пуст.
- Доказательства: `01-first-launch-light.png`, `README.md:12`
- Предполагаемое место: `README.md:12`.

### IOS1-08. После смены языка интерфейса заголовок «Библиотека» и кнопка «Назад» остаются на старом языке
- Серьёзность: Cosmetic
- Область: настройки, локализация
- Устройство/настройки: iPhone, реальное хранилище
- Шаги:
  1. Библиотека → Настройки → Interface language: ru → en → pl.
  2. Посмотреть кнопку «Назад» в настройках и, вернувшись, заголовок библиотеки.
- Ожидалось: «Biblioteka» / «Wstecz».
- Фактически: кнопка назад и заголовок — «Библиотека» до перезапуска; содержимое экранов и таб-бар при этом переключились.
- Воспроизводимость: всегда
- Доказательства: `22-library-title-stale-after-pl.png`
- Предполагаемое место в коде: `App/ContentView.swift:96` — `.navigationTitle("Library")` литералом (SwiftUI-локализация по bundle, не через `AppLanguage`), поэтому не перерисовывается при смене `interface.language.v1`.

### IOS1-09. Импорт TXT с очень длинным именем файла показывает сырую системную ошибку
- Серьёзность: Minor
- Область: импорт
- Устройство/настройки: iPhone, pl
- Шаги: «Dodaj książkę» → «Book text» → «Wybierz TXT» → файл с именем из 196 символов (`qa/Very long title … .txt`).
- Ожидалось: понятное локализованное сообщение (или имя файла укорачивается при копировании во временную папку).
- Фактически: «The operation couldn’t be completed. File name too long» на английском.
- Воспроизводимость: всегда
- Доказательства: `24-long-filename-raw-error.png`
- Предполагаемое место в коде: `App/Services/BookImportService.swift:89–92` — `candidateName(for: text.lastPathComponent)` сохраняет исходное имя в `transcript-candidates`; с префиксом имя превышает 255 байт (NAME_MAX). Ошибка `POSIXError` не маппится в пользовательское сообщение.

### IOS1-10. Импорт словаря: режимы и строки предпросмотра не переведены
- Серьёзность: Minor
- Область: бэкап словаря, локализация
- Устройство/настройки: iPhone, pl (в ru — то же, ключей нет)
- Шаги: тулбар → бэкап → «Importuj słownik JSON» → подменю; выбрать `dictionary-v3.json` → предпросмотр.
- Ожидалось: «Scal słownik / Przywróć kopię / Tylko tłumaczenia», строки «Bez zmian», «Pominięte».
- Фактически: «Merge dictionary / Restore backup / Update translations only»; в предпросмотре «Restore backup», «Unchanged, 0», «Skipped, 0».
- Воспроизводимость: всегда
- Доказательства: `25-dictionary-import-modes-untranslated-pl.png`
- Предполагаемое место в коде: `App/Services/DictionaryTransferService.swift:127–129` — `rawValue` режимов используется как ключ (`AppLanguage.text(mode.rawValue)` в `LibraryBackupMenu.swift`), ключей нет в `ru/pl.lproj`; `App/Views/DictionaryView.swift:495–496` — `LabeledContent("Unchanged"/"Skipped", …)` без переводов.

### IOS1-11. ⋮ → «Replace text» молча не применяется: мастер сбрасывается на шаг 1
- Серьёзность: Major (функция не работает, пользователь не получает ни результата, ни ошибки)
- Область: карточка книги, обновление ресурсов
- Устройство/настройки: iPhone, `--uitesting --progressive-books-fixture`, en
- Шаги:
  1. На полке у «Text example» открыть ⋮ → «Replace text» → «Choose TXT» → `qa/sample-text.txt` → «Check files».
  2. На «Step 2 of 2 · Review book» (Text: sample-text.txt, Unique words: 19) нажать «Save changes» → в диалоге «Replace existing files?» нажать «Replace and save».
- Ожидалось: «Book updated» со ссылкой «Start reading»; на полке у книги 19 новых форм слов; в «Book files» — новый текст.
- Фактически: мастер мгновенно возвращается на «Step 1 of 2 · Choose files» (пустой «Choose TXT»), без ошибки и без подтверждения. После «Cancel» книга не изменилась: 11 форм слов, «Book files» → `text.txt`, книга не поднялась в сортировке «Recent».
- Воспроизводимость: 2 из 2. Для сравнения ⋮ → «Add audio» на той же книге (без confirmationDialog) завершается «Zaktualizowano książkę» нормально.
- Доказательства: `35-replace-text-confirm.png`, `36-replace-text-reset-step1-repro2.png`, `34-replace-text-back-to-step1.png`
- Предполагаемое место в коде: `App/Views/BookImportWizard.swift:257–258` (`confirmationDialog` → `commit()`), `:332` (`commit`), `.onAppear` `:283–286` (при `item`+`action` и `step == 0` ставит `step = 1` — именно это состояние видно после сбоя, т. е. `@State` мастера пересоздаётся); `App/Views/BookResourceMenu.swift:44` `.sheet(item: $action)`. Гипотеза: `BookResourceUpdateService.apply` меняет `item.resourceRevision` (`BookResourceUpdateService.swift:152`) → родительская карточка перерисовывается и пересоздаёт лист → `.onDisappear { work?.cancel() … }` отменяет задачу → журнал откатывается (`:223`). Нужен воспроизводящий UI-тест на «Replace text» с проверкой текста книги после сохранения.

### IOS1-12. Импортированные записи словаря на языке, для которого нет книги, невидимы во вкладке «Словарь»
- Серьёзность: Major (данные импортируются, но пользователь их не видит и считает импорт неудавшимся)
- Область: словарь, импорт словаря
- Устройство/настройки: iPhone, `--uitesting --progressive-books-fixture` (все книги en), en/pl
- Шаги:
  1. Тулбар → бэкап → «Import Dictionary JSON» → «Restore backup» (или «Merge dictionary») → `qa/dictionary-v3.json` (2 записи `pl`: zamek, Dom).
  2. Предпросмотр «New entries 2 / New studied words 3» → «Apply».
  3. Открыть вкладку «Dictionary».
- Ожидалось: 2 фразы видны (или доступен фильтр «🇵🇱 Polski» в переключателе языка).
- Фактически: «0 PHRASES / No saved phrases», фильтр языка показан как неизменяемая подпись «🇬🇧 English». Переключателя нет, потому что список языков строится только из языков книг.
- Воспроизводимость: 2 из 2 (Restore backup и Merge dictionary)
- Доказательства: шаги выше; `25-dictionary-import-modes-untranslated-pl.png` (предпросмотр)
- Предполагаемое место в коде: `App/Models/SourceLanguage.swift:44–47` — `filterGroups(bookCodes:entryCodes:)` берёт `entryCodes` только когда книг нет вовсе (`bookCodes.isEmpty ? entryCodes : bookCodes`); нужно объединять оба множества. `App/Views/DictionaryView.swift:139–150`.

## Наблюдения по UX (не дефекты)
- Гость в реальном хранилище: лист «Войдите через Google…» показывается сразу при открытии мастера, но после «Готово» мастер остаётся доступен — пользователь выбирает файл, обложку, язык, и только на последней кнопке получает тот же отказ. Логичнее не открывать мастер или заблокировать шаг 1.
- Повторный импорт того же TXT создаёт вторую одноимённую книгу без предупреждения (дубли защищены только для встроенной библиотеки, `docs/BOOK_LIBRARY.md:24`).
- Добавление первого аудио к книге без аудио: текст последствий говорит о замене всех дорожек, а меню называлось «Dodaj audio».
- «Pliki książki»: аудиофайл показан как `<UUID>.m4a`, исходное имя `sample-audio.m4a` пользователь не узнаёт.
- Фильтры «W toku» / «Przeczytane» при пустом результате оставляют заголовок секции «Wszystkie książki».
- Каталог при ошибке сети/Keychain показывает пустое состояние поиска «Nie znaleziono książek / Spróbuj innego zapytania» вместе с текстом ошибки.
- Имя файла бэкапа берёт дату в UTC (`library-backup-2026-12-23.json` в 00:33 24.12 по локальному времени).
- Quick guide упоминает «audio tracks in a ZIP», но мастер новой книги ZIP не предлагает (ZIP остаётся только в legacy-источнике SRT/VTT).
- Приложение стартует на русском при системном en-GE — по дизайну (`knowledgebase/PROJECT.md:53`), но англоязычный пользователь должен сам найти ⚙︎ → язык.
- iPad: из четырёх кнопок тулбара видна только «Built-in library», остальные (бэкап, настройки, «+») за «More», хотя места достаточно (`11-ipad-shelf.png`, `27-ipad-sidebar-overflow-landscape.png`). Кнопка «+» — основное действие, и она спрятана.
- В режиме `--uitesting` интерфейс принудительно английский, но пикер «Interface language» показывает сохранённое «Polski» — только тестовый режим, пользователей не касается.
- После импорта через «Audio or video with SRT / VTT subtitles» пользователь возвращается на экран «What do you have?» мастера без «Book added» — непонятно, что импорт прошёл.
- Оверлей тура («Krok 1 z 8») не виден в дереве accessibility (`inspect` возвращает пустое дерево, пока тур на экране) — VoiceOver-пользователь не дойдёт до «Dalej» / «Pomiń samouczek»; стоит проверить агенту читалки.
- Сетевые ошибки встроенной библиотеки показываются системным `localizedDescription` на языке системы («A server with the specified hostname could not be found.») рядом с польским «Brak dostępnych książek» — смесь языков.
- Экспорт логов дал `[]` — за сессию с ошибкой Keychain в `DiagnosticLog` ничего не попало; возможно, стоит писать туда ошибки AccountSession/BuiltinLibrary.
- `docs/BOOK_LIBRARY.md` говорит про «Sign in under Settings → Built-in library», а в приложении встроенная библиотека открывается кнопкой тулбара.

## Не дотестировано
- Kill посреди импорта (`simctl terminate` во время загрузки Mały Książę) и целостность после него.
- «Add synchronization» с полноценным ZIP-пакетом (с аудио): под рукой была только фикстура без аудио.
- Невалидные SRT из `qa/invalid/` через источник «Audio or video with SRT / VTT».
