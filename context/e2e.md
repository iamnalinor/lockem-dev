# Сквозные тесты на эмуляторе

Основа для сценариев: Python без сторонних библиотек, `unittest`, эмулятор в CI. Демона, Lockem и Android не подменяем.

| Где | Что |
| --- | --- |
| `e2e/run.py` | запуск, повторы, сбор логов при падении |
| `e2e/harness/scenario.py` | `Scenario`, от него наследуется каждый тест: установка, аккаунт, Device Owner, кнопки |
| `e2e/harness/device.py` | shell, приложения, фоновые программы, экран, перезагрузка |
| `e2e/harness/keys.py` | нажатия и запись того, что пришло из `/dev/input` |
| `e2e/harness/ui.py` | экраны: найти, нажать, дождаться |
| `e2e/harness/checks.py` | проверки по самому Android |
| `e2e/apps/` | тестовые приложения, отдельный модуль Gradle: в APK Lockem не попадают |
| `e2e/tools/keys.c` | виртуальная клавиатура на uinput |
| `e2e/tests/` | сценарии, по файлу `test_*.py` на тему. Сейчас там тесты самой основы |

## Новый сценарий

Положить файл `e2e/tests/test_<тема>.py`. Правка CI не нужна, он найдётся сам. Пример, который ждёт шагов 6 и 7 (`start_daemon` и настройка комбинации ещё не существуют):

```python
from harness import checks
from harness.checks import App, eventually
from harness.keys import VOLUME_DOWN, VOLUME_UP, click, hold, sequence
from harness.scenario import PLAIN, Scenario


class LightTest(Scenario):
    def test_combo_hides_the_app(self):
        self.install(PLAIN)
        self.addCleanup(self.device.shell, "pm", "enable", PLAIN)
        package = self.install_lockem()
        keys = self.plug_in_keys()  # до запуска демона
        daemon = start_daemon(self, package)  # запуск и настройка демона
        self.addCleanup(daemon.stop)
        eventually(checks.expect_one_process, self.device, daemon.command)
        daemon.wait_ready()  # демон читает клавиатуру до ввода комбинации
        checks.expect_app(self.device, PLAIN, App.VISIBLE)
        keys.play(sequence(click(VOLUME_UP), click(VOLUME_UP), hold(VOLUME_DOWN)))
        eventually(checks.expect_app, self.device, PLAIN, App.DISABLED)
        checks.expect_one_process(self.device, daemon.command)
        checks.expect_no_notifications(self.device, package)
```

Правила:

- Ждём состояния: `eventually(проверка, ...)`, `wait_until(...)`, `ui.wait_for(...)`. `sleep` в тестах не пишем, повторов упавшего теста нет.
- «Ничего не произошло» проверяем после события, которое точно случилось позже. Мгновенная проверка сразу после нажатия ничего не доказывает: Android мог не успеть.
- Всё, что сценарий меняет, возвращаем через `addCleanup`. `install`, `make_device_owner`, `make_admin`, `plug_in_keys` и `record` делают это сами. Спрятанное приложение верни до конца теста.
- Имя пакета Lockem бери из `self.install_lockem()`, в `e2e/` его не пиши.

## Действия

| Действие | Как |
| --- | --- |
| Установить | `self.install(PLAIN \| ACCOUNT \| ADMIN)`, `self.install_lockem()`; удаляются сами |
| Открыть | `self.device.open_app(package)` |
| Тестовое уведомление | `self.command(PLAIN, "notify")`, `"cancel"`. С Android 13 сначала `pm grant` |
| Аккаунт | `self.add_account()`, `self.command(ACCOUNT, "remove-account")` |
| Права | `self.make_admin()`, `self.make_device_owner()` |
| Спрятать как Device Owner | `self.command(ADMIN, "hide", package=PLAIN)`, `"show"` |
| Команда shell | `self.device.shell("pm", "list", "packages")`, ошибка команды роняет тест |
| Программа в фоне | `self.device.background("sleep", "100")`: `send`, `wait_for(регулярка)`, `close` |
| Экраны | `self.ui.tap("Next")`, `self.ui.tap(description="Back")`, `self.ui.wait_for(...)`, `self.ui.wait_gone(...)`. Текст сравнивается целиком |
| Перезагрузка | `self.device.reboot()`. Клавиатуру после неё подключить заново |
| Нажатия | `keys.play(...)` ждёт конца, `keys.start(...)` возвращается сразу, дальше `.wait()` |

