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
| M4 · Погода меняет сцену | код готов, 161 тест зелёный, все строки «Погода → сцена» проверены в превью на эмуляторе; ждёт проверки в DHU |
| M5 · Живой режим на стоянке | код готов, 214 тестов зелёные; на эмуляторе через отладку проверены 30/20 fps, выход в статику, нагрев, настройка, 10-минутная пауза, дождь, снег, листва; ждёт проверки в DHU и теста на прогрев на телефоне |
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
2. На телефоне (debug-сборка): вкладка «Отладка» → «Время суток»: «Ночь», «Рассвет», «День», «Золотой час»,
   «Сумерки». Переопределение действует и в Android Auto: картинка в DHU должна совпасть с превью.
3. `day` / `night` в консоли DHU: днём тёмная тема хоста даёт −1 EV и более тёмный фон.
4. В простое кадры не рисуются (logcat `SceneRenderer: frame #…` молчит).

Что проверить на M4:

1. На телефоне (debug-сборка): вкладка «Отладка» → «Прогнать все состояния». Каждая строка
   таблицы «Погода → сцена» держится 3 с, подпись шага — поверх картинки. Та же картинка должна
   идти и в DHU: прогон живёт в общем для телефона и Android Auto процессе.
2. Переопределения (код WMO, температура, облачность, дата, фаза) сохраняются и действуют в DHU.
   Ручная проверка гистерезиса: температура 0 °C → снег на крышах; +0,5…+2,5 °C → снег лежит;
   «+1 ч» три раза → снега нет.
3. `day` / `night` в консоли DHU вместе со снегом, дождём и туманом: фон и туман одного цвета.
4. Каждая смена состояния — ровно один кадр (`SceneRenderer: frame #…`), в простое — ни одного.

Что проверить на M5 (живой режим на стоянке):

1. Настройки → Диагностика, строка «Состояние»: движение, как хост шлёт скорость («при изменении» /
   «поток»), почему анимации нет («едем», «нет данных о скорости», «выключена в настройках»,
   «телефон нагрелся», …) и уровень нагрева. В строке «Скорость» — возраст значения `raw`.
2. `speed 0` → через 5 с анимация: идёт дождь или снег (если в погоде осадки), качаются деревья. В logcat
   раз в секунду: `SceneRenderer: animated: 30.0 fps (target 30), CPU avg … ms`.
3. `speed 10` → в тот же момент статика: `SceneRenderer: live: ON_DEMAND (MOVING)` и ровно один `frame #…`,
   дальше ни одного кадра.
4. Без данных о скорости (DHU без `speed = true` в `[sensors]`, или до первой команды `speed`) анимации нет:
   «нет данных о скорости».
5. Переопределения на телефоне (вкладка «Отладка» → «Движение», «Нагрев») действуют и в DHU:
   `WARM` → 20 fps, `HOT` и `BATTERY` → только статика.
6. Через 10 минут анимации — пауза («10 минут анимации — пауза…»); `speed 10`, затем `speed 0` — снова
   анимация через 5 с. Смена погоды тоже снимает паузу.

**Тест на прогрев (на телефоне, 30 минут).** Телефон на зарядке, DHU или машина на стоянке
(`speed 0`), открыт экран Machi с анимацией. В начале и в конце:

```bash
adb shell dumpsys thermalservice | grep -iE "status|temperature"
adb shell dumpsys battery | grep temperature      # десятые доли °C
```

Пройден, если за 30 минут тепловой статус не выше `LIGHT` (1), а батарея нагрелась не больше чем на 5 °C.
Ход теста виден в debug-сборке на телефоне: вкладка «Диагностика» → «Лог нагрева» — раз в минуту
статус, запас (headroom), температура батареи, уровень и режим кадров (`car=ANIMATED/30`). Файл —
`/data/data/app.machi.debug/files/thermal_log.txt`
(`adb exec-out run-as app.machi.debug cat files/thermal_log.txt`).

Время кадра для приёмки (GPU ≤ 12 мс, CPU ≤ 4 мс) меряется на телефоне Android GPU Inspector или Perfetto;
CPU-время кадра видно и в logcat (`animated: … CPU avg/max`) и в оверлее «FPS и время кадра».

