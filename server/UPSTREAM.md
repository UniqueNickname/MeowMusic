# Импорт и обновление Navidrome

[Navidrome v0.66.0](https://github.com/navidrome/navidrome/releases/tag/v0.66.0) импортирован в `server/navidrome/` через Git subtree с `--squash`. Закреплены коммит `759695ae53a36c004b48eb7ba3ddc2b87765c092` и дерево `d0f985d9b60e0fb8e4ba0fd87f9bb57ca7d83451`. Достаточно обычного клона MeowMusic. Подмодули и отдельный checkout Navidrome для сборки не нужны.

Значения `VERSION`, `REV`, `TREE` и SHA-256 дистрибутивов находятся в [build.py](build.py). Git хранит в subtree снимок исходников без полной истории upstream. SHA дерева позволяет сверить каждый файл и его режим даже в неглубоком клоне CI. Служебный коммит с `git-subtree-dir` и `git-subtree-split` связывает снимок с ревизией upstream. **Объединяйте PR с импортом или обновлением через merge commit**, чтобы сохранить эту связь. При squash всего PR или rebase с удалением merge-коммитов она может потеряться.

## Как подключается код MeowMusic

[go.work](go.work) объединяет исходный модуль Navidrome и [модуль MeowMusic](meowmusic/go.mod). Сборка сверяет дерево `HEAD:server/navidrome` с закреплённым, проверяет отсутствие правок отслеживаемых файлов и экспортирует только индекс Git этой директории во временный каталог. Туда же копируются рабочие файлы MeowMusic и `go.work`. [Патч подключения](meowmusic/mount.patch) добавляет импорт и вызов `meowmusic.Mount` в `cmd/root.go` временной копии. Ошибка применения прерывает сборку. Собранный сервер имеет суффикс версии `-meowmusic`.

Собственные пакеты размещайте в `server/meowmusic/`. Регистрируйте обработчики в [router.go](meowmusic/router.go) и описывайте публичный контракт в [OpenAPI](../contracts/meowmusic.yaml). Зависимости от Navidrome передавайте через узкие интерфейсы в точке подключения. Используйте существующий HTTP-сервер и контекст запроса. Для фоновых задач используйте контекст и группу завершения `runNavidrome`, если такая интеграция потребуется. В текущей сборке единственный публичный маршрут расширения — проверка доступности без пользовательских данных. `MountRouter` сам по себе не авторизует запросы. Обработчикам данных потребуется проверка сессии и прав на библиотеку.

## Обновление

Выполняйте команды из корня полного клона MeowMusic в Bash на отдельной ветке с чистым рабочим деревом. Для первого обновления в новом клоне добавьте remote командой `git remote add navidrome https://github.com/navidrome/navidrome.git`. Если remote существует, проверьте `git remote get-url navidrome`.

Передайте в `TAG` выбранный тег релиза и в `EXPECTED` его проверенный полный SHA коммита. Ветка обновления должна содержать предыдущий импорт. Команда `subtree merge` с явно проверенным коммитом исключает повторное разрешение тега между проверкой и импортом.

```bash
set -eu
: "${TAG:?Set the release tag}" "${EXPECTED:?Set the full release commit SHA}"
test -z "$(git status --porcelain)"
git switch -c "build/navidrome-$TAG"
git fetch --no-tags navidrome "refs/tags/$TAG"
rev=$(git rev-parse 'FETCH_HEAD^{commit}')
test "$rev" = "$EXPECTED"
tree=$(git rev-parse "$rev^{tree}")
git subtree merge --prefix=server/navidrome --squash \
  -m "build(server): update Navidrome to $TAG" "$rev"
test "$(git rev-parse HEAD:server/navidrome)" = "$tree"
printf 'REV=%s\nTREE=%s\n' "$rev" "$tree"
```

Обновите закреплённые значения в `build.py` и в начале этого документа. Для каждого архива используйте контрольную сумму из нового релиза. Сверьте версии Go, Node.js, параметры Makefile и требования к CGO с настройками сборки и CI. Проверьте изменения миграций, сканера и порядка регистрации маршрутов. Если точка подключения изменилась, адаптируйте патч и модуль MeowMusic вне subtree.

```bash
python3 server/build.py --check-upstream
(cd server/meowmusic && GOWORK=off go test -race ./...)
python3 server/build.py --release
python3 -m unittest discover -s server -v
python3 server/build.py --source
MEOWMUSIC_TEST_INTEGRATED=1 python3 -m unittest discover -s server -v
```

Зафиксируйте обновление параметров сборки и адаптера отдельным коммитом. Проверьте GitHub Actions для обеих архитектур Linux. Перед обновлением рабочей установки испытайте миграции на копии данных. Для отката восстановите совместимую резервную копию вместе с прежним бинарником.

При распространении производной сборки сохраняйте [лицензию Navidrome](navidrome/LICENSE), уведомления, соответствующие исходники, патч и инструкции сборки.
