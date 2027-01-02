# Открытый каталог: план реализации

Дата: 2027-01-02. Основа: `main` `f3a4ba9`, продуктовый план «Переход на открытый каталог» и ответы владельца от 2027-01-02. Код по плану ещё не написан.

Сейчас без Premium открыты три назначенные сервером книги. После работы человек с аккаунтом сам выбирает три книги из всего каталога, а короткие произведения берёт без счёта.

## 1. Решения

### Решил владелец

| Вопрос | Решение |
| --- | --- |
| Каталог | Виден всем целиком. Отдельного списка бесплатных книг нет. |
| Бесплатный план | 3 книги на выбор, навсегда, на аккаунт. Выбор необратим. Лимит назван на онбординге. |
| Гость | Видит каталог, но ничего не берёт без входа. «Алиса» тоже занимает место. Тур начинается только после входа. |
| Короткие произведения | Короче 10 минут: место не тратится, вход нужен. От 10 минут: место. Каждый том считается отдельно. Порог задаётся на сервере. |
| Запуск | Сразу для всех, без флага и A/B. События считает сервер, аналитики в приложениях нет. |
| Popular | Часть книг отмечена, топ-20 предлагается при первом входе. |

### Принято в этом плане, можно отменить до начала работ

| Вопрос | По умолчанию |
| --- | --- |
| Бывший подписчик | Книга, взятая с Premium, места не занимает и после его окончания закрывается. Пока есть свободные места, её можно оставить бесплатно. |
| Предпросмотр | Остаётся то, что уже есть на странице книги: отрывок и список глав. Отдельной бесплатной главы нет. |
| Автозапуск тура | В первой открытой книге каталога, а не только в «Алисе»: иначе выбравший другую книгу тура не увидит. |
| Офлайн | Полностью доступен: книга и так скачивается файлом. |
| Топ-20 | Один общий список. |

## 2. Что в исходном плане не совпало с проектом

| В исходном плане | В проекте | Что делаем |
| --- | --- | --- |
| Открыть каталог | Гость уже видит все 1548 подготовленных книг | Снимаем метки «Бесплатно»/Premium и фиксированный список |
| Фильтр по языку и уровню, не меньше 3 книг на язык | Все 1548 книг польские, поля уровня нет, онбординг об этом не спрашивает | Один список, от простого к сложному. Уровень в разделе 9 — редакторская оценка, в приложении не показывается |
| Отбор по статистике чтения | Статистики нет | Отбор по известности (п. 6.2 исходного плана) |
| Фича-флаг, A/B, откат по выручке | Приложение не опубликовано, удалённых флагов нет | Не делаем. Лимит и порог меняются настройкой сервера |
| Миграция бесплатных пользователей | Есть только тестовые аккаунты, `AGENTS.md` запрещает миграции до публикации | Не делаем |
| «Первые 3 открытые» для бывшего подписчика | Сервер не хранит книги, взятые с Premium | «Оставить бесплатно», см. раздел 1 |
| Семь клиентских событий | Клиентской аналитики нет, в анкетах магазинов это заявлено | Четыре серверных события, раздел 7 |

**Масштаб:** 1113 записей каталога короче 10 минут, 435 займут место.

**Решение раньше уже меняли.** Модель «3 книги на выбор» действовала до 2026-12-26. Её сняли, потому что надпись «Войти и читать бесплатно» скрывала, что каталог продаёт Premium. Поэтому новые тексты сразу называют число книг и то, что остальное входит в Premium.

Прежний код можно взять за основу: сервер `git show 2d18de4^:backend/dotnet/ForeignLanguageLearner.PrivateCloud/BookAllowances.cs`, приложения `git show 6cc5793^:App/...` и `git show 275ab44^:App/...`.

## 3. Правила доступа

1. Оператор берёт всё.
2. С активным Premium книга берётся без места. Короткое произведение при этом записывается в аккаунт и остаётся после Premium.
3. Без Premium короткое произведение берётся без места и остаётся навсегда.
4. Без Premium книга от 10 минут занимает место. Если мест нет, сервер отвечает `403 CATALOG_BOOK_LIMIT`.
5. Повторный запрос той же книги места не тратит. Удаление книги или аккаунта место не возвращает.
6. Если длительность пуста или не разбирается, книга занимает место.
7. Неподготовленная книга отвечает `409 BOOK_NOT_PREPARED` до списания.
8. Свои книги по-прежнему требуют Premium.
9. Если лимит снизили, уже взятые книги остаются, остаток равен `max(0, лимит − взято)`.

