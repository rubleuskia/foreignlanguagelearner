# UI-playbook: основные сценарии iOS-приложения

Дата: 2026-12-25. Описывает текущее поведение iOS-приложения; в Android пока прежние первый запуск и встроенная библиотека (`docs/FUTURE_IMPROVEMENTS.md`).

Android-приложение повторяет те же экраны; идентификаторы из колонки ID там — `testTag` Compose с теми же именами, так что сценарии годятся для обеих платформ (отличия: ML Kit вместо языковых пакетов Apple, Custom Tabs для входа, Material 3).

Playbook нужен, чтобы вручную (или агенту через симулятор) пройти путь пользователя: первый запуск → чтение и выбор перевода → добавление в словарь → тренировка. У каждого шага указаны ожидаемый результат, `accessibilityIdentifier` для автоматизации и что отметить по эргономике. Найденные проблемы и предложения — в [MOBILE_UX_REDESIGN.md](MOBILE_UX_REDESIGN.md).

## 0. Подготовка

1. Сборка: `brew install xcodegen`, затем `bash scripts/bootstrap.sh` (генерирует игнорируемый `.xcodeproj`, см. README). Сборка и запуск в Xcode на симуляторе.
2. **Чистый первый запуск:** удалить приложение с симулятора (данные SwiftData и подсказки хранятся локально).
3. **Повторный показ подсказок без переустановки:** вкладка Settings → «Help and tutorial» → «Reset tips» (`settings.reset-tips`).
4. **Повторяемые данные** (аргументы запуска схемы, Edit Scheme → Arguments; так же их передают UI-тесты):

| Аргументы | Что даёт |
|---|---|
| `--uitesting` | Изолированное хранилище, подсказки скрыты |
| `--uitesting --onboarding-fixture` | Подсказки показываются |
| `--uitesting --progressive-books-fixture` | Книги «Text example» и другие частичные книги |
| `… --onboarding-fixture --tutorial-book-fixture` | «Combined example» помечена как Alicja w Krainie Czarów: в ней запускается тур |
| `--uitesting --reading-vocabulary-fixture --phrase-pages-fixture` | Книга с фразовыми страницами и словарём чтения |
| `… --trial-exhausted-fixture --premium-fixture` | Бесплатные запросы исчерпаны: перевод, вопрос и объяснение слова предлагают Premium (магазин — заглушка) |
| `… --trial-exhausted-fixture --book-limit-fixture` | То же, но Premium не продаётся: сообщение без кнопки «Get Premium» и без страницы Premium |
| `--uitesting --premium-fixture --cloud-storage-fixture` | Аккаунт без Premium, в облаке две свои книги (1,5 ГБ и 250 МБ); лимиты планов приходят от заглушки бэкенда |
| `--uitesting --learning-ux-fixture` | Словарь из двух фраз («dzień dobry» на изучении, «do widzenia» выучено) |
| `-UIPreferredContentSizeCategoryName UICTContentSizeCategoryAccessibilityXXXL` | Крупный шрифт |

5. **Контекстный перевод.** С `--uitesting` перевод не настроен: лист просит войти в аккаунт («Sign in to your account to use contextual translation.»), а «Add to Dictionary» заканчивается ошибкой «Translation or playback error» и **ничего не сохраняет**. Для сценариев 2.5–3.x задать ключ OpenAI или облачный аккаунт в настройках перевода. Без него шаги 2.5 и 3.1–3.2 проверяют только поведение ошибки, а словарь для сценария 4 берите из `--learning-ux-fixture`.
6. **Матрица прогона** (минимум): iPhone SE (3rd gen), iPhone 17 Pro, iPhone 17 Pro Max, iPad (вкладки в верхней строке). Для каждого устройства: светлая и тёмная тема, язык интерфейса RU и EN, Dynamic Type XXXL, VoiceOver на сценариях 2–4, ландшафт на сценарии 2 (компактный плеер).

Как отмечать результат: ✅ — работает как ожидалось; ⚠️ — работает, но есть трение (записать, что именно); ❌ — не работает. Для ⚠️ и ❌ сделать скриншот и записать устройство и настройки.

## Сценарий 1. Первый запуск и онбординг

**Цель:** новый пользователь без инструкции открывает текст и понимает, что делать дальше.

