# Публикация в App Store: пошаговый гайд

Порядок действий владельца от подтверждённого аккаунта Apple Developer до первой публикации iOS-приложения. Требования Apple и состояние
репозитория проверены 2026-12-25. Почему нужен каждый пункт и что уже сделано, написано в [чеклисте релиза](PRODUCTION_CHECKLIST.md);
выполненное отмечайте там. Устройство публикации описано в [RELEASING.md](RELEASING.md).

Цель разбита на две части: сначала **внутренний TestFlight** (этапы 1–4), потом **App Store** (этапы 5–9). Для внутреннего TestFlight не нужны
ни юридические страницы, ни скриншоты, ни договор о платных приложениях.

## Исходные данные

| Что | Значение |
| --- | --- |
| Bundle ID | `com.rubleuskia.foreignlanguagelearner` |
| Имя под иконкой | Language Learner |
| Минимальная iOS, устройства | 18.0, iPhone и iPad |
| Team ID | `MDKWDGFTGT` |
| Сборка | Xcode 27.2 (SDK iOS 27.2), образ `xcode-27`, workflow **Publish iOS** |
| Capabilities | Sign in with Apple, In-App Purchase; фоновое аудио задано в Info.plist |
| Подписки | `com.rubleuskia.foreignlanguagelearner.premium.monthly` ($5.99), `….premium.yearly` ($39.99), без пробного периода |
| Шифрование | `ITSAppUsesNonExemptEncryption = false` |

Apple требует SDK iOS 26 или новее, а с апреля 2027 года — SDK iOS 27. Workflow собирает с SDK iOS 27 с 2026-12-26 (тесты перед сборкой пока идут на Xcode 26.6); сборка с Mac подойдёт
после апреля 2027 года, только если на нём стоит Xcode 27 (нужна macOS 26.6 или новее).

## Что сейчас мешает

| Блокер | Мешает | Где решается |
| --- | --- | --- |
| Нет окружения `app-store` с секретами в GitHub | TestFlight | 3 |
| Иконка временная | App Review | 5.1 |
| Нет страниц политики, условий и поддержки | App Review | 5.2 |
| «Маленький принц» в каталоге: в США и Франции оригинал ещё защищён | App Review | 5.3 |
| Google OAuth в режиме Testing | вход всех, кроме тестовых пользователей | 6.2 |
| Premium не заведён в App Store Connect | продажи | 7 |

## 1. Аккаунт и идентификаторы

Портал: <https://developer.apple.com/account>.

1. **Примите соглашения.** Если на странице аккаунта есть баннер о новом соглашении, подпишите его. Без этого не создаётся запись приложения.
2. **Team ID платной команды — `MDKWDGFTGT`** (сверено 2026-12-25, записан в `project.yml`). Раньше Xcode подписывал сборки бесплатной Personal
   Team `P2HAB4L7VL`. Приложение, подписанное другой командой, обычно не ставится поверх старого: сначала сохраните на iPhone копию через **Library →
   Backup Library**, затем удалите старое приложение и установите новое. Файлы книг в копию не входят, их придётся импортировать снова.
3. **Зарегистрируйте App ID:** Certificates, Identifiers & Profiles → Identifiers → «+» → App IDs → App. Тип Explicit, Bundle ID из таблицы. Включите
   **Sign in with Apple** (primary App ID); In-App Purchase включён по умолчанию.
   Если портал отвечает, что идентификатор недоступен, посмотрите, нет ли его уже в списке. Если нет, его могла занять Personal Team: напишите в
   поддержку Apple Developer и не меняйте Bundle ID наспех, он записан в приложении, бэкенде и id подписок.
   Поле Server-to-Server Notification Endpoint оставьте пустым: обработчика этих событий на бэкенде нет, для входа он не нужен.