Место списывает `POST /v1/catalog/books/{id}/import`, нового маршрута нет. Сбой скачивания после списания не страшен: книга уже закреплена, повтор бесплатный.

## 4. Контракты сервера

### 4.1 Каталог

`GET /v1/catalog/books` и `GET /v1/catalog/public-books`:

```json
{
  "books": [{ "id": "wl-katarynka-3dab91e1", "duration": "26:55", "takesPlace": true }],
  "cursor": "…",
  "popular": ["wl-carroll-alicja-w-krainie-czarow-537c341c", "wl-sniezka-041b2569"],
  "plan": { "freeBooks": 3, "shortWorkMinutes": 10 }
}
```

- `takesPlace` есть у каждой книги, также в `GET …/{id}`. Приложения не считают его сами.
- `popular` и `plan` приходят только на первой странице (без `cursor`), дальше `null`. Порядок `popular` и есть ранг; отдельные `is_popular` и `popular_rank` не нужны.
- В `popular` попадают только книги активной генерации с готовым результатом. Неизвестный id пропускается и пишется в журнал.
- `plan` нужен гостю: `/v1/me` ему недоступен, а число книг надо назвать до входа.

### 4.2 `GET /v1/me` → `library`

```json
{
  "premium": false,
  "catalog_books": { "limit": 3, "used": 1, "remaining": 2 },
  "free_catalog_books": ["wl-bajka-…", "wl-katarynka-3dab91e1"],
  "limits": { "catalog_books": 3, "short_work_minutes": 10 }
}
```

`free_catalog_books` сохраняет имя, но теперь это книги **этого человека**, которые остаются без Premium: занявшие место и взятые короткие. Благодаря этому офлайн-замок (`PremiumSnapshot`, `CatalogBookAccess`) не меняется, а короткое произведение не закроется после смены порога. Остальные поля ответа прежние.

### 4.3 Ошибки

| Код | Когда |
| --- | --- |
| `403 CATALOG_BOOK_LIMIT` | Импорт без свободных мест; скачивание книги, которой нет ни в местах, ни в коротких, без Premium |
| `403 PREMIUM_REQUIRED` | Только свои книги, для каталога больше не возвращается |
| `409 BOOK_NOT_PREPARED`, `429 DOWNLOAD_LIMIT_REACHED` | Без изменений |

### 4.4 Хранение

Таблица `OPERATOR_TABLE`, запись `id=books:catalog:{TrialKey}`, без TTL:

| Поле | Содержимое |
| --- | --- |
| `book_ids` (SS) | Книги, занявшие место |
| `short_ids` (SS) | Взятые короткие произведения |

Списание одним запросом, поэтому параллельные запросы не превысят лимит:

```text
UpdateExpression:    ADD book_ids :books
ConditionExpression: attribute_not_exists(book_ids) OR size(book_ids) < :limit OR contains(book_ids, :book)
ReturnValues:        ALL_OLD   // по старому набору видно, новое ли это место
```

Короткие: `ADD short_ids :books` без условия. У старых тестовых аккаунтов в `book_ids` могли остаться книги с декабря: эти записи удалить вручную перед проверкой.

### 4.5 Настройки

| Контекст CDK | Переменная | По умолчанию | Допустимо |
| --- | --- | --- | --- |
| `freeCatalogBooks` | `FREE_CATALOG_BOOKS` | 3 | 1–100 |
| `shortWorkMinutes` | `SHORT_WORK_MINUTES` | 10 | 1–120 |
| `popularBooks` | `POPULAR_BOOKS` | список раздела 9 | до 40 id через запятую, без повторов |

Меняются в Cloud Control с выкладкой стека, без релиза приложений. Приложение увидит изменение при следующем обновлении каталога (кеш живёт час). `freeLibraryBooks` и `FREE_LIBRARY_BOOKS` удаляются. Список popular хранится в настройке, а не в записях каталога: генерации каталога заменяются еженедельно. Общий размер переменных Lambda ограничен 4 КБ, поэтому список не длиннее 40.

