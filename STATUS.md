# STATUS — Sakuta

Последнее обновление: 2026-12-30 (выпуск **0.1.1 / versionCode = 6**, ветка `fix/0.1.1-backup-ui` от `main` `8c4c9ab`)

## 1. Цель выпуска 0.1.1
Закрыть окно гонки и предтранзакционной проверки страховочной копии в `FullLedgerBackupService.confirmRestore`, исправить два дефекта экрана резервной копии на Redmi (`activeOperationsCount` и вёрстка «Итоговый остаток»), обновить материал Liquid Glass в холодный графит и выполнить редизайн Главной (компактная карточка баланса + приподнятый `+` с долгим тапом) и Редактора операции (опущенный вариант макета).

## 2. Среда исполнения
- **Локально (телефон):** Android ARM64 (`aarch64`, `com.agy` sandbox). Android SDK/эмулятор локально отсутствуют.
- **CI (GitHub Actions, Ubuntu x64):**
  - PR CI (`.github/workflows/android-debug.yml`) — без секретов; прогоняет `:app:testDebugUnitTest` (включая Robolectric + Compose UI tests), `:app:lintDebug`, `:app:assembleDebug`, `:app:assembleDebugAndroidTest`, `:app:assembleRelease` + `zipalign` + проверку манифеста.
  - Personal Release (`.github/workflows/android-release.yml`) — не запускался (до ручной проверки и аудита).
- **Инструментальные тесты (`:app:connectedDebugAndroidTest`) и эмулятор:** НЕ запускались; скриншоты на эмуляторе недоступны в текущей среде.

## 3. Что реализовано в 0.1.1
- **Целостность восстановления (`FullLedgerBackupService.kt`):**
  - Непрерывная защита `confirmRestore` (без разрыва `activeTempOps` между подготовкой `pending` и применением) + блокировка одновременного второго `confirmRestore` + отложенный повтор пропущенного `recoverPendingSafetyBackups()` без блокировки главного потока.
  - Предтранзакционная проверка `verifyPendingSafetyBeforeApply` (наличие, `safetyId`, `expectedTargetGeneration`, размер и `SHA-256` пары `.sktb` + `meta.json`) на IO до очистки таблиц.
- **Резервная копия (`BackupRestoreScreen.kt`):**
  - Пользовательские счётчики операций и TalkBack переведены на `totals.activeOperationsCount`; при `!metadataVerified` показывается «Нет данных».
  - «Итоговый остаток» в предпросмотре вынесен на отдельную строку с адаптивным 2-колоночным / вертикальным размещением «Сейчас» и «В копии» без обрезания знака, тыйынов и валюты.
- **Liquid Glass, Главная и Редактор (`SakutaDesignSystem.kt`, `LiquidGlass.kt`, `SakutaIcons.kt`, `HomeScreen.kt`, `MainActivity.kt`, `OperationEditorScreen.kt`):**
  - Холодный графит (`#000000` фон, `#151B24` карточки, `#1C2430` клавиши, `#293444` нажатие, `#FFFFFF`/`#BCC4CF` текст), переиспользуемый `LiquidGlassKeySurface`, поддержка светлой темы.
  - Белая карточка баланса с одной горизонтальной чёрной капсулой «Перевод» (готовой к паре с «Импорт выписки» в S4.2); приподнятый 58 dp `+` с взаимоисключающими коротким (Расход) и долгим тапом (меню Расход/Доход/Перевод).
  - Редактор операции без заголовка «Новая операция» и текстовой кнопки вставки: верхняя строка (крестик + капсула типов), сумма по центру + круглая кнопка буфера справа, единая стеклянная карточка параметров с BottomSheet/календарём/комментарием, клавиатура 4×3 и широкая белая кнопка «Сохранить» (блокируется при нулевой/некорректной сумме или переводе себе).
- **Версия и документация:** `version.properties` (`0.1.1` / `6`), `CHANGELOG.md`, `STATUS.md`.

## 4. Тесты и проверки
- Доработка P2 на Android ARM64 (com.ce.ide), исходный HEAD 811ffdd. Чистая копия по git.statusMatrix. Локально `sh gradlew --version` завершился с кодом 1, JDK и SDK отсутствуют.
- В FullLedgerBackupService проверка файла прерывается по блокам. BackupViewModel атомарно выбирает отмену или применение. BackupRestoreScreen и MainActivity учитывают решение при закрытии. В S41FullBackupRestoreTest добавлены четыре барьера для отмены и повторного подтверждения с проверкой Room, страховки и UI.
- Ожидают подтверждения прогона в GitHub Actions CI на ветке `fix/0.1.1-backup-ui`.
- Добавлены регрессионные тесты в `S41FullBackupRestoreTest.kt` (барьер без sleep, исчезновение/подмена `pending`, сценарий Redmi 22 → 122 → 22 → откат) и Compose UI-тесты `Sakuta011UiTest.kt`.

## 5. Следующее действие
- Дождаться зелёного PR CI, скачать Debug APK (`sakuta-debug-0.1.1-6.apk`) и SHA-256 в `Download`, передать отчёт на независимый аудит и ручную проверку на Redmi Note 14 Pro 4G. Не мержить и не запускать S4.2 до подтверждения.
