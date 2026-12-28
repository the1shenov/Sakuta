# Выпуск личного Release APK — Sakuta

> **Важно:** резервная копия ключа подписи защищает только возможность обновлять приложение поверх. **Она НЕ заменяет резервную копию финансовой базы данных.**

## 1. Идентичность пакета

- **Личный Release:** `applicationId = com.the1shenov.sakuta`, `debuggable = false`, имя в лаунчере `Sakuta`.
- **Debug для разработки:** `applicationId = com.the1shenov.sakuta.debug`, `debuggable = true`, имя в лаунчере `Sakuta Debug`. Ставится рядом, данные между Debug и Release не переносятся автоматически.
- **Единый источник версии:** `version.properties` (`VERSION_NAME`, `VERSION_CODE`).
- **Постоянный сертификат:** alias из `signing/release-key-alias.txt` (`sakuta-release`), ожидаемый публичный SHA-256 из `signing/expected-release-cert-sha256.txt`:
  `ed9027c8e37e49120080236a0e0bef35405381d1c7f9d2407d507f36c07be15d`

## 2. Одна команда штатного выпуска (после merge в `main`)

Перед выпуском обнови `VERSION_NAME` и увеличь `VERSION_CODE` в `version.properties` в PR и влей PR в `main`. Затем запусти выпуск:

```sh
gh workflow run android-release.yml -R the1shenov/Sakuta --ref main
```

Опционально можно закрепить точный SHA коммита:

```sh
gh workflow run android-release.yml -R the1shenov/Sakuta --ref main -f expected_sha=<40-char-sha>
```

Workflow состоит из двух изолированных job:
1. `build-unsigned-release` (без секретов): проверяет `refs/heads/main`, прогоняет unit-тесты, lint, `:app:assembleRelease`, выравнивает APK (`zipalign`) и проверяет манифест.
2. `sign-and-verify-release` (окружение `sakuta-release`, без Gradle): подписывает проверенный артефакт через `apksigner`, сверяет `apksigner verify --verbose --print-certs` с `signing/expected-release-cert-sha256.txt`, проверяет `applicationId`, `debuggable=false`, `versionCode`, `versionName` и отсутствие `INTERNET`, выгружает артефакт `sakuta-release-<version>-<code>` (открытый GitHub Release не создаётся).

Скачать проверенный выпуск в приватный локальный архив на телефоне:

```sh
gh run download <run-id> -R the1shenov/Sakuta -n sakuta-release-<version>-<code> -D /storage/emulated/0/Documents/SakutaReleases/<version>-<code>
```

## 3. Однократная настройка окружения и секретов

Окружение `sakuta-release` уже настроено на политику веток **только `main`**. Если потребуется пересоздать секреты из своей резервной копии ключа (без вывода пароля в консоль и логи):

```sh
# Секреты передаются строго через stdin в защищённое окружение sakuta-release:
base64 -w0 /path/to/sakuta-release.p12 | gh secret set SAKUTA_KEYSTORE_B64 --env sakuta-release -R the1shenov/Sakuta
gh secret set SAKUTA_STORE_PASSWORD --env sakuta-release -R the1shenov/Sakuta < /path/to/pass_file
gh secret set SAKUTA_KEY_PASSWORD --env sakuta-release -R the1shenov/Sakuta < /path/to/pass_file
```

Никогда не загружай ключ подписи в обычные repository-level secrets и не коммить `.p12`/`.jks`/пароли в Git.

## 4. Локальная подпись (до merge нового workflow или офлайн)

```sh
# 1. Проверь контрольную сумму и выравнивание неподписанного APK:
sha256sum -c sakuta-release-<ver>-<code>-unsigned.apk.sha256

# 2. Подпиши постоянным ключом (пароль через переменную окружения, не в аргументах!):
read -r -s -p "Keystore password: " SAKUTA_PW; echo
export SAKUTA_PW
apksigner sign \
  --ks /path/to/sakuta-release.p12 \
  --ks-type PKCS12 \
  --ks-key-alias sakuta-release \
  --ks-pass env:SAKUTA_PW \
  --key-pass env:SAKUTA_PW \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out sakuta-release-<ver>-<code>.apk \
  sakuta-release-<ver>-<code>-unsigned.apk
unset SAKUTA_PW
```

## 5. Проверка готового APK и восстановления ключа

Проверка APK:

```sh
apksigner verify --verbose --print-certs "$APK"
aapt2 dump badging "$APK" | grep -E "^(package:|application-label:|application-debuggable|uses-permission:)"
sha256sum "$APK"
```

Проверка резервной копии ключа (во временном каталоге):

```sh
read -r -s -p "Keystore password: " SAKUTA_PW; echo
export SAKUTA_PW
keytool -list -v -keystore /storage/emulated/0/Documents/SakutaKeyBackup/sakuta-release.p12 \
  -storetype PKCS12 -alias sakuta-release -storepass:env SAKUTA_PW | grep SHA256:
unset SAKUTA_PW
```

Отпечаток обязан совпасть с `signing/expected-release-cert-sha256.txt`.

## 6. Приватный архив и безопасный откат

- Храни каждый установленный `sakuta-release-<version>-<code>.apk`, его `.sha256` и `.meta.txt`/`.commit.txt` в приватной папке `/storage/emulated/0/Documents/SakutaReleases/` (вне временных артефактов Actions и вне Git).
- **Безопасный откат:** Android запрещает downgrade с сохранением данных. Если в версии `N` найден дефект, исправь код (или сделай `git revert`), увеличь `VERSION_CODE` до `N+1` и `PATCH` в `version.properties`, собери и подпиши тем же ключом новую сборку и установи поверх без удаления приложения.
