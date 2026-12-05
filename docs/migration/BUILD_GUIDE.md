# Сборка и проверка Android

Соберите ядро из ветки `migration/core-5.1-mvp` в репозитории владельца. Скопируйте AAR, установщик и один манифест SHA-256 из той же сборки. Android использует Gradle Wrapper 9.5.1, JDK 17 и SDK Platform 37.0. Укажите Android SDK через `ANDROID_HOME`.

```bash
mkdir -p app/libs
cp ../free-turn-proxy/dist/{freeturn.aar,install.sh,checksums.txt} app/libs/
bash gradlew -PfreeturnAar=local testDebugUnitTest lintDebug assembleDebug assembleRelease
```

Локальные AAR и установщик проверяются до компиляции. Сборка без `-PfreeturnAar=local` получает оба артефакта из зафиксированного релиза форка `v5.1.0-p1`. Для эмулятора замените архив на собственный AAR x86_64, обновите манифест той же пары файлов и добавьте `-PfreeturnEmulator=true`. Последняя опция предназначена для отдельной тестовой сборки.

```bash
adb install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
git push -u origin migration/android-core-5.1-mvp
gh pr create --base main --head migration/android-core-5.1-mvp
```

Debug имеет applicationId `com.freeturn.app.debug` и ставится рядом с существующей версией. Для проверки обновления поверх старой установки потребуется release APK с тем же сертификатом подписи и большим versionCode. Проверьте APK по ABI, applicationId, versionCode, minSdk и подписи. Версию ядра проверьте в экране «О приложении».

В разрешённом тестовом окружении добавьте профиль с тестовым сервером версии 5.1.0-p1. Для WorkSpace используйте встречу с гостевым доступом. Для обычного VK Calls войдите в собственный тестовый аккаунт через экран авторизации. На контролируемом endpoint сравните двусторонний payload. Отдельно проверьте VPN, SOCKS5, DNS, смену сети, остановку и обновление со старого профиля. При запросе CAPTCHA приложение прерывает попытку с сообщением о необходимой проверке.