## 5. Изменения по файлам: сервер и инфраструктура

**`backend/dotnet/ForeignLanguageLearner.PrivateCloud/`**

- `BookAllowances.cs`: `BookLimits(int CatalogBooks, int ShortWorkMinutes, long DailyDownloadBytes)`. Вместо `FreeBooks` и `RequireCatalogBook` — `Status`, `Kept` (места и короткие), `Claim(person, book, takesPlace)`, `RequireDownload`. `Claim` сообщает, занято ли новое место и последнее ли оно.
- `CatalogBookAccess` там же: реализует новый `ICatalogImportAccess`.
- `BookFunctions.cs`: `AuthorizeJob` зовёт `RequireDownload`; события раздела 7; `Catalog(...)` передаёт настройки каталога.
- `OperatorFunctions.cs`: удалить анонимные `GET /v1/library/free-books*` и `FreeBooks()`; обновить `LibraryStatus`, `Allowances`, `PlanLimits`.
- `OperatorContracts.cs`: `LibraryAllowance.catalog_books`, два поля в `PlanLimits`.
- `OperatorLibrary.cs`: удалить белый список. Маршруты `/v1/library/books*` остаются оператору.
- `AccountDeletion.cs`: код прежний, в комментарий добавить, что занятые места сохраняются.

**`backend/dotnet/ForeignLanguageLearner.Books/`**

- `CatalogApi.cs`: `ICatalogImportAccess` получает `Claim(book, takesPlace)` и `RequireDownload(book)`; импорт вызывает `Claim` **после** проверки готовности; `Page` добавляет `popular` и `plan`.
- `BookContracts.cs`: новые поля `CatalogBookView`, `CatalogBookDetail`, `CatalogPage`.
- Длительность разбирает существующий `Duration(string)` из `BookEstimate.cs`; второй разборщик не писать.

**`infra/dotnet/ForeignLanguageLearner.Infrastructure/`**: `OperatorStack.cs` (опции и проверка), `OperatorAssembly.cs`, `OperatorStackParts.cs` (переменные, удаление двух публичных маршрутов), `BookAlignmentParts.cs` (фильтры метрик книжной Lambda).

**`tools/cloud_control/dotnet/ForeignLanguageLearner.CloudControl/`**: `ControlConfig.cs` (три настройки, границы, подписи), `ControlDeployment.cs` (убрать два маршрута из `PublicRoutes`).

## 6. Приложения

### 6.1 Путь нового человека

1. **Первый экран.** Называет лимит, предлагает вход; вторая кнопка — «Посмотреть каталог».
2. **Вход.** Если человек пришёл со страницы книги, он возвращается на неё (`bookToReturnTo`), экран 3 не показывается.
3. **«Выберите первую книгу».** Правило трёх книг, топ-20 и кнопка «Весь каталог». Показывается один раз на аккаунт, если нет Premium и занятых мест. Отдельного экрана только про лимит нет: правило и выбор на одном экране.
4. **Страница книги → «Добавить в библиотеку» → подтверждение.** Для короткого произведения и с Premium подтверждения нет.
5. **Скачивание, открытие, тур.** Тур запускается в первой открытой книге каталога, один раз.

### 6.2 Поведение в каталоге

- Меток доступа и замков на обложках нет. Есть метка «Популярное».
- Полка «Популярное» стоит первой, открывается целиком.
- Счётчик «Осталось бесплатных книг: 2 из 3» — над полками, на странице книги под кнопкой и на странице Premium. С Premium, оператору и гостю он не показывается. Гость видит «После входа: 3 книги бесплатно».
- На странице короткого произведения: «Короткое произведение: не занимает место».
- **Мест нет.** Приложение всё равно отправляет запрос импорта, без подтверждения, и открывает Premium по ответу `CATALOG_BOOK_LIMIT`. Так отказ попадает в счётчик сервера. После покупки добавление продолжается само.
- **Остаток неизвестен.** Сначала запрос `/v1/me`. Если ответа нет, показывается ошибка сети; вслепую место не тратится.
- **Книга закрылась после Premium.** Если места есть, на странице Premium появляется «Оставить эту книгу бесплатно» с тем же подтверждением. Короткое произведение оставляется сразу.