| # | Действие | Ожидаемый результат | ID |
|---|---|---|---|
| 1.0 | Запустить чисто установленное приложение (для UI-тестов — `--uitesting --welcome-fixture`) | Экран входа: Apple, Google, «Continue as a guest» и пометка про функции гостя; при следующих запусках его нет | `account.apple`, `account.google`, `welcome.guest` |
| 1.1 | Нажать «Continue as a guest» | Вкладка Library, пустое состояние «Your library is empty», кнопки «Open the catalog» и «Add your own book»; вкладки Exams нет | `library.start-tutorial`, `library.upload` |
| 1.2 | Нажать «Open the catalog» | Вкладка Catalog, первой идёт Alicja w Krainie Czarów с пометкой «Start here» (без входа под бесплатными книгами идёт весь каталог, раздел «The whole catalog»); открыть её страницу → «Add to library» → «Open book» → «Start reading» — запускается пошаговый тур (`tour.next`, `tour.skip`) | `catalog.featured`, `catalog.add`, `catalog.open`, `book.continue` |
| 1.2a | В туре нажать «Skip tutorial», затем в читалке ⋮ → «Show tutorial» | Сообщение «Tutorial skipped», где найти обучение; тур идёт с начала. Пункт есть только в открытой книге из каталога | `tour.skip`, `reader.show-tutorial` |
| 1.3 | Посмотреть верх читалки | Поповер-подсказка «Your first phrase» с кнопками «Got it» и «Skip tutorial» | `onboarding.reading`, `onboarding.got-it` |
| 1.4 | Нажать «Got it» | Подсказка закрыта и больше не появляется на этом экране | — |
| 1.5 | Вернуться назад | В библиотеке есть карточка «Continue reading» с кнопкой Continue | `library.continue` |
| 1.6 | **Альтернатива:** «Add book» → «Book text» | Визард: 4 варианта ввода, «Choose TXT»; «Check files» неактивна без файла | `import.check` |
| 1.7 | Выбрать TXT из Files → «Check files» → шаг «Review book» (язык, обложка) → «Add book» | Экран «Book added» и кнопка «Start reading» | `import.language`, `import.commit` |
| 1.8 | **Альтернатива:** вкладка Catalog → книга → «Add to library» | Книга появляется в библиотеке после загрузки | `catalog.add` |
| 1.9 | Гостем (`--account-fixture --guest-catalog-fixture --premium-fixture`): Catalog → «Lalka» → «Add to library» → войти через Google | В каталоге на обложках метки «Free» и «Premium». «Add to library» открывает страницу Premium с текстом «This book is part of Premium. The books marked “Free” are open to everyone.»; после входа снова открыта страница книги, и «Add to library» предлагает планы. Бесплатная книга добавляется сразу, без входа | `catalog.add`, `premium.limit`, `account.google`, `premium.buy.yearly` |
| 1.10 | Вкладка Settings → «Library backup» | «Backup Library», «Import Library» и импорт старого JSON словаря; в верхней панели Library только плюс | `library.backup`, `library.backup.export`, `library.backup.import` |
| 1.11 | Без Premium (`--uitesting --premium-fixture`): Library → + → «Add book» или «Audio and text» | Вместо окна добавления сразу открывается страница Premium («Adding your own books is part of Premium.» или «Synchronizing your own audio and text is part of Premium.»). «Done» возвращает в библиотеку. После покупки и «Done» само открывается то окно, которое просили | `library.upload`, `library.add-menu`, `library.cloud-alignment`, `premium.limit`, `premium.done`, `alignment.audio` |
| 1.12 | Аудио книги каталога (`--uitesting --catalog-navigation-fixture --recognized-audio-fixture`): Library → + → «Audio and text» | Вместо «Create synchronized book» стоит текст «This book is already in the catalog, with its audio and text synchronized.» и кнопка «Open it in the catalog»; она закрывает форму и открывает страницу книги на вкладке Catalog. Ничего не загружается. Выбор другого аудио возвращает обычную форму |
| 1.13 | Premium закончился (`--uitesting --progressive-books-fixture --premium-fixture --premium-ended-fixture`): Library → «Text example» | На обложке замок «Needs Premium». Книга не открывается: вместо читалки страница Premium с текстом «This catalog book was added with Premium. Renew Premium to keep reading.» и строкой «Your reading progress and words are kept.». После покупки книга открывается без загрузки. Свои книги и словарь доступны |
| 1.14 | Страница Premium (`--uitesting --premium-fixture --cloud-storage-fixture`): Settings → «Get Premium» | Строки «Free requests: 40 of 100» и «Your books in the cloud: 1.75 GB of 10 GB», под ней «Manage cloud storage». В разделе Premium числа из ответа бэкенда (20 часов, 5000 запросов, 10 ГБ), перед планами — что книги каталога закрываются с окончанием Premium, «Up to 30 questions a day and 5 GB of downloads a day.» и «A page of parallel text uses one request for every 3 sentences.». После покупки: «Requests this month: 0 of 5,000», «Synchronization hours this month: 3.5 of 20». С `--book-limit-fixture` планов и «Restore purchases» нет, внизу «Premium is not on sale yet.» | `premium.requests`, `premium.storage`, `premium.hours`, `premium.manage-storage`, `premium.buy.yearly` |
| 1.14a | Сеанс закончился (`--uitesting --account-fixture --premium-fixture --session-ended-fixture`): войти через Google, Settings → Premium → «Sign in again» | До входа — «The session has ended…» и нет числа запросов; после входа раздел пропадает, строка «Free requests» появляется | `premium.session-ended`, `premium.sign-in-again` |
| 1.15 | Там же: «Manage cloud storage» → «Delete from cloud» у первой книги → подтвердить | Лист «Books in the cloud»: книги по убыванию размера, сверху занятое место. Подтверждение «Delete this book from the cloud?» объясняет, что книга остаётся на устройстве, а часы не возвращаются. После удаления книга исчезает из списка, занятое место уменьшается и здесь, и на странице Premium; книга в библиотеке не тронута | `storage.book.<id>`, `storage.delete.<id>`, `storage.confirm-delete`, `storage.used`, `storage.done` |

