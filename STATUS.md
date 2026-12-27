# STATUS — Sakuta

Последнее обновление: 2026-12-27 (этап S2, после аудита `gpt-6.3-astra --effort high` и исправления всех P0–P2)

## 1. Цель этапа S2
Реализовать ядро журнала (чистый `domain/` без Android/Room/Excel), полную схему Room v2 со всеми сущностями из AGENTS.md §3, внешними ключами и индексами, явную неразрушающую миграцию `MIGRATION_1_2` с экспортом `2.json`, транзакционный `LedgerRepository` (поколения, ревизии, версии, идемпотентные `Receipt`, архивация справочников, возвраты, связи `Allocation` и сверка) и пройти тесты DAO, миграции и сценарии T01, T02, T04–T05, T07–T09.

## 2. Среда исполнения
- **Тип:** удалённая Linux VM (`Ubuntu 24.04`, `x86_64`, 4 CPU, 15 ГБ RAM, ~85 ГБ свободно).
- **JDK:** OpenJDK `21.0.13.0.3` (таргет JVM 17).
- **Android SDK:** `/opt/android-sdk` (`platforms/android-34..37.2`, `build-tools/36.0.0`).
- **Эмулятор / Redmi:** недоступны на VM (S0 подтверждён на Redmi Note 14 Pro 4G; тесты S2 прогнаны на JVM / Robolectric SDK 35).

## 3. Ключевые решения S2 и итоги аудита `gpt-6.3-astra --effort high`
- **Чистота ядра:** `domain/` (`CheckedMoneyMath`, `LedgerModels`, `LedgerCalculator`, `ReconciliationEngine`, `MoneyParser`) имеет 0 импортов `android.*`, `androidx.*` и `org.apache.poi.*`.
- **Схема Room v2 + `MIGRATION_1_2`:** 13 таблиц (включая `s0_probe_entries`), 10 внешних ключей `ON DELETE RESTRICT`, 18 индексов (включая уникальный `(row_id, posting_id)` в `allocations`), экспорт схемы в `app/schemas/com.the1shenov.sakuta.data.SakutaDatabase/2.json`. Миграция 1→2 проверена независимо в SQLite и через Room (`PRAGMA integrity_check = ok`, `PRAGMA foreign_key_check` пуст, запись `1700` из S0 сохранена).
- **Исправления по аудиту Astra 6.3 (`--effort high`):**
  - **P0-01 (строгое «Сверено»):** запрещено `RECONCILED` при `statementOpeningMinor == null`, при `periodStart > periodEnd` и при наличии пропущенных (`SKIPPED`) финансовых строк; валюта и арифметика проверяются для всех строк (строка `USD` в `SKIPPED` откатывает всю транзакцию).
  - **P0-02 (единая валидация операций):** импорт (`NEW`) и исторические операции проверяются общим валидатором; неясное положительное зачисление без явной классификации отклоняется; одиночные `TRANSFER`/`REFUND`/`FEE` запрещены.
  - **P0-03 (транзакционная дедупликация T04):** `commitStatementImport` перепроверяет `bankId` внутри счёта через `findRowsByAccountAndBankId`, автоматически предотвращает дубли при повторе файла с новым `commandId` и сырым `decision = NEW`, и отклоняет конфликт по сумме/дате/валюте.
  - **P0-04 (пересмотр зависимых сверок):** создание движений импортом, подтверждение `PENDING` и сдвиг начальной даты переводят все зависимые сверки (`period_end >= affectedDate`) в `STALE` в той же транзакции до записи новой сверки.
  - **P1-01..P1-09:** полный версионированный length-prefixed `payloadHash` для всех команд; неизменяемый JSON-результат импорта в `ReceiptEntity`; обязательные `expectedGeneration`/`expectedRevision` на правках, отмене, импорте и сдвиге начала; защита подтверждённых `Allocation` при отмене; запрет пустых `Allocation` для `LINKED`/`DUPLICATE`; приоритет банковской `postedOn` при подтверждении `PENDING` (T08); проверка дат и категорий при редактировании; учёт существующих движений при сдвиге начала; валидация статусов `POSTED`/`CANCELLED`.
  - **Расчёты и целостность:** независимые от порядка точные суммы через `BigInteger` с проверкой границ `Long`; исправлен пересчёт категории возврата при снятии категории у исходной покупки (`null` = «Без категории»); учёт ручных сверок при архивации/удалении счёта и очистка `settings.primary_account_id`; проверяемое сложение для `version`/`generation`/`revision`; добавлен тест позднего отката транзакции с последующим успешным повтором того же `commandId`.

## 4. Ключевые файлы S2
- `app/src/main/java/com/the1shenov/sakuta/domain/{CheckedMoneyMath,LedgerModels,LedgerCalculator,ReconciliationEngine}.kt`
- `app/src/main/java/com/the1shenov/sakuta/data/{LedgerEntities,LedgerDaos,LedgerMappers,SakutaDatabase,LedgerRepository}.kt`
- `app/schemas/com.the1shenov.sakuta.data.SakutaDatabase/2.json`
- `app/src/test/java/com/the1shenov/sakuta/data/{SakutaMigrationAndDaoTest,LedgerScenariosT01ToT09Test}.kt`

## 5. Команды и результаты
| Проверка | Среда | Код выхода | Успешно | Провалено | Пропущено |
|---|---|---:|---:|---:|---:|
| `./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest` | JVM / Robolectric (SDK 35) | 0 | 27 | 0 | 0 |
| `./gradlew :app:connectedDebugAndroidTest` | Эмулятор / Redmi | — | 0 | 0 | 1 (нет устройства/KVM) |

- Тесты (27/27): `MoneyParserTest` (4), `ProbeEntryDaoTest` (1), `ProbeViewModelTest` (5), `MbankImportT03T06Test` (6), `BackupContainerT10Test` (2), `SakutaMigrationAndDaoTest` (3 — миграция 1→2, FK/Receipt/версии/возвраты/архив/порядок сумм, откат транзакции при позднем сбое), `LedgerScenariosT01ToT09Test` (6 — T01, T04, T05, T07, T08, T09 + регрессии аудита).
- Lint: 0 ошибок.

## 6. Артефакт APK
- **Путь:** `app/build/outputs/apk/debug/app-debug.apk` (17 МБ)
- **SHA-256:** `30c098a2822bb14342e0790c0fe71e6f7413e3e13795f023f8b4fffce1f98bf0`

## 7. Следующее действие
Запушить `s2/ledger-core`, открыть PR #3 по S2 и после влития перейти к этапу **S3** (ручной ввод, «Главная» по референсу Lotm в чёрно-бело-красно-серой теме, «История», «Счета», настройки и аналитика: T11–T13).
