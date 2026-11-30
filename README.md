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
| M3 · Сцена Осаки | код готов, тесты зелёные, превью и пять фаз суток проверены на эмуляторе; ждёт проверки в DHU |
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
./gradlew :app:assembleRelease      # release + lint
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

Что проверить на M3:

1. Сцена квартала появляется не позже чем через 3 с после открытия (в превью на телефоне —
   «первый кадр N мс»), квартал целиком виден в области, не закрытой карточками, при всех трёх
   разрешениях.
2. На телефоне (debug-сборка): вкладка «Превью» → фаза «Ночь», «Рассвет», «День», «Золотой час»,
   «Сумерки». Переопределение действует и в Android Auto: картинка в DHU должна совпасть с превью.
3. `day` / `night` в консоли DHU: днём тёмная тема хоста даёт −1 EV и более тёмный фон.
4. В простое кадры не рисуются (logcat `SceneRenderer: frame #…` молчит).

## Сцена и города

Город — папка `app/src/main/assets/cities/<id>/` с `city.json`, `scene.glb`, `preview.png`,
`LICENSES.md`. `CityRegistry` находит папки сам; папки с `_` в начале — служебные
(`_shared/ibl` — наборы IBL, `_template` — шаблон нового города). Код не знает город по имени.

`city.json`: названия, заголовок сцены для панели карточек, координаты (для режима «погода в
городе сцены»), камера и пять пресетов времени суток (`NIGHT`, `DAWN`, `DAY`, `GOLDEN`, `DUSK`):
солнце (азимут, высота, цвет, сила в люксах), набор IBL и его сила, цвет фона, экспозиция,
цветокоррекция, подсветка, bloom, тени, поправка для тёмной темы. Числа подобраны на глаз в превью.

### Тестовый квартал

Пока нет настоящей модели, сцены собираются скриптом из простых блоков с теми же именами
материалов и узлов, что и в Blender-пайплайне:

```bash
python3 tools/scene/make_test_scene.py quarter app/src/main/assets/cities/osaka/scene.glb
python3 tools/scene/make_test_scene.py cube /tmp/test_cube.glb     # сцена M1
```

Квартал 200 × 200 м на подставке: проспект и поперечная улица с разметкой, торговая улица с
фонарями-тэтин и вывесками, дома с двускатными крышами, высотки, площадь со смотровой башней,
канал с мостом, сакура, святилище с тории, столбы с проводами, торговые автоматы, велосипеды.
45 тыс. треугольников (снег — 3,2 тыс.), 64 отрисовки, 15 материалов, 4,1 МБ; AO запечён в цвета вершин.
Снежные узлы `SNOW_ROOF_*` / `SNOW_GROUND_*` и коробка `FX_PRECIP_VOLUME` в M3 в сцену не добавляются.

### Скрипты Blender

```bash
BLENDER=/Applications/Blender.app/Contents/MacOS/Blender
# проверка имён, снежных слоёв и бюджетов (код выхода 1 при ошибке)
$BLENDER -b scene.blend -P tools/blender/validate_scene.py
$BLENDER -b -P tools/blender/validate_scene.py -- --gltf app/src/main/assets/cities/osaka/scene.glb
# снежные слои: крыши M_Roof* (нормаль вверх) + пятна на земле и дорогах
$BLENDER -b scene.blend -P tools/blender/snow_caps.py -- --replace --save
$BLENDER -b -P tools/blender/snow_caps.py -- --gltf in.glb --replace --export out.glb
```

Оба скрипта проверены в Blender 5.1.1 на тестовом квартале.

### IBL

`cities/_shared/ibl/{day_clear,day_overcast,night}_ibl.ktx` сделаны `cmgen` 1.81.0 из HDRI
Poly Haven (CC0). Как скачать утилиты и пересобрать наборы — `tools/filament/README.md`.

## Структура

```
app/src/main/java/app/machi/
  car/            MachiCarAppService, MachiSession, MainScreen, PermissionScreen,
                  SettingsScreen, DiagnosticsScreen, CardsTemplateBuilder, CardFormatter,
                  Cards (набор карточек, троттлинг), CarSurfaceHost
  city/           CityRegistry (assets/cities/*/city.json), CityManifest, City
  data/car/       CarDataRepository, CarSnapshot, MotionDetector
  data/weather/   WeatherRepository, OpenMeteoApi, WeatherCache, WeatherSchedule, WmoCode
  data/location/  LocationProvider, weatherLocations
  data/diagnostics/ DiagnosticsStore, thermal status
  scene/          DayPhase, TimeOfDay (фазы от восхода/заката), Lighting + LightingMixer
                  (смешивание пресетов), lightingFlow (когда пересчитывать)
  settings/       SettingsRepository, DebugOverrides (DataStore)
  render/         SceneRenderer (Filament), CameraRig, FrameScheduler, IblLibrary,
                  MaterialController, GlbMaterials, AgxInverse, Colors
  phone/          MainActivity, PreviewScreen, ScenePreview, SettingsScreen,
                  DiagnosticsScreen, AboutScreen (Compose)
app/src/main/assets/cities/
  _shared/ibl/    day_clear_ibl.ktx, day_overcast_ibl.ktx, night_ibl.ktx, LICENSES.md
  _template/      шаблон папки города
  osaka/          city.json, scene.glb, preview.png, LICENSES.md
tools/
  scene/          генератор тестовых .glb
  blender/        snow_caps.py, validate_scene.py
  filament/       README (утилиты 1.81.0 скачиваются в 1.81.0/bin, не в git)
  dhu/            конфиги DHU и скрипт запуска
```

## Атрибуция

Weather data by [Open-Meteo.com](https://open-meteo.com/) (CC BY 4.0) — ссылка есть на экране
«О приложении» в телефоне. HDRI для освещения — Poly Haven (CC0). Сводка — в [`LICENSES.md`](./LICENSES.md).
