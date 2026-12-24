# Кросс-чек паритета iOS ↔ Android

- Коммит: `526033e` (origin/main), worktree `.worktrees/qa-2026-12-23`. Дата: 2026-12-23.
- Метод: статический анализ без устройств. Прошёл инвентарь раздела 2 плана `docs/ANDROID_IMPLEMENTATION_PLAN.md`
  (2.1–2.7) пункт за пунктом: для каждого экрана сопоставил элементы управления по строкам и тегам
  (`accessibilityIdentifier` ↔ `testTag`, `Localizable.strings` ↔ `strings.xml` через `tools/android-strings/keys.json`),
  прочитал код там, где списки расходились. Три узкие сверки (бэкенд-клиенты; константы, ключи и форматы; UI-тесты
  и фикстуры) делегировал подагентам, их выводы перепроверены выборочно и включены сюда с указанием файлов.
  Осознанные отклонения раздела 4 плана и решения `knowledgebase/decisions/2026-12-2x-android-*` считаются
  задокументированными (📝) и в расхождения не входят.
- Скрипт аудита строк: `/private/tmp/claude-501/s/218731386410/scratchpad/qa/strings_audit.py`
  (полный вывод: `strings_unused.txt` рядом). `python3 tools/android-strings/convert_strings.py --check` — exit 0.
- Важно: план описывает `origin/main@2c51678`; после него в iOS влиты #187 (лимиты книг, каталог для всех аккаунтов)
  и #189 (Premium). Android эти изменения не получил — это главный источник расхождений Critical/Major.

Обозначения: ✅ паритет · ⚠️ частично · ❌ нет на Android · ➕ только на Android · 📝 задокументированное отклонение · ❔ не сверялось.

## Сводная матрица

### 2.1 Оболочка

| Элемент | iOS | Android | Статус | Комментарий |
| --- | --- | --- | --- | --- |
| Четыре вкладки | `App/ContentView.swift:24-31` | `ui/AppShell.kt:74-77,228` (`NavigationSuiteScaffold`) | ✅ | обе показывают «Каталог» всем; но содержимое каталога см. PAR-03 |
| Запуск: профиль, контейнер на профиль, пересоздание дерева | `ForeignLanguageLearnerApp.swift` | `ui/account/ProfileScopes.kt`, `data/di/ProfileScopeManager.kt` | ✅ | |
| Фоновые задачи при старте | `ContentView.swift:37-60` (backfill кулдаунов, `recover` переводов, восстановление файловых транзакций, опрос каталога 5 с, инбокс YouTube), `ForeignLanguageLearnerApp.swift:64` (`PremiumModel.recover`) | `library/LibraryStartup.kt:62` (восстановление), `data/learning/LearningSessionStore.kt:174,320` (backfill только при старте раунда), `ui/dictionary/DictionaryViewModel.kt:150` (`recover` при открытии словаря), `di/CatalogModule.kt:126-133` (опрос с первого открытия каталога), `MainActivity.kt:49` (share-intent) | ⚠️ | PAR-22, PAR-28; Premium нет (PAR-05) |
| Онбординг: 4 подсказки + тур | `Views/OnboardingViews.swift`, `GuidedTour.swift` | `ui/onboarding/*`, `ui/tour/*` | ✅ | ключи `onboarding.*`, порядок, 700 мс совпадают; текст гайда упоминает Apple (PAR-33) |
| Язык интерфейса ru/en/pl, `interface.language.v1` | `Models/AppLanguage.swift` | `locale/InterfaceLocale.kt`, `settings/SettingsScreen.kt:199` | ✅ | |
| Тема: цвета, serif 21 pt × 0,75–1,75 | `Views/Theme.swift`, `NativeDesign.swift:75-84` | `ui/theme/EditorialColors.kt`, `reader/ReadingTypography.kt:22-23`, `ReaderDisplaySettings.kt:16-19` | 📝/⚠️ | Material 3 — 4.4; четыре оттенка отличаются на 1 единицу (PAR-36) |
| Планшет: sidebar / две колонки | iPad sidebar | `ui/library/LibraryScreen.kt:93` (`library.two-column` от 800 dp) | 📝 | фаза 11 |
| Настройки: вход в экран | `ContentView.swift:107` (`library.settings`) | `ui/AppShell.kt:280` | ✅ | |
| Настройки: состав | `ContextualTranslationSettingsView.swift`: аккаунт, «Premium and free books», язык, облачный анализ, help, **Export logs** (`ExportLogsButton.swift`) | `SettingsScreen.kt:61-81`: аккаунт, язык, help, **Accessibility** (📝), облачный анализ, кулдауны | ⚠️ | нет Premium (PAR-05), нет Export logs (PAR-31); кулдауны на iOS — отдельный `PracticeSettingsView` из листа раунда, на Android и там, и в настройках |

### 2.2 Библиотека и импорт

| Элемент | iOS | Android | Статус | Комментарий |
| --- | --- | --- | --- | --- |
| Полка: поиск, фильтр Все/В процессе/Прочитано, сортировка, герой «Продолжить», удаление с предупреждением | `Views/BookLibraryViews.swift:150-268` | `ui/library/LibraryShelf.kt:76-380` | ✅ | бейдж «YouTube» на строке на Android не найден (PAR-38) |
| Пустая библиотека: «Открыть библиотеку» / «Добавить свою книгу» | `ContentView.swift:78-87` | `LibraryScreen.kt:123-143` | ✅ | |
| Меню «+»: Audio and text, Add book, YouTube video | `ContentView.swift:112-118` | `LibraryTopBarActions.kt:46-79`: Add book, **Add material**, Cloud alignment, YouTube video | ⚠️ | PAR-32 (старый импорт на iOS — кнопка внутри мастера) |
| Карточка книги: обложка, статистика, provenance, главы | `BookLibraryViews.swift:284-454` | `ui/book/BookDetailScreen.kt` | ✅ | |
| Меню ресурсов книги | `Views/BookResourceMenu.swift`: текст, аудио, синхронизация, **Update phrase audio**, Book files | `ui/book/BookResourceMenu.kt:35-82`: текст, аудио, синхронизация, Book files | ❌ | PAR-09 |
| Меню ресурсов YouTube | `YouTubeResourceMenu.swift`: Update subtitles | `ui/youtube/YouTubeResourceMenu.kt`: Update subtitles, **Open on YouTube** | ➕ | PAR-41 |
| Мастер импорта: источники, файлы, проверка, обложки, порядок треков, предпросмотр словаря, коммит | `Views/BookImportWizard.swift`, `BookCoverPicker.swift`, `Services/BookImportService.swift` | `ui/importing/ImportWizardScreen.kt`, `BookCoverPicker.kt`, `data/importing/BookImportService.kt` | ⚠️ | нет карточки `import.source.aligned` и кнопки старого импорта в мастере (PAR-32); лимиты равны |
| Старый импорт (аудио/видео + SRT/VTT/TXT, части) | `Views/ImportItemView.swift`, `Services/MediaImportService.swift` | `ui/importing/LegacyImportScreen.kt`, `data/importing/MediaImportService.kt` | ✅ | 10 мин, 1–60 — равно |
| Встроенная библиотека | `Views/BuiltinLibraryView.swift`, `Services/BuiltinLibraryService.swift`, `BookDownloadService.swift` | `ui/builtin/*`, `network/BuiltinLibraryService.kt`, `BookDownloadService.kt` | ✅ | маршруты, allowlist S3, размер, SHA-256 равны; «Library unavailable (503)» не локализуется (PAR-13) |
| Лимиты книг (`LibraryAllowance`, `GET /v1/me`, `POST /v1/library/personal-books`) | `Services/LibraryAllowance.swift:57-107` | не найдено | ❌ | PAR-04 (известно) |
| Бэкап: экспорт, импорт бэкапа, импорт словаря с режимами | `Views/LibraryBackupMenu.swift`, `DictionaryView.swift:455-516` | `ui/library/BackupMenu.kt` | ⚠️ | превью словаря урезано (PAR-20); `wordExplanations` не переносятся (PAR-21); повторный restore (PAR-01); `cloudEnabled` (PAR-10) |
| Файловые транзакции, журналы, корзина, восстановление | `Services/LibraryFileTransactionService.swift`, `BookResourceUpdateService.swift` | `data/library/*` | ✅ | имена каталогов совпадают |

