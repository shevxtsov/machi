# Machi

Личное приложение для Android Auto: стилизованная 3D-диорама квартала Осаки (Filament)
и карточки с данными машины и погодой. Ставится вручную, в Google Play не публикуется.

Полная постановка — в файле
[`Android Auto 3D-квартал, погода и данные машины — постановка для Claude Code.md`](./Android%20Auto%203D-квартал,%20погода%20и%20данные%20машины%20—%20постановка%20для%20Claude%20Code.md).
Допущения и открытые вопросы — в [`OPEN_QUESTIONS.md`](./OPEN_QUESTIONS.md).

## Статус

| Этап | Состояние |
| --- | --- |
| M1 · Каркас Android Auto | код готов, тесты зелёные, превью на телефоне проверено; ждёт проверки в DHU |
| M2 · Данные машины и погода | код готов, тесты зелёные, погода и кэш проверены на эмуляторе; ждёт проверки в DHU |
| M3 · Сцена Осаки | — |
| M4 · Погода меняет сцену | — |
| M5 · Живой режим на стоянке | — |
| M6 · Несколько городов | — |

## Стек

Kotlin 2.4.21 (встроенный в AGP), AGP 9.5.3, Gradle 9.6.0, Car App Library 1.7.0
(категория WEATHER, `MapWithContentTemplate`), Filament 1.81.0 (OpenGL ES), Jetpack Compose.
`minSdk 29`, `targetSdk 37`, `compileSdk 37.1`.

## Сборка

Нужен JDK 17+. Подойдёт JDK из Android Studio:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:assembleDebug        # APK: app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest    # unit-тесты (JVM + Robolectric)
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Проверка в DHU

1. DHU: `sdkmanager "extras;google;auto"` (уже установлен в `~/Library/Android/sdk/extras/google/auto`).
2. На телефоне: настройки Android Auto → 10 раз нажать «Версия» → меню разработчика:
   включить **Unknown sources** и запустить **Start head unit server**.
3. Запустить DHU с нужным разрешением:

```bash
tools/dhu/run_dhu.sh 1280x720     # также 800x480, 1920x1080, wide
```

Команды в консоли DHU: `speed 13.4` (м/с), `fuel 65`, `range 420`, `lowfuel on`,
`odometer 23517`, `day` / `night`, `restrict all` / `restrict none`.

Что проверить на M2:

1. Первый запуск: экран «Нужен доступ…» → «Разрешить на телефоне» (на стоянке) → выдать
   разрешения на телефоне.
2. Карточки меняются от `speed`, `fuel`, `range`, `odometer`; `lowfuel on` красит иконку топлива.
3. Настройки → Диагностика: статусы полей, их возраст, Car API, движение, нагрев, погода.
4. 30 минут работы без ошибок лимита шаблонов (их видно в логе DHU и в logcat хоста).
5. Без сети: карточка погоды показывает кэш, а если ему больше часа — «−7° · 2 ч назад».

## Тестовая сцена

Пока нет настоящей модели, сцены собираются скриптом из простых блоков с теми же именами
материалов и узлов, что и в Blender-пайплайне:

```bash
python3 tools/scene/make_test_scene.py cube app/src/main/assets/debug/test_cube.glb
```

## Структура

```
app/src/main/java/app/machi/
  car/            MachiCarAppService, MachiSession, MainScreen, PermissionScreen,
                  SettingsScreen, DiagnosticsScreen, CardsTemplateBuilder, CardFormatter,
                  Cards (набор карточек, троттлинг), CarSurfaceHost
  data/car/       CarDataRepository, CarSnapshot, MotionDetector
  data/weather/   WeatherRepository, OpenMeteoApi, WeatherCache, WeatherSchedule, WmoCode
  data/location/  LocationProvider, weatherLocations
  data/diagnostics/ DiagnosticsStore, thermal status
  settings/       SettingsRepository (DataStore)
  render/         SceneRenderer (Filament), CameraRig, FrameScheduler, Colors
  phone/          MainActivity, PreviewScreen, ScenePreview, SettingsScreen,
                  DiagnosticsScreen, AboutScreen (Compose)
tools/
  scene/    генератор тестовых .glb
  dhu/      конфиги DHU и скрипт запуска
```

## Атрибуция

Weather data by [Open-Meteo.com](https://open-meteo.com/) (CC BY 4.0) — ссылка есть на экране
«О приложении» в телефоне.
