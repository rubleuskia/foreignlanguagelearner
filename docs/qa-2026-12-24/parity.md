# Паритет iOS и Android, второй прогон (24.12.2026)

## 1. Что проверялось

- Commit `31652d6` (#194), worktree `/Users/arublevsky/dev/foreignlanguagelearner/.worktrees/qa-2026-12-24`. Worktree не изменён (`git status` чистый).
- Работа только по коду. Сборки, тесты, устройства и симуляторы не запускались. «ИСПРАВЛЕН» ниже значит: код обеих платформ прочитан и делает одно и то же. На экране это не проверено.
- Запущено: `python3 tools/android-strings/convert_strings.py --check` (exit 0) и свои скрипты из `qa2/parity-scripts/`: `par01.swift`, `Par01.java` (даты бэкапа), `ids.py` (идентификаторы), `strings_audit.py`, `untranslated.py` (строки).
- Сокращения: `$P` = `android/app/src/main/kotlin/com/rubleuskia/foreignlanguagelearner`; «core», «data», «network» — модули в `android/`.

## 2. Статусы PAR-01…PAR-40

Итог: ИСПРАВЛЕН 34, ЧАСТИЧНО 3 (PAR-01, 02, 32), ОТЛОЖЕН 3 (PAR-08, 14, 18).

| ID | Статус | Чем подтверждено |
|---|---|---|
| PAR-01 | ЧАСТИЧНО | Повторное восстановление бэкапа, снятого на iPhone, проходит на обеих. Бэкап, снятый на Android, на том же Android почти всегда отклоняется: R2-PAR-01. core `LibraryBackupService.kt:366-374`, `SecondsSince2001Serializer.kt:32-41`, data `Converters.kt` (`instantToLong`), `LibraryBackupService.swift:255,307-313` |
| PAR-02 | ЧАСТИЧНО | Отпечаток на обеих считается по размеру файлов (`LibraryBackupService.swift:92-135`, core `LibraryBackupService.kt:151-192`, data `:321-331`). Но рядом осталась проверка позиций по декодированной длительности: R2-PAR-02 |
| PAR-03 | ИСПРАВЛЕН | `$P/di/CatalogModule.kt:79`, `CatalogScreen.kt` (`catalog.sign-in-hint`); `CatalogService.swift:90,117`, `AccountModel.swift:141` |
| PAR-04 | ИСПРАВЛЕН | network `cloud/LibraryAllowance.kt`, `$P/premium/PremiumBackend.kt:54-79`; вызовы `ImportWizardViewModel.kt:169,345`, `LegacyImportViewModel.kt:120`, `CloudAlignmentViewModel.kt:74,115,158`; `LibraryAllowance.swift:76` и далее |
| PAR-05 | ИСПРАВЛЕН | `PremiumModel.kt`, `PremiumScreen.kt`, `PlayPurchaseStore.kt`; `PremiumModel.swift`, `PremiumView.swift`. Реальная покупка не проверена |
| PAR-06 | ИСПРАВЛЕН | `CloudAlignmentClient.kt` (`failure()`), `CloudAlignmentService.swift` (`request`) |
| PAR-07 | ИСПРАВЛЕН | `AccountTranslationClient.kt:310-332`, `ContextAnalysisError.kt:70-81`; `AccountTranslationClient.swift:260-263` |
| PAR-08 | ОТЛОЖЕН | Запись есть, описание частично устарело: см. раздел 5 |
| PAR-09 | ИСПРАВЛЕН | data `library/WordTimingUpdateService.kt`, `ReaderScreen.kt:300`; `WordTimingUpdateService.swift`. Проверки (дорожки, хеш аудио, сдвиг границ фраз) совпадают |
| PAR-10 | ИСПРАВЛЕН | data `backup/LibraryBackupService.kt:248-264`; `LibraryBackupService.swift:51,61` |
| PAR-11 | ИСПРАВЛЕН | `LearningSessionStore.kt`: часы обрезаны до миллисекунд |
| PAR-12 | ИСПРАВЛЕН | `HttpExchange.kt` |
| PAR-13 | ИСПРАВЛЕН | Сообщения переводятся через `MessageFormatter`. Технические ошибки импорта и бэкапа не переведены на обеих платформах одинаково: R2-PAR-11 |
| PAR-14 | ОТЛОЖЕН | Запись `docs/PRODUCTION_CHECKLIST.md:31-36` верна: в `OperatorStackParts.cs:57` есть `CallbackUrls`, `LogoutUrls` нет |
| PAR-15 | ИСПРАВЛЕН | `$P/ui/reader/SelectionExplanationSheet.kt` |
| PAR-16 | ИСПРАВЛЕН | `TranslationHelpScreen.kt` |
| PAR-17 | ИСПРАВЛЕН | `LearningCardDetails.kt` (`learn.edit-audio`) |
| PAR-18 | ОТЛОЖЕН | Запись есть, числа устарели: см. раздел 5 |
| PAR-19 | ИСПРАВЛЕН | `dictionary.share`, `dictionary.copy-translation` |
| PAR-20 | ИСПРАВЛЕН | `BackupMenu.kt:232-283`; `DictionaryView.swift:474-512`. Остаток: на Android кнопка всегда «Восстановить» (`BackupMenu.kt:179-187`), на iOS «Применить» (`DictionaryView.swift:519`); если библиотека изменилась, iOS обновляет превью, Android показывает ошибку со старым превью |
| PAR-21 | ИСПРАВЛЕН | data `LibraryBackupService.kt:123,132-138,206`; `LibraryBackupService.swift:163,336`. Кэш объяснений перечитывается с диска при каждом обращении: network `WordExplanationService.kt` (`reload()`), `WordExplanationService.swift:55-60` |
| PAR-22 | ИСПРАВЛЕН | `LibraryStartup.kt` |
| PAR-23 | ИСПРАВЛЕН | `PhraseAudioEditorViewModel.kt` |
| PAR-24 | ИСПРАВЛЕН | `BookAutoTranslationCoordinator.kt` |
| PAR-25 | ИСПРАВЛЕН | data `settings/DeviceSettings.kt` |
| PAR-26 | ИСПРАВЛЕН | `LearningItemEntity.kt` (`resourceStatus`) |
| PAR-27 | ИСПРАВЛЕН | `CachingSentenceQuestionGateway` |
| PAR-28 | ИСПРАВЛЕН | `CatalogModel.kt` (`shelfBooks`), `CatalogPoller`; `CatalogService.swift:61-64` |
| PAR-29 | ИСПРАВЛЕН | Карта кодов совпадает с `CloudAlignmentService.swift:122-145` |
| PAR-30, PAR-31 | ИСПРАВЛЕНЫ | Код обеих платформ прочитан, расхождений нет |
| PAR-32 | ЧАСТИЧНО | Меню «+» и карточка «Аудио и текст» есть (`LibraryTopBarActions.kt:55-90`), но мастер новой книги на Android по-прежнему принимает архивы: R2-PAR-08 |
| PAR-33 | ИСПРАВЛЕН | Код обеих платформ прочитан |
| PAR-34 | ИСПРАВЛЕН | `tools/android-strings/reader_keys.json`, `--check` проходит |
| PAR-35 | ИСПРАВЛЕН | Гость с включённым облаком получает `UNAUTHORIZED` до запроса (`$P/di/TranslationModule.kt`, `requireAccount`). Порядок «кэш или отказ гостю» с iOS до конца не сверен |
| PAR-36 | ИСПРАВЛЕН | Код обеих платформ прочитан |
| PAR-37 | ИСПРАВЛЕН | 76 из 77 ID плейбука есть на обеих. Исключение: `preview.add-to-dictionary` на Android называется `preview.add` (R2-PAR-12) |
| PAR-38 | ИСПРАВЛЕН | `BookLabels.kt` (`YouTubeBadge`), `BookDetailScreen.kt:191` |
| PAR-39 | ИСПРАВЛЕН | Входа в «Слушать фразы» нет ни на одной платформе |
| PAR-40 | ИСПРАВЛЕН | «Открыть на YouTube» и переключатель группировки убраны |

### Бэкап: полный путь

Моделировались только даты событий активности (200 000 случайных дат). Проценты — доля событий с конфликтом.

| Путь | Конфликт на событие |
|---|---|
| Бэкап iPhone, дважды на iPhone | 0 % |
| Бэкап iPhone, дважды на Android | 0 % |
| Бэкап Android на тот же Android | 49,5 % |
| iPhone → Android → тот же iPhone | 11,2 % |

Один конфликт отклоняет весь бэкап. Для «Android → тот же Android» это отказ в 87 % случаев при 3 событиях и в 99,9 % при 10. События учёта времени с целыми секундами не страдают. На пустом телефоне первое восстановление проходит: сравнивать не с чем.

## 3. Новые дефекты

### 3.1. Внесены исправлениями или остались из-за неполного исправления

**R2-PAR-01. Critical. Android не восстанавливает собственный бэкап на том же телефоне.** Подтверждено кодом и расчётом, на устройстве не проверено.
- Шаги: Android, несколько ответов в практике → экспорт → восстановить этот же файл.
- Ожидалось: восстановление проходит. Фактически: «Conflicting activity identity.», не восстанавливается ничего.
- Причина: дата в файле — дробное число секунд. При чтении 16,270 с превращается в 16,269999981, и `truncatedTo(MILLIS)` отбрасывает миллисекунду. Нужно округлять до ближайшей миллисекунды на обеих платформах.
- То же ломает путь iPhone → Android → iPhone. Каждый такой перенос ещё и сдвигает часть дат на 1 мс назад.
- Тесты этого не ловят: `LibraryBackupTests.kt:508-545`, `LibraryBackupServiceTest.kt:219-257`, `LibraryBackupTests.swift:246-272`.

**R2-PAR-02. Major. Дослушанная глава может заблокировать перенос бэкапа между платформами.** Условие подтверждено кодом, сам отказ нужно проверить на файлах.
- Код требует `lastPosition <= duration` (`LibraryBackupService.swift:277-284`, core `LibraryBackupService.kt:333-339`). У дослушанной главы позиция равна длительности (`BookPlaybackController.kt:231-233`, `BookPlaybackController.swift:146-147`), а длительность одного MP3 на платформах разная — это и было причиной PAR-02.
- Последствие: «saved positions do not match this edition», весь бэкап отклонён. Срабатывает, когда на принимающей платформе длительность меньше. То же возможно для частей книги (`parts.end`).
- Проверка: дослушать до конца главу MP3 без заголовка Xing на iPhone, перенести бэкап на Android; затем наоборот.

**R2-PAR-03. Minor. Исправления сессии 23.12 сделаны только на iOS.** Подтверждено кодом.
- a) Сбой хранилища ключей (аналог IOS1-07). Android `BuiltinLibraryService.kt:75` не перехватывает ошибку `AccountSession.kt:62`: бесплатные книги и каталог недоступны. iOS читает их как гость (`BuiltinLibraryService.swift:160`).
- b) Длинное имя TXT (IOS1-09). Android кодирует имя в base64 (core `BookArchiveValidation.kt:107`, data `BookImportService.kt:616`): имя от 187 байт (около 94 русских букв) даёт больше 255 байт, и импорт падает с системной ошибкой. iOS берёт хеш имени.
- c) Каталог: Android показывает «Ничего не найдено» вместе с ошибкой загрузки (`CatalogScreen.kt`), iOS скрывает подсказку.