### 2.3 Ридер

| Элемент | iOS | Android | Статус | Комментарий |
| --- | --- | --- | --- | --- |
| Диспетчер локальный/YouTube | `Views/ReaderView.swift` | `ui/AppShell.kt` (`Route.reader(item)`) | ✅ | |
| Аудиокнига: панель плеера, главы, скорость, завершение трека, отчёт о рассинхроне | `BookReaderView.swift`, `BookPlaybackController.swift` | `ui/reader/ReaderPlayerBar.kt`, `ReaderScreen.kt:168-273`, `playback/book/BookPlaybackController.kt` | ✅ | скорости 0,5–2, авто-переход главы равны |
| Обновление таймингов слов из ZIP («Update phrase audio») | `Services/WordTimingUpdateService.swift`, `BookResourceMenu.swift:34` | не найдено (grep `WordTimingUpdate|updateWordTimings` по `android/`) | ❌ | PAR-09 |
| Вертикальный текст: подсветка, подчёркивание, следование 35–60 %, позиция, тап | `TranscriptTextView.swift` | `reader/VerticalTranscript.kt`, `TranscriptFollowLayout.kt` | ✅ | |
| Страницы: пагинация, кэш ±1, блокировка при автопереводе | `BookPagedTranscriptView.swift`, `StableBookPager.swift` | `reader/BookPagedTranscript.kt`, `BookTextPagination.kt`, `ReaderDialogs.kt:33-43` | 📝 | «инварианты, не разрывы страниц» — решение фазы 3 |
| Выделение: правила тапа, долгое нажатие, хэндлы, 0,55 с у края | `CrossPageSelection.swift` | `reader/CrossPageSelection.kt`, `TranscriptGestureLayer.kt:49-52` | ✅ | |
| Док выделения: перевод, В словарь + Undo, Explain, Listen, Sentence, Ask, Copy | `ReaderSelectionDock.swift` | `reader/ReaderSelectionDock.kt` | ⚠️ | «Learn how» в тосте на Android только закрывает тост (PAR-16) |
| Лист «Explain» (`SelectionTranslationView`) | ▶ аудио + скорость, Copy ×4, «How to get translations», Retry, Add | `ui/reader/SelectionExplanationSheet.kt` | ⚠️ | PAR-15 |
| Разбор слова (`ContextWordExplanationView`) | toggle + details, примеры | `ui/dictionary/DictionaryEntryBreakdown.kt` | ✅ | теги `word-explanation.details.*` нет, функция есть |
| Лист «Ask» | `SentenceQuestionView.swift`, `SentenceQuestionService.swift` | `ui/reader/SentenceQuestionSheet.kt`, `SentenceQuestionActions.kt` | ⚠️ | кэш ответов и Retry (PAR-27) |
| Меню «Aa»: размер, раскладка, новые слова, параллельный текст, только новые, аудио сначала, перевод вперёд | `ReaderTranslationControls.swift` | `reader/ReaderDisplayMenu.kt` | ✅ | значения равны; фильтр «только новые» при переводе вперёд (PAR-24); ключи `reader.*` в профиле (PAR-25) |
| Автоперевод страницы | `BookAutoTranslationCoordinator.swift` | `data/translation/BookAutoTranslationCoordinator.kt` | ✅/⚠️ | PAR-24 |
| Меню ⋮: отчёт, завершить главу/книгу, файлы книги | `ReadingVocabularyViews.swift`, `BookReaderView.swift:84` | `ReaderScreen.kt:230-273` | ✅ | |
| Выбор главы | `ChapterPickerView.swift` | `reader/ChapterPicker.kt` | ✅ | |
| Строки модуля `reader` | — | `android/reader/src/main/res/values*/strings.xml` (48, вручную) | ⚠️ | PAR-34 |

### 2.4 Словарь и практика

| Элемент | iOS | Android | Статус | Комментарий |
| --- | --- | --- | --- | --- |
| Словарь: счётчики, язык-источник, «Продолжить раунд», «Повторить N», фильтры, поиск, группировка, удаление с Undo | `DictionaryView.swift` | `ui/dictionary/DictionaryScreen.kt` | ✅ | группировка на iOS всегда, на Android переключатель (Cosmetic) |
| «Слушать фразы» | `ListeningPracticeView.swift` — **не вызывается нигде** (grep `ListeningPractice` по `App/`) | `DictionaryScreen.kt:182` (`dictionary.listen`) | ➕ | PAR-39: на iOS экран недостижим |
| Карточка фразы: аудио, правка перевода, цитата, разбор, заметка, уровень | `DictionaryEntryPage.swift` | `ui/dictionary/DictionaryEntryScreen.kt`, `DictionaryEntryTranslation.kt` | ✅ | |
| Карточка: меню More | Translate again, **Share**, Delete; `CopyButton` «Copy translation» | Translate again, Delete | ⚠️ | PAR-19 |
| «How to get translations» (`TranslationHelpView`) из карточки, раунда, Explain, Ask | `TranslationHelpView.swift`, ссылки `dictionary.translation-help`, `learn.translation-help`, `preview.translation-settings` | не найдено (grep `how_to_get_translations|TranslationHelp` по `android/app`) | ❌ | PAR-16 |
| Скачивание языковой модели | системный диалог Apple | `DictionaryEntryTranslation.kt:132-156` (Wi-Fi, старт) | 📝 | 4.1 |
| Границы аудио: два хэндла, ±5 с, сдвиг, предпрослушивание | `PhraseAudioEditing.swift` | `ui/dictionary/PhraseAudioEditorScreen.kt`, `data/dictionary/PhraseAudioBoundaryRules.kt` | ✅/⚠️ | сдвиг по умолчанию 0,1 ↔ 0,5 (PAR-23) |
| Лист раунда: размер, отдыхающие, продолжить, интервалы | `RoundStartSheet.swift` | `ui/practice/RoundStartSheet.kt` | ✅ | |
| Раунд: карточка, свайпы, Undo 3 с, чекпоинт, итоги, правка перевода, контекст | `LearningSessionView.swift`, `LearningRoundState.swift` | `ui/practice/*`, `data/learning/LearningSessionStore.kt`, `core/learning/*` | ⚠️ | нет `learn.edit-audio` (PAR-17); диалог Leave/Stay — 📝; Undo и точность дат (PAR-11) |
| Слушание: 10 карточек, 5 вариантов с сервера / 3 локальных, промахи вперёд | `ListeningPracticeView.swift`, `Models/Listening.swift` | `ListeningPracticeScreen.kt`, `ListeningSessionStore.kt`, `ListeningLocalChoices.kt` | ✅ | |
| Кулдауны 24/72/96 (+720) | `PracticeSettingsView.swift` | `PracticeSettingsSection.kt`, `PracticeSettings.kt` | ✅ | |