Отметить по эргономике:
- Сколько секунд и касаний от запуска до первого прочитанного абзаца (цель — не больше 2 касаний и 10 с).
- Понятно ли из подсказки, что слово выделяется **долгим нажатием**. Попробовать сначала короткий тап — что происходит?
- Язык подсказок совпадает с языком интерфейса?
- Где находится кнопка «Add book» в визарде (в конце формы, нужно прокручивать?).

## Сценарий 2. Чтение и выбор перевода (ключевой)

**Предусловие:** открыта книга с текстом (Alicja w Krainie Czarów из 1.2 или `--progressive-books-fixture` → «Text example» → `book.continue`). Если есть аудио — плеер внизу (`reader.player`).

### 2A. Страничный режим (по умолчанию)

| # | Действие | Ожидаемый результат | ID |
|---|---|---|---|
| 2.1 | Короткий тап по слову | Слово выделено, по краям ручки; внизу вместо плеера карточка: сверху «Listen» (если есть аудио), «Copy» и ✕, затем слово между соседними словами предложения, быстрый перевод (если есть запись в словаре или установлена языковая пара Apple) или подсказка, «Explain in context», «Add to Dictionary». Аудио на паузе, запросов нет | `reader.selection.dock`, `reader.selection.text`, `reader.selection.listen`, `reader.selection.copy` |
| 2.2 | Тап по соседнему слову (справа или слева) | Выделение расширяется до фразы; запятая между словами не мешает, переход на новый абзац — мешает (выделяется новое слово) | `reader.selection.text` |
| 2.3 | Тап по первому или последнему слову фразы | Фраза сокращается на это слово; тап по единственному слову снимает выделение | — |
| 2.4 | Потянуть ручку на 2–3 слова | Выделение расширяется по словам; у края экрана через ~0,5 с страница перелистывается | `reader.selection.start`, `reader.selection.end` |
| 2.5 | Долгое нажатие на слове | То же, что тап (2.1). Долгое нажатие или тап между абзацами ничего не выделяют | — |
| 2.6 | В карточке «Explain in context» (или потянуть её за верх) | Карточка растёт вверх, не выше панели навигации: перевод с учётом контекста на месте быстрого, предложение из книги с отмеченной фразой, пояснение слов. Справа от предложения значок «Ask about the sentence». Верхние кнопки и «Add to Dictionary» остаются на местах, длинный текст прокручивается между ними | `reader.selection.explain`, `reader.explanation.sentence`, `reader.selection.ask` |
| 2.7 | Нажать «Listen» | Проигрывается фраза из книги; в раскрытой карточке рядом есть скорость | `reader.selection.listen` |
| 2.8 | «Hide the breakdown» (или потянуть карточку вниз) | Карточка снова низкая, выделение и позиция страницы не изменились; повторное раскрытие не делает нового запроса | `reader.selection.explain` |
| 2.8a | Нажать соседнее слово в карточке | Выделение расширяется до фразы; раскрытый разбор сворачивается, новая фраза сама не разбирается | `reader.selection.previous-word`, `reader.selection.next-word` |
| 2.9 | Тап по пустому месту или ✕ в доке | Выделение снимается, плеер возвращается | `reader.selection.close` |

