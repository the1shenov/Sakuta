# STATUS — Sakuta

Последнее обновление: 2026-12-27 (этап S0, после аудита `gpt-6.3-astra --effort high`)

## 1. Цель этапа S0
Подтвердить сборку, юнит-тесты (разбор суммы T02, Room DAO и ViewModel), lint и структуру минимального прототипа:
один экран, ввод `17,00`, сохранение `1700` тыйынов через Room DAO, отображение из БД и чтение после перезапуска.

## 2. Среда исполнения
- **Тип:** удалённая Linux VM (`Ubuntu 24.04`, `x86_64`, 4 CPU, 15 ГБ RAM, ~85 ГБ свободно).
- **JDK:** OpenJDK `21.0.13.0.3` (`/usr/lib/jvm/java-21-openjdk-amd64`), компиляция под JVM 17 (`sourceCompatibility = 17`, `targetCompatibility = 17`, `kotlin.compilerOptions.jvmTarget = JVM_17`).
- **Android SDK:** `/opt/android-sdk` — `platforms/android-34..37.2`, `build-tools/33.0.2..36.0.0`, `platform-tools`, `cmdline-tools/latest`.
- **Эмулятор / Redmi:** недоступны на удалённой VM (`/dev/kvm` отсутствует, физического телефона нет). Проверки на устройстве помечены как пропущенные (не равны успеху).

## 3. Закреплённые версии
- **Gradle Wrapper:** `9.9.4-bin`
  - `distributionSha256Sum`: `b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b`
  - `gradle-wrapper.jar` SHA-256: `621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8`
- **AGP:** `9.5.3` (built-in Kotlin), `compileSdk = 37` (`compileSdkMinor = 2`), `minSdk = 26`, `targetSdk = 36`
- **Kotlin / Compose Compiler plugin:** `2.5.0`
- **KSP:** `2.3.16`
- **Compose BOM:** `2026.12.00` (Material 3)
- **Room:** `2.8.5` (`exportSchema = true`, `app/schemas/com.the1shenov.sakuta.data.SakutaDatabase/1.json`, без destructive migration)
- **Coroutines:** `1.11.0`, **JUnit:** `4.13.2`, **Robolectric:** `4.18.1`
- **applicationId:** `com.the1shenov.sakuta` (debug: `com.the1shenov.sakuta.debug`), `versionCode = 1`, `versionName = 0.0.1-s0`

## 4. Принятые решения и итоги аудита
- Репозиторий: `the1shenov/Sakuta`, ветка `s0/prototype`. `the1shenov/Lotm` не изменялся.
- В `settings.gradle.kts` и `app/build.gradle.kts` (для Robolectric) добавлено официальное зеркало Google для Maven Central (`https://maven-central.storage-download.googleapis.com/maven2`), так как `repo1.maven.org` возвращает HTTP 429 с этой VM.
- В манифесте нет `INTERNET`; `allowBackup="false"`, `fullBackupContent="false"`, `data_extraction_rules.xml` исключает все 9 доменов (`root`, `file`, `database`, `sharedpref`, `external`, `device_root`, `device_file`, `device_database`, `device_sharedpref`) в `<cloud-backup>` и `<device-transfer>` (проверено в `res/xml/data_extraction_rules.xml` внутри APK через `aapt2 dump xmltree`).
- `MoneyParser` — чистый Kotlin (`Long`, без `Float`/`Double`), покрывает S0 и T02.
- **Аудит Codex CLI (`gpt-6.3-astra`, `--effort high`, `--sandbox read-only`, `--no-subagents`):**
  - T02 принят (дополнительно проверено 10 009 значений, граничные переполнения и `Long.MIN_VALUE`).
  - Найдены и исправлены:
    - P1: ошибка чтения `dao.observeAll()` больше не завершает `stateIn` — добавлены `EntriesLoadState` (`Loading`, `Loaded`, `ReadError`), `onStart`, `catch` и `onRetryReadClick()`.
    - P1: ввод не стирается при завершении предыдущего сохранения (`inputVersion` в `ProbeViewModel` + `enabled = !state.isSaving` у поля).
    - P2: `CancellationException` пробрасывается дальше и не превращается в `SaveFailed`.
    - P2: в `data_extraction_rules.xml` добавлены домены `device_*`.
    - P3: экран `ProbeScreen` переведён на общий `LazyColumn` (прокручивается при 200% и открытой клавиатуре), в `MoneyParser` добавлен `U+2009`, расширены тесты (`MoneyParserTest` и новый `ProbeViewModelTest`).

