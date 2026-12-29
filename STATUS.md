# STATUS — Sakuta

Последнее обновление: 2026-12-30 (выпуск **0.1.1 / versionCode = 6**, ветка `fix/0.1.1-backup-ui` от `main` `8c4c9ab`)

## 1. Цель выпуска 0.1.1
Закрыть окно гонки и предтранзакционной проверки страховочной копии в `FullLedgerBackupService.confirmRestore`, исправить два дефекта экрана резервной копии на Redmi (`activeOperationsCount` и вёрстка «Итоговый остаток»), обновить материал Liquid Glass в холодный графит и выполнить редизайн Главной (компактная карточка баланса + центрированный `+` с долгим тапом) и Редактора операции (опущенный вариант макета).

## 2. Среда исполнения
- **Локально (телефон):** Android ARM64 (`aarch64`, `com.ce.ide`). Android SDK/эмулятор локально отсутствуют.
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
  - Для Главной, навигации и редактора добавлено отдельное стекло с направленным светом. Перевод по ширине содержимого, плюс 52 dp по центру.
  - Редактор измеряет сумму и фактическую высоту параметров. Цифровая панель и сохранение закреплены снизу. Для двух действий редактирования используется проверка ширины текста.
- **Версия и документация:** `version.properties` (`0.1.1` / `6`), `CHANGELOG.md`, `STATUS.md`.

## 4. Тесты и проверки
- Доработка P2 на Android ARM64 (com.ce.ide), исходный HEAD 811ffdd. Чистая копия по git.statusMatrix. Локально `sh gradlew --version` завершился с кодом 1, JDK и SDK отсутствуют.
- В FullLedgerBackupService проверка файла прерывается по блокам. BackupViewModel атомарно выбирает отмену или применение. BackupRestoreScreen и MainActivity учитывают решение при закрытии. В S41FullBackupRestoreTest добавлены четыре барьера для отмены и повторного подтверждения с проверкой Room, страховки и UI.
- P2 [CI 996e927](https://github.com/the1shenov/Sakuta/actions/runs/52592550016) завершён с кодом 0. В отчёте 66 успешных тестов, 0 ошибок, 0 пропусков.
- [CI 97d3ebb](https://github.com/the1shenov/Sakuta/actions/runs/52593422172) вернул код 1. Из 66 тестов прошли 65, пропусков нет. Проверка на 320 dp выявила отсутствие переноса действий. Для узкого режима добавлено явное условие, сохранена проверка границ и включена нативная графика Robolectric. По снимкам 0 и 88 сом уточнено распределение высоты.
- [CI d2baabf](https://github.com/the1shenov/Sakuta/actions/runs/52594311520) вернул код 1. Прошли 65 тестов, 1 сбой, 0 пропусков. Перенос проверен. В новом сценарии комментария Espresso не дождался покоя отдельного окна. Ввод комментария и комиссии перенесён в окно редактора с обработкой IME. Тест проверяет также сохранённый текст. На узком экране увеличено место для вкладки перевода.
- Добавлены регрессионные тесты в `S41FullBackupRestoreTest.kt` (барьер без sleep, исчезновение/подмена `pending`, сценарий Redmi 22 → 122 → 22 → откат) и Compose UI-тесты `Sakuta011UiTest.kt`.
- [CI efb7bcb](https://github.com/the1shenov/Sakuta/actions/runs/52595388338) завершился с кодом 1 до тестов. Расчёт отступа вынесен в область BoxWithConstraints для доступа к maxHeight.

- [CI 46f65d1](https://github.com/the1shenov/Sakuta/actions/runs/52595785700) завершён с кодом 0. По HTML-отчёту прошли 66 тестов, 0 ошибок, 0 пропусков. JDK 21, Gradle 9.9.4, AGP 9.5.3, SDK 37.2, Build Tools 36.0.0. Пройдены все задачи раздела 2, проверены манифесты, подпись Debug и выравнивание неподписанного Release.
- [Debug APK для 46f65d1](https://github.com/the1shenov/Sakuta/actions/runs/52595785700/artifacts/18174809996) имеет SHA-256 `2b12d730ee295dcf8f884645dd678771fb2476c90fc7305599027715bd17f188`. Для последующих коммитов сверять SHA-256 со своим запуском.
- В [отчёте](https://github.com/the1shenov/Sakuta/actions/runs/52595785700/artifacts/18177076066) есть 5 PNG из Compose на Robolectric API 35. На 412×915 dp и масштабе 1,0 центр суммы на 20,1% высоты, карточка от 29,8% до 54,6%, начало клавиатуры на 59,7%. До первой клавиши 0,73 её высоты, перед сохранением 26 dp. На 320×640 dp при 1,3 видны дробная часть и валюта, действия перенесены в столбец.

## 5. Следующее действие
- Передача на независимый аудит и ручную проверку по [HANDOFF.md](HANDOFF.md). Установка и запуск на Redmi не выполнялись.