### 2B. Вертикальный режим

| # | Действие | Ожидаемый результат | ID |
|---|---|---|---|
| 2.9а | «Aa» | У групп есть названия: «Text layout», «Parallel text», «Parallel text options»; под каждым режимом и настройкой параллельного текста — строка о том, что он делает. На телефоне в портрете «Two columns» неактивен с пояснением «Turn the phone on its side» | `reader.options` |
| 2.10 | «Aa» → «Vertical scrolling» | Текст прокручивается; раздел в меню «Aa» неактивен и называется «Parallel text: only with Book pages» | `reader.options`, `reader.layout.vertical`, `reader.parallel-text.tap` |
| 2.11 | Тап, затем тап по соседнему слову | Как 2.1–2.2: выделение и тот же док; системное меню редактирования не появляется | `reader.selection.dock` |
| 2.12 | При воспроизведении прокрутить текст или перевернуть страницу | Кнопка «Follow audio» появляется, только если аудио на другой странице (в вертикальном режиме — если текст прокручен от него); в паузах между фразами не мигает; нажатие возвращает к текущему месту. Закрыть и открыть книгу: открывается место, где вы остановились, а без прокрутки — место аудио | — |

### 2C. Параллельный текст, вопрос о предложении и плеер

| # | Действие | Ожидаемый результат | ID |
|---|---|---|---|
| 2.12 | «Aa» → «Book pages», затем «Aa» → Parallel text → «On tap» | Индикатор «Translating page…», переведённые предложения отмечены; режим запоминается для этой книги | `reader.parallel-text.tap` |
| 2.12a | «Aa» → Parallel text → «Under the sentence» / «Two columns» | Страница перевёрстывается: перевод под каждым предложением (или справа, если ридер шире 600 pt); при «Audio first» непрослушанные предложения показывают «…» | `reader.parallel-text.under`, `reader.parallel-text.columns`, `reader.parallel-text.audio-first` |
| 2.12г | «Under the sentence», аудио стоит в начале, пролистать вперёд; «Aa» → включить и снова выключить «Audio first» (по умолчанию выключен) | Переводы открытой страницы видны сразу; после включения вместо них «…», после выключения снова переводы | `reader.parallel-text.audio-first` |
| 2.12д | Поворот телефона (`--uitesting --reading-vocabulary-fixture --chapter-texts-fixture --long-sentences-fixture --auto-translation-fixture`): «Under the sentence», следующая страница, повернуть набок и обратно | Набок — две колонки, в портрете — перевод под предложением; та же страница текста; перевод нигде не лежит поверх текста; галочка в «Aa» на том, что показано | `reader.parallel-text.under`, `reader.parallel-text.columns` |
| 2.12b | Запросы закончились (`--uitesting --reading-vocabulary-fixture --phrase-pages-fixture --trial-exhausted-fixture --premium-fixture`): «Aa» → Parallel text → «On tap» | Вместо переводов одна строка «You have used all free contextual translation requests.» с кнопкой «Get Premium»; «Retry» нет, страница Premium сама не открывается, страницы листаются. С `--book-limit-fixture` вместо `--premium-fixture` строка без кнопки | `reader.translation-limit`, `reader.translation-limit.premium` |
| 2.12в | Лишние списания (`--uitesting --reading-vocabulary-fixture --chapter-texts-fixture --auto-translation-fixture`): пролистать текст от аудио, «Aa» → Parallel text → «On tap», затем выбрать другую главу или «+10 с» | Перевод новой страницы — «Запрос 2»: страница, с которой ушло аудио, не переводится | `reader.selection.sentence-translation` |
| 2.13 | Тап по слову в переведённом предложении | В карточке под переводом слова — перевод предложения; после «Explain in context» он стоит под предложением из книги | `reader.selection.sentence-translation` |
| 2.13в | Вошедший, облачный анализ ещё не включали: «Explain» или «Ask» с вопросом (для UI-тестов — `--cloud-consent-fixture`) | Один раз сам открывается вопрос «Turn on contextual translation?» с упоминанием OpenAI. «Turn on» — запрос сразу выполняется; «Not now» — на месте ответа кнопка «Turn on contextual translation» | `preview.translation-help.consent`, `ask.translation-help.consent` |
| 2.13б | Гостем: «Explain in context» → «Ask» | Лист «Sign in to ask about sentences» с Apple и Google | `sign-in.close` |
| 2.13a | Тап по слову → «Explain in context» → значок «Ask» у предложения → чип или свой вопрос → Send → «Add to Dictionary with answer» | Лист «Ask about the sentence»: «Thinking…», ответ, строка «Answered by the app server · N of M questions left today». До ответа кнопка неактивна, после нажатия «Saved in Dictionary». В словаре появляется выделенное слово (не предложение) с переводом. Под листом карточка уже показывает «In Dictionary» | `reader.selection.ask`, `ask.chip.grammar`, `ask.question`, `ask.send`, `ask.answer`, `ask.footer`, `ask.save` |
| 2.13д | Открыть это слово в Dictionary | Блок «Questions and answers» с вопросом и ответом, заметка пустая; «⋯» у вопроса удаляет его. Значок «Ask» у предложения открывает тот же лист, новый ответ добавляется в блок | `dictionary.ask`, `dictionary.question`, `dictionary.answer`, `dictionary.question-more` |
| 2.13е | Меню «⋮» | Своя книга: «Replace/Add text», «Replace/Add audio», «Book files». Книга из каталога: только «Show tutorial» в читалке; на полке и странице книги «⋮» нет | `book.resources`, `reader.show-tutorial` |
| 2.13г | Закрыть лист и задать тот же вопрос о том же предложении | Тот же ответ сразу, без «N of M questions left today»: запроса нет | `ask.answer`, `ask.footer` |
| 2.14 | Сразу перелистнуть, пока идёт перевод | Alert «Translations in progress» | — |
| 2.15 | «▶», «↺10», «10↻», скорость, выбор главы | Аудио и подсветка текста синхронны; выбор главы — лист со списком | `reader.choose-chapter`, `reader.chapters-list` |
| 2.16 | Повернуть устройство | Компактный плеер в одну строку | `reader.player` |