## 5. Ключевые файлы S0
- `AGENTS.md`, `STATUS.md`, `.gitignore`
- `gradle/libs.versions.toml`, `gradle/wrapper/gradle-wrapper.properties`, `settings.gradle.kts`, `build.gradle.kts`, `app/build.gradle.kts`
- `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/data_extraction_rules.xml`
- `app/src/main/java/com/the1shenov/sakuta/domain/MoneyParser.kt`
- `app/src/main/java/com/the1shenov/sakuta/data/{ProbeEntryEntity,ProbeEntryDao,SakutaDatabase}.kt`
- `app/schemas/com.the1shenov.sakuta.data.SakutaDatabase/1.json`
- `app/src/main/java/com/the1shenov/sakuta/{SakutaApp.kt,ui/MainActivity.kt,ui/ProbeViewModel.kt,ui/SakutaTheme.kt}`
- `app/src/test/java/com/the1shenov/sakuta/{domain/MoneyParserTest.kt,data/ProbeEntryDaoTest.kt,ui/ProbeViewModelTest.kt}`
- `app/src/androidTest/java/com/the1shenov/sakuta/data/ProbeEntryDaoAndroidTest.kt`

## 6. Команды и результаты
| Проверка | Среда | Код выхода | Успешно | Провалено | Пропущено |
|---|---|---:|---:|---:|---:|
| `./gradlew --version` | Linux VM | 0 | — | — | — |
| `./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest` | JVM / Robolectric (SDK 35) | 0 | 10 | 0 | 0 |
| `./gradlew :app:connectedDebugAndroidTest` | Эмулятор / Redmi | — | 0 | 0 | 1 (нет устройства/KVM) |

- Юнит-тесты (10/10): `MoneyParserTest` (4/4), `ProbeEntryDaoTest` (1/1 — запись `1700` тыйынов, чтение `Flow`, переоткрытие файловой БД SQLite), `ProbeViewModelTest` (5/5 — ошибка чтения и retry, ввод до первой эмиссии DAO, сохранение нового ввода во время записи, отмена корутины, ошибка записи с повтором).
- Lint (`:app:lintDebug`): 0 ошибок, 3 информационных предупреждения (`OldTargetApi`, `ObsoleteSdkInt` для `mipmap-anydpi-v26`, `MonochromeLauncherIcon`).

## 7. Артефакт APK
- **Путь:** `app/build/outputs/apk/debug/app-debug.apk` (14 МБ)
- **SHA-256:** `4de274dac605f1cd78273a5196073210c836e2a46926b3bcf722c51510d1f901`
- **apksigner verify:** `Verifies` (v2 scheme, 1 debug signer)
- **application-id:** `com.the1shenov.sakuta.debug`
- **version-code:** `1`
- **permissions:** только `com.the1shenov.sakuta.debug.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (`INTERNET` отсутствует).
- **CI (GitHub Actions):** добавлен `.github/workflows/android-debug.yml` (`ubuntu-latest`, `contents: read`, actions по SHA, без ключей подписи, публикация `sakuta-debug-apk` и `sakuta-reports` в Artifacts).
- **Дизайн-тема:** тёмная по умолчанию (`#000000` фон, `#FFFFFF` текст, `#D32F2F` акцент с контрастом 4,99:1, нейтральные серые карточки/подписи).

## 8. Блокеры и следующее действие
- **Блокер для полной приёмки S0:** на удалённой VM нет подключённого Redmi и нет `/dev/kvm`, поэтому установка APK, запуск и проверка перезапуска процесса на реальном телефоне не выполнены (статус: *пропущено*).
- **Ручная проверка на Redmi (офлайн, синтетика):**
  1. Скачать `sakuta-debug-apk` из GitHub Actions (или собрать локально) и установить `app-debug.apk` (`com.the1shenov.sakuta.debug`).
  2. Ввести `17,00` и нажать «Сохранить» → должна появиться одна запись `17,00 сом` (`1700 тыйынов · #1`).
  3. Принудительно остановить приложение в настройках Android (без очистки данных) и открыть снова → та же запись `17,00 сом` (`1700 тыйынов · #1`) на месте, дублей нет.
- **Следующее действие:** после публикации PR скачать debug APK на Redmi для проверки S0 и перейти к этапу **S1** (испытания XLS/XLSX и защищённого паролем контейнера на синтетике: T03, T06, T10).