### 6.3 iOS

| Файл | Изменение |
| --- | --- |
| `App/Services/CatalogService.swift` | `CatalogBook.takesPlace`; убрать `needsPremium`, `marksAccess`; `start` после успеха обновляет `/v1/me`, иначе новая книга выглядит закрытой; `ready` только у оператора |
| `App/Services/CatalogCache.swift` | `popular` и `plan` в снимке, версия кеша 2 |
| `App/Services/BuiltinLibraryService.swift` | Убрать анонимный путь |
| `App/Services/LibraryAllowance.swift` | `catalog_books`, новые поля `PlanLimits`, код `CATALOG_BOOK_LIMIT`, тексты `LibraryLimit` |
| `App/Services/CatalogBookLock.swift` | Вернуть `placeTaken()` |
| `App/Services/PremiumModel.swift` | Вернуть `keep(_:)` |
| `App/Views/CatalogView.swift` | Удалить полку гостя и `CatalogAccessBadge`; счётчик, «Популярное», подтверждение; гостю — `SignInSheet` вместо Premium |
| `App/Views/FirstBooksView.swift` | **Новый:** экран выбора первой книги |
| `App/Views/SignInViews.swift`, `App/ForeignLanguageLearnerApp.swift` | Тексты первого экрана, показ `FirstBooksView` после входа |
| `App/Views/PremiumView.swift` | Раздел «Бесплатно», счётчик, «Оставить бесплатно» |
| `App/Views/GuidedTour.swift`, `App/Views/BookReaderView.swift` | Вместо `bookID` условие «книга каталога с текстом» |
| `App/Services/CatalogNavigationUIFixture.swift`, `PremiumUIFixture.swift`, `ProgressiveBookUIFixture.swift` | Новые данные фикстур |

`CatalogBookAccess.swift` и формат резервной копии не меняются.

### 6.4 Android

| Файл (`android/`) | Изменение |
| --- | --- |
| `network/…/cloud/{CatalogBook,LibraryAllowance,CloudAlignmentClient}.kt`, `core/…/premium/PlanLimits.kt` | Поля раздела 4 |
| `network/…/BuiltinLibraryService.kt` | Убрать анонимный путь |
| `app/…/catalog/{CatalogModel,CatalogCache}.kt` | Как на iOS |
| `app/…/premium/{PremiumModel,CatalogBookGate}.kt` | «Оставить», обновление после списания |
| `app/…/ui/catalog/{CatalogScreen,CatalogDetailScreen,CatalogViewModel,CatalogCovers}.kt` | Счётчик, «Популярное», подтверждение, без меток |
| `app/…/ui/premium/{PremiumScreen,LibraryLimitSheet,BookGate}.kt` | Тексты и «Оставить» |
| `app/…/ui/tour/GuidedTour.kt`, `ui/reader/ReaderScreen.kt` | Автозапуск в первой книге каталога |
| `app/…/ui/onboarding/` | **Новые:** первый экран со входом и выбор первой книги |
| `app/…/ui/builtin/`, `ui/AppShell.kt`, `ui/library/LibraryScreen.kt` | Пустая библиотека ведёт в каталог; встроенная библиотека остаётся только оператору |

На Android нет первого экрана со входом, который есть на iOS (`docs/FUTURE_IMPROVEMENTS.md`). Без него лимит негде назвать, поэтому экран входит в эту работу.

### 6.5 Тексты

Источник — `App/{en,pl,ru}.lproj/Localizable.strings`, для Android их переносит `tools/android-strings/`. Формулировки не зависят от склонения числа.

