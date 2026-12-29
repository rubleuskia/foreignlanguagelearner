# План реализации Android-приложения — полной копии iOS

Дата: 22 декабря 2026. Описывает код `origin/main@2c51678`. Экзамены (`Exam*`, вкладка «Экзамены»,
`web/`, `tools/exam-digitizer`) в план не входят: домен заморожен (`AGENTS.md`). Инвентарь iOS-приложения
ниже снят с кода, а не с документов: часть документов (`MOBILE_UX_REDESIGN.md`, `TRANSLATION_REQUEST_SETTINGS.md`,
`DICTIONARY_BACKUP.md` про ключ OpenAI) устарела, и там, где они расходятся с кодом, источником истины считается код.

## 0. Статус выполнения

| Фаза | Состояние | PR |
| --- | --- | --- |
| 0 Фундамент | готово 2026-12-22; DataStore устройства — один на процесс (`DeviceDataStore`) и один открытый профиль на процесс (`ProfileScopeManager` закрывает профиль другого менеджера), чтобы инструментальные тесты с компонентом Hilt на каждый тест не падали на «multiple DataStores active for the same file»; прогон на эмуляторе: 21 тест, 20 проходят, один `@Ignore`, 2026-12-23 | #157, см. запись в CHANGELOG за 2026-12-23 |
| 1 Ядро `core` | готово 2026-12-22, golden-фикстуры в `Tests/Fixtures/`; 2026-12-23 доведено до 311 тестов: циклы по входам в 26 тестах стали именованными под-кейсами (JUnit `@TestFactory`), добавлен `InterfaceLanguageTests`; `ReaderSelectionTapTests`, `CrossPageSelectionTests`, `SyncReportTests` и `VocabularyIndexTests` живут в `reader`, `network` и `data` рядом со своими реализациями | #161, см. записи в CHANGELOG за 2026-12-22 и 2026-12-23 |
| 2 Хранилище, библиотека, импорт | готово 2026-12-22; временные копии алгоритмов в `data` заменены на `core` 2026-12-23, бэкап экспортирует и восстанавливает настоящий документ | #160, см. запись в CHANGELOG за 2026-12-23 |
| 7 Активность | готово 2026-12-23: `data/activity` (история, снимок, кэш `statistics-v1.json`, драйвер рекордера), вкладка `ActivityScreen` с графиком на `Canvas`, `ActivityTracking` для ридера и плеера; ридеры и плеер подключены к нему 2026-12-23 (`ReaderActivityTracking` → `ActivityTracking`, `LevelChangeSink` → история активности) | см. записи в CHANGELOG за 2026-12-23 |
| 8 Аккаунты | готово 2026-12-23: вход Google через Custom Tabs, `AccountModel` со сменой профиля через Hilt-скоуп, перенос гостя, экран настроек и аккаунта; «Сменить аккаунт» ждёт регистрации `fll://operator/callback` как sign-out URL, удаление аккаунта на сервере — отдельная задача (чеклист) | см. запись в CHANGELOG |
| 5 Словарь и переводы | частично 2026-12-23: хранилище словаря, координаторы переводов (ML Kit на устройстве, шлюзы облачного анализа как интерфейсы с заглушками), экраны словаря, карточки фразы и редактора границ аудио; сетевая часть (`AccountSession`, клиенты переводов, каталога и облака) смержена 2026-12-23 (#164); шлюзы подключены к `ContextAnalysisService` / `WordExplanationService`, sheet «Объяснить» и док ридеров работают через `SelectionDictionaryActions` 2026-12-23; настройки облачного анализа — экран настроек | см. записи в CHANGELOG за 2026-12-23, #164 |
| 3 Читалка | готово 2026-12-23: текстовый движок `reader` (вертикальный и постраничный режимы, выделение, док, меню «Aa», выбор главы) и экран `ReaderScreen` с `ReaderViewModel`; швы `ReaderDictionaryActions` / `ReaderActivityTracking` забинжены на словарь и рекордер активности, автоперевод страницы (`BookAutoTranslationCoordinator`) подключён к пейджеру 2026-12-23 | см. записи в CHANGELOG за 2026-12-23 |
| 4 Воспроизведение | готово 2026-12-23: Media3-контроллеры и сессия (ранее), `RoomPlaybackPositionStore`, панель плеера в читалке, отметка главы прочитанной по концу дорожки | см. записи в CHANGELOG за 2026-12-23 |
| 9 Операторские функции | готово 2026-12-23: вкладка «Каталог» (полки, жанры, поиск, страница книги, очередь импортов, кэш `BookCatalog/metadata.json` на час, опрос `book-alignments` раз в 5 с в foreground, автозагрузка импортов этой сессии), мастер облачного выравнивания (`Route.CloudAlignment`; пункт «Облачная синхронизация» в меню «+» библиотеки, как в iOS между «Добавить книгу» и «Видео YouTube», добавлен 2026-12-23), `SyncReportSheet` (открывается из меню ⋮ ридера с захватом момента и паузой, как `syncReportButton` iOS, 2026-12-23); смена аккаунта блокируется, пока каталог качает (`CatalogActivity` поверх `CatalogModel.busy`, сообщение iOS, 2026-12-23); модели живут в `app`, потому что `network` зависит от `data` | см. записи в CHANGELOG за 2026-12-23 |
| 6 Раунды повторения и аудирование | готово 2026-12-23: `data/learning` (`LearningSessionStore` поверх `core`: пул, чекпоинт под ключами iOS, ответ и событие активности в одной транзакции Room, Undo 3 с; `ListeningSessionStore`, `PracticeSettings`), экраны `RoundStartSheet`, `LearningSessionScreen` (свайпы 30/80 dp и 1,5×, подсказка на первых трёх, перехват «Назад»), `ListeningPracticeScreen`, секция интервалов в настройках; `ListeningChoicesGateway` подключён к `AccountTranslationClient.listeningChoices` через `AccountListeningChoicesGateway` с той же гейт-логикой, что у шлюзов словаря, 2026-12-23 | см. записи в CHANGELOG за 2026-12-23 |
| 11 Онбординг и планшеты | готово 2026-12-23: четыре подсказки и тур с ключами iOS (`ui/onboarding`, `ui/tour`, реестр якорей по `testTag`), «Быстрое руководство», «Показывать подсказки», «Сбросить подсказки» в настройках; двухколоночная библиотека и плеер сбоку в ридере от 800 dp; переключатель «Различать без цвета»; подсказка практики показана наверху `RoundStartSheet` (как в iOS, когда у языка есть фразы) 2026-12-23 | см. записи в CHANGELOG за 2026-12-23 |
| 12 Релиз | механика готова 2026-12-23: `publish-android.yml` (ручной запуск: версия, versionCode, трек, статус релиза; CI → `bundleRelease` с upload-ключом из окружения `google-play` → internal testing через `r0adkll/upload-google-play` с `mapping.txt` → артефакт на 30 дней), signing config с fallback на debug-ключ, бандл без языковых сплитов, `docs/RELEASING.md` (Android), чеклист «Google Play», `knowledgebase/PROJECT.md`, `docs/THIRD_PARTY_NOTICES.md` (AppAuth и Vico не используются). Остались действия владельца: приложение в Play Console, Play App Signing и upload-ключ, секреты в GitHub, сервисный аккаунт, первый черновой релиз, листинг, Data safety, рейтинг, ссылка на удаление аккаунта, targetSdk 36 | см. запись в CHANGELOG за 2026-12-23 |
| 10 YouTube | импорт убран 2026-12-24 (PR 204), остался ридер сохранённых видео; было готово 2026-12-23: `data/youtube` (модель и проверка, allowlist, миниатюры, добавление и замена субтитров), экраны импорта и ридера с `WebView` + `addJavascriptInterface`, share-intent, copy-task для `Shared/YouTubeCapture.js`, Node-тест страницы плеера; пункт меню «Видео YouTube» в библиотеке и диспетчеризация `Route.reader(item)` → `Route.YouTubeReader` / `Route.Reader` добавлены 2026-12-23, док YouTube-ридера работает через общий `ReaderDictionaryActions` | см. записи в CHANGELOG за 2026-12-23 |

## 1. Цель и критерий «полной копии»

Android-приложение повторяет iOS-приложение один в один по функциям, данным и бэкенду:

- те же четыре вкладки — Библиотека, Каталог, Словарь, Активность — и те же экраны внутри них;
- та же модель данных, те же правила обучения, статистики и завершения чтения (вплоть до тех же юнит-тестов);
- байт-совместимые переносимые форматы: пакет книги `.book.zip`, словарь JSON v3, бэкап библиотеки, SRT/WebVTT,
  сайдкар таймингов слов. Бэкап, снятый на iPhone, восстанавливается на Android и наоборот;
- тот же бэкенд, те же маршруты, тот же пул Cognito, тот же Google-аккаунт и профили; данные обучения, как и на iOS,
  никуда не выгружаются;
- те же три языка интерфейса (ru по умолчанию, en, pl), те же шесть языков книг и русский как язык перевода.

Копия «функциональная», а не «пиксельная»: вид следует Material 3 с той же тёплой «редакторской» палитрой и шрифтами
(serif для заголовков и текста книги), а не стеклу iOS 26. Отклонения, которых не избежать, перечислены в разделе 4;
каждое из них — осознанное решение, записываемое в `knowledgebase/DECISIONS.md` при реализации.

## 2. Что именно копируем: инвентарь iOS-приложения

Объём: `App/` ≈ 20,4 тыс. строк Swift (без экзаменов ≈ 19 тыс.), из них экраны ≈ 9,8 тыс. Юнит-тестов 335 (без экзаменов),
UI-тестов 71. Ниже — то, что должно появиться на Android, с размером iOS-реализации как мерой объёма.

### 2.1 Оболочка

| Элемент | iOS | Что переносим |
| --- | --- | --- |
| Вкладки | `ContentView.swift`: Library, Catalog, Dictionary, Activity; на iPad в верхней строке | Bottom navigation на телефоне, NavigationRail на планшете |
| Запуск | `ForeignLanguageLearnerApp.swift`: выбор профиля, контейнер данных на профиль, пересоздание дерева при смене аккаунта | То же: `ProfileScope` со своей базой Room, координатором переводов и индексом словаря |
| Фоновые задачи при старте | backfill кулдаунов, `recover` переводов, восстановление файловых транзакций, старт индекса словаря, опрос каталога каждые 5 с в foreground, проверка входящих YouTube | Те же задачи в `Application`/`MainActivity` и `WorkManager` там, где нужно пережить смерть процесса |
| Онбординг | `OnboardingViews.swift`: 4 подсказки-popover, ключи `onboarding.*`; `GuidedTour.swift`: тур по кнопкам ридера на «Маленьком принце» в два этапа | Те же подсказки и тур; якоря шагов через `Modifier.onGloballyPositioned`; те же ключи и порядок пропуска отсутствующих шагов |
| Язык интерфейса | `AppLanguage`: ru/en/pl, ключ `interface.language.v1`, смена без перезапуска | `AppCompatDelegate.setApplicationLocales` + те же ключи; строки из одного источника (см. 5.6) |
| Тема | `Theme.swift`, `NativeDesign.swift`: фон #15130F/#F7F2E8, поверхность #221F19/#FFFCF5, акцент #E8B36A/#8A5A14, serif 21 pt × масштаб 0,75–1,75 | Material 3 `ColorScheme` с теми же цветами, `FontFamily.Serif`, масштаб текста книги в DataStore |

### 2.2 Библиотека и импорт

| Экран / сервис | iOS (строк) | Содержание |
| --- | --- | --- |
| Полка | `BookLibraryViews.swift` (503) | поиск, фильтр Все/В процессе/Прочитано, герой «Продолжить чтение», список с обложкой, прогрессом, бейджем новых слов и числом фраз, удаление свайпом с предупреждением о фразах |
| Карточка книги | там же | обложка, статистика слов, provenance, список глав с переходом в ридер |
| Меню ресурсов | `BookResourceMenu.swift` (75), `YouTubeResourceMenu.swift` (24) | добавить/заменить текст, аудио, синхронизацию; обновить аудио фраз; файлы книги |
| Мастер импорта | `BookImportWizard.swift` (408), `BookCoverPicker.swift` (65), `BookImportService.swift` (602), `BookManifest.swift` (224) | три шага: источник (TXT, аудио, ZIP аудио + текст, полный пакет), файлы, проверка; обложки (6 встроенных, из ZIP, своя); порядок треков; предпросмотр словаря; транзакционный коммит с откатом |
| Старый импорт | `ImportItemView.swift` (144), `MediaImportService.swift` | аудио/видео + SRT/VTT/TXT, деление на части |
| Встроенная библиотека | `BuiltinLibraryView.swift` (113), `BuiltinLibraryService.swift` (180), `BookDownloadService.swift` (126) | список с бэкенда, загрузка с проверкой размера и SHA-256, «Маленький принц» первым |
| Бэкап | `LibraryBackupMenu.swift` (163), `LibraryBackupService.swift` (373), `DictionaryTransferService.swift` (511) | экспорт `library-backup-YYYY-MM-DD.json`, импорт бэкапа и словаря с предпросмотром и режимами merge/restore/translations |
| Файловые транзакции | `LibraryFileTransactionService.swift`, `BookResourceUpdateService.swift` (226) | staging, журналы импорта/удаления/ресурсов, корзина, восстановление при запуске |

### 2.3 Ридер — самая дорогая часть

| Элемент | iOS (строк) | Содержание |
| --- | --- | --- |
| Диспетчер | `ReaderView.swift` (342) | локальный ридер (один файл, части, видео) или YouTube-ридер |
| Аудиокнига | `BookReaderView.swift` (418), `BookPlaybackController.swift` (177), `BookTimeline.swift` | режим трека/всего текста, панель плеера, главы, скорость, отчёт о рассинхроне, завершение трека по концу аудио, обновление таймингов слов из ZIP |
| Вертикальный текст | `TranscriptTextView.swift` (568), `TranscriptLayoutManager.swift` (109) | подсветка активной реплики, пунктирное подчёркивание новых слов, акцентное — для автопереведённых предложений, следование за аудио (строка в 35–60 % экрана), сохранение позиции чтения, выделение тапом |
| Страницы | `BookPagedTranscriptView.swift` (299), `StableBookPager.swift` (225) | пагинация без разрыва реплик, кэш ±1 страница, следование за аудио, блокировка перелистывания при незавершённом автопереводе |
| Выделение | `CrossPageSelection.swift` (400) | правила тапа (первый тап — слово, соседний — расширить, крайний — сузить), долгое нажатие, два хэндла, удержание у края 0,55 с перелистывает страницу |
| Док выделения | `ReaderSelectionDock.swift` (400), `SelectionTranslationView.swift` (172) | быстрый перевод (словарь, затем на устройстве), «В словарь» с Undo, «Объяснить», «Слушать», «Предложение», «Копировать» |
| Автоперевод | `BookAutoTranslationCoordinator.swift` (323), `ReaderTranslationControls.swift` (98) | перевод предложений с новыми словами на видимой странице через бэкенд, кэш в базе |
| Прочее | `ChapterPickerView.swift`, `ReadingVocabularyViews.swift` (253), `ReaderLayoutView.swift` | выбор главы, меню «Завершить» (глава/книга) с подтверждением, статус индекса словаря |

### 2.4 Словарь и практика

| Экран | iOS (строк) | Содержание |
| --- | --- | --- |
| Словарь | `DictionaryView.swift` (475) | счётчики уровней, выбор языка-источника, «Продолжить раунд», «Повторить N фраз», «Слушать фразы», фильтры, поиск, группировка по книге, удаление с Undo |
| Карточка фразы | `DictionaryEntryPage.swift` (564) | аудио фразы/предложения, правка перевода, цитата с контекстом, разбор по словам, заметка и предпочтительное значение, уровень, меню (перевести заново, поделиться, удалить) |
| Границы аудио | `PhraseAudioEditing.swift` (283) | слайдер с двумя хэндлами, окно ±5 с, сдвиг числом, предпрослушивание |
| Раунд | `RoundStartSheet.swift` (131), `LearningSessionView.swift` (862), `LearningSwipeModifier.swift` (72), `LearningRoundState.swift` (457) | размер раунда, «добавить отдыхающие», предпросмотр новых фраз, карточка-вспоминание, свайп влево/вправо, Undo 3 с, чекпоинт, экран итогов |
| Слушание | `ListeningPracticeView.swift` (311) | до 10 карточек, 4 варианта с бэкенда или 3 локальных дистрактора, промахи поднимаются в следующем раунде |
| Настройки | `PracticeSettingsView.swift` (53) | кулдауны уровней 1–3 (24/72/96 ч) |

### 2.5 Активность, аккаунт, облако, YouTube

| Экран | iOS (строк) | Содержание |
| --- | --- | --- |
| Активность | `ActivityDashboardView.swift` (356), `ActivityStatisticsCache.swift` (191), `ActivityTimeRecorder.swift` (97) | день/неделя/месяц, карточки метрик, столбчатый график, прогресс уровней, календарь серии, последние переходы; недели с понедельника, DST |
| Аккаунт и настройки | `AccountViews.swift`, `ContextualTranslationSettingsView.swift`, `AccountSession.swift` (250), `CognitoLogin.swift` (121), `AccountModel.swift` (206), `ProfileStorage.swift` (145) | вход Google через Cognito (PKCE), перенос данных гостя, выход с отзывом токена, язык интерфейса, подсказки, переключатель облачного анализа, экспорт логов |
| Каталог | `CatalogView.swift` (244), `CatalogService.swift` (223), `CatalogCache.swift` | только для операторов: полки, жанры, поиск, карточка с выдержкой, запуск импорта на сервере, очередь запросов |
| Облачное выравнивание | `CloudAlignmentView.swift` (178), `CloudAlignmentModel/Service/Files.swift` (403) | мастер: аудио + TXT/EPUB → ZIP ≤ 100 МБ → presigned PUT → `complete` → `start` → опрос → импорт результата; черновик переживает перезапуск |
| Отчёт о рассинхроне | `SyncReportSheet.swift` (76), `SyncReportService.swift` (139) | снимок момента, вид проблемы, комментарий, `POST /v1/sync-reports` |
| YouTube | `YouTubeImportView.swift` (183), `YouTubeReaderView.swift` (80), `YouTubePlayback.swift` (86), `Shared/YouTubeCapture.js`, `YouTubeShare/` | встроенный браузер m.youtube.com с инъекцией `YouTubeCapture.js`, захват субтитров json3, ридер с iframe-плеером и мостом позиции, Share Extension из Safari |

### 2.6 Данные и форматы, которые обязаны совпасть байт в байт

Полный разбор — в отчётах по `App/Models`, `App/Services` и `docs/book.schema.json`, `docs/dictionary.schema.json`,
`docs/WORD_AUDIO_TIMINGS.md`, `docs/DICTIONARY_BACKUP.md`. Главное:

- **Семь сущностей базы** (`LearningItem`, `DictionaryEntry`, `ReadVocabularyWord`, `ReadVocabularyBatch`,
  `UserActivityEvent`, `SentenceTranslation`, `BookSentenceTranslation`) без связей, с UUID-ссылками и аддитивной схемой.
- **Разметка хранилища на профиль:** `default.store`, `Library/<uuid>/{transcript.txt, audio/, subtitles/, word-timings/,
  manifest.json, cover.jpg, provenance.json, source.epub, resource-updates/}`, журналы `ImportJournals`, `DeleteJournals`,
  `ResourceJournals`, staging и корзина; производный `VocabularyIndex/index-v1.sqlite`; кэши `Activity`, `VocabularyPositions-v1`.
  Гость живёт в корне, аккаунты — в `Profiles/<id>/`; перенос гостя в пустой аккаунт один раз, всё или ничего.
- **Ключи настроек** с префиксами `source-language.`, `learning.`, `onboarding.` — на профиль; `interface.language.v1`,
  `reader.*`, `account.*` — на устройство; `contextAnalysis.cloudEnabled` — свой у каждого профиля (с 2026-12-24).
- **Пакет книги** `manifest.json` (`format: foreign-language-learner.book`, `schemaVersion: 1`, треки, `textMapping`,
  нормализация `aligner-nfc-whitespace-v1`), запрет неизвестных ключей, правила путей, лимиты (ZIP 4 ГиБ, 100 треков,
  субтитры 50 МБ), обложка по имени `cover.*`.
- **Сайдкар таймингов слов** `{schemaVersion, trackID, audioSHA256, textSHA256, words[]}` с проверкой один-к-одному с токенами `\S+`.
- **Словарь JSON v3** и **бэкап библиотеки v1** с их правилами кодирования: ключи отсортированы, слэши не экранируются,
  UUID в верхнем регистре, даты словаря — ISO-8601 с долями секунды, даты бэкапа и чекпоинтов — Double секунд от 2001-01-01
  (Swift по умолчанию), словари с UUID-ключами — плоский массив `["UUID", 2, "UUID", 1]`.
- **Алгоритмы:** токенизатор v1 (`\p{L}[\p{L}\p{M}]*(?:['’]\p{L}[\p{L}\p{M}]*)*`, NFC → `’`→`'` → lowercase en_US_POSIX → NFC),
  парсер SRT/VTT, поиск активной реплики («последняя начавшаяся»), полуоткрытая шкала треков, порядок пула раунда
  (промахи слушания → повторы 2–3 → новые с квотой `limit/3` → до двух выученных на 30-дневную проверку → остаток),
  кулдауны (24/72/96/720 ч), блок повышения после 4 ошибок, отпечаток книги для бэкапа, статистика активности и серии,
  рекордер времени (тики ≤ 5 с, разрез по полуночи, сброс каждые 15 с).

### 2.7 Бэкенд: что должно вызываться без изменений

Конфигурация захардкожена в `AccountSession.swift` и `BuiltinLibraryService.swift` (Info.plist-ключи никем не задаются):
client id `6lsol40jf4jq189v89ar5o73cu`, hosted UI `https://fll-operator-558378327643.auth.eu-north-1.amazoncognito.com`,
API `https://5h6q49tdi4.execute-api.eu-north-1.amazonaws.com`, callback `fll://operator/callback`.

| Группа | Маршруты | Авторизация |
| --- | --- | --- |
| Вход | `/oauth2/authorize` (PKCE S256, `identity_provider=Google`, scope `openid email profile aws.cognito.signin.user.admin`), `/oauth2/token`, `/oauth2/revoke` | публичный клиент без секрета |
| Модельные запросы | `POST /v1/context-analyses`, `POST /v1/word-explanations`, `POST /v1/listening-choices`, `GET /v1/requests/by-key/{key}` | Bearer, `Idempotency-Key`, точный набор полей, опрос 0,5→4 с с бюджетом 30 с, одна повторная попытка после 401 и при сетевой ошибке, до двух при `503 DEADLINE_TOO_CLOSE` |
| Встроенная библиотека | `GET /v1/library/free-books`, `GET /v1/library/free-books/{id}/download` (анонимно); `GET /v1/library/books`, `…/{id}/download` (оператор) | presigned S3 только на `s3[.dualstack].eu-north-1.amazonaws.com` / `s3.amazonaws.com`, проверка размера и SHA-256 |
| Каталог | `GET /v1/catalog/books[?cursor]`, `GET /v1/catalog/books/{id}`, `POST /v1/catalog/books/{id}/import` | оператор |
| Выравнивание | `POST /v1/book-alignments`, `GET …`, `GET …/{id}`, `POST …/{id}/upload`, `PUT <presigned>`, `POST …/{id}/complete`, `POST …/{id}/start`, `GET …/{id}/result` | оператор |
| Отчёты | `POST /v1/sync-reports` | оператор |
| Не наш бэкенд | `i.ytimg.com` миниатюры, `wolnelektury.pl` обложки, YouTube iframe API и `/api/timedtext` | — |

Ошибки `{"error":{"code":"…"}}` и их отображение (`TRIAL_EXHAUSTED`, `ADMISSION_UNAVAILABLE`, `OPERATOR_REQUIRED`,
`RESULT_EXPIRED`, `outcome_unknown`) копируются из `ContextAnalysisError.userMessage`.

## 3. Архитектура Android-приложения

### 3.1 Стек

| Область | Выбор | Почему |
| --- | --- | --- |
| Язык и UI | Kotlin 2.x, Jetpack Compose + Material 3, Navigation Compose | единственный современный путь; Compose даёт `TextMeasurer` и `drawBehind`, без которых не повторить ридер |
| minSdk / target | minSdk 26, targetSdk 35 | ICU-токенизация и `java.time` без костылей; ML Kit и Media3 требуют ≥ 21, но 26 упрощает всё остальное. Планшеты поддерживаются через `WindowSizeClass` |
| База | Room поверх SQLite, один файл `default.db` на профиль | прямая замена SwiftData; индекс словаря — отдельный SQLite с той же схемой, что `index-v1.sqlite` |
| Настройки | DataStore Preferences: устройство — `device.preferences_pb`, профиль — `ProfileDefaults.preferences_pb` в папке профиля | повторяет разделение `ProfileDefaults.plist` |
| Секреты | `EncryptedSharedPreferences`/Keystore (`AES256_GCM`), без облачного бэкапа (`android:allowBackup="false"` + `dataExtractionRules`) | аналог Keychain `WhenUnlockedThisDeviceOnly` |
| Сеть | OkHttp + kotlinx.serialization | сортировка ключей и неэкранированные слэши задаются явным сериализатором; Retrofit не нужен, маршрутов немного |
| JSON-форматы | kotlinx.serialization с собственными сериализаторами UUID (верхний регистр), дат (ISO-8601 с долями / Double от 2001), `Map<UUID,Int>` как плоского массива | байт-совместимость с Swift `JSONEncoder` |
| Аудио | Media3 ExoPlayer + `MediaSessionService` (foreground service `mediaPlayback`) | фон, уведомление, Bluetooth-кнопки, `setPlaybackSpeed`, клипы через `ClippingConfiguration` или контроль позиции |
| Видео | Media3 `PlayerView` | локальное видео в старом ридере |
| Перевод на устройстве | ML Kit Translation (en/fr/es/de/it/pl → ru) | единственный офлайн-аналог Apple Translation; см. 4.1 |
| Вход | AppAuth-Android (Custom Tabs, PKCE) с тем же клиентом Cognito и тем же `fll://operator/callback` | без правок инфраструктуры: клиент публичный, схема уже в allowlist (`OperatorStackParts.cs`, `CloudStackTests.cs:62`) |
| ZIP | Apache Commons Compress | нужны CRC, проверка симлинков (unix mode) и потоковое чтение, чего нет в `java.util.zip` |
| Хэши | `MessageDigest` SHA-256 | — |
| Текстовые границы | `java.text.BreakIterator` (ICU) для предложений и слов вместо `NLTokenizer` | — |
| Файлы пользователя | Storage Access Framework (`OpenDocument`, `CreateDocument`, `OpenMultipleDocuments`) | аналог `fileImporter`/`fileExporter`; копирование в staging через `ContentResolver` |
| WebView | `WebView` + `WebViewClient` с allowlist хостов, `evaluateJavascript`, `addJavascriptInterface` | YouTube захват и плеер; `Shared/YouTubeCapture.js` переиспользуется как есть |
| Графики | Vico (Compose) или свой `Canvas` | один столбчатый график с выбором столбца |
| DI | Hilt | стандарт; `ProfileScope` как кастомный компонент |
| Тесты | JUnit 5 + kotlinx-coroutines-test для `core`, Robolectric для Room/SQLite, Compose UI tests на Gradle Managed Devices | см. 5.7 |

### 3.2 Структура репозитория

Приложение живёт в монорепозитории, чтобы делить `Shared/YouTubeCapture.js`, схемы, фикстуры и бэкенд-контракты:

```
android/
  settings.gradle.kts, build.gradle.kts, gradle/libs.versions.toml
  core/            — чистый Kotlin/JVM: модели, форматы, алгоритмы; без Android-зависимостей
  data/            — Room, DataStore, файловое хранилище профилей, индекс словаря, транзакции
  network/         — Cognito, клиенты API, загрузчик S3, YouTube-миниатюры
  playback/        — Media3, сервис, таймлайн, аудио фраз
  reader/          — текстовый движок: пагинация, выделение, подчёркивания, следование
  app/             — экраны Compose, навигация, DI, ресурсы, манифест
  fixtures/        — симлинк или copy-task на Tests/Fixtures (общие с iOS)
Tests/Fixtures/    — новые общие эталонные файлы (book.zip, словарь, бэкап, SRT, тайминги)
tools/android-strings/ — конвертер App/*.lproj/Localizable.strings → res/values-*/strings.xml
```

`core` — ключевое решение: туда переносятся все алгоритмы и форматы из раздела 2.6, и там же живут порты 335 юнит-тестов.
Этот модуль не знает об Android, собирается и тестируется на обычной JVM за секунды, и именно он даёт гарантию
совместимости бэкапов.

### 3.3 Соответствие платформенных механизмов

| iOS | Android |
| --- | --- |
| `ASWebAuthenticationSession` (эфемерная) | AppAuth + Custom Tabs; сессия Chrome не эфемерная — см. 4.3 |
| Keychain | Keystore + `EncryptedSharedPreferences` |
| `UserDefaults` / `@AppStorage` | DataStore + `collectAsState` |
| SwiftData `@Query` | Room `Flow` |
| `.fileImporter` / `.fileExporter` | SAF |
| `ShareLink`, `UIPasteboard` | `ACTION_SEND`, `ClipboardManager` |
| `MPNowPlayingInfoCenter` / `MPRemoteCommandCenter` | `MediaSession` + `MediaStyle` уведомление |
| `UIBackgroundModes: audio` | foreground service `mediaPlayback`, `POST_NOTIFICATIONS` на API 33+ |
| `TextKit` измерение / `UIPageViewController` | `TextMeasurer`/`Paragraph` + `HorizontalPager` (с `userScrollEnabled` для «гейта») |
| `NLTokenizer` | `BreakIterator` |
| Safari Share Extension с JS-препроцессором | `ACTION_SEND text/plain` с URL → открытие встроенного браузера захвата (см. 4.2) |
| `UIAccessibility.post(.announcement)` | `View.announceForAccessibility` / `LiveRegion` |
| Dynamic Type | `fontScale` из `Configuration` |
| `.sidebarAdaptable` | `NavigationSuiteScaffold` |
| OSLog | `android.util.Log` с теми же категориями, без секретов |

## 4. Осознанные отклонения от iOS

### 4.1 Перевод на устройстве: ML Kit вместо Apple Translation

Apple Translation — системная функция, на Android её нет. ML Kit Translation даёт тот же пользовательский результат:
бесплатный офлайн-перевод предложения целиком для пар en/fr/es/de/it/pl → ru после загрузки модели (~30 МБ на язык).
Переносим поведение, а не API:

- статусы записи словаря те же: `pending`, `translating`, `needsDownload`, `failed`, `unsupported`, `ready`; `unsupported`
  на Android недостижим для шести поддерживаемых языков, но остаётся ради бэкапов с историческими языками;
- `needsDownload` означает «модель ML Kit не скачана»; вместо системного диалога Apple показываем собственный экран
  «Загрузить язык для офлайн-перевода» (Wi-Fi по умолчанию, `DownloadConditions`), и только по явному действию
  «Перевести сейчас», как на iOS;
- быстрый перевод в доке выделения — только при скачанной модели (`RemoteModelManager.isModelDownloaded`), иначе ничего,
  как и на iOS;
- происхождение `apple` в данных переименовывать нельзя (бэкапы); на Android записываем то же значение `apple`
  в смысле «перевод на устройстве» и фиксируем это в `DECISIONS.md`. Вариант с новым значением `device` потребовал бы
  правки валидации на iOS и в `dictionary.schema.json`; решение принять до фазы 5.

ML Kit тянет Google Play Services; на устройствах без них перевод на устройстве недоступен, статус `needsDownload` с
пояснением. Это ограничение записывается в чеклист релиза.

### 4.2 YouTube: share-intent вместо Share Extension

> **Импорт YouTube убран 2026-12-24** (PR 204, [решение](../knowledgebase/decisions/2026-12-24-youtube-import-is-withdrawn-until-learners-bring-their-own-subtitles.md)): остался только ридер сохранённых видео. Ниже исторический план.

Android не умеет запускать JS в странице Chrome из расширения. Через «Поделиться» из любого браузера приложение
получает только URL, поэтому share-intent ведёт в тот же встроенный браузер захвата, что и вставка ссылки. Это ровно
путь «Personal Team Debug» на iOS (`docs/YOUTUBE_IMPORT.md`). Папка-инбокс App Group не нужна. Сам захват
(`YouTubeCapture.js`, `PerformanceObserver` по `/api/timedtext`, `fmt=json3`) переиспользуется в `WebView`; требует
проверки, что `PerformanceObserver` видит ресурсы в Android WebView (есть в Chromium, но проверить на фазе 10).

### 4.3 Вход: Custom Tabs не эфемерны

`ASWebAuthenticationSession` с `prefersEphemeralWebBrowserSession` не оставляет cookie. Custom Tabs делят сессию Chrome:
второй вход «другим Google-аккаунтом» покажет выбор аккаунта Google, а не чистую форму. Принимаем: Cognito
`/oauth2/authorize` с `identity_provider=Google` и так ведёт на Google, где есть смена аккаунта; `/logout` Cognito
вызываем при «Сменить аккаунт» для сброса cookie hosted UI. Callback `fll://operator/callback` ловится `intent-filter`
со `BROWSABLE`; проверка `state`, одного `code` и пустого фрагмента переносится из `CognitoLogin.swift` дословно.

### 4.4 Внешний вид

Material 3 вместо стекла iOS 26 и capsule-кнопок; sheet-ы — `ModalBottomSheet`; popover-подсказки — `Popup` с якорем;
`fullScreenCover` раунда — отдельный destination с перехватом «Назад» (на iOS interactive dismiss отключён).
Шрифт книги — `FontFamily.Serif` (Noto Serif на большинстве устройств); при необходимости bundling шрифта решается
на фазе 3 после сравнения пагинации.

### 4.5 Чего на Android нет и не будет

- Sign in with Apple: с 2026-12-30 есть, через тот же hosted login Cognito, что и Google ([аккаунты](ACCOUNTS.md#sign-in)).
- Экзамены: заморожены.
- Старый плист-кэш `VocabularyPositions-v1` и `Caches/BookCatalog/metadata.json` — локальные кэши, не переносимые; на Android свой формат.

## 5. Фазы работ

Порядок задан зависимостями и риском: сначала то, что гарантирует совместимость данных (фаза 1), потом самый дорогой
и рискованный ридер (фазы 3–4), потом остальное. Оценки — в неделях для одного разработчика с агентом; фазы 1, 2 и 5–8
можно вести параллельно после фазы 0.

### Фаза 0 — Фундамент (1 неделя)

- `android/` с Gradle, version catalog, модулями из 3.2, Hilt, Compose, линтом (`ktlint`/`detekt`) и правилом «типизированный JSON, без `JsonObject`» по аналогии с `docs/CODING_RULES.md` для .NET.
- Оболочка: четыре вкладки, навигация, тема с палитрой из 2.1, `NavigationSuiteScaffold`, пустые экраны.
- Конвертер строк `tools/android-strings` и первые `res/values{,-en,-pl}/strings.xml` (см. 5.6); `setApplicationLocales`.
- `ProfileScope` и разметка папок профилей из 2.6; DataStore на устройство и на профиль; `EncryptedSharedPreferences`.
- CI: `android` job в `.github/workflows/ci.yml` (`./gradlew :core:test :data:testDebug lint assembleRelease`), фильтр `changes` расширяется на `android/` и `Tests/Fixtures/`.
- Экспорт эталонных фикстур из iOS-тестов в `Tests/Fixtures/` (см. 5.7).

Готово: пустое приложение собирается в CI на трёх языках, переключает вкладки, создаёт профиль гостя.

### Фаза 1 — Переносимое ядро `core` (3 недели, параллелится)

Порт всего раздела 2.6 с тестами:

1. `TranscriptParser` (SRT/VTT/TXT, предобработка, сортировка, `TranscriptDocument.ranges` в UTF-16) — `TranscriptTests`.
2. `VocabularyTokenizer` v1, `SourceLanguage.canonical`, `VocabularyTextIndex` (бинарный поиск, ≤ 4096 диапазонов) — `ReadingVocabularyTests`, `VocabularyIndexTests`.
3. `BookManifest` + валидация архива (пути, коллизии после NFC/case-fold, лимиты, `textMapping`, нормализация `aligner-nfc-whitespace-v1`) — `BookFeatureTests`, `BookPackageSupplementTests`.
4. `WordAudioTiming` и `PhraseAudioSourceResolver` (порядок источников диапазона, ±0,5 с, legacy-паддинг) — `WordAudioTimingTests`, `WordAudioTimingLalkaTests`, `PhraseAudioRequestTests`, `WordTimingUpdateTests`.
5. `BookTimeline`, `activeSegment`, `LearningPartPlanner`, `readingProgress` — `BookFeatureTests`.
6. `LearningRoundState`, `LearningRoundPool`, `LearningCooldown`, `LearningAnswerUndo`, `LearningPreviewState`, чекпоинт — `LearningUXTests`, `DictionaryFeatureTests`.
7. `UserActivity` (summary, периоды, серии), `ActivityTimeRecorder` (на `SystemClock.elapsedRealtime`) — `UserActivityTests`.
8. Словарь JSON v3 (`DictionaryTransferService`: экспорт, валидация, три режима импорта) — `DictionaryFeatureTests`, `LegacyTranslationCompatibilityTests`.
9. Бэкап библиотеки v1 (отпечаток, матчинг книг, слияние активности, лимиты) — `LibraryBackupTests`.
10. `ContextAnalysisRequestBuilder` (границы UTF-16, суррогаты, ZWJ, лимит 256/1400), `ListeningChoices.validated`, `ContextWordRows` — `ContextAnalysisRequestTests`, `ListeningPracticeTests`, `WordExplanationTests`.
11. JSON-слой: сериализаторы UUID, дат (обе стратегии), `Map<UUID,Int>` как плоского массива, сортировка ключей; golden-тесты «iOS-файл → Kotlin → байты совпадают».

Готово: `core:test` зелёный, в нём ≥ 300 тестов, golden-тесты читают бэкап и словарь, экспортированные с iPhone, и
записывают их обратно без диффа.

### Фаза 2 — Хранилище, библиотека, импорт (3 недели)

- Room-схема семи сущностей; индекс словаря `index-v1.sqlite` той же схемой; `ReadingVocabularyStore`, `ReadingCompletionService`, миграция `readingVocabularyMigrationVersion`.
- Файловые транзакции: staging, журналы, корзина, `LibraryRecoveryService` при старте — `ProgressiveBookTests`.
- Импорт: `BookImportService` (превью архива/файлов, кандидаты транскрипта, извлечение обложки, подготовка, перенос в библиотеку, откат), `MediaImportService`, `BookResourceUpdateService`, `BookCoverService` (JPEG ≤ 1200 px, q 0,75), длительности через `MediaMetadataRetriever`.
- Экраны: полка, карточка книги, меню ресурсов, файлы книги, мастер импорта с выбором обложки и порядком треков, старый импорт, удаление с Undo, статус индекса.
- Встроенная библиотека: `free-books` анонимно, загрузка через `BookDownloadService` с allowlist S3-хостов и проверкой SHA-256 — `BuiltinLibraryTests`, `BookDownloadTests`, `BookCoverTests`.
- Бэкап: экспорт/импорт через SAF с предпросмотром и режимами.

Готово: «Маленький принц» скачивается и импортируется, бэкап с iPhone восстанавливается на Android, книги с текстом
без аудио и с аудио без текста импортируются и отображаются как на iOS.

### Фаза 3 — Текстовый движок ридера (4 недели, главный риск)

- Вертикальный режим: `LazyColumn` по абзацам или один `Text` с `TextLayoutResult`; `drawBehind` для фона активной реплики и пунктирных подчёркиваний (обычное, акцентное, сплошное при «различать без цвета»); следование за аудио с удержанием строки в 35–60 % экрана и остановкой при скролле; сохранение `readingCharacterOffset`; новые слова только в видимом окне ±50 %.
- Страничный режим: `BookTextPagination` на `TextMeasurer` с теми же инвариантами (реплика не рвётся, негабаритная реплика — своя прокручиваемая страница, чанки 8192, поля `max(24, (w-680)/2)`), ключ по тексту/размеру/масштабу; `HorizontalPager` с кэшем ±1 и гейтом перелистывания; футер «‹ N/M ›» и «Следовать за аудио» — `BookPaginationTests` (адаптированные под метрики Android).
- Выделение: `CrossPageSelection` (правила тапа, расширение до границ слова через `BreakIterator`), long press 0,45 с, хэндлы 44 dp с `pointerInput`, удержание у края 0,55 с → перелистывание, TalkBack-доступность хэндлов — `CrossPageSelectionTests`, `ReaderSelectionTapTests`.
- `SelectionContext` (предыдущее/текущее/следующее предложение ≤ 15 слов), `ReaderSelectionModel`, док выделения с быстрым переводом из словаря (ML Kit подключается в фазе 5), «В словарь» с Undo, «Копировать»; меню «Aa» (масштаб, раскладка, новые слова, автоперевод); выбор главы; меню «Завершить».

Готово: текстовая книга читается в обоих режимах, выделение фразы через границу страницы попадает в словарь, новые
слова подчёркнуты, тур по ридеру ещё не включён.

### Фаза 4 — Аудио и видео (2 недели)

- `PlaybackController` на ExoPlayer: один владелец «now playing», скорость 0,5–2, точный seek, периодический тик 200 мс, клип `[start, end)` с остановкой за 30 мс до конца, пауза при audio focus loss и отключении наушников — `PlaybackControllerTests`.
- `MediaSessionService` + уведомление `MediaStyle`: заголовок, книга, позиция относительно клипа, ±10 с, seek; экран не гаснет при воспроизведении (`keepScreenOn`).
- `BookPlaybackController`: таймлайн, автопереход между треками, сохранение `lastTrackID`/`lastPosition` каждые 5 с, в фоне и при выходе.
- `BookReaderView`: режим трека/всего текста, панель плеера, компактная раскладка в ландшафте, завершение трека по концу аудио, обновление таймингов слов из ZIP; локальный ридер с частями и `PlayerView` для видео; аудио фраз в доке и карточке.
- Рекордер времени чтения (`.readingActivity()` → `LifecycleEventEffect`).

Готово: многотрековая аудиокнига играет с экрана блокировки, активная реплика подсвечивается, фраза проигрывается
отрезком, прогресс сохраняется.

### Фаза 5 — Словарь и переводы (3 недели)

- Клиент аккаунта: `AccountSession` (lease, один общий refresh, счётчик поколений, повтор после 401), `AccountTranslationClient` (три маршрута, `Idempotency-Key`, опрос, маппинг ошибок), `ContextAnalysisService` (1 активный + 1 ожидающий), `WordExplanationService` с кэшем на 200 записей (`word-explanation-v4`), `DiagnosticLog` на 200 записей — `AccountTranslationClientTests`, `AccountSessionTests`, `SelectionDictionarySaveTests`.
- `DictionaryTranslationCoordinator` на ML Kit: последовательная очередь, статусы, `recover` при старте, запрет перезаписи `manual`/`imported`; `SelectionTranslationCoordinator` (сохранение до перевода, поздний результат, откат); `ContextualTranslationCoordinator`; `BookAutoTranslationCoordinator` с кэшем в Room и блокировкой ручного перелистывания — `BookAutoTranslationTests`, `SelectionDictionarySaveTests`.
- Экраны: словарь (счётчики, выбор языка, фильтры, поиск, группировка, Undo), карточка фразы целиком, редактор границ аудио, sheet «Объяснить», разбор по словам (заголовки секций на iOS захардкожены по-русски — на Android вынести в строки и завести такой же ключ в iOS), настройки (аккаунт-заглушка, язык, подсказки, облачный анализ, экспорт логов через SAF).

Готово: фраза из ридера получает перевод на устройстве или из облака, карточка редактируется, объяснения слов
кэшируются, автоперевод страницы работает.

### Фаза 6 — Практика (2 недели)

- `RoundStartSheet`, `LearningSessionView` (превью новых, вспоминание, свайп по тем же порогам 30/80 dp и 1,5×, Undo 3 с, подсказка свайпа на первых трёх, чекпоинт, итоги с переходами уровней, «ещё 5»), `LearningTranslationEditor`, `PracticeSettingsView`.
- `ListeningPracticeView`: 10 карточек, варианты из `listening-choices` или локальные, промахи.
- Перехват «Назад» в раунде; `ActivityHistory.levelChange` на каждое изменение уровня.

Готово: раунд проходится, прерывается и продолжается после перезапуска, слушание работает офлайн.

### Фаза 7 — Активность (1 неделя)

Дашборд с периодами, карточками, графиком (Vico или `Canvas`), прогрессом уровней, календарём серии и списком
переходов; двухколоночная раскладка от 800 dp; `ActivityStatisticsCache` в `Caches/Activity/statistics-v1.json`
того же формата — `ActivityStatisticsCacheTests`.

### Фаза 8 — Аккаунты (2 недели)

- AppAuth: authorize с теми параметрами, что в `CognitoLogin.swift`, строгая проверка callback, обмен кода, разбор ID-токена (`email`, `name`, `cognito:groups`, `identities[].userId` для Google), отзыв при выходе, `/logout` при смене аккаунта.
- `AccountModel`: смена профиля с пересозданием `ProfileScope`, перенос гостя (условия, всё или ничего, откат), запрет входа во время загрузки каталога — `AccountProfileTests`.
- Экран аккаунта в настройках; маршруты операторов (`/v1/library/books`) для группы `operator`.
- **Удаление аккаунта в приложении** — требование Google Play (и App Store 5.1.1(v), уже в чеклисте). Нужен бэкенд-маршрут удаления пользователя Cognito и серверных данных; это новая работа на бэкенде, общая с iOS, выделяется в отдельную задачу до релиза Android.

Готово: вход Google на реальном устройстве, данные гостя переезжают в аккаунт, оператор видит полную библиотеку.

### Фаза 9 — Каталог, облачное выравнивание, отчёты (2 недели, только операторы)

- Каталог: полки, жанры, поиск, карточка с выдержкой и главами, запуск импорта, опрос `book-alignments/{id}` каждые 5 с в foreground, автозагрузка результата только для импортов этой сессии, `catalog-imports.json`, кэш каталога на 1 ч — `CatalogLoadingTests`, `CloudAlignmentTests`.
- Облачное выравнивание: мастер, сборка ZIP ≤ 100 МБ (`audio-%04d.<ext>`, `text.txt|epub`, `input.json`), presigned PUT с точными заголовками, `complete`/`start`, черновик, список задач, импорт результата.
- Отчёт о рассинхроне: снимок момента (±3 реплики, 40 слов), sheet, `POST /v1/sync-reports` — `SyncReportTests`.

### Фаза 10 — YouTube (1,5 недели)

> **Импорт YouTube убран 2026-12-24** (PR 204, [решение](../knowledgebase/decisions/2026-12-24-youtube-import-is-withdrawn-until-learners-bring-their-own-subtitles.md)): остался только ридер сохранённых видео. Ниже исторический план.

- Импорт: `WebView` на `m.youtube.com` с allowlist `youtube.com`, `*.youtube.com`, `consent.google.com`, инъекция `Shared/YouTubeCapture.js` (общий файл через Gradle copy-task), «Получить субтитры», проверка полезной нагрузки (`YouTubeImport.validated`), миниатюра с `i.ytimg.com`, замена субтитров — `YouTubeImportTests` и порт `Tests/YouTubePlayback.test.cjs` через Node в CI.
- Ридер: iframe API в `WebView` с `addJavascriptInterface` вместо `webkit.messageHandlers`, позиция каждые 200 мс, автоплей со сохранённой позиции, подсказка о блокировке автоплея.
- `intent-filter` `ACTION_SEND text/plain` для ссылок YouTube.

### Фаза 11 — Онбординг, тур, планшеты, доступность (1,5 недели)

Подсказки и тур с теми же ключами и порядком, `NavigationRail` и двухколоночные раскладки, TalkBack-метки (те же
`testTag`/`contentDescription`, что `accessibilityIdentifier` на iOS), «различать без цвета», `fontScale` до 2×,
проверка `InterfaceLanguageFlowTests` на Android.

### Фаза 12 — Релиз (1 неделя + внешние действия)

- Play Console: приложение `com.rubleuskia.foreignlanguagelearner`, upload key и Play App Signing, сервисный аккаунт для CI; workflow `publish-android.yml` (`bundleRelease` → internal testing через `r0adkll/upload-google-play`), хранение `mapping.txt` (аналог dSYM).
- Листинг, форма Data safety (данные обучения не покидают устройство; в облако уходят только тексты запросов), возрастной рейтинг, политика конфиденциальности (общая с iOS), удаление аккаунта (ссылка на веб и в приложении).
- `docs/PRODUCTION_CHECKLIST.md`: раздел «Google Play»; `docs/RELEASING.md`: Android; `knowledgebase/PROJECT.md`: второй клиент; `docs/THIRD_PARTY_NOTICES.md`: Media3, ML Kit, Commons Compress и остальные зависимости (AppAuth и Vico в итоге не используются).

### Сводная оценка

| Фаза | Недели | Можно параллельно с |
| --- | --- | --- |
| 0 Фундамент | 1 | — |
| 1 Ядро | 3 | 2, 7 |
| 2 Хранилище и библиотека | 3 | 1 |
| 3 Текстовый движок | 4 | 5, 6, 7, 8 |
| 4 Аудио | 2 | 5, 6 |
| 5 Словарь и переводы | 3 | 3, 4 |
| 6 Практика | 2 | 3, 4 |
| 7 Активность | 1 | любая |
| 8 Аккаунты | 2 | 3–7 |
| 9 Каталог и облако | 2 | 10, 11 |
| 12 Релиз | 1 | — |
| Итого последовательно | ≈ 27 | при двух потоках ≈ 16–18 |

Оценки грубые: ридер (фаза 3) может вырасти вдвое, если пагинация на `TextMeasurer` окажется медленной на длинных
главах и потребует перехода на `StaticLayout` в `AndroidView`.

## 6. Общие правила на время разработки

### 6.1 Совместимость данных — обязательная

- Любой переносимый формат из 2.6 меняется только одновременно на обеих платформах и с записью в `DECISIONS.md`.
- Golden-фикстуры в `Tests/Fixtures/` — общие; iOS-тесты переводятся на них там, где сейчас строят данные в коде, чтобы
  обе платформы проверялись одним набором. Минимальный набор: словарь v1/v2/v3, бэкап со всеми полями и несколькими
  раундами, пакет книги с `textMapping` и таймингами, SRT/VTT с CRLF и Unicode, невалидные примеры из тестов.
- Перед релизом — ручная проверка «бэкап iPhone → Android → iPhone» на реальных данных.

### 6.2 Бэкенд

Изменений для Android не требуется, кроме двух:

1. маршрут удаления аккаунта (нужен обеим платформам, см. фазу 8);
2. `client` в `sync-reports` и `User-Agent` должны отличать Android (`os: "Android 15"`, `device: <Build.MODEL>`) — поля
   уже свободной формы, лимит 40 символов.

Отдельный Cognito app client для Android не нужен; если захочется различать платформы в аналитике входа, завести его
в `OperatorStackParts.cs` позже, не меняя callback.

### 6.3 Правила репозитория

- Работа идёт по `AGENTS.md`: ветки `codex/android-*` от `origin/main`, в каждом PR — `knowledgebase/CHANGELOG.md`,
  решения — в `DECISIONS.md`, действия для релиза — в `PRODUCTION_CHECKLIST.md`.
- До первой публикации в Play ломающие изменения в Android допустимы без миграций, как и на iOS.
- `docs/CODING_RULES.md` дополняется разделом для Kotlin: типизированный JSON через `@Serializable`, без `JsonObject`
  в домене; репозитории Room возвращают сущности; Compose-экраны без бизнес-логики (ViewModel + `core`).
- Экзамены не трогаем; вкладки «Экзамены» в Android нет.

### 6.4 Тесты и CI

- `core` и `data` — JUnit на каждом PR; цель — те же имена тестов, что в `Tests/Unit`, чтобы покрытие сравнивалось по списку.
- Compose UI-тесты повторяют `Tests/UI` по сценариям, используя те же фикстуры через intent extras (`--uitesting`,
  `--reading-vocabulary-fixture` и т. д. → `extras`), те же идентификаторы (`testTag` = iOS `accessibilityIdentifier`,
  список в `docs/UI_PLAYBOOK.md`); запуск на Gradle Managed Devices только для PR, меняющих `android/`.
- Node-тесты `Tests/YouTube*.test.cjs` уже в CI; они покрывают общий `YouTubeCapture.js`.

## 7. Открытые вопросы (не блокируют старт)

1. **minSdk**: предложено 26; если нужны устройства на Android 7, пересмотреть до фазы 0.
2. **Происхождение перевода на устройстве** в данных: оставить `apple` или ввести `device` с правкой схемы на iOS (4.1). Решить до фазы 5.
3. **ML Kit** как зависимость от Google Play Services: приемлемо ли, что на устройствах без GMS перевода на устройстве нет; альтернатива — Bergamot/Marian в приложении, это отдельная исследовательская работа.
4. **Шрифт книги**: системный serif или bundled Noto Serif ради одинаковой пагинации между устройствами (4.4).
5. **Отдельный Cognito-клиент для Android** (6.2) — по желанию.
6. **Планшеты в первом релизе** или только телефоны: влияет на фазу 11 и на листинг.
7. **Где вести Android-доски задач**: предполагается, что по одной задаче на фазу, с подзадачами на экраны из раздела 2.

## 8. Что сделать первым

1. Утвердить стек (3.1) и ответить на вопросы 1–3 из раздела 7.
2. Фаза 0 одним PR: каркас `android/`, CI-job, конвертер строк, тема и четыре вкладки.
3. Экспортировать фикстуры из iOS-тестов в `Tests/Fixtures/` отдельным PR (меняет только тесты iOS).
4. Запустить фазу 1 и фазу 2 параллельно: они не делят файлы и обе нужны для первой читаемой книги.