Отметить по эргономике:
- Сколько касаний нужно, чтобы собрать фразу из 2–4 слов тапами и ручками.
- Были ли случайные выделения при попытке перелистнуть страницу свайпом.
- Видна ли кнопка «Add to Dictionary» в листе 2.6 без прокрутки на SE (она закреплена внизу).
- Понятно ли, что делает Parallel text, и почему раздел неактивен в 2.10.
- Виден ли цвет выделения на тёмной теме и поверх жёлтой подсветки новых слов.
- Не подсвечен ли жёлтым весь текст страницы (статус «новые слова»).
- Какая доля экрана остаётся тексту на SE (сверху навбар, строка перевода; снизу док или плеер).
- VoiceOver: можно ли выделить слово и вызвать «Explain» и «Add to Dictionary» без зрения (у кнопок дока есть подписи, ✕ — «Clear selection»).

## Сценарий 3. Добавление в словарь

**Предусловие:** сценарий 2, на экране текст.

| # | Действие | Ожидаемый результат | ID |
|---|---|---|---|
| 3.1 | Выделить слово (2.1) → в доке «Add to Dictionary» | Сразу сохраняется, лист не открывается; над плеером тост «Added to Dictionary» с «Undo». Без настроенного контекстного перевода — одна строка, что сделать (гостю — войти, вошедшему — включить облачный анализ), и кнопка «Learn how», без alert | `reader.selection.add`, `reader.toast`, `reader.toast.undo`, `reader.toast.settings` |
| 3.1a | В тосте «Undo» | Запись удалена; при новом выделении того же слова кнопка снова «Add to Dictionary», а не «In Dictionary» | `reader.toast.undo` |
| 3.2 | **Альтернатива:** «Add to Dictionary» в раскрытой карточке (2.6) | Разбор остаётся открытым, на кнопке «In Dictionary» | `reader.selection.add` |
| 3.3 | Выделить и сохранить фразу из 2–4 слов, захватив переход на следующую страницу | Сохраняется вся фраза; контекст — исходное предложение | — |
| 3.4 | Открыть вкладку Dictionary | Фраза в «In progress», уровень 1; есть перевод или статус «Translating…» | `dictionary.stats.level.1` |
| 3.5 | Нажать на фразу | Карточка: Source phrase (▶ / копировать), Russian translation, Meaning in context, Source context, Progress | `dictionary.play-audio`, `dictionary.detail-translation` |
| 3.6 | «Edit» → изменить перевод → «Save» | Новый перевод сохранён и виден в списке | `dictionary.translation-editor` |
| 3.7 | «Translate in Context» в карточке | Появляется разбор и «Overall translation»; «Use as Saved Translation» заменяет перевод | — |
| 3.8 | Сегментированный фильтр «All / Learning / Ready / Learned» → «Ready», затем снова «All» | Список фильтруется и сбрасывается; в карточке уровень меняется через `dictionary.level` → `dictionary.level-picker` | `dictionary.filter`, `dictionary.level`, `dictionary.level-picker` |
| 3.9 | Library → свайп влево по книге в списке «All books» → Delete | Диалог «Delete “<книга>”?» с числом фраз из этой книги в словаре; после подтверждения книга и её карточки удалены (Undo нет на обеих платформах). Проверять на тестовой книге | `library.delete.confirm` |

