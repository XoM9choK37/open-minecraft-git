# Мод OMG

Этот мод делает то же самое, что Python-программа OMG, только команды выполняются в мире.

Нужны Minecraft 1.21.1, NeoForge, WorldEdit и доработанный Activity Logger из этого репозитория. Общая инструкция: [../README.md](../README.md).

## Установка

Соберите мод, если jar ещё нет:

```powershell
cd omg-mod
.\gradlew.bat build
```

Положите в `mods` два файла:

```text
activity-logger-fixed/dist/activitylog-1.1.9-neoforge-1.21.1.jar
omg-mod/dist/omg-0.1.0-neoforge-1.21.1.jar
```

Оригинальный Activity Logger с CurseForge рядом оставлять нельзя. Нужна именно доработанная копия из этого репозитория.

## Как начать

1. Запустите Minecraft.
2. Откройте мир.
3. Выдайте себе права оператора.
4. Выполните `/omg init`, если репозитория в мире ещё нет.
5. Постройте что-нибудь и выполните `/omg status`.
6. Сохраните изменения: `/omg commit wool wall`.

## Команды

Все команды требуют права оператора.

| Команда | Что делает |
| --- | --- |
| `/omg init` | Создаёт `.omg` в текущем мире |
| `/omg status` | Показывает ветку и незакоммиченные блоки |
| `/omg log` | Показывает коммиты |
| `/omg commit <текст>` | Сохраняет текущие изменения |
| `/omg branch` | Показывает ветки |
| `/omg branch <имя>` | Создаёт ветку и оставляет вас на текущей |
| `/omg switch <имя>` | Переключает мир на другую ветку |
| `/omg merge <имя>` | Вливает указанную ветку в текущую |
| `/omg rebase <имя>` | Переносит текущую ветку на другую |
| `/omg restore <hash>` | Возвращает коммит по хешу из `/omg log` |
| `/omg compact` | Убирает пустые изменения |

Пример:

```text
/omg init
/omg commit wool wall
/omg branch tower
/omg switch tower
/omg commit tower base
/omg switch main
/omg merge tower
```

`/omg switch`, `/omg merge`, `/omg rebase` и `/omg restore` сразу меняют блоки в мире.

## Схемы

После коммита схема появляется в папке мира `.omg/schematics` и в схемах WorldEdit, в каталоге `omg_<мир>`.

```text
//schem load omg_<мир>/<ветка>_<текст>_at_<x>_<y>_<z>_<hash>
//paste -a
```

## Ограничения

- `/omg init` пока не проверяет мир так же строго, как Python.
- `/omg restore` принимает только хеш коммита.
- Блоки ставятся в обычный мир, без отдельной поддержки Незера и Энда.
- Если merge или rebase упирается в конфликт, мир не меняется.
- Обмена коммитами с другим компьютером пока нет.