### 2.5 Активность, аккаунт, облако, YouTube

| Элемент | iOS | Android | Статус | Комментарий |
| --- | --- | --- | --- | --- |
| Активность: периоды, карточки, график, уровни, серия, переходы | `ActivityDashboardView.swift`, `ActivityStatisticsCache.swift`, `ActivityTimeRecorder.swift` | `ui/activity/*`, `core/activity/*` | ✅/📝 | кэш обновляется при записи — решение; подписи осей «Date»/«Words» (a11y) не найдены — Cosmetic |
| Аккаунт: вход Google, перенос гостя, выход | `AccountViews.swift`, `AccountSession.swift`, `CognitoLogin.swift` | `ui/account/*`, `network/account/*` | ✅/📝 | Custom Tabs — 4.3; «Сменить аккаунт» ждёт sign-out URL (PAR-14) |
| «Удалить данные аккаунта с устройства» | нет | `ui/account/AccountModel.kt:218-233` | ➕ | известно (checklist:134) |
| Экспорт логов | `ExportLogsButton.swift` | `DiagnosticLog.export()` есть, кнопки нет | ❌ | PAR-31 |
| Premium (`PremiumView`, `PurchaseStore`, `POST /v1/purchases/apple`) | `Views/PremiumView.swift` | не найдено | ❌ | PAR-05 (известно) |
| Каталог: полки, жанры, поиск, карточка, импорт, очередь | `CatalogView.swift`, `CatalogService.swift` | `ui/catalog/*`, `catalog/CatalogModel.kt` | ⚠️ | доступ только операторам (PAR-03), подсказка `catalog.sign-in-hint` отсутствует, части сборников (PAR-28) |
| Облачное выравнивание | `CloudAlignmentView.swift`, `CloudAlignmentModel/Service/Files.swift` | `ui/cloud/*`, `cloud/*`, `data/cloud/CloudAlignmentFiles.kt`, `network/cloud/CloudAlignmentClient.kt` | ⚠️ | PAR-06, PAR-08, PAR-29 |
| Отчёт о рассинхроне | `SyncReportSheet.swift`, `SyncReportService.swift` | `ui/syncreport/*`, `network/report/*` | ✅ | код в сообщении не локализуется (PAR-13); локальный лимит 16 КБ (PAR-35) |
| YouTube: импорт, захват, ридер | `YouTubeImportView.swift`, `YouTubeReaderView.swift`, `YouTubePlayback.swift` | `ui/youtube/*`, `data/youtube/*` | ✅/📝 | share-intent — 4.2; текст подсказки свой (`android_youtube_share_hint`) |

### 2.6 Данные и форматы

| Элемент | iOS | Android | Статус | Комментарий |
| --- | --- | --- | --- | --- |
| Семь сущностей, поля | `App/Models/*.swift` | `data/db/*Entity.kt` | ✅/⚠️ | полей-сирот нет; даты в Room с точностью до мс (PAR-01, PAR-11) |
| Разметка хранилища, журналы, профили | `ProfileStorage.swift:26-42` | `data/profile/ProfileStorage.kt`, `data/library/LibraryPaths.kt` | ✅ | |
| Ключи `source-language.*`, `learning.*`, `onboarding.*` (профиль) | см. `ProfileStorage.swift:125` | `data/settings/ProfileSettings.kt` | ✅ | |
| `interface.language.v1`, `account.*`, `contextAnalysis.cloudEnabled` (устройство) | — | `data/settings/DeviceSettings.kt:57-61` | ✅/⚠️ | бэкап читает не то хранилище (PAR-10) |
| `reader.*` | устройство | профиль (`ProfileSettings.kt:150-160`) | ⚠️ | PAR-25; `reader.follow-audio`, `reader.differentiate-without-color` только на Android (Cosmetic) |
| Пакет книги: манифест, лимиты, обложка | `BookManifest.swift:16-27` | `core/book/BookManifest.kt` | ✅ | |
| Сайдкар таймингов | `WordAudioTiming.swift` | `core/audio/WordAudioTimingFile.kt` | ✅ | |
| Словарь JSON v3, бэкап v1: кодирование | `DictionaryTransferService.swift`, `LibraryBackupService.swift` | `core/json/SwiftJson.kt`, `SwiftDate.kt`, `UuidIntMapSerializer.kt` | ✅ | сортировка ключей, слэши, UUID, даты равны; `diagnostics` в экспорте из бэкапа всегда `unknown` (Cosmetic) |
| Отпечаток книги для бэкапа | `BookImportService.swift:517` (`AVURLAsset.duration`), `LibraryBackupService.swift:92` | `data/importing/MediaProbe.kt:31-33` (целые мс), `core/backup/LibraryBackupService.kt:151-183` | ⚠️ | PAR-02 |
| Алгоритмы: токенизатор, SRT/VTT, активная реплика, пул раунда, кулдауны, статистика, рекордер | `App/Services/*` | `core/*` | ✅ | золотые фикстуры `Tests/Fixtures` читаются `GoldenFixtureTests.kt`; пустая папка — тесты пропускаются, не падают |

### 2.7 Бэкенд

| Элемент | iOS | Android | Статус | Комментарий |
| --- | --- | --- | --- | --- |
| Конфигурация (client id, hosted UI, API, callback), PKCE, scopes, state/code/fragment | `AccountSession.swift`, `CognitoLogin.swift` | `network/account/AccountConfig.kt`, `CognitoLogin.kt`, `CognitoLoginFlow.kt` | ✅ | |
| Токены: обновление ≤ 60 с, `invalid_grant`, revoke при выходе, 401 → одно обновление и повтор | `AccountSession.swift` | `AccountSession.kt`, `SessionSecrets.kt` (AES-GCM в Keystore) | ✅ | |
| Модельные маршруты, заголовки, поля, опрос 0,5→4 с/30 с, повторы | `AccountTranslationClient.swift`, `ContextAnalysisService.swift` | `network/translation/*` | ✅ | |
| Коды ошибок и сообщения | `AccountTranslationClient.swift:263` и др. | `AccountTranslationClient.kt:313-317`, `core/context/ContextAnalysisError.kt` | ⚠️ | `MONTHLY_LIMIT_REACHED` (PAR-07) |
| Таймауты | 45 с модельные, 25 с выравнивание | `network/http/HttpExchange.kt:66-71` — только `callTimeout`, `readTimeout` OkHttp по умолчанию 10 с | ⚠️ | PAR-12 |
| Встроенная библиотека | `BuiltinLibraryService.swift` | `BuiltinLibraryService.kt` | ✅ | |
| `GET /v1/me`, `POST /v1/library/personal-books`, `POST /v1/purchases/apple` | `LibraryAllowance.swift`, `PurchaseStore.swift` | не найдено | ❌ | PAR-04, PAR-05 |
| Каталог: маршруты, курсор, кэш 1 ч, опрос 5 с | `CatalogService.swift`, `CatalogCache.swift` | `catalog/CatalogModel.kt`, `CatalogCache.kt` | ✅/⚠️ | PAR-03, PAR-28 |
| Выравнивание: create→upload→PUT→complete→start→poll→result, лимиты | `CloudAlignmentService.swift` | `CloudAlignmentClient.kt` | ✅/⚠️ | PAR-06, PAR-08, PAR-29 |
| Отчёты `POST /v1/sync-reports` | `SyncReportService.swift` | `SyncReportService.kt` | ✅ | |
| Журнал диагностики (200 записей) | `DiagnosticLog.swift` | `network/diagnostics/DiagnosticLog.kt` | ✅ | экспорт — PAR-31 |
| Сетевые ошибки без сети | текст `URLError` | сырой `IOException.message` | ⚠️ | PAR-30 |