| Место | en | pl | ru |
| --- | --- | --- | --- |
| Первый экран | The whole catalog is open to browse. Free with an account: %d books of your choice. Premium opens the rest. | Cały katalog możesz przeglądać. Za darmo z kontem: %d (liczba książek do wyboru). Resztę otwiera Premium. | Весь каталог открыт для просмотра. Бесплатно с аккаунтом: %d (число книг на ваш выбор). Остальное открывает Premium. |
| То же, число неизвестно | The whole catalog is open to browse. Sign in to choose your free books. | Cały katalog możesz przeglądać. Zaloguj się, aby wybrać darmowe książki. | Весь каталог открыт для просмотра. Войдите, чтобы выбрать бесплатные книги. |
| Кнопка гостя | Browse the catalog | Przeglądaj katalog | Посмотреть каталог |
| Заголовок выбора | Choose your first book | Wybierz pierwszą książkę | Выберите первую книгу |
| Пояснение | Free books: %d. They stay yours for good. Works shorter than %d min do not count. | Darmowe książki: %d. Zostają Twoje na zawsze. Utwory krótsze niż %d min się nie liczą. | Бесплатных книг: %d. Они останутся у вас навсегда. Произведения короче %d мин не считаются. |
| Переход | Whole catalog | Cały katalog | Весь каталог |
| Полка, метка | Popular | Popularne | Популярное |
| Счётчик | Free books left: %d of %d | Pozostałe darmowe książki: %d z %d | Осталось бесплатных книг: %d из %d |
| Гость на странице | After sign-in, free books: %d | Po zalogowaniu darmowe książki: %d | После входа бесплатных книг: %d |
| Короткое | Short work: does not use a free book | Krótki utwór: nie zużywa darmowej książki | Короткое произведение: не тратит бесплатную книгу |
| Подтверждение, заголовок | Use a free book? | Wykorzystać darmową książkę? | Потратить бесплатную книгу? |
| Подтверждение, текст | “%@” will stay yours for good. Free books left after this: %d. The choice cannot be undone, even if you delete the book. | „%@” zostanie Twoja na zawsze. Pozostałe darmowe książki: %d. Wyboru nie można cofnąć, nawet po usunięciu książki. | «%@» останется у вас навсегда. Бесплатных книг после этого: %d. Выбор нельзя отменить, даже удалив книгу. |
| Лимит исчерпан | You have chosen all your free books. Premium opens the whole catalog. | Wszystkie darmowe książki są już wybrane. Premium otwiera cały katalog. | Вы выбрали все бесплатные книги. Premium открывает весь каталог. |
| Закрыта после Premium | Keep this book for free | Zachowaj tę książkę za darmo | Оставить эту книгу бесплатно |

Тексты «Free books», «The books of the catalog marked “Free”», «This book is part of Premium. The books marked “Free”…» удалить на трёх языках.

## 7. Счётчики сервера

Образец — `ModelAdmittedLog` и `MetricFilter` в `OperatorStackParts.cs`. В журнал не попадают ни ключ человека, ни id книги.

| Событие | Когда | Поля |
| --- | --- | --- |
| `catalog_place_taken` | Занято новое место | `used`, `limit`, `popular`, `last` |
| `catalog_limit_reached` | Импорт отклонён по лимиту | `limit` |
| `premium_started` | Подписка впервые записана за человеком (в `Assign` прежнего владельца не было) | `store`, `places_used` |
| `catalog_kept` | Книга оставлена после Premium | `used` |

Первые три становятся метриками CloudWatch: журнал хранится неделю, метрики дольше. Тревоги не нужны. `places_used` читается в момент покупки.

**Видно:** сколько человек взяли первую книгу (`used=1`), сколько исчерпали лимит (`last=true`), сколько подписок началось при полном лимите. **Не видно:** показы экранов, удержание, выручка на установку. Число отказов — это попытки, а не люди.

## 8. Проверка

### Автотесты

