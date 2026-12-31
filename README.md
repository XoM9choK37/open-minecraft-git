# Open Minecraft Git

OMG сохраняет постройки мира Minecraft как коммиты. Программа смотрит текстовые логи и по ним понимает, какие блоки изменились. Файлы региона мира она не открывает.

Сейчас есть две рабочие части:

- Python-программа: коммиты и ветки создаются в терминале, а переключение веток и откат делаются в игре.
- Мод для NeoForge: те же действия выполняются командами `/omg` прямо в мире.

Обе части рассчитаны на Minecraft 1.21.1.

История изменений лежит в [CHANGELOG.md](CHANGELOG.md). Что можно делать дальше, описано в [ROADMAP.md](ROADMAP.md).

## Что нужно поставить

- Minecraft 1.21.1
- NeoForge 21.1.250
- WorldEdit 7.3.8
- доработанный Activity Logger из этого репозитория
- Python 3.11 или новее, если пользуетесь программой
- Java 21, если собираете моды из исходников

Оригинальный Activity Logger: [CurseForge, версия 1.1.0 для NeoForge 1.21.1](https://www.curseforge.com/minecraft/mc-mods/activity-logger).

Оригинальный мод для OMG недостаточен. В репозитории лежит его доработанная копия: сначала был скачан открытый `1.1.0`, затем логгер правили, пока он не начал писать всё, что нужно для коммитов. Готовый файл этой копии:

```text
activity-logger-fixed/dist/activitylog-1.1.9-neoforge-1.21.1.jar
```

Число `1.1.9` в имени файла — внутренняя пометка этой доработки, а не новая официальная версия с CurseForge. Подробности: [activity-logger-fixed/README.md](activity-logger-fixed/README.md).

## Как это работает

У каждого мира свой репозиторий в папке `.omg`.

1. Доработанный логгер пишет `activity_logs` внутри мира.
2. OMG читает новые строки и запоминает текущие изменения.
3. Коммит сохраняет только эту постройку и её схему.
4. Откат возвращает в мир полное состояние выбранного коммита.

Незакоммиченные блоки остаются на месте, если откат эти координаты не трогает.

## Логгер

Закройте Minecraft. Уберите из `mods` оригинальный Activity Logger и положите туда файл из `activity-logger-fixed/dist`.

Оригинальный и доработанный jar одновременно держать нельзя: у них одно и то же имя мода.

## Python-программа

### Установка

Откройте терминал в корне этого репозитория и создайте виртуальное окружение:

```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -e .
```

После этого в том же терминале должна работать команда `omg`. Проверка:

```powershell
omg --version
```

Окружение нужно включать заново в каждом новом терминале:

```powershell
.\.venv\Scripts\Activate.ps1
```

Если PowerShell не даёт выполнить `Activate.ps1`, можно вызывать программы из окружения напрямую:

```powershell
.\.venv\Scripts\python.exe -m pip install -e .
.\.venv\Scripts\omg.exe --version
```

### Путь к Minecraft

Один раз укажите папку установки Minecraft:

```powershell
omg config minecraft_dir "$env:APPDATA\.minecraft"
```

Если игра стоит в другом месте, подставьте свой путь. Настройка хранится в `%APPDATA%\omg\config.json`.

### Первый запуск в мире

Зайдите в папку мира и создайте репозиторий:

```powershell
cd "$env:APPDATA\.minecraft\saves\<мир>"
omg init
```

`omg init` проверяет, что это действительно мир из указанной установки Minecraft и что рядом есть WorldEdit.

Дальше все команды Python выполняются из папки этого мира.

### Обычная работа

Постройте что-нибудь в мире, затем в терминале:

```powershell
omg status
omg commit -m "wool wall"
omg log
omg branch tower
```

`omg commit` сохраняет текущие изменения. `omg branch tower` создаёт ветку и оставляет вас на текущей.

После коммита или создания ветки зайдите в мир и выполните `/reload`. Затем можно переключаться и сливать ветки:

```text
/reload
/function omg:switch_tower
/function omg:switch_main
/function omg:merge_tower
/function omg:rebase_main
```

Вернуть конкретный коммит:

```text
/function omg:main_wool_wall_<hash>
```

Хеш печатает `omg log` и `omg load`.

Схему коммита можно вставить через WorldEdit:

```text
//schem load omg_<мир>/main_wool_wall_at_<x>_<y>_<z>_<hash>
//paste -a
```

### Когда нужен `/reload`

Python записывает функции датапака на диск. Игра видит новые функции только после `/reload`.

`/reload` нужен:

- после `omg commit`
- после `omg branch`
- после `omg sync`
- после merge или rebase в игре, если ветка сдвинулась

После одного только переключения ветки повторный `/reload` не нужен.

### Остальные команды

```powershell
omg log
omg load
omg sync
omg ingest
omg compact
omg watch
omg repl
```

`omg watch` читает логи, пока вы не нажмёте Ctrl+C. `omg repl` открывает те же команды внутри одного сеанса.

## Мод

Мод удобнее, если не хочется держать терминал рядом с игрой. Коммит, ветка, переключение, merge, rebase и откат делаются командами `/omg`.

### Сборка

Если готового jar ещё нет:

```powershell
cd omg-mod
.\gradlew.bat build
```

Готовый файл:

```text
omg-mod/dist/omg-0.1.0-neoforge-1.21.1.jar
```

### Установка

В `mods` должны лежать два файла:

```text
activitylog-1.1.9-neoforge-1.21.1.jar
omg-0.1.0-neoforge-1.21.1.jar
```

Запустите игру, откройте мир и выдайте себе права оператора.

### Команды

```text
/omg init
/omg status
/omg commit wool wall
/omg branch tower
/omg switch tower
/omg merge tower
/omg rebase main
/omg restore <hash>
/omg log
```

`/omg init` нужен один раз, если в мире ещё нет `.omg`. После этого можно строить, смотреть `/omg status` и сохранять `/omg commit <текст>`.

Переключение, merge, rebase и restore мод выполняет сразу. `/reload` для этих команд не нужен.

Подробнее: [omg-mod/README.md](omg-mod/README.md).

## Что программа умеет учитывать

- постановку и слом блока руками
- `/fill`, `/setblock`, `/clone`, `/place`
- основные команды WorldEdit: выделение, `//set`, `//replace`, копирование, вставка, цилиндр, сфера, пирамида
- кисти WorldEdit, если доработанный логгер записал клик

Схему лучше вставлять через `//paste -a`.

## Чего пока нет

- обмена коммитами между компьютерами
- нормального разбора конфликта: если две ветки изменили один блок по-разному, мир не меняется
- rebase ветки, в которой уже есть merge
- автотестов мода
- полной проверки мира при `/omg init`

Python после коммита всё ещё требует `/reload`. Мод ставит блоки сам и этой команды не требует.

## Проверка

Тесты Python, из корня репозитория и с включённым окружением:

```powershell
python -m unittest tests.test_omg
```

Сборка мода:

```powershell
cd omg-mod
.\gradlew.bat build
```