## Расхождения

### PAR-01. Повторное восстановление бэкапа с событиями уровней отклоняется на Android
- Серьёзность: Critical
- Тип: данные несовместимы
- iOS: `App/Services/LibraryBackupService.swift:282-290` — события активности сравниваются на точное равенство; даты в SwiftData хранятся без округления, поэтому повтор того же бэкапа идемпотентен.
- Android: `android/data/.../db/Converters.kt:26` обрезает `Instant` до миллисекунд; `android/core/.../backup/LibraryBackupService.kt:351-361` сравнивает так же точно. Событие `kind=level` с дробными секундами после первого restore перечитывается уже с другой датой → «Conflicting activity identity.»
- Влияние: второе восстановление того же (или более нового) бэкапа iPhone на Android, повтор Android→Android и путь iPhone→Android→iPhone блокируются целиком. Первый restore проходит. Расчёт на 100 000 случайных меток: 99 % не совпадают после ms→Double→Instant. Тесты не ловят (`data/backup/LibraryBackupServiceTest.kt` без повторного restore).
- Известно: нет, новое. Проверить на устройстве: восстановить один бэкап дважды.

### PAR-02. Отпечаток книги зависит от длительности аудио, которую даёт платформа
- Серьёзность: Critical (риск, требует подтверждения на файлах)
- Тип: данные несовместимы
- iOS: `App/Services/BookImportService.swift:517` берёт `AVURLAsset.duration` (дробные секунды, без `preciseDurationAndTiming`); отпечаток — `LibraryBackupService.swift:92`.
- Android: `android/data/.../importing/MediaProbe.kt:31-33` берёт `METADATA_KEY_DURATION` (целые мс); отпечаток `core/.../backup/LibraryBackupService.kt:151-183`.
- Влияние: при расхождении хотя бы в 1 мс книга «не найдена» в бэкапе с другой платформы и restore требует «import this book first». Golden-фикстура `backup/fingerprint.json` берёт готовые длительности и это не покрывает.
- Известно: нет. Проверить: импортировать один ZIP (MP3 и M4A) на обеих платформах, сравнить `duration`/`fingerprint` в экспортах.

### PAR-03. Каталог на Android закрыт для обычных аккаунтов
- Серьёзность: Critical
- Тип: поведение различается
- iOS: `App/Services/CatalogService.swift:90,117,133-136`, `AccountModel.swift:141-144` — после #187 каталог доступен любому вошедшему; гость видит бесплатную полку и подсказку «Sign in with Google in Settings to open the whole catalog: 3 books are free.» (`CatalogView.swift:72`, `catalog.sign-in-hint`).
- Android: `android/app/.../di/CatalogModule.kt:79` (`operatorAccess = { session.isOperator() }`), `catalog/CatalogModel.kt:142-144`, `ui/catalog/CatalogScreen.kt:162` — не-оператор всегда видит только бесплатную полку; подсказки нет (grep `sign_in_with_google_in_settings_to_open` по `android/app/src/main` — только ресурс). Тест `CatalogModelTest.kt` `withoutOperatorAccessOnlyReadyBooksAreShown…` закрепляет старое поведение.
- Влияние: вошедший пользователь на Android не получает каталог, который на iOS уже открыт; бэкенд отдаёт его всем (`docs/CATALOG.md`).
- Известно: нет (чеклист 184 говорит о лимитах, не о доступе; раздел 2.7 плана устарел: «оператор»).

### PAR-04. Нет лимитов книг (`LibraryAllowance`)
- Серьёзность: Critical
- Тип: отсутствует на Android
- iOS: `App/Services/LibraryAllowance.swift:57-107` — `GET /v1/me`, `POST /v1/library/personal-books`, гость обязан войти, 3 книги каталога + 3 свои, экран лимитов.
- Android: не найдено (grep `allowance|premium|entitlement|v1/me|personal-books|PERSONAL_BOOK|CATALOG_BOOK_LIMIT` по `android/` `*.kt`).
- Влияние: гость и бесплатный аккаунт добавляют книги без учёта на сервере; счётчик мест между платформами расходится.
- Известно: да — `docs/PRODUCTION_CHECKLIST.md:184`, `knowledgebase/changelog/2026-12.md:62`.

### PAR-05. Нет Premium
- Серьёзность: Major
- Тип: отсутствует на Android
- iOS: `App/Services/PremiumModel.swift`, `PurchaseStore.swift`, `App/Views/PremiumView.swift`, `settings.premium` в настройках, `POST /v1/purchases/apple`.
- Android: не найдено (grep `storekit|premium|purchase|billing` по `android/` — только текст ошибки в `ContextAnalysisError.kt:60`); в `strings.xml` лежат неиспользуемые строки про «Apple Account».
- Влияние: статус Premium, купленного на iOS, на Android не виден; лимиты не поднимаются.
- Известно: да — `docs/PRODUCTION_CHECKLIST.md:87`, `changelog/2026-12.md:45`.

### PAR-06. Коды лимитов в облачном выравнивании теряются за 403
- Серьёзность: Major
- Тип: поведение различается
- iOS: `App/Services/CloudAlignmentService.swift:106-111` — сначала разбирается код (`CATALOG_BOOK_LIMIT`, `PERSONAL_BOOK_LIMIT`, `ALIGNMENT_HOURS_LIMIT`, коды покупок), открывается экран лимитов.
- Android: `android/network/.../cloud/CloudAlignmentClient.kt:92` — любой 403 → `DENIED` «This Google account has no access to this feature.», тело не читается. Пункт «Cloud alignment» в меню «+» виден всем (`LibraryTopBarActions.kt:64-70`).
- Влияние: пользователь с исчерпанным лимитом видит неверную причину.
- Известно: нет.