| Область | Что проверить |
| --- | --- |
| `BookAllowancesTests` | Три места и отказ на четвёртом; повтор бесплатен; 10 параллельных запросов дают ровно 3 места; Premium места не тратит; короткое остаётся после Premium; сниженный лимит; пересозданный аккаунт |
| `BookAllowancesTests`, каталог | 9:59 не занимает место, 10:00 занимает, пустая длительность занимает; `BOOK_NOT_PREPARED` не списывает; скачивание в обход импорта отклонено |
| `WireFormatTests`, `OperatorLibraryTests` | Форма ответов раздела 4; `popular` только на первой странице, неизвестный id пропущен; анонимных маршрутов нет |
| `AccountDeletionTests` | Запись мест сохраняется |
| `PurchasesTests`, `GooglePurchasesTests` | `premium_started` один раз при повторных уведомлениях |
| `CloudStackTests`, `ControlTests` | Настройки, границы, публичные маршруты, фильтры метрик |
| iOS unit | `CatalogPresentationTests`, `CatalogLoadingTests`, `LibraryAllowanceTests`, `CatalogBookLockTests`, `PremiumModelTests`, `BuiltinLibraryTests` |
| iOS UI | `WelcomeFlowTests`, `OnboardingFlowTests`, `CatalogNavigationFlowTests`, `PremiumUsageFlowTests` |
| Android | `CatalogModelTest`, `CatalogCacheTest`, `CatalogViewModelTest`, `CatalogScreenTest`, `CatalogBookGateTest`, `CloudAlignmentClientTest`, `PremiumFlowTest`, `PremiumEndedFlowTest`, `GuidedTourTest` |

### Приёмка

- [ ] Гость видит весь каталог без замков. «Добавить» ведёт ко входу, после входа открывается та же книга.
- [ ] Новый аккаунт один раз видит выбор первой книги с топ-20 и переходом в каталог.
- [ ] Первые три книги берутся после подтверждения, счётчик идёт 3 → 2 → 1 → 0.
- [ ] Четвёртая открывает Premium; прямой запрос к API даёт `403 CATALOG_BOOK_LIMIT`.
- [ ] Отмена подтверждения ничего не тратит.
- [ ] При нуле мест короткое произведение добавляется.
- [ ] Выбранные книги открываются без сети.
- [ ] Подписчик не видит счётчика и подтверждений. После окончания Premium закрытую книгу можно оставить, если есть место.
- [ ] Тур начинается в первой открытой книге, какой бы она ни была.
- [ ] Лимит, порог и топ меняются из Cloud Control без новой сборки.
- [ ] Меток «Бесплатно» и старого списка нет ни в приложениях, ни в настройках.

## 9. Топ-20 popular

**Статус: предложение, нужно утверждение владельца.** Собрано по выгрузке живого каталога 2027-01-02: все id существуют, каждая книга не короче 10 минут, не больше двух книг автора, ни одной нет в списке дефектов `BOOK_TIMINGS_2026-12-31.md`. Все тексты польские. Уровень — редакторская оценка по языку перевода и сюжету, не измерение.