### 3.2. Остальные расхождения

**R2-PAR-04. Major. У видео YouTube на Android чужое меню.** Подтверждено кодом.
- На полке и в карточке книги Android всегда показывает `BookResourceMenu` (`LibraryShelf.kt:344`, `BookDetailScreen.kt:133`): «Заменить текст», «Добавить аудио», «Файлы книги». iOS показывает там `YouTubeResourceMenu` с «Обновить субтитры» (`BookLibraryViews.swift:194-198,442`).
- Последствие: «Заменить текст» перезаписывает субтитры текстом без времени (data `BookResourceUpdateService.kt`, ветка `TEXT`), и текст перестаёт следовать за видео. «Обновить субтитры» доступно только внутри ридера; оттуда же субтитры можно вернуть.

**R2-PAR-05. Major. Мастер импорта на Android: после ошибки на шаге 2 кнопка «Добавить книгу» не включается.** Подтверждено кодом.
- Шаги: шаг 2 → выбрать битую обложку или потерять сеть при проверке лимита.
- Ожидалось: повторить нажатием, как на iOS. Фактически: `canCommit` требует `error == null` (`ImportWizardViewModel.kt:126-127`), а `clearError()` (`:289`) никто не вызывает.
- Обход: «Назад» → «Проверить файлы». При этом `review()` затирает исправленные название и язык, а при обложке в архиве — и выбранную обложку.