4. **Создайте Services ID** (для первой загрузки в TestFlight шаги 4 и 5 можно отложить):
   1. [Identifiers → Services IDs](https://developer.apple.com/account/resources/identifiers/list/serviceId) → «+» → Services IDs. Description
      `Language Learner`, Identifier `com.rubleuskia.foreignlanguagelearner.login` → Continue → Register.
   2. Откройте его в списке, включите **Sign in with Apple** → **Configure**. Primary App ID — App ID из шага 3.
   3. Domains: `fll-operator-ACCOUNT_ID.auth.eu-north-1.amazoncognito.com`. Return URLs:
      `https://fll-operator-ACCOUNT_ID.auth.eu-north-1.amazoncognito.com/oauth2/idpresponse`. `ACCOUNT_ID` — 12-значный номер аккаунта AWS.
   4. Next → Done → Continue → **Save**.
5. **Создайте ключ Sign in with Apple:**
   1. [Keys](https://developer.apple.com/account/resources/authkeys/list) (раздел Keys, не Identifiers) → «+», Key Name `Sign in with Apple`.
   2. Отметьте **Sign in with Apple** → **Configure** → Primary App ID из шага 3 → Save.
   3. Continue → **Register** → **Download**. Файл `AuthKey_<Key ID>.p8` скачивается один раз. Сохраните его и запишите Key ID.

   Ключ и Services ID понадобятся в 6.1.

## 2. Сертификат, профиль и запись приложения

1. **Сертификат Apple Distribution:**
   1. Xcode → Settings → Accounts → команда `MDKWDGFTGT` → Manage Certificates → «+» → Apple Distribution.
   2. Keychain Access → слева связка **login** (не System) → My Certificates → правой кнопкой по `Apple Distribution: … (MDKWDGFTGT)` → Export →
      `.p12`. Задайте пароль файла. Затем macOS спросит пароль связки login, обычно это пароль от Mac.
   3. Сохраните файл и его пароль в менеджере паролей.
2. **Профиль** (после включения Sign in with Apple: если позже поменять capabilities, его надо выпустить заново):
   1. [Новый профиль](https://developer.apple.com/account/resources/profiles/add) на developer.apple.com → блок Distribution → **App Store Connect** → Continue.
   2. App ID `com.rubleuskia.foreignlanguagelearner` → Continue → сертификат Distribution из шага 1 → Continue.
   3. Имя `Language Learner App Store` → **Generate** → **Download**. Скачается `.mobileprovision`.
3. **Запись приложения.** <https://appstoreconnect.apple.com> → Apps → «+» → New App: платформа iOS, имя (должно быть свободно в App Store),
   основной язык, Bundle ID из списка, SKU (внутренний код, например `foreignlanguagelearner-ios`), доступ Full Access.
   Запишите **Apple ID** приложения (App Information, число): это `appleAppId` для этапа 7.
4. **Ключ App Store Connect API:**
   1. [App Store Connect → Users and Access → Integrations](https://appstoreconnect.apple.com/access/integrations/api) → слева App Store Connect API.
   2. Если видна кнопка **Request Access**, её нажимает Account Holder. Ключ затем создаёт Account Holder или Admin.
   3. Вкладка **Team Keys** (не Individual Keys) → Generate API Key или «+». Имя `GitHub Actions`, доступ **App Manager** → Generate.
   4. Скопируйте **Issuer ID** над таблицей и **Key ID** из строки ключа.
   5. В строке ключа нажмите **Download**. Файл `AuthKey_<Key ID>.p8` скачивается один раз.

Всего получится три разных ключа `.p8`: Sign in with Apple (1.5), App Store Connect API (2.4) и In-App Purchase (7.3). Подпишите файлы сразу.
Ни один не должен попасть в Git: репозиторий публичный.

## 3. GitHub

1. **Исправление сборки должно быть в `main`.** Подпись теперь задаётся только цели приложения (`fastlane/Fastfile`). Проверено 2026-12-25 на Mac:
   та же lane без загрузки собрала `.ipa` с сертификатом и профилем команды `MDKWDGFTGT`.
2. Settings → Environments → New environment → **app-store**. Deployment branches: только `main`. Добавьте себя в Required reviewers.
3. Добавьте в окружение переменные:

   | Переменная | Значение |
   | --- | --- |
   | `APP_IDENTIFIER` | `com.rubleuskia.foreignlanguagelearner` |
   | `APPLE_TEAM_ID` | `MDKWDGFTGT` |

4. Добавьте в окружение секреты:

   | Секрет | Что вставить |
   | --- | --- |
   | `IOS_CERTIFICATE_BASE64` | `.p12` в base64 |
   | `IOS_CERTIFICATE_PASSWORD` | пароль от `.p12` |
   | `IOS_PROFILE_BASE64` | `.mobileprovision` в base64 |
   | `ASC_KEY_ID` | Key ID из 2.4 |
   | `ASC_ISSUER_ID` | Issuer ID из 2.4 |
   | `ASC_KEY_CONTENT` | `.p8` из 2.4 в base64 |

   Команда копирует файл в base64, не показывая его:

   ```bash
   base64 -i ~/Downloads/distribution.p12 | pbcopy
   ```

## 4. Первая сборка в TestFlight

1. GitHub → Actions → **Publish iOS** → Run workflow: ветка `main`, версия `0.1.0`, канал `testflight`. После тестов подтвердите деплой.
2. Дождитесь письма Apple об обработке сборки или статуса в App Store Connect → TestFlight.
3. TestFlight → Internal Testing → создайте группу, добавьте себя и сборку. Установите её через приложение TestFlight.
4. Проверьте на iPhone чтение, звук с выключенным экраном, импорт книги и вход через Google. Вход через Apple до этапа 6 даёт ошибку, а Google
   пускает только тестовых пользователей.

Внутренних тестировщиков может быть до 100, все они должны быть пользователями App Store Connect. Внешних до 10 000, но первая сборка для них проходит
Beta App Review. Сборка живёт 90 дней.

## 5. Контент и юридическая часть

1. **Иконка:** PNG 1024×1024 без прозрачности вместо `App/Assets.xcassets/AppIcon.appiconset/AppIcon.png`.
2. **Три https-страницы:** политика конфиденциальности, условия, поддержка. В политике назовите OpenAI, AWS и Google, что им передаётся, сроки
   хранения, удаление аккаунта и отзыв согласия на облачный анализ. Ссылки нужны в App Store Connect, в Settings, на экране Premium и в Google OAuth.
3. **Права на книги:** уберите «Маленького принца» из каталога и библиотеки (стартовая книга теперь «Алиса») и получите письменный ответ Wolne Lektury о платном приложении.

## 6. Вход и бэкенд

1. **Sign in with Apple** (включён и проверен 2026-12-25; шаги нужны при замене ключа). Положите ключ из 1.5 в Secrets Manager. Команда не выводит его на экран:

   ```bash
   aws secretsmanager create-secret --region eu-north-1 --name apple-sign-in-key --secret-string "$(jq -Rs '{private_key: .}' ~/Downloads/AuthKey_SIGNIN.p8)" --query ARN
   ```

   Задайте в `context` файла `.cloud-control/config.json` четыре настройки `appleSignInSecretArn`, `appleSignInServicesId`, `appleSignInTeamId`,
   `appleSignInKeyId` и разверните `OperatorStack` через Cloud Control.
2. **Google:** Google Auth Platform → Audience → Publish app. Понадобятся страницы из 5.2.
3. **Остальные деплои** из чеклиста: удаление аккаунта, таблица `Feedback`, refresh token на 365 дней, образ воркера.
4. **AWS:** переведите проект на платный план (AWS Settings → Billing), задайте бюджет и оповещения. Бэкенд должен работать всё время проверки.
5. **Проверьте на устройстве:** вход через Apple с «Hide My Email», выход, повторный вход с теми же данными, удаление аккаунта.

## 7. Premium

1. **Business → Agreements:** подпишите Paid Apps Agreement, затем заполните банк и налоговые формы. Пока договор не действует, StoreKit
   не отдаёт товары даже в Sandbox. Начните заранее: проверка идёт на стороне Apple.
2. **Small Business Program:** подайте заявку на <https://developer.apple.com/app-store/small-business-program/>. Комиссия станет 15% вместо 30%; условие
   — выручка не больше 1 млн USD.
3. **Ключ покупок:** Users and Access → Integrations → In-App Purchase → Generate. Скачайте `.p8` и сохраните секрет:

   ```bash
   aws secretsmanager create-secret --region eu-north-1 --name apple-iap-key --secret-string "$(jq -Rs --arg k KEY_ID --arg i ISSUER_ID '{private_key: ., key_id: $k, issuer_id: $i}' ~/Downloads/SubscriptionKey.p8)" --query ARN
   ```

4. **Подписки:** приложение → Monetization → Subscriptions → группа Premium → два продукта с id и ценами из таблицы. Вводных
   предложений не добавляйте: пробного периода нет. Нужны названия, описания и скриншот для проверки. Id нельзя использовать повторно, Family Sharing не включайте.
5. **Деплой `OperatorStack`** с `appleApiSecretArn` и `appleEnvironments` = `Sandbox`.
6. **Уведомления:** App Information → App Store Server Notifications → `https://<operator API>/v1/purchases/apple/notifications`, версия 2, для
   Production и Sandbox.
7. **Тест:** Users and Access → Sandbox → создайте тестовый аккаунт. На устройстве проверьте покупку, продление, отмену, возврат,
   восстановление, Ask to Buy и переход к подписке из окна удаления аккаунта.
8. **Перед отправкой на проверку:** `appleEnvironments` = `Production,Sandbox` и `appleAppId` из 2.3, снова деплой. App Review покупает в Sandbox.

## 8. Страница приложения в App Store Connect

| Раздел | Что указать |
| --- | --- |
| Название, подзаголовок | до 30 символов каждое |
| Описание | что переводы только на русский; что входит в Premium; ссылка на условия |
| Скриншоты iPhone | от 1 до 10, 1206×2622 или 1179×2556 |
| Скриншоты iPad | от 1 до 10, 2064×2752 или 2048×2732 (приложение поддерживает iPad) |
| Формат скриншотов | PNG или JPEG без прозрачности |
| URL | поддержка и политика конфиденциальности |
| Категория | Education, при желании вторая: Books |
| Age Rating | анкета целиком, в том числе вопросы об ИИ, если они есть |
| App Privacy | ответы ниже |
| DSA | статус trader для ЕС: адрес, телефон и почта будут видны на странице; Apple проверяет их по документам |
| Pricing and Availability | приложение бесплатное, выберите страны |

**App Privacy** должен совпадать с `App/PrivacyInfo.xcprivacy`. Всё связано с пользователем, цель App Functionality, трекинга нет: Email Address, Name,
User ID, Purchase History, Other User Content, Audio Data, Customer Support, Other Usage Data, Other Diagnostic Data.

**Review Notes:** демо-аккаунт, который проверяющий сможет открыть из другой страны (Google может запросить подтверждение входа, проверьте заранее);
зачем Premium нужен аккаунт; что ответы ИИ даёт OpenAI и только после согласия пользователя; откуда книги и по какой лицензии.

## 9. Отправка и публикация

1. Actions → **Publish iOS** → `main`, версия `1.0.0` (или выбранная), канал `app-store`. Workflow загружает сборку, но не отправляет её на проверку.
2. В App Store Connect откройте версию, выберите сборку. На странице подписок добавьте обе через **Add for Review** к этой же версии:
   первая подписка проверяется только вместе с новой версией приложения.
3. Выберите **Manually release this version**, чтобы самому решить, когда выпустить приложение.
4. Submit for Review. При отказе ответьте в App Review или исправьте и отправьте снова.
5. После одобрения нажмите Release и запишите дату публикации в `AGENTS.md` и `knowledgebase/PROJECT.md`: с этого дня изменения требуют миграций.
6. Сохраните dSYM из артефактов workflow: GitHub хранит их 7 дней.

## Источники Apple

- [Действующие требования](https://developer.apple.com/news/upcoming-requirements/) и
  [SDK с апреля 2027](https://developer.apple.com/news/?id=k1mtkt1k)
- [Регистрация App ID](https://developer.apple.com/help/account/identifiers/register-an-app-id),
  [новое приложение](https://developer.apple.com/help/app-store-connect/create-an-app-record/add-a-new-app),
  [ключи API](https://developer.apple.com/help/app-store-connect/get-started/app-store-connect-api)
- [TestFlight](https://developer.apple.com/help/app-store-connect/test-a-beta-version/testflight-overview),
  [размеры скриншотов](https://developer.apple.com/help/app-store-connect/reference/app-information/screenshot-specifications/)
- [Договоры](https://developer.apple.com/help/app-store-connect/manage-agreements/sign-and-update-agreements/),
  [ключи покупок](https://developer.apple.com/help/app-store-connect/configure-in-app-purchase-settings/generate-keys-for-in-app-purchases),
  [отправка подписки](https://developer.apple.com/help/app-store-connect/manage-submissions-to-app-review/submit-an-in-app-purchase)
- [Статус trader](https://developer.apple.com/help/app-store-connect/manage-compliance-information/manage-european-union-digital-services-act-trader-requirements/),
  [правила App Review](https://developer.apple.com/app-store/review/guidelines/)