| № | id | Название | Автор | Уровень | Длительность | Почему | Перевод и права |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | `wl-sniezka-041b2569` | Śnieżka | Jacob i Wilhelm Grimm | A2 | 19:41 | Сюжет знают все, 20 минут | М. Тарновский, ум. 1945 |
| 2 | `wl-legendy-warszawskie-zlota-kaczka-f3eabe0c` | Złota kaczka | Artur Oppman | A2–B1 | 12:59 | Варшавская легенда, самая короткая в списке | автор ум. 1931 |
| 3 | `wl-brzydkie-kaczatko-5647f710` | Brzydkie kaczątko | Hans Christian Andersen | A2–B1 | 25:08 | Знакомая сказка за 25 минут | Ц. Невядомская, ум. 1925 |
| 4 | `wl-carroll-alicja-w-krainie-czarow-537c341c` | Alicja w Krainie Czarów | Lewis Carroll | B1 | 2:43:00 | Современный перевод, самая узнаваемая книга каталога | Я. Вестермарк, LAL 1.3 |
| 5 | `wl-piekna-bestia-23ae5fd8` | Piękna i Bestia | Jeanne-Marie Leprince | B1 | 37:46 | Современный перевод, одна глава | М. Леманьчик, LAL 1.3 |
| 6 | `wl-hugh-lofting-doktor-dolittle-i-jego-zwierzeta-c714da8a` | Doktor Dolittle i jego zwierzęta | Hugh Lofting | B1 | 2:35:11 | Современный перевод, короткие главы, много диалогов | Я. Вестермарк, LAL 1.3 |
| 7 | `wl-katarynka-3dab91e1` | Katarynka | Bolesław Prus | B1–B2 | 26:55 | Польская школьная классика за 27 минут | автор ум. 1912 |
| 8 | `wl-krolowa-sniegu-77ed75d7` | Królowa śniegu | Hans Christian Andersen | B1 | 1:03:54 | Известна по экранизациям, около часа | Ц. Невядомская, ум. 1925 |
| 9 | `wl-porter-pollyanna-806cc8b0` | Pollyanna | Eleanor H. Porter | B1 | 4:26:20 | Простые диалоги, 30 коротких глав | В. Юшкевич, ум. 1940 |
| 10 | `wl-salten-bambi-884baadb` | Bambi | Feliks Salten | B1 | 4:47:44 | Известна по фильму, короткие главы | М. Тарновский, ум. 1944 или 1945 |
| 11 | `wl-hoffmann-dziadek-do-orzechow-11343e99` | Dziadek do orzechów | E. T. A. Hoffmann | B1–B2 | 2:38:12 | Известна по балету, 14 глав | Ю. Крамштык, ум. 1932 |
| 12 | `wl-robinson-crusoe-6e335391` | Robinson Crusoe | Daniel Defoe | B1–B2 | 4:58:33 | Мировая классика приключений в обработке переводчика | Ф. Мирандола, ум. 1930 |
| 13 | `wl-klechdy-sezamowe-ali-baba-i-czterdziestu-zbojcow-bef34cac` | Ali-baba i czterdziestu zbójców | Bolesław Leśmian | B2 | 1:56:24 | Известный сюжет в пересказе Лесьмяна | автор ум. 1937 |
| 14 | `wl-tajemniczy-ogrod-4b89d8e3` | Tajemniczy ogród | Frances Hodgson Burnett | B1–B2 | 8:09:09 | Любимая детская классика, длинная | Я. Влодаркевич, ум. 1943 |
| 15 | `wl-przygody-tomka-sawyera-5308cace` | Przygody Tomka Sawyera | Mark Twain | B2 | 6:52:31 | Юмор и приключения, 36 коротких глав | Я. Билиньский, ум. 1939 |
| 16 | `wl-czarny-kot-f079bf5b` | Czarny kot | Edgar Allan Poe | B2 | 26:32 | Ужасы для взрослых за 27 минут | Б. Лесьмян, ум. 1937 |
| 17 | `wl-latarnik-1f5a1fa1` | Latarnik | Henryk Sienkiewicz | B2 | 41:47 | Новелла нобелевского лауреата, 42 минуты | автор ум. 1916 |
| 18 | `wl-pies-baskervilleow-06d59fdf` | Pies Baskerville'ów | Arthur Conan Doyle | B2 | 5:30:13 | Самый известный детектив каталога | Э. Жмиевская, ум. 1923 |
| 19 | `wl-w-80-dni-dookola-swiata-62c26da6` | W osiemdziesiąt dni dookoła świata | Jules Gabriel Verne | B2 | 5:50:56 | Известный сюжет, 37 коротких глав | переводчик неизвестен, издание 1891 |
| 20 | `wl-kafka-proces-d5f5c277` | Proces | Franz Kafka | C1 | 9:03:30 | Современная проза для сильных читателей, новый перевод | К. Лакомик, LAL 1.3 |

**Запасные**

| № | id | Название | Автор | Уровень | Длительность | Почему | Перевод и права |
| --- | --- | --- | --- | --- | --- | --- | --- |
| З1 | `wl-kopciuszek-a328f0fe` | Kopciuszek | Jacob i Wilhelm Grimm | A2 | 10:49 | Знакомая сказка за 11 минут, близко к порогу | Б. Лондыньский, ум. 1928 |
| З2 | `wl-kamizelka-cc11bccc` | Kamizelka | Bolesław Prus | B2 | 22:21 | Короткая классика | автор ум. 1912 |
| З3 | `wl-janko-muzykant-f7cc771d` | Janko Muzykant | Henryk Sienkiewicz | B2 | 16:26 | Школьная новелла за 16 минут | автор ум. 1916 |
| З4 | `wl-heidi-05a331a7` | Heidi | Johanna Spyri | B1–B2 | 6:59:58 | Известна по экранизациям | Ф. Мирандола, ум. 1930 |
| З5 | `wl-legendy-warszawskie-bazyliszek-5c3225dc` | Bazyliszek | Artur Oppman | B1 | 35:00 | Варшавская легенда за 35 минут | автор ум. 1931 |