### PAR-07. Не обрабатывается `MONTHLY_LIMIT_REACHED`
- Серьёзность: Major
- Тип: поведение различается
- iOS: `App/Services/AccountTranslationClient.swift:263` → «You have used all contextual translations for this month. New ones start on the 1st.»
- Android: `android/network/.../translation/AccountTranslationClient.kt:313-317` → `RATE_LIMITED` «…temporarily rate limited. Try again later.»; в `core/.../context/ContextAnalysisError.kt` кода нет (перевод в ресурсах есть).
- Влияние: Premium-пользователь получает совет «попробуйте позже» вместо «лимит до 1-го числа».
- Известно: нет.

### PAR-08. Мастер облачного выравнивания остался старым
- Серьёзность: Major
- Тип: поведение различается
- iOS (`CloudAlignmentModel.swift:15,56-137`, `CloudAlignmentView.swift:73-76,155`): до 500 отдельных аудиофайлов, ZIP не принимается; одна кнопка «Create synchronized book» с автостартом; «Try again» после `failed` с новым ключом; гостю сразу экран «нужен вход»; результат импортируется через экран проверки с `personal_book_id`.
- Android (`CloudAlignmentScreen.kt:58,74`, `data/cloud/CloudAlignmentFiles.kt:88-93`, `cloud/CloudAlignmentModel.kt:168-213`, `CloudAlignmentImporter.kt`): один файл или audio ZIP; «Upload», затем отдельно «Generate»; повтора нет (только «New alignment»); гость видит форму и получает ошибку при опросе; импорт сразу в библиотеку (прямой импорт назван намеренным в комментарии и решении фазы 9 — эта часть 📝).
- Влияние: другой пользовательский путь, нет повтора после сбоя, лимиты не учитываются.
- Известно: частично — `PRODUCTION_CHECKLIST.md:184` («operator wording, accepts audio ZIPs»).

### PAR-09. Нет «Update phrase audio» (обновление таймингов слов из ZIP)
- Серьёзность: Major
- Тип: отсутствует на Android
- iOS: `App/Views/BookResourceMenu.swift:34` (`reader.update-phrase-audio`), `App/Services/WordTimingUpdateService.swift`; 5 юнит-тестов `WordTimingUpdate*`, UI-тест `testExistingBookOffers…`.
- Android: меню `ui/book/BookResourceMenu.kt:35-82` без пункта; сервиса нет (grep `WordTimingUpdate|updateWordTimings|word-timings` по `android/app`, `android/data` — только импорт сайдкара при первичном импорте, `BookImportService.kt:499,711`).
- Влияние: к уже импортированной книге нельзя добавить/обновить word-timings; аудио фраз в словаре для таких книг не появится.
- Известно: нет.

### PAR-10. `contextAnalysis.cloudEnabled` не переносится бэкапом
- Серьёзность: Major
- Тип: данные несовместимы
- iOS: `App/Services/LibraryBackupService.swift:61` — одно хранилище настроек.
- Android: настройка в device store (`data/settings/DeviceSettings.kt:57-61`), а бэкап читает/пишет profile store (`data/backup/LibraryBackupService.kt:221-231`).
- Влияние: бэкап с Android всегда несёт `false` → restore на iPhone выключает облачный анализ; `true` из бэкапа iPhone на Android не действует.
- Известно: нет.

### PAR-11. «Отменить» в раунде может молча не сработать
- Серьёзность: Major (гипотеза по коду)
- Тип: поведение различается
- iOS: дата ответа одна в памяти и в базе.
- Android: `data/learning/LearningSessionStore.kt:117,279,288` — ожидаемая дата взята из `Instant.now()` без округления, запись перечитана из Room в мс; `LearningAnswerUndo.restore` требует равенства. Тесты используют целые секунды.
- Влияние: Undo после ответа, изменившего уровень, может не отменить его, если `Instant.now()` даёт точность выше мс.
- Известно: нет. Проверить на устройстве.

### PAR-12. Фактический таймаут чтения на Android — 10 с
- Серьёзность: Major (вывод, проверить с медленным сервером)
- Тип: поведение различается
- iOS: 45 с модельные (`AccountTranslationClient.swift:218`), 25 с выравнивание (`CloudAlignmentService.swift:92`).
- Android: `network/http/HttpExchange.kt:66-71` задаёт только `callTimeout`; `readTimeout` нигде не переопределён (grep `readTimeout`: только `BookDownloadService.kt:131` и обложки YouTube), у OkHttp 4.12 он 10 с. Бэкенд держит POST до ответа модели (до 18 с).
- Влияние: ответ дольше 10 с обрывается; для модельных запросов тратится единственный сетевой повтор, для выравнивания/каталога/отчётов/входа повтора нет — ошибка сразу.
- Известно: нет.

### PAR-13. Часть сообщений на Android всегда по-английски
- Серьёзность: Major (как класс), по отдельности Minor
- Тип: строки
- Причина 1 — ключей нет в `keys.json`, `Localize.text` возвращает ключ как есть: «The prepared ZIP exceeds 100 MB…», «Choose MP3, M4A, WAV or an audio ZIP.», «Audio or ZIP must be between…», «The audio archive is invalid…», пять сообщений «Audio ZIP …»/«Choose a ZIP with 1–500…», статусы «Preparing upload ZIP…», «Creating alignment request…», «Uploading artifacts…», «Library unavailable. Please try again.», «Invalid catalog cursor.».
- Причина 2 — код подставлен до поиска ключа: `network/BuiltinLibraryService.kt:101` («Library unavailable (503)…»), `network/report/SyncReportService.kt:18` («The report was not sent (503)…»); ресурсы `library_unavailable_d_please_try_again`, `the_report_was_not_sent_d_please_try_again` не используются. iOS форматирует локализованную строку (`BuiltinLibraryService.swift:154,161`, `SyncReportService.swift:135`).
- Известно: нет.

### PAR-14. «Сменить Google-аккаунт» зависит от внешней настройки Cognito
- Серьёзность: Major до выполнения
- Тип: поведение различается
- Android: `network/account/CognitoLogin.kt:22-26` вызывает `/logout`; без регистрации `fll://operator/callback` как sign-out URL пользователь не вернётся в приложение. iOS `/logout` не нужен.
- Известно: да — `PRODUCTION_CHECKLIST.md:31`; 4.3 плана.

### PAR-15. Лист «Explain» без аудио, копирования и ссылки на помощь
- Серьёзность: Major
- Тип: отсутствует на Android
- iOS: `App/Views/SelectionTranslationView.swift:100-160` — ▶ аудио фразы с меню скорости (`preview.play-audio`), `CopyButton` ×4 (`preview.copy-original`, `.copy-source-sentence`, `.copy-translation`, `.copy-word-explanations`), «How to get translations» (`preview.translation-settings`).
- Android: `ui/reader/SelectionExplanationSheet.kt` — original, source sentence, translation, explanation, Add, Close, Retry; grep `play|audio|copy` по файлу — ничего.
- Влияние: нельзя прослушать фразу из листа объяснения (iOS UI-тест `testPlayWhileDictionaryTranslationIsLoading`), нельзя скопировать результат.
- Известно: нет.