Отметить по эргономике:
- Число касаний от слова в тексте до карточки в словаре (сейчас: тап по слову, «Add to Dictionary»).
- Сколько прокрутки в Словаре до первой фразы.
- Можно ли найти фразу без поиска (поиска в словаре нет).

## Сценарий 4. Тренировка слов

**Предусловие:** в словаре есть фразы с готовым переводом. Для повторяемости — `--uitesting --learning-ux-fixture`.

| # | Действие | Ожидаемый результат | ID |
|---|---|---|---|
| 4.1 | Dictionary → кнопка «Repeat N phrases» (неактивна, когда повторять нечего; подпись под ней — когда появится следующая фраза) | Лист старта раунда: «N ready · new M», размер раунда 5/10/20/All, «Repetition intervals», «Start round» | `dictionary.repeat`, `practice.ready-count`, `learn.size`, `practice.settings`, `learn.start` |
| 4.2 | **Альтернатива:** незавершённый раунд → карточка «Continue the round · N of M answered» | «Continue learning» продолжает раунд с той же карточки | `dictionary.resume`, `learn.resume` |
| 4.3 | Если готовых фраз нет: включить «Ignore words cooldown» | «Start round» становится активной | `learn.ignore-cooldown` |
| 4.4 | «Start round» | Экран «Preview 1 of N», перевод крупно; у новых фраз сразу виден оригинал | `learn.preview-progress` |
| 4.5 | На предпросмотре выбрать действие | Кнопки внизу: «Start learning», «Move to next level», «Mark as known», «Skip» | `learn.preview-learn`, `learn.preview-next-level`, `learn.preview-known`, `learn.preview-skip` |
| 4.6 | После предпросмотра всех карточек | Экран «Completed 0 of N», виден только перевод и «Tap the card to reveal» | `learn.translation`, `learn.check` |
| 4.7 | Тап по карточке | Оригинал, ▶ фразы, контекст, «Meaning in context», кнопки «Wrong» и «Right» | `learn.original`, `learn.wrong`, `learn.right` |
| 4.8 | Нажать «Right» | Следующая карточка; над нижней кнопкой на 3 с появляется «Undo». Быстрые повторные нажатия и касания во время ухода карточки после свайпа ответ не меняют | `learn.undo` |
| 4.9 | Нажать «Undo» | Возврат к предыдущей карточке, ответ отменён | `learn.undo` |
| 4.10 | Свайп карточки **вправо** | Засчитывается **Right** (зелёная метка); подсказка «Swipe left: Wrong · Swipe right: Right» на первых карточках | `learn.swipe-hint`, `learn.answer-status` |
| 4.11 | Свайп карточки **влево** | Засчитывается **Wrong**; фраза возвращается в очередь | `learn.answer-status` |
| 4.12 | «Close» посреди раунда | Диалог «Close training?» → «Save and close» | — |
| 4.13 | Снова Dictionary | «Continue unfinished training» → «Continue learning» продолжает раунд | `dictionary.resume`, `learn.resume` |
| 4.14 | Завершить раунд | Экран итогов с переходами уровней | `learn.completion.level-transition` |
| 4.15 | Аудирование («Listen to phrases») | Временно убрано на обеих платформах до доработки (решение 2026-12-24); экрана и кнопки в словаре нет | — |
| 4.16 | Вкладка Activity | Время с книгами, слова, серия; переключение периода | `activity.previous` |
| 4.16a | Activity с Premium (`--uitesting --activity-fixture --premium-fixture --premium-used-fixture --cloud-storage-fixture`) | Над отчётом полосы «Requests this month: 4,250 of 5,000», часов и хранилища; почти израсходованный лимит другого цвета | `activity.limit.requests` |

