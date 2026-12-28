# STATUS — Sakuta

Последнее обновление: 2026-12-28 (этап S3, после архитектурного ревью и аудита `gpt-6.3-astra --effort high`, ветка `s3/ui-and-manual-entry`)

## 1. Цель этапа S3
Реализовать ручной ввод, экраны «Главная» (компактный дашборд в чёрно-бело-красно-серой теме), «История», «Счета», «Настройки», аналитику месяца, локальные черновики вне журнала, защиту от двойного тапа/сбоев (T11), конфликтов версий/поколений (T12) и скрытие счетов/переименование категорий/темы/TalkBack (T13).

## 2. Среда исполнения
- **Тип:** Android ARM64 (`aarch64`, `com.agy` sandbox).
- **JDK / Android SDK:** отсутствуют локально на устройстве — сборка и прогон JVM/Robolectric тестов выполняются через GitHub Actions CI (`.github/workflows/android-debug.yml`) после пуша ветки с разрешения владельца.
- **Аудит и дизайн:** `codex-cli 0.177.4` (`gpt-6.3-astra`, `reasoning_effort = high`) + визуальный макет Nano Banana.

## 3. Ключевые решения S3 и итоги двух проходов `gpt-6.3-astra --effort high`
- **Схема Room v2 сохранена без изменений** (миграция не потребовалась):
  - `DraftStore` хранит черновики в таблице `drafts` вне журнала; `SavedStateHandle` хранит только ID (`draftId`, `editingOperationId`).
  - Детерминированные `commandId`/`operationId`/`postingId` выводятся из `DraftEntity.id` (UUID); `commitDraft` в одной транзакции Room записывает операцию, `Receipt` и удаляет черновик. Поздние автосохранения используют `updateExisting` с проверкой `generation` и не воскрешают удалённый черновик.
  - Ручные операции по счёту `MBANK` создаются в статусе `PENDING` (`postedOn = null`), чтобы сразу учитываться в «По записям», но не конфликтовать с банковской сверкой (T08).
- **Единый источник истины и дизайн (iOS-стиль, строго чёрный + белый):**
  - `AccountEntity.hiddenOnHome` — источник истины для видимости счёта; `SettingsEntity.primaryAccountId` синхронизируется транзакционно с `AccountEntity.isPrimary` и очищается при архивации основного счёта.
  - По референсам владельца `SakutaTheme` переведена на строгую монохромную iOS-палитру (только чистый OLED-чёрный `#000000` без серо-фиолетового оттенка и чистый белый `#FFFFFF`, контраст 21:1, режимы `DARK` / `LIGHT` / `SYSTEM`): белая Hero-карточка баланса на `#000000` с пилл-чипами счетов и круглыми чёрными быстрыми действиями, тёмные `#080808`-карточки с тонкой обводкой `#1F1F1F` и плавающая iOS-пилюля навигации с центральной белой кнопкой `+`.
- **Исправления по аудиту Astra 6.3 (`--effort high`):**
  - Исправлен API `MoneyParser.parseTyiyn()` / `AmountParseResult.Valid.minorUnits` во всех файлах S3.
  - Добавлены: восстановление редактора после смерти процесса (`restoreIfNeeded`), синхронный сброс состояния перед открытием формы, проверка `expectedGeneration` + `expectedOriginalVersion` при оформлении возврата, `BackHandler` для сохранения позиции истории, `CheckedMoneyMath.addExact` для суммы скрытых счетов, мульти-фильтр типов (`EXPENSE+FEE`, `EXPENSE+FEE+REFUND`), наследование категории возврата в истории, нейтральный знак перевода в общем списке, обновление гражданской даты `Asia/Bishkek`, обработка ошибок хранилища без падения UI.

## 4. Ключевые файлы S3
- `app/src/main/java/com/the1shenov/sakuta/data/{DraftStore,LedgerDaos,LedgerRepository}.kt`
- `app/src/main/java/com/the1shenov/sakuta/SakutaApp.kt`
- `app/src/main/java/com/the1shenov/sakuta/ui/{SakutaTheme,SakutaFormatters,SakutaViewModel,OperationEditorViewModel,HomeScreen,HistoryScreen,AccountsAndSettingsScreens,OperationEditorScreen,MainActivity}.kt`
- `app/src/test/java/com/the1shenov/sakuta/ui/S3ScenariosT11ToT13Test.kt`

## 5. Проверки
| Проверка | Среда | Статус |
|---|---|---|
| Архитектурное ревью + статический аудит кода | `gpt-6.3-astra` (`high`) | Пройдено, все 13 замечаний (P0–P1) исправлены |
| `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` | Локально (Android ARM64) | Пропущено (нет JDK/SDK локально; требуется запуск в GitHub Actions CI) |

## 6. Блокер / Следующее действие
Локально нет JDK/SDK. С согласия владельца: закоммитить и запушить `s3/ui-and-manual-entry`, открыть PR #4, дождаться зелёного CI (`android-debug.yml`, включая тесты T11–T13) и проверить APK на Redmi.