### PAR-16. Нет экрана «How to get translations»; «Learn how» в тосте ридера ничего не открывает
- Серьёзность: Major
- Тип: отсутствует на Android / поведение различается
- iOS: `App/Views/TranslationHelpView.swift` (три способа, кнопки «Enable cloud analysis», «Enter my own»); ссылки из карточки (`DictionaryEntryPage.swift:224-249`), раунда (`LearningSessionView.swift:479`), Explain, Ask; тост дока: `ReaderSelectionDock.swift:415-420` открывает настройки перевода.
- Android: экрана нет (grep `how_to_get_translations|TranslationHelp` по `android/app/src/main` — только ресурсы); `ReaderScreen.kt:315` и `YouTubeReaderScreen.kt:170`: `onLearnHow = viewModel.selection::dismissToast` — кнопка только закрывает тост. `SentenceQuestionSheet.kt:177` всегда показывает Retry, ссылки нет.
- Влияние: пользователь без перевода не узнаёт, как его получить; кнопка «Learn how» вводит в заблуждение.
- Известно: нет.

### PAR-17. Правка границ аудио из раунда отсутствует
- Серьёзность: Minor
- Тип: отсутствует на Android
- iOS: `LearningSessionView.swift:617-624` (`learn.edit-audio` → `PhraseAudioEditing`).
- Android: `ui/practice/LearningCardDetails.kt` — `learn.play-audio`, `learn.audio-mode`; тега/кнопки правки нет. Редактор доступен из карточки словаря (`dictionary.edit-audio`).
- Известно: нет.

### PAR-18. Покрытие UI-тестами: 51 из 74 сценариев iOS без аналога, 24 из 29 фикстур нет, `androidTest` не в CI
- Серьёзность: Major (процесс)
- Тип: поведение различается (тесты)
- iOS: `Tests/UI/*` (74 без Exams), фикстуры `App/Services/*UIFixture.swift` (29). Android: `android/app/src/androidTest` (21 тестов), `fixtures/UiTestFixtures.kt` (5 + `russian-ui`); `.github/workflows/ci.yml` гоняет только JVM-тесты.
- Major-сценарии без аналога: автоперевод → словарь, переключение раскладки с сохранением места, свайп на паузе, список глав при воспроизведении, ▶ в Explain, редактор границ (3), правка перевода в раунде, карточка → глава, обложка при импорте, лимит книг, Premium, оба пикера, контекстный перевод в раунде, разбор слова, обновление аудио фраз.
- Известно: частично — решение `2026-12-22-android-phase-2…` («UI tests on an emulator, not in CI») — это 📝; разрыв по сценариям и фикстурам — новое.

### PAR-19. Карточка фразы: нет «Share» и «Copy translation»
- Серьёзность: Minor
- Тип: отсутствует на Android
- iOS: `DictionaryEntryPage.swift:206` (`dictionary.copy-translation`), `:460` («Share» в меню More). Android: `DictionaryEntryScreen.kt:163-182` — только Translate again и Delete; grep `share|ACTION_SEND` по `ui/dictionary` пуст.
- Известно: нет.

### PAR-20. Превью импорта словаря урезано
- Серьёзность: Minor
- Тип: поведение различается
- iOS: `DictionaryView.swift:455-516` — режим с пояснением, «Changes» (New entries, Translation updates, Entries to restore, Conflicts kept local, Unchanged, Skipped), «Words from read texts» (New studied words / Already studied / «%d reading words will be skipped…»), примечания про аудио и старые бэкапы.
- Android: `ui/library/BackupMenu.kt:166-171` — только «Dictionary entries» и «Studied reading words» + issues.
- Известно: нет.

### PAR-21. `wordExplanations` не экспортируются и не восстанавливаются на Android
- Серьёзность: Minor
- Тип: данные несовместимы
- iOS: `LibraryBackupService.swift:149,312`. Android: экспорт всегда `emptyList()` (`data/backup/LibraryBackupService.kt:114`), импорт игнорирует (`:174-196`), при этом превью показывает их число (`BackupMenu.kt:212`).
- Известно: нет.

### PAR-22. Фоновые задачи запускаются позже, чем на iOS
- Серьёзность: Minor
- Тип: поведение различается
- iOS: `ContentView.swift:47,58` — backfill кулдаунов и `recover` переводов при старте; `LibraryBackupMenu.swift:157-159` — enqueue после restore.
- Android: backfill только при сборе раунда (`LearningSessionStore.kt:174,320`); `recover` при создании `DictionaryViewModel` (`:150`), один раз на профиль; `BackupViewModel.restore()` не ставит ожидающие переводы в очередь.
- Влияние: после restore записи остаются `pending` до перезапуска/пересоздания профиля; кулдауны старых записей в словаре могут показываться неверно до первого раунда.
- Известно: нет.

### PAR-23. Сдвиг границы аудио по умолчанию
- Серьёзность: Minor · iOS `PhraseAudioEditing.swift:59` — 0,1 с; Android `PhraseAudioEditorViewModel.kt:41` — 0,5 с. Новое.

### PAR-24. Перевод вперёд при «только предложения с новыми словами»
- Серьёзность: Minor · iOS `BookAutoTranslationCoordinator.swift:291-302` ставит в очередь все непереведённые предложения страниц вперёд; Android `data/translation/BookAutoTranslationCoordinator.kt:317-321,357-372` применяет фильтр и к страницам вперёд. Новое.

### PAR-25. Область ключей `reader.*`
- Серьёзность: Minor · план (стр. 118) и iOS: устройство (`ProfileStorage.swift:125`); Android: профиль (`ProfileSettings.kt:150-160`). При смене аккаунта шрифт и раскладка сбрасываются. Ключ режима книги: UUID в нижнем регистре и запись `"off"` вместо удаления (`ParallelText.swift:62,69` ↔ `ProfileSettings.kt:87,160`) — Cosmetic. Новое.

### PAR-26. Статус синхронизации книги
- Серьёзность: Minor · iOS `LibraryModels.swift:174-179` «Synchronized» / «Partly synchronized»; Android `data/db/LearningItemEntity.kt` (`resourceStatus`) «Synchronization needs review». Новое.

### PAR-27. Вопросы о предложении: кэш и Retry
- Серьёзность: Minor · iOS `SentenceQuestionService.swift:10-26` хранит до 100 ответов, повтор не тратит квоту, Retry скрыт при исчерпанной квоте; Android `SentenceQuestionActions.kt` очищает ответы при `close()`, `SentenceQuestionSheet.kt:177` всегда Retry. Новое.

### PAR-28. Каталог: части неподготовленных сборников и старт опроса
- Серьёзность: Minor/Cosmetic · iOS `CatalogService.swift:61-64` показывает часть, если сборника нет в списке; Android `CatalogViewModel.kt:56`, `CatalogScreen.kt:304` скрывают всё с `parentID != null`. Опрос импортов на iOS с запуска (`ContentView.swift:34-39`), на Android — с первого открытия каталога (`CatalogModule.kt:126-133`). Новое.

### PAR-29. Коды выравнивания без своего текста
- Серьёзность: Minor · iOS `CloudAlignmentService.swift:127-130`: `ALIGNMENT_IN_PROGRESS`, `ALIGNMENT_DAILY_LIMIT`, `BOOK_NOT_PREPARED`; Android `CloudAlignmentClient.kt:232-246` — общее «temporarily unavailable»; тексты `INPUT_TOO_LARGE`, `INVALID_ARCHIVE` различаются. Новое.