Отметить по эргономике:
- **Направление свайпов (4.10–4.11):** попросить тестировщика ответить свайпом без подсказки. Совпадает ли его ожидание с поведением? Кнопка «Wrong» слева, «Right» справа — стороны совпадают со свайпами.
- Видны ли «Wrong» и «Right» без прокрутки при длинном разборе в контексте (SE, крупный шрифт).
- Понятно ли на предпросмотре, что «Start learning» относится к одной фразе, а не к раунду.
- Сколько касаний занимает раунд из 10 фраз целиком, включая предпросмотр.
- Вход в тренировку один — «Repeat N phrases»; понятно ли, почему кнопка неактивна и когда появится следующая фраза?

## Сценарий 5. Сквозной: от нуля до повторения (дымовой)

Короткий прогон для каждого релиза, около 5 минут:

1. Чистая установка → «Continue as a guest» → «Open the catalog» → Alicja w Krainie Czarów и тур (1.1–1.2).
2. Сохранить 3 слова и 1 фразу через перенос страницы (3.1, 3.3).
3. Dictionary: 4 записи, у всех есть перевод (3.4).
4. «Repeat N phrases» → при необходимости «Ignore words cooldown» → «Start round» → пройти предпросмотр → ответить 2 раза кнопками и 2 раза свайпами (4.1–4.11).
5. Activity показывает время чтения и тренировки за сегодня (4.16).
6. Settings → Reset tips → открыть читалку → подсказка появилась снова.

## Сценарий 6. Отзыв из настроек

**Предусловие:** вход через Google или аргументы `--uitesting --feedback-fixture` (только iOS: два сообщения ждут ответа, одно отвечено).

| # | Действие | Ожидаемый результат | ID |
|---|---|---|---|
| 6.1 | вкладка Settings → «Send feedback» | Поле сообщения, кнопка «Send» неактивна, пока текста нет; ниже прежние сообщения со статусом и ответом | `settings.feedback`, `feedback.text`, `feedback.send`, `feedback.answer` |
| 6.2 | Ввести текст → «Send» | Поле очищено, сообщение первым в списке со статусом «Waiting for an answer» | `feedback.send` |
| 6.3 | Отправить, пока ответа ждут три сообщения | Вместо формы объяснение, что новое можно отправить после ответа | `feedback.limit` |
| 6.4 | Ответить в Cloud Control («Отзывы») и открыть экран снова | Статус «Answered», виден ответ, форма снова доступна | `feedback.answer` |
| 6.5 | Открыть экран гостем | Просьба войти в аккаунт вместо формы | `feedback.sign-in` |

## Шаблон отчёта

```
Сборка: <commit / TestFlight build>   Устройство: <модель, iOS>   Тема: <светлая/тёмная>
Язык интерфейса: <RU/EN>   Dynamic Type: <default/XXXL>   VoiceOver: <да/нет>

| Шаг | Результат (✅/⚠️/❌) | Заметка | Скриншот |
|-----|------------------|---------|----------|
| 1.1 |                  |         |          |
```

## Связь с автотестами

UI-тесты в `Tests/UI` покрывают часть шагов: `OnboardingFlowTests` (1.1–1.7), `ReadingVocabularyFlowTests`, `SelectionAudioFlowTests` и `BookRedesignFlowTests` (2.x, 3.x), `WordExplanationFlowTests` (2.5, 3.7), `ActivityDashboardFlowTests` (4.16), `FeedbackFlowTests` (6.1–6.3). Новый ручной сценарий, который стабильно повторяется, стоит переносить в UI-тест с теми же идентификаторами. Запуск: `bash scripts/test.sh` (см. [IOS_CI.md](IOS_CI.md)).
