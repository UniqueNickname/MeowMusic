# MeowMusic для Android

Клиент основан на [AETHER](https://github.com/GHOSTxASR/AETHER), ветка main,
ревизия `5294b7e55a9c2df32bde2f5a671a8cff11730401`. Импорт выполнен через
Git subtree с `--squash`. Сохраняются [лицензия](LICENSE) и notices upstream.
При обновлении из корня репозитория используйте
`git subtree pull --prefix=clients/android https://github.com/GHOSTxASR/AETHER main --squash`.
После слияния проверьте, что upstream не вернул свои сервисы и обновления.

## Сборка

В каталоге `clients/android` с JDK 17+ и настроенным ANDROID_HOME нужны
Android SDK Platform 37.0, Build Tools 36.0.0, NDK 28.2.13676358 и CMake 3.22.1.
Для телефона arm64 под Windows выполните

```powershell
.\gradlew.bat :sources:meowmusic:test :app:assembleDebug -Pandroid.injected.build.abi=arm64-v8a
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Идентификатор debug-приложения — `app.meowmusic.debug`. Минимальная версия Android — 10.

## Подключение

На приветственном экране или в Settings выберите MeowMusic → Sign in.
Введите HTTPS-адрес с базовым путём Navidrome, имя пользователя и пароль.
Путь `/meowmusic/v1` добавляется автоматически. Для теста на USB с локальным
сервером на порту 4533 выполните `adb reverse tcp:4533 tcp:4533` и укажите
`http://127.0.0.1:4533`. HTTP разрешён только на loopback.

В Discover введите часть названия и подтвердите поиск. Откройте исполнителя,
альбом и трек. Проверьте обложку, паузу, перемотку и управление из уведомления.
У записей без доступного файла отображается Unavailable.

Модуль `:sources:meowmusic` реализует MusicSource по [контракту](../../contracts/meowmusic.yaml).
Ключ MediaId имеет вид `meowmusic:<uuid>`, запросы содержат только UUID.
Токен хранится с защитой Android Keystore. При истечении сессии войдите повторно
через Settings. Выход удаляет сессию на устройстве. Серверный отзыв сессии,
рекомендации, радио, Connect и синхронизация пользовательских данных в API v1
отсутствуют. Группы релизов не имеют отдельного экрана.
Локальная библиотека, история, очередь и кэш общие для установки и сохраняются
после выхода. Не используйте одну установку для разных пользователей.