### PAR-30. Без сети Android показывает сырой текст исключения
- Серьёзность: Minor · `CloudAlignmentClient.kt:109-120`, `SyncReportService.kt:49` не переводят `IOException` (напр. «Unable to resolve host …»); iOS показывает системный `URLError`. Новое.

### PAR-31. Нет «Export logs»
- Серьёзность: Minor · iOS `ContextualTranslationSettingsView.swift:31`, `ExportLogsButton.swift`; Android `DiagnosticLog.export()` есть (`network/diagnostics/DiagnosticLog.kt:54`), кнопки нет (grep `export_logs|Export logs|DiagnosticLog` по `android/app/src/main` — только ресурс). Новое.

### PAR-32. Точки входа импорта расставлены иначе
- Серьёзность: Minor · iOS: в мастере карточка «Audio and text» (`BookImportWizard.swift:103-110`, `import.source.aligned`) и кнопка «Audio or video with SRT / VTT subtitles» (`:132`) к старому импорту; меню «+»: Audio and text / Add book / YouTube video. Android: в мастере только четыре источника (`ImportWizardScreen.kt:140,416-419`), старый импорт и выравнивание — пункты меню «+» («Add material», «Cloud alignment», `LibraryTopBarActions.kt:55-70`). Новое.

### PAR-33. Тексты про Apple на Android
- Серьёзность: Minor · строки · «Ordinary translation into Russian uses Apple language packs…» в быстром руководстве (`OnboardingGuideScreen.kt:34`, ресурс `ordinary_translation_into_russian_uses_apple_language_packs`) и перенесённые дословно тексты iOS там, где на Android ML Kit; у Android есть свои `android_download_the_language_*`, но гайд не обновлён. Новое.

### PAR-34. Строки модуля `reader` ведутся вручную
- Серьёзность: Minor (процесс) · `android/reader/src/main/res/values*/strings.xml` (48 строк `reader_*`) не генерируются `convert_strings.py`; сейчас тексты ru/pl совпадают с iOS (сверено скриптом, расходятся только `reader_page_of`, `reader_handle_next/previous_word`, которых на iOS нет), но правило `.claude/rules/ios-project.md` («Android strings… must not be edited by hand») для них не выполняется. Новое.

### PAR-35. Мелкие отличия клиентов
- Серьёзность: Cosmetic · ошибка хранилища упоминает «Keychain» (`AccountCredentials.kt:93`); гость при включённом облаке получает `unauthorized` до проверки кэша объяснений (`TranslationModule.kt:75-77` ↔ `WordExplanationService.swift:79`); Android локально отклоняет отчёт > 16 КБ как 413 (`SyncReportService.kt:31`); `diagnostics` в экспорте словаря из бэкапа всегда `unknown` (`core/dictionary/DictionaryTransferService.kt:82-83`). Новое.

### PAR-36. Палитра отличается на единицу в четырёх оттенках
- Серьёзность: Cosmetic · `EditorialColors.kt`: `1F1B15`, `2B2720`, `4A443A`, `6B6253` ↔ `Theme.swift`: `1F1B16`, `2B2620`, `4A4238`, `6B6255`; остальные (`15130F`, `221F19`, `E8B36A`, `8A5A14`, `F7F2E8`, `FFFCF5`, `EFE8DC`, `9C9283`) совпадают. 4.4 допускает.

### PAR-37. `docs/UI_PLAYBOOK.md` устарел для обеих платформ
- Серьёзность: Minor (документация) · ID `dictionary.quick-start`, `dictionary.learn`, `dictionary.practice`, `practice.listening`, `dictionary.filter.ready`, `.reset`, `.level.2` в `App/` отсутствуют; шаги 4.10–4.11 («влево = Right») противоречат тестам обеих платформ; шаг 3.9 («удаление без подтверждения») — на обеих есть подтверждение. У Android своего playbook нет.

### PAR-38. Бейдж «YouTube» в библиотеке
- Серьёзность: Cosmetic · iOS `BookLibraryViews.swift:284,385` (`Label("YouTube")`); Android `BookLabels.kt` показывает только длительность (grep `youtube` по `ui/library`, `ui/book`, `ui/common`). Новое.

### PAR-39. «Слушать фразы» достижимо только на Android — на iOS экран без точки входа
- Серьёзность: Major (для iOS)
- Тип: отсутствует на iOS
- iOS: `App/Views/ListeningPracticeView.swift` существует, но `grep -rn 'ListeningPractice' App` не находит ни одного вызова вне файла; ID `dictionary.practice`/`practice.listening` из playbook 4.15 в коде нет. План 2.4 обещает кнопку «Слушать фразы» в словаре.
- Android: `ui/dictionary/DictionaryScreen.kt:182` (`dictionary.listen`, строка `android_listen_to_phrases`), `ListeningPracticeScreen.kt`.
- Влияние: пользователь iOS не может открыть аудирование; `learning.listening-misses.v1` на iOS не пополняется.
- Известно: нет.

### PAR-40. Только на Android: «Удалить данные аккаунта с устройства», «Open on YouTube», переключатель группировки, Leave/Stay, «Различать без цвета»
- Серьёзность: Cosmetic
- `AccountModel.kt:218-233` (известно, checklist:134-135); `YouTubeResourceMenu.kt:38-44` (новое, iOS меню — только Update subtitles); `DictionaryScreen.kt:278` `android_group_by_book` (iOS группирует всегда); Leave/Stay и «Различать без цвета» — 📝 решения 2026-12-23.

## Строки