**Права.** Сверены метаданные Wolne Lektury: указан год смерти переводчика или свободная лицензия. LAL 1.3 — Licencja Wolnej Sztuki, требует указать авторство. По правилу «70 лет после смерти» вопросов к списку нет, кроме «W osiemdziesiąt dni…»: переводчик неизвестен, но изданию больше 130 лет. Не проверено: лицензии записей и статус в США переводов, изданных после 1930 года или без даты («Śnieżka», «Bambi», «Pollyanna», «Dziadek do orzechów», «Przygody Tomka Sawyera»).

**Не вошли из-за прав:** «Opowieść wigilijna» (переводчик неизвестен, издание 1947), «Studium w szkarłacie» (переводчик «E.S.», 1947), «Wehikuł czasu» (год смерти переводчика не указан), «Duch z Canterville» (переводчик неизвестен, 1927), «Mały Książę» (авторское право действует в части стран).

## 10. Порядок работ

Каждый PR — ветка `codex/…` от свежего `origin/main`, тесты изменённого кода, обновление документов в том же PR, затем squash.

| PR | Содержание | Зависит от |
| --- | --- | --- |
| 1. Сервер | Разделы 4, 5 и 7, решение в `knowledgebase`, `OPERATOR_CLOUD.md`, `CATALOG.md`, `BOOK_LIBRARY.md` | — |
| 2. iOS | Разделы 6.1–6.3, все тексты на трёх языках, `PURCHASES.md`, `ACCOUNTS.md`, `UI_PLAYBOOK.md` | 1 |
| 3. Android | Раздел 6.4, первый экран, `android/README.md`, `FUTURE_IMPROVEMENTS.md` | 1, тексты из 2 |

**Выкладка.** Запустить Cloud Control из версии PR 1, выложить `OperatorStack` и `OperatorAlignment`, проверить первую страницу каталога без токена, затем выпускать сборки. Старые тестовые сборки после выкладки потеряют три гостевые книги: это допустимо до публикации.

**Документы, общие для работы:**

- Новое решение `knowledgebase/decisions/2027-01-02-three-books-of-ones-choice-from-the-whole-catalog.md`. Оно заменяет `2026-12-26-only-three-chosen-books-are-free-…` и повторяет его часть о своих книгах: они остаются в Premium.
- В том же решении назвать, что изменено в решениях о гостевых книгах, стартовой «Алисе», первом экране, бесплатном плане (2026-12-29) и закрытии книг после Premium. Полностью заменённым поставить `status: superseded`.
- `PROJECT.md`, `DECISIONS.md`, `PREMIUM_ECONOMICS_2026-12.md`; создать `changelog/2027-01.md` и добавить его в `CHANGELOG.md`; строку об этом плане — в `docs/README.md`.
- `PRODUCTION_CHECKLIST.md`: закрыть как неактуальные пункты о трёх гостевых книгах, добавить пункты раздела 11.

## 11. До публикации

- [ ] **Владелец утверждает топ-20** и значения по умолчанию из раздела 1.
- [ ] **Прослушать 20 книг и сверить с текстом:** начало, середина и конец. `BOOK_TIMINGS_2026-12-31.md` их не упоминает, но 387 книг, выровненных в AWS, не проверялись вовсе. У «Katarynka» пометка `review-required`.
- [ ] **Проверить текст «Алисы» из каталога** на косые черты в стихах. 2026-12-31 исправили встроенную копию, собранную из XML; каталог берёт txt или epub, поэтому дефекта, скорее всего, нет.
- [ ] **Права:** лицензии записей и статус в США пяти переводов из раздела 9.
- [ ] **App Review, 5.1.1(v).** Без входа теперь нельзя взять ни одной книги, и рецензент может счесть вход принудительным. В заметках объяснить, что выбранные книги закрепляются за аккаунтом, каталог открыт без входа; приложить тестовый аккаунт со свободными местами.
- [ ] **Анкеты приватности:** сервер хранит id взятых книг, в том числе коротких, и сохраняет их после удаления аккаунта, чтобы места не возвращались. Отразить в политике и `ACCOUNTS.md`.
- [ ] **Описания в магазинах:** три книги на выбор вместо трёх назначенных.