## Сцена и города

Город — папка `app/src/main/assets/cities/<id>/` с `city.json`, `scene.glb`, `preview.png`,
`LICENSES.md`. `CityRegistry` находит папки сам; папки с `_` в начале — служебные
(`_shared/ibl` — наборы IBL, `_template` — шаблон нового города). Код не знает город по имени.

`city.json`: названия, заголовок сцены для панели карточек, координаты (для режима «погода в
городе сцены»), камера и пять пресетов времени суток (`NIGHT`, `DAWN`, `DAY`, `GOLDEN`, `DUSK`):
солнце (азимут, высота, цвет, сила в люксах), набор IBL и его сила, цвет фона, экспозиция,
цветокоррекция, подсветка, bloom, тени, поправка для тёмной темы. Числа подобраны на глаз в превью.

Погода → сцена (M4) — тоже из `city.json`, все ключи необязательные (по умолчанию — значения
постановки): `foliage` (листва по сезонам, сакура, иней), `fog` (плотность дымки и тумана на метр,
`hazeMaxOpacity` / `fogMaxOpacity`), `thresholds` (`snowOnC`, `snowHeavyC`, `snowOffC`,
`snowOffHoldMin`, `wetHoldMin`, `hazeCloudPct`).

### Погода → сцена

`SceneStateMapper` — чистая функция (погода, история погоды, время, координаты, настройки города,
тёмная тема, отладка) → `SceneState`; `LightingMixer` превращает его вместе с пресетами в свет.
Сцена меняется только параметрами: `baseColorFactor` листвы и сакуры, мокрые `M_Ground*` /
`M_Road*` / `M_Roof*` (roughness × 0,4, не ниже 0,15; цвет × 0,8), изморозь на дорогах, рябь на
`M_Water*` в дождь, подсветка `M_Emissive_*`, туман Filament цвета фона, сила солнца и набор IBL
от облачности, тёмное небо в грозу. Снег — готовые узлы `SNOW_ROOF_*` (≤ 0 °C) и `SNOW_GROUND_*`
(снегопад или ≤ −5 °C) добавляются в `Scene` или убираются из неё.

Правила с памятью — `WeatherHistory`: снег уходит только после трёх часов подряд при ≥ +2 °C без
снегопада (около нуля не мигает), «мокро» держится 30 мин после дождя. История хранится в
DataStore и переживает перезапуск; отладка ведёт свою, отдельную историю.

### Живой режим на стоянке (M5)

`MotionDetector` → `AnimationPolicy` → `FrameScheduler` (всё чистое, с unit-тестами), `ThermalGovernor` —
уровень нагрева, `LiveMode` — связка этих частей для одной поверхности (машина или превью телефона).

- **Когда анимация:** `STOPPED` (5 с ниже 1 км/ч) + настройка «Анимация на стоянке» + нагрев `NORMAL`
  (30 fps) или `WARM` (20 fps) + экран виден. `MOVING` и `UNKNOWN` — статика в том же вызове слушателя
  скорости. Через 10 минут анимации — пауза до следующей остановки или смены погоды. На телефоне своей
  скорости нет (`UNKNOWN`), поэтому превью анимируется только с переопределением движения в отладке.
- **Кадры:** `FrameScheduler` в `ANIMATED` рисует по сетке 30 fps на `Choreographer` (каждый второй vsync
  при 60 Гц, третий при 20 fps; 90/120 Гц — тоже не больше 30). `ON_DEMAND` как раньше: в простое 0 кадров.
- **На стоянке всё плавно за 3 с:** свет, материалы, снег (ложится и тает пятнами), частицы появляются и
  гаснут, деревья начинают качаться, DOF уходит. В движении и в статике — сразу.
- **Постобработка анимации:** DOF выключен, bloom ночью в уменьшенном разрешении, dynamic resolution
  0,6–1,0; при `WARM` — FXAA вместо MSAA, без bloom, 0,5–0,8; при `HOT` статичные кадры в 0,75.