- `python3 tools/android-strings/convert_strings.py --check` — exit 0, сгенерированные файлы совпадают с iOS (1023 ключа × 3 локали).
- Аудит использования (скрипт `strings_audit.py`): строка считается использованной на Android, если встречается `R.string.<name>` или сам английский ключ (путь `Localize.text`). Итог: 1023 ключа, 309 не используются на Android, из них 188 используются на iOS (остальные 121 мертвы на обеих — в основном Exams и устаревшие). Полный список — `strings_unused.txt`.
- iOS-строки без использования на Android (ресурс → ключ → экран), сгруппированно:
  - Premium/лимиты (PAR-04/05): `premium_is_active`, `paid_until`, `manage_subscription`, `restore_purchases`, `free_limits_used`, `free_trial_days_d`, `check_the_purchase_again`, `n_3_catalog_books_and_3_own_books_*`, `n_100_contextual_*`, `n_1000_contextual_*`, `the_whole_catalog_*`, `the_reader_dictionary_practice_*`, `own_books_with_audio_*`, `premium_is_not_on_sale_yet_*`, `the_subscription_renews_*`, `the_app_store_*` (2), `the_purchase_is_*` (2), `no_active_premium_*`, `this_subscription_was_bought_*`, `you_have_added_all_your_free_*` (2), `sign_in_with_google_to_add_books_*`, `sign_in_with_google_in_settings_to_open_the_whole_catalog_3`, `catalog_books`, `own_books`, `contextual_translations_this_month`, `you_have_used_all_contextual_translations_for_this_month` (PAR-07), `you_have_used_all_synchronization_hours_*`, `too_many_synchronization_requests_today_*` → Settings/Premium, Catalog, Cloud alignment.
  - Помощь по переводу (PAR-16): `how_to_get_translations`, `phrases_need_a_russian_translation_*`, `n_1_sign_in_with_google`, `n_2_apple_language_pack`, `n_3_your_own_translation`, `contextual_translation_with_notes_*`, `ordinary_word_translation_into_russian_*`, `type_the_translation_yourself_*`, `contextual_translation_needs_a_signed_in_account`, `no_source_context_is_saved_*` → TranslationHelpView, LearningSessionView.
  - Explain/копирование (PAR-15, PAR-19): `copy_translation`, `copy_source_sentence`, `copy_word_explanations`, `copy_phrase_translation`, `copied`, `share`, `preparing_translation`, `the_phrase_is_saved_its_translation_will_be_added_later`, `show_or_hide_a_detailed_explanation_*`, `explain_each_word_in_this_sentence`.
  - Облачное выравнивание (PAR-08): `create_synchronized_book`, `your_synchronized_books`, `choose_the_recording_and_the_text_*`, `audio_mp3_m4a_or_wav_one_or_several_*`, `audio_and_text_together_exceed_100_mb_*`, `audio_must_be_between_1_byte_and_100_mb`, `choose_mp3_m4a_or_wav_files`, `choose_at_most_500_audio_files`, `another_book_is_being_synchronized_*`, `uploading_files`, `the_uploaded_files_are_damaged_*`, `start_another_book_*` (2), `try_again`, `could_not_save`, `synchronization_requires_a_complete_package_*`.
  - Импорт словаря/бэкап (PAR-20): `mode`, `changes`, `new_entries`, `translation_updates`, `entries_to_restore`, `conflicts_kept_local`, `conflicting_local_translations_*`, `restores_saved_details_*`, `audio_files_are_not_included_*`, `this_older_backup_does_not_contain_*`, `words_from_read_texts`, `new_studied_words`, `already_studied`, `reading_vocabulary_is_merged_*`, `d_reading_words_will_be_skipped_*`, `apply`, `import_failed`, `restore_failed`, `preparing_library_backup`, `library_changed_review_*`, `could_not_open_the_library`.
  - Мастер импорта (PAR-32): `audio_and_text`, `only_one_of_them`, `audio_or_video_with_srt_vtt_subtitles`, `choose_text`, `text_utf_8_txt_up_to_10_mb_audio_one_*`, `replace_existing_files`, `preparing_files`, `d_audio_files`, `d_parts_d_transcript_segments`, `d_tracks_d_min`, `d_min_b2aa867b`.
  - Ридер/аудио: `update_phrase_audio` (PAR-09), `audio_fragment`, `audio_start`, `audio_end`, `boundary`, `direction`, `start_s`, `end_s`, `selection_start`, `selection_end`, `could_not_save_or_play`, `audio_duration`, `playback_position`, `part_d_of_d`, `full_text`, `track_transcript`, `open_full_text_to_read_*`, `listen_to_your_book`, `read_and_listen_independently_*`, `this_transcript_has_no_timestamps_*`, `add_text_from_the_menu_*`, `tap_a_neighbouring_word_*`, `clear_selection`, `next_page`, `previous_page`, `the_media_has_no_valid_duration` — часть это дубли дотированных ключей, которые Android берёт из `reader_*` (`text_size`, `smaller_text`, `larger_text`, `default_text_size`, `text_layout`, `vertical_scrolling`, `book_pages`, `reading_options`, `off`, `on_tap`); функция есть, строка-дубль не нужна.
  - Прочее: `export_logs`, `could_not_export_logs` (PAR-31), `practice_settings`, `language_89b86ab0`, `level`, `level_d_to_d`, `wrong_attempts_d`, `date`, `words`, `period`, `share_of_saved_phrases_in_this_language`, `tap_to_flip_the_card`, `this_account_already_has_data_on_this_device_guest_data_was` (iOS сообщение о неперенесённом госте), `the_language_is_locked_after_marking_a_text_read`, `the_report_was_not_sent_d_please_try_again`, `library_unavailable_d_please_try_again` (PAR-13), `this_book_is_not_ready_yet_*`, `you_can_also_open_a_video_in_safari_*` (📝 свой текст), `check_in`, `in`, `ready_to_repeat_e6e54bc0`, `waits_for_a_translation`, `unique_word_forms_d`, `new_unique_word_forms_d`, `book_read`, `problem`, `a_month`, `a_year`.
  - Exams (вне объёма): `exams`, `d_exams`, `loading_exams`, `search_exams`, `no_exams_available`, `adults`, `children_and_teenagers`, `exam_service_unavailable`, `opens_on_the_exam_website`, `original_exam_papers_*`, `the_exam_catalog_uses_*`, `unlock_your_device_to_load_the_exam_catalog`, `sign_in_to_your_cloud_library_in_settings_then_refresh_the`, `the_account_changed_refresh_the_exam_catalog`, `exams_open_on_the_website_*`.
- Android-only строки (`strings_android.xml`, 35 + `app_name`): `android_part_length_minutes`, `android_merge_dictionary`, `android_restore_backup`, `android_update_translations_only` (режимы импорта — на iOS их названия — `rawValue` режима), `android_move_up/down`, `android_cancel_download`, `android_sort`, `android_more`, `android_try_again`, `android_operator`, `android_signing_in`, `android_delete_local_account_data*` (3, ➕), `android_open_account`, `android_listen_to_phrases` (PAR-39), `android_group_by_book`, `android_in_simple_words`, `android_here`, `android_download_the_language*`/`android_downloading_language`/`android_language_downloaded`/`android_wifi_only`/`android_no_pack_for_this_language_pair` (📝 4.1), `android_subtitle_segments`, `android_youtube_share_hint` (📝 4.2), `android_leave_the_round*`/`android_leave`/`android_stay` (📝), `android_accessibility`/`android_differentiate_without_colour*` (📝).
- Строки модуля `reader` (48 `reader_*`) — см. PAR-34; сообщения, которых нет в `keys.json` — см. PAR-13.

## Что не сверялось

- Пиксельная вёрстка, анимации, типографика страниц и фактические разрывы страниц (решение фазы 3 допускает отличие).
- Поведение на устройстве: ML Kit (скачивание моделей, устройства без Play Services), `PerformanceObserver` в WebView для захвата субтитров YouTube, Media3 (фоновое воспроизведение, media session), Custom Tabs и `/logout`.
- Численная проверка PAR-02 (отпечатки одних и тех же файлов), PAR-11 (точность `Instant.now()`), PAR-12 (поведение при ответе > 10 с).
- Полный список имён golden-фикстур, перебираемых в циклах `GoldenFixtureTests.kt` (`invalid/*`, `transcript/*`), и покрытие iOS unit-тестов Android-тестами по телам (сверялось по именам и выборочно).
- Детали экрана «Активность» на планшете, двухколоночная библиотека, доступность (TalkBack ↔ VoiceOver), крупный шрифт.
- Экзамены (`Exam*`, `web/`) — вне объёма по `AGENTS.md`.
- Все Android-only теги (185) по смыслу — проверены только группами.