**R2-PAR-06. Minor. Android всегда предлагает польский язык для новой книги.** Подтверждено кодом. iOS помнит последний выбор (`BookImportWizard.swift:43,360`, `ImportItemView.swift:22,114`). На Android `SourceLanguage.IMPORT_KEY` используется только в бэкапе. Изучающий английский рискует импортировать книгу как польскую: неверны словарь и перевод.

**R2-PAR-07. Minor. «Следовать за аудио» на Android видна и на странице текущего аудио** (`BookPagedTranscript.kt`, `PageFooter`): достаточно, чтобы следование было выключено. iOS после IOS2-08 показывает её только вне этой страницы. Подтверждено кодом.

**R2-PAR-08. Minor. Архивы для новых книг на Android не убраны (остаток PAR-32).** Мастер предлагает ZIP с дорожками и пакет книги (`ImportWizardViewModel.kt`, `kinds`), iOS — только текст или аудио (`BookImportWizard.swift:6-20`). Решение владельца от 23.12: «Uploading archives for new books is dropped». Подтверждено кодом.

**R2-PAR-09. Minor. Короткая вводная фраза перед длинной** на Android остаётся одна на странице: правка разбиения страниц (часть IOS2-01/06/08 в #194) сделана только на iOS, `BookTextPagination.kt` прежний. Вид на экране нужно проверить.

**R2-PAR-10. Cosmetic. Строки.**
- «%d сегментов субтитров» на Android без форм числа: «1 сегментов», «2 сегментов»; в польском так же. iOS пишет «Фрагментов субтитров: %d».
- На iOS «%d of 4» на странице фразы не переведено (`DictionaryEntryPage.swift:414`, ключа нет ни в одном языке).
- «%d уникальных слов» без форм числа на обеих платформах: «1 уникальных слов».

**R2-PAR-11. Minor. Английские технические ошибки на обеих платформах.** Не расхождение. Без перевода: «Conflicting activity identity.», «import this book first», «saved positions do not match this edition», «Not enough free storage…», «No subtitle segments were found.», «This archive has different tracks from the open book.» и ещё около 40.

**R2-PAR-12. Cosmetic. `preview.add-to-dictionary` на Android называется `preview.add`** (`SelectionExplanationSheet.kt:142`). Плейбук обещает одинаковые имена, сценарии 2.6 и 3.2 на Android не найдут кнопку.

**Мелкие отличия без отдельного ID (Cosmetic):** облачный экран называется «Cloud alignment» на Android и «Audio and text» на iOS; панель вкладок на Android видна в мастере импорта, облачном экране и Premium; подсказка входа на бесплатной полке на Android над сеткой, на iOS под ней; сетка каталога на Android всегда в 2 колонки; после замены аудио кнопка «Replace and save» против «Save changes».

## 4. Известное и записанное

- Android не сохраняет страницу, на которую читатель перелистнул вручную в синхронизированной главе (IOS2-01 исправлен только на iOS). Запись в `docs/FUTURE_IMPROVEMENTS.md:81` верна. В бэкап эта страница не входит и на iOS.
- Импорт SRT/VTT на iOS закрывается без «Книга добавлена»; Android открывает карточку книги. Записано там же.

## 5. Отложенные PAR: точность записей

- **PAR-08** (`docs/FUTURE_IMPROVEMENTS.md:77`, `docs/PRODUCTION_CHECKLIST.md:222`). Верно: один файл или ZIP, отдельные «Upload» и «Generate», нет «Try again», импорт без экрана проверки. Устарело: гостю Android уже показывает лист лимита (`CloudAlignmentViewModel.kt:74`), а `personal_book_id` уже передаёт (`:158`).
- **PAR-14**: запись верна.
- **PAR-18** (`docs/FUTURE_IMPROVEMENTS.md:56-70`). Суть верна, CI гоняет только JVM-тесты (`ci.yml:102`). Устарело: сценариев iOS без экзаменов 77, а не 74; лимит книг и Premium уже покрыты `PremiumFlowTest`; путь `App/Services/*UIFixture.swift` указывает на 5 файлов, а фикстур запуска около 30.

## 6. Покрытие

- Прочитано на обеих платформах: бэкап и восстановление, импорт словаря, каталог, лимиты и Premium, мастер импорта и старый импорт, облачное выравнивание, полка и карточка книги, ридер (открытие, страницы, следование), обновление аудио фраз, перевод и объяснения.
- Сверены и совпали: интервалы повторения 24/72/96 ч и 720 ч для выученных; раунд 5/10/20/все; скорости 0,5/0,75/1/1,5/2; шесть языков книг; значения ридера по умолчанию (страницы, подсветка новых слов, «только с новыми словами», «сначала аудио», без перевода наперёд); состав настроек.
- Строки: 1050 ключей есть в ru и pl, `%`-параметры в переводах совпадают. Упоминания Apple и App Store в Android-ресурсах есть; те, что проверены аудитом, кодом Android не используются.

## 7. Что не проверено и почему

- Всё на экране: внешний вид, жесты, TalkBack и VoiceOver, крупный шрифт (в задании нет устройств).
- R2-PAR-02 и R2-PAR-09 требуют реальных файлов и экрана. R2-PAR-01 стоит подтвердить на Android одним экспортом и восстановлением.
- Покупка Premium, вход, серверные ответы: нужны аккаунты.
- Активность, YouTube-импорт и экран практики сверены выборочно: константы и точки входа, не каждая ветка.
- Догадка: на Android выключенное «следование» хранится между открытиями книги. Обычно открытие главы включает его снова (`ReaderViewModel.kt:567`), но если настройки прочитаются позже главы, книга откроется на первой странице. Нужна проверка на устройстве.