Жесты: `click(key, ms=100)`, `hold(key, ms=800)`, `sequence(a, b, gap=200)`, `together(a, b)`, `nested(key, a, b)`. Это кортежи из `Step(когда, кнопка, нажата)`, нестандартный жест можно собрать руками. Кнопки: `VOLUME_UP`, `VOLUME_DOWN`, `POWER`.

## Проверки

Каждая смотрит один раз и при несовпадении бросает `AssertionError` с тем, что увидела.

| Проверка | Что спрашивает у Android |
| --- | --- |
| `expect_app(device, package, App.VISIBLE)` | `dumpsys package`. Состояния `VISIBLE`, `HIDDEN`, `DISABLED` и `HIDDEN \| DISABLED` (Root) не заменяют друг друга. Неустановленное приложение — всегда ошибка |
| `in_launcher(device, package)` | отдаст ли Android приложение лаунчеру |
| `expect_one_process(device, команда)`, `expect_no_process` | живой процесс ровно с этой командной строкой, ровно один. Зомби живым не считается. Перезапуск видно по `pid` |
| `expect_setting(device, "secure", имя, значение)` | `None` — настройки нет, `""` — пустая |
| `expect_no_notifications(device, package)`, `expect_notifications(..., count)` | показанные уведомления пакета |
| `accounts`, `device_owner`, `is_admin` | аккаунты, Device Owner, права администратора |
| `assert_same(жест, recorder.steps())` | те же кнопки в то же время |
| `key_is_down(device, кнопка)`, `key_down_devices(device, кнопка)`, `key_released(device, кнопка, device_id)` | состояние кнопки по `RecentQueue` из `dumpsys input`; отпускание требует явного `UP` или `DeviceResetEvent` того же устройства |

`recorder = self.record(keys)` читает устройство системной программой `getevent`. Пока демон держит устройство через `EVIOCGRAB`, `getevent` ничего не получает: это правильное поведение ядра.

## Запуск

Только в CI: `run.py` отказывается работать вне GitHub Actions и не с эмулятором. В PR идёт на Android 11 и 17 вместе с остальным. Вручную на любой ветке:

```bash
gh workflow run ci.yml --ref <ветка> -f full_matrix=false
```

20 раз подряд, до первого падения, на каждом из двух эмуляторов:

```bash
gh workflow run ci.yml --ref <ветка> -f full_matrix=false -f e2e_repeat=20
```

При падении в артефакте `e2e-<версия>-default` лежит папка `run-NN/<имя теста>/`: снимок экрана, logcat, состояние экранов, устройства ввода и процессы на момент падения, до уборки.

## Кнопки и время

Весь жест уходит на эмулятор одной строкой, и время отсчитывает программа внутри него, поэтому задержки adb на нажатия не влияют. Распознаватель делит промежутки на 80, 300 и 500 мс. Занятый эмулятор изредка опаздывает: когда включался экран, одно нажатие питания в 100 мс вышло 185 мс. Такое нажатие остаётся тем же `click`, поэтому `play` его принимает. Если из-за опоздания получился другой жест (например, `hold` вместо `click`) или промежуток ушёл больше чем на 300 мс, `play` бросает `BadTiming`: это сбой стенда, а не Lockem. Само время сверяет `assert_same`, по умолчанию с допуском 40 мс.

## На чём легко обжечься

- **Клавиатура подключается до демона.** Если демон читает список `/dev/input` один раз при старте, новое устройство он не увидит.
- **Клавиатура живёт, пока живо подключение adb.** Выключение отладки или перезагрузка её отключает.
- **`adb reboot` теряет последние изменения.** Android записывает, какие приложения отключены, не сразу. При резком обрыве приложение, отключённое несколько секунд назад, снова включено. `device.reboot()` перезагружает штатно, как кнопка в меню.
- **`uiautomator` на время чтения экрана отключает службы Accessibility.** Пока проверяешь службу Lockem, экран через `ui` не читай.
- **После отказа назначить Device Owner** права администратора снимаются с задержкой: перед второй попыткой дождись `not is_admin(...)`.
- **Двойное питание открывает камеру,** если между нажатиями меньше 300 мс: паузу даёт `shift(click(POWER), 500)`. Питание с громкостью вниз делает снимок экрана, и так далее: кнопки видит и сам Android.
