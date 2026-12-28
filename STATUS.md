# STATUS — Sakuta

Последнее обновление: 2026-12-29 (этап **S4.1 — Full Encrypted Backup & Restore**, ветка `s4.1/encrypted-backup`, версия `0.1.0` / `versionCode = 5`)

## 1. Цель этапа S4.1
Реализовать полную переносимую парольно-зашифрованную резервную копию (`.sktb`) и безопасное двухфазное восстановление для полной схемы Room v2 (без изменения схемы БД и без привязки к Android Keystore / ключу подписи APK), с монохромным UI в Настройках и регрессионным покрытием T10/T14.

## 2. Среда исполнения
- **Локально (телефон):** Android ARM64 (`aarch64`, `com.agy` sandbox). Android SDK/эмулятор локально отсутствуют.
- **CI (GitHub Actions, Ubuntu x64):**
  - PR CI (`.github/workflows/android-debug.yml`) — без секретов; прогоняет `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`, `:app:assembleDebugAndroidTest`, `:app:assembleRelease` + `zipalign` + проверку манифеста.
  - Personal Release (`.github/workflows/android-release.yml`) — только вручную через `workflow_dispatch` с `main`.
- **Инструментальные тесты (`:app:connectedDebugAndroidTest`) и эмулятор:** НЕ запускались.

## 3. Что реализовано в S4.1
- **Ядро бэкапа и восстановления (`FullLedgerSnapshotCodec.kt`, `FullLedgerBackupService.kt`, `LedgerDaos.kt`, `LedgerRepository.kt`, `SakutaApp.kt`):**
  - Согласованный логический снимок Room v2 (все 9 рабочих таблиц: `accounts`, `categories`, `operations`, `postings`, `import_batches`, `import_rows`, `allocations`, `reconciliations`, `settings`) читается в одной Room-транзакции; `drafts`, `receipts` и `s0_probe_entries` исключены.
  - Переносимый контейнер `SKTB v1` (`PBKDF2-HMAC-SHA256` + потоковый `AES-256-GCM`, 64 КиБ чанки, лимит 32 МиБ).
  - Двухфазное восстановление (`prepareRestorePreview` → `confirmRestore`): расшифровка в приватный временный файл, валидация во временной Room v2 БД (`PRAGMA integrity_check`, `PRAGMA foreign_key_check`), расчёт diff, проверка `generation`/`revision` перед заменой, создание и верификация постоянной зашифрованной страховочной копии в `filesDir/safety_backups/latest-safety-backup.sktb` (защищена паролем восстановления; доступна для отката, экспорта и удаления в UI), неотменяемая (`NonCancellable`) атомарная замена таблиц с очисткой `drafts`/`receipts` и увеличением `generation + 1`.
  - Безопасный экспорт в SAF (`exportToStream` полностью шифрует `.sktb` во временный файл до записи в `OutputStream`, при отмене/ошибке удаляет пустой SAF-документ через `DocumentsContract.deleteDocument`) и автоочистка осиротевших временных файлов в `cacheDir` при старте `SakutaApp.onCreate()`.
  - В `LedgerRepository` добавлена проверка `expectedGeneration` для `updateViewSettings` и `resetHomeViewSettings`.
- **UI, ViewModel и навигация (`BackupViewModel.kt`, `BackupRestoreScreen.kt`, `AccountsAndSettingsScreens.kt`, `MainActivity.kt`, `SakutaIcons.kt`):**
  - Секция «Резервная копия» в Настройках с переходом на отдельный экран `OverlayRoute.BACKUP` (строгий монохром AMOLED Black + White + Liquid Glass).
  - Экспорт через системный SAF `CreateDocument("application/octet-stream")` с именем `sakuta-backup-YYYY-MM-DD-HHmm.sktb` (без запроса доступа ко всему хранилищу), валидация пароля (≥ 8 символов, двойной ввод, поддержка длинных фраз и вставки, переключатель видимости), прогресс, отмена и немедленная очистка пароля из `CharArray` и UI state.
  - Восстановление через системный SAF `OpenDocument` с фазой предпросмотра (дата копии, сравнение счетов, операций, выписок и итогового остатка с учётом `hideBalances`), явным предупреждением об удалении черновиков, предложением сначала создать копию текущих данных, двухшаговым подтверждением замены, блокировкой отмены/выхода во время `APPLYING_RESTORE` и карточкой управления последней страховочной копией (откат, экспорт, удаление).
- **Версия и документация (`version.properties`, `CHANGELOG.md`, `STATUS.md`):**
  - Версия `0.1.0` (`versionCode = 5`).

## 4. Тесты и проверки
- **Unit + Robolectric (GitHub Actions CI, PR #6):** 53 пройдено, 0 провалено, 0 пропущено (включая 12 комплексных регрессионных наборов `S41FullBackupRestoreTest.kt`: полный цикл Room v2, исключение `drafts`/`receipts`/`s0_probe_entries` и локальный `generation + 1`, чистая установка и повторное восстановление без дублей, негативные сценарии T10, блокировка при изменении БД после предпросмотра, отказ страховочной копии, регрессия `generation` в `OperationEditorViewModel` / отложенных командах / черновиках + идемпотентность/конфликт `commandId`, переживание `bankId`/allocations и повторный импорт без дублей, а также правки обоих раундов аудита P1/P2/P3: откат/экспорт/удаление страховочной копии, сохранение прежней `latest-safety-backup` при сбое отката и удаление `pending-safety-*`, реальный `Job.cancel()` во время `APPLYING_RESTORE` без потери `RestoreResult`, явное предупреждение при `DocumentsContract.deleteDocument == false`, 0 байт в потоке при отмене `exportToStream` и синхронизированная очистка осиротевших временных файлов).
- **Сборка и проверки CI:** `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`, `:app:assembleDebugAndroidTest`, `:app:assembleRelease` + `zipalign` + проверка манифеста — всё успешно (код выхода 0).
- **Доступные артефакты PR CI (до merge):** `sakuta-debug-apk`, `sakuta-release-unsigned-apk`, `sakuta-reports`.
- **Не проверено автоматически:** `:app:connectedDebugAndroidTest` и ручная проверка на Redmi Note 14 Pro 4G (нет подключённого эмулятора/устройства в CI).

## 5. Следующее действие
- Аудит PR #6 владельцем (Codex/Astra по желанию владельца) и ручная проверка на Redmi (через Debug APK из CI или после merge в `main` — через ручной `android-release.yml`). PR #6 не смержен.