- **`ThermalGovernor`:** `PowerManager.currentThermalStatus` и слушатель, `getThermalHeadroom(10)` раз в 10 с
  (API 30+), `ACTION_BATTERY_CHANGED`. Повышение уровня сразу, понижение — после 2 минут спокойного статуса.
- **Материалы `matc`:** осадки (800 квадратов в `FX_PRECIP_VOLUME`, один вызов отрисовки), листва с
  покачиванием, снег с покрытием — `tools/filament/README.md`.
- Скорость у хоста, который шлёт её только при изменении, — `OPEN_QUESTIONS.md` №46.

На эмуляторе с `-gpu swiftshader_indirect` (программный GPU, 1 ядро) анимация идёт 10–24 fps — упирается
эмулятор. Для проверки каденции запускать с GPU компьютера: `-gpu host -cores 4` — там ровно 30 fps.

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
Снег: `SNOW_ROOF_*` на всех крышах; `SNOW_GROUND_*` — белый покров дворов, тротуаров и площади,
валы вдоль бордюров и пятна (так «снег везде» читается с высоты камеры). Коробка
`FX_PRECIP_VOLUME` — пустой узел (единичный куб, растянутый на объём 200 × 64 × 188 м над кварталом):
сам не рисуется, по нему ставятся частицы дождя и снега (M5).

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
                  Cards (набор карточек, троттлинг), CarSurfaceHost, DiagnosticsText
  city/           CityRegistry (assets/cities/*/city.json), CityManifest, City
  data/car/       CarDataRepository, CarSnapshot, MotionDetector (+ SpeedDelivery)
  data/weather/   WeatherRepository, OpenMeteoApi, WeatherCache, WeatherSchedule, WmoCode,
                  WeatherHistoryRepository (история погоды для сцены, DataStore)
  data/location/  LocationProvider, weatherLocations
  data/diagnostics/ DiagnosticsStore
  scene/          SceneState, SceneStateMapper, WeatherMemory + WeatherHistory (снег, «мокро»),
                  SeasonPalette, SceneConfig (пороги, листва, туман), DayPhase, TimeOfDay,
                  Lighting + LightingMixer (пресеты + погода), sceneFlow (когда пересчитывать)
  settings/       SettingsRepository, DebugOverrides (DataStore)
  debug/          DebugLab (переопределения → своя погода и история, часы отладки, прогон),
                  DebugScenarios (строки таблицы «Погода → сцена»), DebugWeather
  render/         SceneRenderer (Filament, снег, туман, живой режим), CameraRig, FrameScheduler
                  (ON_DEMAND / ANIMATED), AnimationPolicy, LiveMode + LiveRegistry, ThermalGovernor +
                  ThermalMonitor + ThermalLog, RenderQuality, Transitions (рампы, частицы), PrecipMesh,
                  LiveEffects (свои материалы, слой осадков, листва, снег), IblLibrary,
                  MaterialController + MaterialLook, GlbMaterials, AgxInverse, Colors, ThermalLevel
  phone/          MainActivity, PreviewScreen, DebugScreen (только debug), ScenePreview,
                  SceneStateText, SettingsScreen, DiagnosticsScreen, AboutScreen (Compose)
app/src/main/assets/cities/
  _shared/ibl/    day_clear_ibl.ktx, day_overcast_ibl.ktx, night_ibl.ktx, LICENSES.md
  _template/      шаблон папки города
  osaka/          city.json, scene.glb, preview.png, LICENSES.md
app/src/main/assets/materials/  foliage, precipitation, snow (.filamat, собраны matc 1.81.0)
tools/
  scene/          генератор тестовых .glb
  blender/        snow_caps.py, validate_scene.py
  filament/       README (утилиты 1.81.0 скачиваются в 1.81.0/bin, не в git), materials/*.mat,
                  build_materials.sh
  dhu/            конфиги DHU и скрипт запуска
```

## Атрибуция

Weather data by [Open-Meteo.com](https://open-meteo.com/) (CC BY 4.0) — ссылка есть на экране
«О приложении» в телефоне. HDRI для освещения — Poly Haven (CC0). Сводка — в [`LICENSES.md`](./LICENSES.md).
