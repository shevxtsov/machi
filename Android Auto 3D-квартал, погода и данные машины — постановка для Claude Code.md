# Android Auto: 3D-квартал, погода и данные машины — постановка для Claude Code

Nov 30, 2026 · @Dmitriy S

## Цель и рамки

Строим личное приложение для Android Auto (рабочее название **Machi**). Оно показывает стилизованную 3D-диораму одного квартала Осаки, а рядом — карточки с данными машины и погодой. Сцена слегка меняется под текущую погоду и время суток. Ставится вручную на свой телефон, в Google Play не публикуется.

**Входит в v1**

- Один город — Осака, одна сцена квартала. Архитектура сразу рассчитана на несколько городов: новый город = новая папка ассетов и `city.json`, без правок кода.
- Карточки: скорость, топливо и запас хода, пробег, погода (температура и состояние).
- Мягкие погодные изменения сцены: оттенок деревьев, снег на крышах при минусе, мокрые поверхности в дождь, туман, облачность, день и ночь с подсветкой окон и вывесок.
- Приложение на телефоне: настройки, превью сцены, отладка.

**Не входит в v1**

- Публикация в Google Play, навигация, OBD-адаптер, виджеты на дашборде.
- Анимация осадков и деревьев — это этап M5, и только на стоянке.

**Жёсткие правила**

- В движении сцена статична: кадр перерисовывается только при смене состояния (погода, время суток, размер видимой области). Анимация — только на стоянке.
- Никаких вспышек, мигания и резких скачков яркости. Молнии не рисуем.
- Нет источника скорости — считаем, что машина едет (безопасный вариант по умолчанию).
- Телефон не должен греться: на стоянке не больше 30 fps, при росте температуры — откат в статичный режим.
- Для Google Play анимация в этой категории запрещена правилом SA-1 ([Car app quality](https://developer.android.com/docs/quality-guidelines/car-app-quality?category=weather)). Для личной установки это не блокер, но правило берём как ориентир безопасности.

## Стек, версии и манифест

Всё работает на телефоне, сервер не нужен. Каркас — Car App Library в категории WEATHER, 3D — Filament, рисующий прямо на Surface, который даёт Android Auto.

| Что | Версия | Зачем |
| --- | --- | --- |
| Kotlin, AGP, Gradle Kotlin DSL | актуальные стабильные | сборка |
| `androidx.car.app:app` + `app-projected` | последняя стабильная, не ниже 1.7.0; если вышла 1.8.0 — её ([релизы](https://developer.android.com/jetpack/androidx/releases/car-app)) | шаблоны, Surface, CarInfo |
| `com.google.android.filament`: `filament-android`, `gltfio-android`, `filament-utils-android` | последняя с Maven Central (на момент написания — 1.78.x) | рендер, загрузка .glb, KTX/IBL |
| `play-services-location` | актуальная | координаты для погоды |
| OkHttp + kotlinx.serialization | актуальные | запрос к Open-Meteo |
| `androidx.datastore` | актуальная | настройки и кэш погоды |
| Jetpack Compose (BOM) | актуальная | приложение на телефоне |
| kotlinx.coroutines / Flow | актуальная | потоки данных |

- `minSdk 29` (нужен API для температурного статуса), `targetSdk` и `compileSdk` — последние стабильные.
- Инструменты Filament (`matc`, `cmgen`) — строго той же версии, что и библиотека: материалы старой версии движок не загрузит.
- Своих шейдеров до этапа M5 нет: на M1–M4 хватает стандартных материалов gltfio и их параметров.

**Манифест (обязательное)**

```xml
<uses-permission android:name="android.permission.INTERNET"/>
<uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION"/>
<uses-permission android:name="androidx.car.app.MAP_TEMPLATES"/>
<uses-permission android:name="androidx.car.app.ACCESS_SURFACE"/>
<uses-permission android:name="com.google.android.gms.permission.CAR_SPEED"/>
<uses-permission android:name="com.google.android.gms.permission.CAR_FUEL"/>
<uses-permission android:name="com.google.android.gms.permission.CAR_MILEAGE"/>

<application ...>
  <meta-data android:name="com.google.android.gms.car.application"
             android:resource="@xml/automotive_app_desc"/>
  <meta-data android:name="androidx.car.app.minCarApiLevel" android:value="7"/>
  <service android:name=".car.MachiCarAppService" android:exported="true">
    <intent-filter>
      <action android:name="androidx.car.app.CarAppService"/>
      <category android:name="androidx.car.app.category.WEATHER"/>
    </intent-filter>
  </service>
</application>
```

- `res/xml/automotive_app_desc.xml`: `<automotiveApp><uses name="template"/></automotiveApp>`.
- Только `MAP_TEMPLATES`, без `NAVIGATION_TEMPLATES`: [документация](https://developer.android.com/training/cars/apps/weather) запрещает объявлять оба сразу.
- `minCarApiLevel = 7`: с этого уровня доступен [MapWithContentTemplate](https://developer.android.com/reference/androidx/car/app/navigation/model/MapWithContentTemplate).
- `ACCESS_SURFACE` даёт доступ к Surface для собственного рендера ([Draw maps](https://developer.android.com/training/cars/apps/library/draw-maps)).
- `HostValidator`: в debug — `ALLOW_ALL_HOSTS_VALIDATOR`, в release — список хостов из примера Google (`hosts_allowlist_sample`).

## Архитектура

Один Gradle-модуль `app` с двумя входами: `CarAppService` для машины и `MainActivity` для телефона. Оба используют одни и те же репозитории, маппер сцены и рендер.

&#91;embedded content: архитектура · источники → общие данные → логика → вывод\]

Данные идут слева направо. Репозитории общие для Android Auto и превью на телефоне, а FrameScheduler решает только, когда рисовать кадр.

**Пакеты**

```
machi/
  car/            MachiCarAppService, MachiSession, MainScreen, PermissionScreen,
                  DiagnosticsScreen, SettingsScreen, CardsTemplateBuilder
  data/car/       CarDataRepository, CarSnapshot, MotionDetector
  data/weather/   WeatherRepository, OpenMeteoApi, WeatherCache, WmoCode
  data/location/  LocationProvider
  settings/       SettingsRepository (DataStore), DebugOverrides
  city/           CityRegistry, CityManifest (city.json)
  scene/          SceneState, SceneStateMapper, SeasonPalette, TimeOfDay
  render/         SceneRenderer, FrameScheduler, CameraRig, MaterialController,
                  IblLibrary, ThermalGovernor
  phone/          MainActivity, PreviewScreen, SettingsScreen, DebugScreen (Compose)
```

**Компоненты**

- `CarDataRepository` — обёртка над `CarInfo`, отдаёт `StateFlow<CarSnapshot>`. Живёт в scope `Session`, потому что нужен `CarContext`.
- `MotionDetector` — из скорости выводит `MotionState { MOVING, STOPPED, UNKNOWN }`. Источник: `CarInfo`, запасной — скорость из геолокации телефона.
- `LocationProvider` — Fused Location, приблизительная точность, обновление раз в 10 минут или при сдвиге на 5 км.
- `WeatherRepository` — Open-Meteo, `StateFlow<WeatherState>`, кэш в DataStore. Живёт на уровне приложения, чтобы превью на телефоне работало без машины.
- `SettingsRepository` — город, анимация на стоянке, источник погоды, отладочные переопределения.
- `SceneStateMapper` — чистая функция `(погода, время, координаты, настройки, darkMode) → SceneState`. Без Android-зависимостей, покрыта unit-тестами.
- `CityRegistry` — читает `assets/cities/*/city.json`.
- `SceneRenderer` — Filament: engine, scene, view, camera; грузит сцену города и применяет `SceneState` через `MaterialController`. Рисует в любой `Surface`: от Android Auto или от `SurfaceView` на телефоне.
- `FrameScheduler` — решает, когда рисовать: один кадр по событию или 30 fps на стоянке.
- `ThermalGovernor` — статус нагрева, заряд и зарядка → уровень качества.
- `MainScreen` — собирает `MapWithContentTemplate` с карточками и обновляет его не чаще раза в секунду.

**Потоки и жизненный цикл**

- Все вызовы Filament — в главном потоке (оттуда же приходят `SurfaceCallback` и `Choreographer`). Чтение файлов и декодирование — в `Dispatchers.IO`, текстуры догружаются асинхронно через `ResourceLoader` по кадрам.
- `onSurfaceAvailable` → `SceneRenderer.attach(surface)`; `onSurfaceDestroyed` → уничтожить `SwapChain`, engine и ассеты оставить; `Session.onDestroy` → освободить всё.
- Экран Android Auto не виден (`ON_STOP`) → рендер и опрос погоды останавливаются.
- Unit-тесты: `SceneStateMapper`, коды WMO, гистерезис снега, `MotionDetector`, троттлинг обновления карточек. Экраны — через `androidx.car.app:app-testing`.

## Экран Android Auto и карточки

Главный экран — `MapWithContentTemplate`: на весь экран 3D-сцена, поверх неё панель с карточками в `GridTemplate`. Этот шаблон принимает в качестве содержимого List, Grid, Pane или Message ([Map + Content](https://developer.android.com/design/ui/cars/guides/templates/map-content-template)).

- Заголовок панели — название сцены из `city.json`, например «Осака · Синсэкай». Меняется только вместе с городом (M6): тот же экран и тот же тип шаблона, те же карточки и их заголовки — меняется лишь заголовок панели (обычно при возврате из настроек, когда новый заголовок уже на месте).
- ActionStrip — одна кнопка «Настройки». `MapController` (панорама, зум) в v1 не нужен.

**Карточки**

| Карточка | Заголовок (постоянный) | Значение (`text`) | Источник | Особенности |
| --- | --- | --- | --- | --- |
| Скорость | Скорость | «72 км/ч» | `Speed.displaySpeedMetersPerSecond`, иначе `rawSpeedMetersPerSecond` | целые км/ч |
| Топливо | Топливо | «48 %» | `EnergyLevel.fuelPercent` | при `energyIsLow` иконка красная |
| Запас хода | Запас хода | «410 км» | `EnergyLevel.rangeRemainingMeters` | округление до 5 км |
| Пробег | Пробег | «23 517 км» | `Mileage.odometerMeters` | целые км |
| Погода | Погода | «−7° · снег» | `WeatherState` | данные старше 1 ч → «−7° · 2 ч назад»; нажатие обновляет погоду |

**Правила обновления (важно)**

- `GridTemplate` считается обновлением (refresh), а не новым шагом, только если не меняются заголовок шаблона, число карточек и заголовок каждой карточки ([GridTemplate](https://developer.android.com/reference/androidx/car/app/model/GridTemplate)). Поэтому заголовки карточек — постоянные подписи, а меняющиеся значения идут в `text`.
- Набор карточек фиксируется на старте сессии. Ждём первые статусы до 3 с: карточка со статусом `UNIMPLEMENTED` убирается до конца сессии, со статусом `UNAVAILABLE` показывает «—».
- `invalidate()` — не чаще раза в секунду и только если изменилась хотя бы одна показанная строка.
- У каждой карточки обязательна иконка (`CarIcon` из векторных ресурсов). Число карточек — не больше `ConstraintManager.getContentLimit(CONTENT_LIMIT_TYPE_GRID)`.

**Другие экраны**

- `PermissionScreen` — `MessageTemplate` «Нужен доступ к данным машины и геолокации» и кнопка «Разрешить на телефоне» → `carContext.requestPermissions(...)`. При отказе главный экран работает без карточек машины.
- `SettingsScreen` — `ListTemplate`: город (строка с текущим городом ведёт на `CityScreen` — список-радио из `CityRegistry`; выбор сохраняется и возвращает в настройки), переключатели «Анимация на стоянке» и «Погода: здесь / в городе сцены», пункт «Диагностика».
- `DiagnosticsScreen` — `PaneTemplate` или `ListTemplate` с фиксированным числом строк: по каждому полю `CarInfo` статус, последнее значение и его возраст; `carContext.carAppApiLevel`; время последнего запроса погоды; `MotionState`; тепловой статус. Это первый экран, который нужно открыть в машине, чтобы понять, какие данные она отдаёт.
- Глубина навигации: главный → настройки → диагностика (или город), укладывается в лимит из 5 шаблонов на задачу.

## Данные машины

Данные берём из `CarInfo` ([Car Hardware APIs](https://developer.android.com/training/cars/apps/library/car-hardware-api)). Что именно придёт, зависит от магнитолы, поэтому у каждого поля свой статус, и приложение обязано работать при любом наборе доступных полей.

| Метод | Поля | Разрешение (Android Auto) |
| --- | --- | --- |
| `addSpeedListener` | `rawSpeedMetersPerSecond`, `displaySpeedMetersPerSecond`, `speedDisplayUnit` | `com.google.android.gms.permission.CAR_SPEED` |
| `addEnergyLevelListener` | `fuelPercent`, `energyIsLow`, `rangeRemainingMeters`, `distanceDisplayUnit` | `com.google.android.gms.permission.CAR_FUEL` |
| `addMileageListener` | `odometerMeters`, `distanceDisplayUnit` | `com.google.android.gms.permission.CAR_MILEAGE` |
| `fetchModel` | `manufacturer`, `name`, `year` | — |

- Доступ: `carContext.getCarService(CarHardwareManager::class.java).carInfo`. Слушатели — на `ContextCompat.getMainExecutor(carContext)`, подписка в `ON_START` экрана, отписка в `ON_STOP`.
- Модель: `CarField<T>(value, status, timestamp)`; статус берём из `CarValue`: `SUCCESS`, `UNAVAILABLE`, `UNIMPLEMENTED`, `UNKNOWN`. Как статусы показываются в карточках — в разделе про экран.
- Единицы: если машина передаёт `speedDisplayUnit` и `distanceDisplayUnit` — берём их, иначе км/ч и км.
- При каждом старте сессии первый статус каждого поля пишем в logcat и в DataStore («последняя диагностика»), чтобы её можно было посмотреть и на телефоне.

**Движение и стоянка (`MotionDetector`)**

- Источник — `rawSpeedMetersPerSecond` со статусом `SUCCESS` и возрастом меньше 3 с.
- `MOVING` — сразу, как скорость больше 3 км/ч. `STOPPED` — когда скорость меньше 1 км/ч держится 5 с подряд.
- Источника нет или данные устарели → `UNKNOWN`, который везде трактуется как `MOVING`: анимация не включается, только статичные кадры.
- На будущее (не в v1): запасной источник — скорость из GPS телефона (потребует `ACCESS_FINE_LOCATION`) и OBD-адаптер ELM327 для оборотов и температуры двигателя.

## Погода

Погода — один GET-запрос к Open-Meteo прямо с телефона. Ключ и регистрация не нужны, для некоммерческого использования бесплатно до 10 000 запросов в день ([open-meteo.com](https://open-meteo.com/), [условия](https://open-meteo.com/en/terms)). Мы делаем максимум около 100.

```
GET https://api.open-meteo.com/v1/forecast
  ?latitude={lat}&longitude={lon}
  &current=temperature_2m,apparent_temperature,is_day,precipitation,rain,showers,
           snowfall,weather_code,cloud_cover,wind_speed_10m
  &daily=sunrise,sunset
  &timezone=auto
  &forecast_days=1
```

- Координаты — из `LocationProvider`, округлённые до 2 знаков. В режиме «Погода в городе сцены» — из `city.json`.
- Опрос: раз в 15 минут, пока открыт экран Android Auto или превью на телефоне. Сразу при старте, если кэш старше 15 минут, и при сдвиге координат больше 10 км.
- Таймаут 10 с; при ошибке — 3 повтора с паузами 30 с, 2 мин, 5 мин.
- Кэш: последний успешный ответ, время и координаты в DataStore. Без сети работаем от кэша, карточка показывает возраст данных.
- Атрибуция по CC BY 4.0: строка «Weather data by Open-Meteo.com» со ссылкой на экране «О приложении» на телефоне.
- Модель: `WeatherState(tempC, apparentC, wmo, isDay, cloudCover, precipMm, rainMm, showersMm, snowfallCm, windKmh, sunrise, sunset, fetchedAt, isStale)`.

**Коды погоды WMO → состояние**

`weather_code` следует кодам WMO ([Open-Meteo](https://open-meteo.com/en/docs)).

| Коды | Текст в карточке | Категория сцены |
| --- | --- | --- |
| 0 | ясно | `CLEAR` |
| 1, 2 | малооблачно / переменная облачность | `PARTLY_CLOUDY` |
| 3 | пасмурно | `OVERCAST` |
| 45, 48 | туман | `FOG` |
| 51, 53, 55 | морось | `DRIZZLE` |
| 56, 57 | ледяная морось | `DRIZZLE` + изморозь |
| 61, 63, 65 | дождь | `RAIN` |
| 66, 67 | ледяной дождь | `RAIN` + изморозь |
| 71, 73, 75, 77 | снег | `SNOW` |
| 80, 81, 82 | ливень | `RAIN` |
| 85, 86 | снегопад | `SNOW` |
| 95, 96, 99 | гроза | `STORM` (без вспышек) |

## Рендеринг сцены

Сцену рисует Filament прямо в Surface от Android Auto. По умолчанию кадр рисуется только по событию, поэтому в покое видеочип не работает и телефон не греется.

**Подключение к Surface**

- `carContext.getCarService(AppManager::class.java).setSurfaceCallback(callback)`.
- `onSurfaceAvailable(container)` → `engine.createSwapChain(container.surface)`, viewport = `container.width × container.height`.
- `onStableAreaChanged` / `onVisibleAreaChanged` → `CameraRig` вписывает вид камеры города в стабильную область (ту, что не закрыта карточками). Камера не двигается: композиция (угол `fovDeg` по вертикали, не уже `minAspect`) масштабируется углом обзора так, чтобы целиком войти в область, а её центр сдвигается в центр области через `Camera.setShift`. Остальная поверхность, в том числе под панелью, показывает тот же вид вокруг. После этого — новый кадр.
- `onSurfaceDestroyed` → `engine.destroySwapChain(...)`.
- Бэкенд — OpenGL ES. На телефоне тот же `SceneRenderer` подключается к `SurfaceView` через `UiHelper`.

**Режимы кадров (`FrameScheduler`)**

- `ON_DEMAND` — по умолчанию и всегда в движении. Один кадр на событие: смена погоды, времени суток, видимой области, dark mode, города, конец загрузки. Если `renderer.beginFrame()` вернул `false` — повтор на следующем vsync, пока кадр не нарисован.
- `ANIMATED` (этап M5) — 30 fps через `Choreographer` (каждый второй vsync). Включается, только если `MotionState == STOPPED`, включена настройка и разрешает `ThermalGovernor`. При `MOVING` или `UNKNOWN` — сразу назад в `ON_DEMAND`.
- Переходы между состояниями: на стоянке — плавно за 3 с (начиная с этапа M5); в движении и до M5 — сразу в следующем статичном кадре.
- Таймер: в окна рассвета и заката новый кадр раз в 5 минут, в остальное время — вместе с обновлением погоды.

**Свет и фон**

- Один направленный свет (солнце). Направление, цвет и сила — из пресета времени суток в `city.json`: угол подобран «красиво», а не по астрономии.
- IBL — три набора: `day_clear`, `day_overcast`, `night`. Делаются из HDRI с лицензией CC0 (Poly Haven) утилитой `cmgen` в KTX размером 256. Используются только для освещения.
- Фон — сплошной цвет из пресета (`Skybox` цветом): диорама на чистом фоне выглядит аккуратнее и стоит дешевле.
- Тени: 1 каскад, карта 1024², PCF. Ночью и при облачности больше 85% — выключены.
- Никаких точечных источников света: фонари, окна и вывески — светящиеся (emissive) материалы плюс bloom.

**Время суток**

Фазы считаются от восхода и заката из ответа погоды: `NIGHT`, `DAWN` (восход ± 40 мин), `DAY`, `GOLDEN` (последний час до заката), `DUSK` (40 мин после заката). Внутри окон параметры линейно смешиваются между соседними пресетами. Пресет: солнце (азимут, высота, цвет, сила), IBL и его интенсивность, цвет фона, экспозиция, цветокоррекция, подсветка вкл/выкл, bloom вкл/выкл. `ColorGrading` создаётся один раз на пресет и переключается в середине перехода; плавность дают экспозиция и цвет солнца.

Если хост включил тёмную тему (`carContext.isDarkMode`) днём, экспозиция − 1 EV и фон темнее, чтобы экран не слепил. Пересчёт — в `Session.onCarConfigurationChanged`.

**Постобработка (стартовые значения)**

| Эффект | Статичный кадр | Анимация 30 fps |
| --- | --- | --- |
| Сглаживание | MSAA ×4 | FXAA (с MSAA капли дождя оставляли тёмные точки на фасадах) |
| Глубина резкости | только если в `city.json` задан `camera.focusM` (у Осаки — нет: «миниатюра» не нужна при виде с улицы) | выкл. |
| Bloom | только ночью, strength 0.15 | только ночью, уменьшенное разрешение |
| Тональная компрессия | AgX, `ColorGrading` по пресету | то же |
| SSAO, SSR, contact shadows, refraction | выкл. (AO запечён в ассетах) | выкл. |
| Dynamic resolution | выкл. | вкл., масштаб 0.6–1.0 |

**Камера и стиль**

- Вид из окна на высоте 2–3 этажей (8–10 м), взгляд почти горизонтальный (наклон 0–5° вниз), угол обзора около 40° по вертикали. На переднем плане — нижняя часть квартала: деревья и святилище; за ними — более высокие здания и смотровая башня, их верх на фоне неба. Крыши высоких домов не видны, видны крыши низких (снег на них виден). Решение пользователя после M5; прежний вид «игрушечная изометрия» сверху с ~450 м заменён.
- Поза камеры — в `city.json`: точка на земле, высота, поворот (азимут взгляда, как у солнца в пресетах), наклон, угол, минимальная ширина композиции. Камера не отъезжает, чтобы вместить квартал: в кадр входит его часть.
- Квартал вырезан «плиткой» на подставке (срез асфальта и грунта), вокруг — чистый фон. Плитка обрезана по тому, что видит камера: то, что не попадает в угол обзора, в сцене не нужно. Низ кадра упирается в улицу, а не в срез подставки.
- Палитра из 8–12 базовых цветов; ночью — тёплые окна и неоновые акценты (розовый, голубой, янтарный).
- Японские детали: столбы с проводами, торговые автоматы, фонари-тэтин, вывески с выдуманными иероглифами (без реальных брендов), велосипеды, сакура.
- Загрузка: байты .glb читаются в `Dispatchers.IO`, `AssetLoader.createAsset` — в главном потоке, далее `ResourceLoader.asyncBeginLoad` и `asyncUpdateLoad()` на каждом vsync до конца загрузки. Пока грузится — фоновый цвет (при старте) или прежний город (при смене города, M6): сцена, свет, ColorGrading и камера нового города появляются в одном кадре, когда он загружен целиком; ассет, инстансы материалов и ColorGrading старого города уничтожаются.

## Погода → сцена

Сцена меняется мягко — только параметрами материалов и света и включением готовых снежных слоёв, без замены геометрии. Все пороги ниже — значения по умолчанию, город может переопределить их в `city.json`.

```kotlin
data class SceneState(
    val phase: DayPhase, val phaseBlend: Float,   // время суток и доля перехода
    val season: Season, val foliageTint: Color,   // деревья
    val snow: SnowLevel,                          // NONE, LIGHT, HEAVY
    val wetness: Float,                           // 0..1
    val fog: FogLevel,                            // NONE, HAZE, FOG
    val cloudiness: Float,                        // 0..1
    val precipitation: Precip,                    // NONE, RAIN, SNOW (частицы на этапе M5)
    val emissiveOn: Boolean,                      // окна, вывески, фонари
    val darkMode: Boolean,
)
```

**Правила**

| Что меняется | Условие | Как |
| --- | --- | --- |
| Деревья: сезон | месяц с учётом полушария точки погоды | зима — приглушённый оливковый; весна — светло-зелёный; лето — насыщенный зелёный; осень — от жёлто-зелёного в сентябре до красного в ноябре, плавно по дню года |
| Деревья: сакура | с 25 марта по 15 апреля | материалы `M_Foliage_Sakura*` — розовые, в остальное время — как обычная листва |
| Деревья: иней | T ≤ 0 °C | цвет на 25% смешивается с бледно-серо-голубым |
| Снег на крышах | T ≤ 0 °C → `LIGHT` | видны узлы `SNOW_ROOF_*` |
| Снег везде | идёт снег (`SNOW`) или T ≤ −5 °C → `HEAVY` | дополнительно узлы `SNOW_GROUND_*` |
| Снег уходит | T ≥ +2 °C и нет снегопада 3 ч подряд | снежные узлы скрываются (гистерезис: снег не мигает около нуля) |
| Мокрые поверхности | `RAIN`, `DRIZZLE`, `STORM` или осадки > 0; держится 30 мин после дождя | `M_Ground*`, `M_Road*`, `M_Roof*`: roughness × 0.4 (не ниже 0.15), цвет × 0.8 |
| Изморозь | коды 56, 57, 66, 67 | как «мокро» плюс лёгкий бело-голубой оттенок дорог |
| Туман | `FOG` | туман Filament, плотность `fog` из `city.json`, цвет = цвет фона |
| Дымка | `OVERCAST` или облачность > 80% | лёгкий туман, плотность `haze` |
| Облачность | `cloud_cover` 0–100% | сила солнца 1.0 → 0.35, IBL `day_clear` → `day_overcast`, фон серее |
| Ночь | фазы `NIGHT`, `DUSK` | включается подсветка `M_Emissive_Window*`, `M_Emissive_Sign*`, `M_Emissive_Lamp*` и bloom |
| Гроза | `STORM` | как дождь, небо темнее; вспышек нет |

**Как применять к материалам**

- .glb грузится со стандартными материалами gltfio. На старте `MaterialController` раскладывает `MaterialInstance` по имени исходного материала glTF в группы по префиксам: `M_Foliage`, `M_Ground`, `M_Road`, `M_Roof`, `M_Emissive_`, `M_Water`.
- Параметры: `baseColorFactor` (оттенок листвы, затемнение мокрых поверхностей), `roughnessFactor` (мокро), `emissiveFactor` и `emissiveStrength` (подсветка). Точные имена проверить в исходниках gltfio для используемой версии.
- Исходные значения параметров запоминаются при загрузке; каждое изменение считается от них, а не накапливается.
- Листва в Blender — светло-серая, чтобы цвет задавал именно `baseColorFactor`.
- Снег: узлы `SNOW_ROOF_*` и `SNOW_GROUND_*` добавляются в `Scene` или убираются из неё. На стоянке появление анимируется масштабом по высоте 0 → 1 за 3 с.
- Unit-тесты на каждую строку таблицы, включая гистерезис около 0 °C, окно сакуры и южное полушарие.

## Города и ассеты

Город — это папка в `assets/cities/` с сценой и `city.json`. Код не знает ни одного города по имени: `CityRegistry` находит папки сам, а поведение задаётся соглашениями по именам внутри .glb.

```
app/src/main/assets/cities/
  _shared/ibl/        day_clear_ibl.ktx, day_overcast_ibl.ktx, night_ibl.ktx
  _template/          шаблон папки города
  osaka/              city.json, scene.glb, preview.png, LICENSES.md
app/src/debug/assets/cities/
  sapporo/            тестовый город M6 (только debug-сборка): квартал Осаки в другой палитре
tools/
  blender/snow_caps.py        генерация снежных слоёв
  blender/validate_scene.py   проверка имён и бюджетов
  filament/<версия>/          matc, cmgen той же версии, что библиотека
```

**`city.json` (пример)**

```json
{
  "id": "osaka",
  "name": { "ru": "Осака", "en": "Osaka" },
  "scene": {
    "title": { "ru": "Осака · Синсэкай" },
    "file": "scene.glb",
    "lat": 34.652, "lon": 135.506,
    "attribution": "3D-модели зданий: Project PLATEAU (MLIT)"
  },
  "camera": { "position": [104, 124], "heightM": 9.5, "yawDeg": -24, "pitchDeg": 1.5, "fovDeg": 38, "minAspect": 1, "focusM": 0 },
  "presets": {
    "DAY":   { "sunAzimuth": 135, "sunElevation": 50, "sunColor": "#FFF4E5", "ibl": "day_clear",
               "background": "#CFE3F2", "ev": 15.0, "emissive": false, "bloom": false },
    "NIGHT": { "sunAzimuth": 200, "sunElevation": 35, "sunColor": "#9FB4FF", "ibl": "night",
               "background": "#141A2E", "ev": 10.0, "emissive": true, "bloom": true }
  },
  "foliage": { "winter": "#7A8B5C", "spring": "#9CCB6A", "summer": "#4F8A3A",
               "autumnEarly": "#B8B04A", "autumnLate": "#B5432C", "sakura": "#F4B6C8", "frost": "#DDE6EE" },
  "fog": { "haze": 0.002, "fog": 0.01 },
  "thresholds": { "snowOnC": 0, "snowHeavyC": -5, "snowOffC": 2, "wetHoldMin": 30 }
}
```

Пресеты `DAWN`, `GOLDEN`, `DUSK` — той же формы. Все числа — стартовые, подбираются глазами в превью на телефоне. Координаты нужны для режима «Погода в городе сцены».

Камера: `position` — точка глаза на земле `[x, z]` в метрах сцены (x — восток, z — юг), `heightM` — высота глаза, `yawDeg` — куда смотрит (0 — север, 90 — восток), `pitchDeg` — наклон вниз от горизонта, `fovDeg` — угол композиции по вертикали, `minAspect` — композиция не уже этой доли ширины к высоте (на узкой свободной области угол растёт), `focusM` — расстояние резкости для глубины резкости статичного кадра (0 — без неё). Подбирается в превью на телефоне жестами отладочной камеры, кнопка «Скопировать в city.json» даёт готовую строку.

**Соглашения в Blender**

- Материалы: `M_Building_*`, `M_Roof_*`, `M_Ground_*`, `M_Road_*`, `M_Foliage_*` (светло-серые), `M_Foliage_Sakura_*`, `M_Emissive_Window_*`, `M_Emissive_Sign_*`, `M_Emissive_Lamp_*`, `M_Water_*`, `M_Base_*` (подставка), `M_Snow`.
- Узлы: `SNOW_ROOF_*`, `SNOW_GROUND_*`; коробка `FX_PRECIP_VOLUME` задаёт объём для осадков на этапе M5 — это пространство перед камерой (примерно 10–130 м от неё), её можно повернуть вокруг вертикали.
- Единицы — метры, начало координат — центр квартала на уровне земли.
- Цвета — из общего атласа-палитры; фоновое затенение (AO) запекается в текстуру или в цвет вершин `COLOR_0`.
- `snow_caps.py`: берёт грани материалов `M_Roof*` с нормалью вверх (z > 0.7), копирует, даёт толщину около 0.15 м, назначает `M_Snow`, именует `SNOW_ROOF_<n>`. То же для земли и дорог пятнами → `SNOW_GROUND_<n>`.
- `validate_scene.py` (запуск: `blender -b scene.blend -P validate_scene.py`) проверяет префиксы имён, наличие снежных узлов и бюджеты из таблицы ниже.

**Пайплайн для Осаки: PLATEAU → Blender → .glb**

1. Скачать CityGML по городу Осака из PLATEAU и выбрать тайлы вокруг нужного квартала (примерно 200 × 200 м). Данные бесплатны при указании источника ([обзор](https://www.utsubo.com/ja/blog/plateau-city-3d-data-guide)).
2. Конвертировать [PLATEAU GIS Converter](https://www.mlit.go.jp/plateau/learning/tpc30/) в glTF или OBJ.
3. В Blender: вырезать квартал, убрать текстуры из аэрофотосъёмки (низкое разрешение и вшитые тени — [отчёт PLATEAU](https://www.mlit.go.jp/plateau/file/libraries/doc/plateau_tech_doc_0062_ver01.pdf)), упростить геометрию, назначить материалы по соглашениям, добавить детали и подставку, запечь AO.
4. Запустить `snow_caps.py` и `validate_scene.py`, экспортировать `scene.glb`.
5. Сжать gltf-transform: `EXT_meshopt_compression` + `KHR_mesh_quantization`, текстуры — `KHR_texture_basisu`. Filament поддерживает все три расширения ([README](https://github.com/google/filament)).
6. Источник PLATEAU — в `city.json` (`attribution`), лицензии сторонних моделей — в `LICENSES.md`. Оба показываются на экране «О приложении».

**Бюджет сцены города** (стартовые цели, уточняются профилированием)

| Параметр | Лимит |
| --- | --- |
| Треугольники, всего | ≤ 150 000 |
| Из них снежные слои | ≤ 15 000 |
| Отрисовок (меш × материал) | ≤ 120 |
| Материалы | ≤ 16 |
| Текстуры | атлас цвета 1024² + атлас подсветки 1024² |
| `scene.glb` после сжатия | ≤ 15 МБ |

**Чек-лист нового города**

1. Скопировать `cities/_template/` в `cities/<id>/` (тестовый город — в `app/src/debug/assets/cities/<id>/`, чтобы не попал в release).
2. Собрать сцену по пайплайну, прогнать оба скрипта.
3. Заполнить `city.json`: название, координаты, камера, пресеты, палитра, источники.
4. Проверить в превью на телефоне с переопределениями: день, ночь, снег, дождь, туман.
5. Код не меняется: город появляется сам в списках городов в Android Auto и на телефоне; переключается без перезапуска.

## Производительность и нагрев

Главное правило — не рисовать, когда ничего не меняется. В движении приложение рисует несколько кадров в час; 30 fps — только на стоянке и только пока телефон не нагрелся.

1. Статичный режим без постоянного цикла отрисовки: нарисовали кадр — ждём события.
2. Анимация — не больше 30 fps. Через 10 минут непрерывной анимации — пауза до следующей остановки или смены погоды.
3. Без SSR, SSAO и contact shadows; AO запечён; один каскад теней; ни одного точечного источника света.
4. `ColorGrading`, IBL, материалы создаются при загрузке города, никаких аллокаций в кадре.
5. Экран Android Auto не виден → рендер остановлен; Surface уничтожен → `SwapChain` освобождён.

**`ThermalGovernor`**

| Уровень | Условие | Что делаем |
| --- | --- | --- |
| `NORMAL` | статус `NONE` или `LIGHT`, запас (headroom) < 0.7 | всё по таблице постобработки |
| `WARM` | статус `MODERATE` или headroom ≥ 0.7 | анимация 20 fps, без bloom, FXAA вместо MSAA, динамическое разрешение 0.5–0.8 |
| `HOT` | статус `SEVERE` и выше или headroom ≥ 0.9 | только статичные кадры в разрешении 0.75 |
| `BATTERY` | не заряжается и заряд < 20% | только статичные кадры |

- Источники: `PowerManager.currentThermalStatus` и `addThermalStatusListener` (API 29), `getThermalHeadroom(10)` (API 30, опрос не чаще раза в 10 с), `ACTION_BATTERY_CHANGED` (заряд, зарядка, температура батареи).
- Возврат на уровень ниже — не раньше чем через 2 минуты спокойного статуса, чтобы качество не прыгало.
- В debug-сборке раз в минуту пишем в файл: тепловой статус, headroom, температуру батареи, режим кадров. Файл открывается в телефонном приложении.

**Как измерять (целевые цифры для приёмки)**

- Статичный режим: между событиями видеочип простаивает, средняя загрузка CPU приложением < 2% (Android Studio Profiler).
- Анимация: время GPU на кадр ≤ 12 мс, CPU ≤ 4 мс (Android GPU Inspector или Perfetto).
- Тест на прогрев: 30 минут анимации на стоянке с включённой зарядкой. Статус не выше `LIGHT`, батарея нагревается не больше чем на 5 °C относительно начала (`adb shell dumpsys thermalservice`).
- Запуск: первый кадр сцены — не позже 3 с после открытия экрана.

## Приложение на телефоне

На телефоне — небольшое Compose-приложение. Главное в нём — превью сцены тем же рендером, чтобы подбирать сцену и погодные эффекты без машины.

- **Превью** — `SceneRenderer` в `SurfaceView` с текущей погодой и `SceneState` текстом под картинкой. Можно придать превью форму экрана машины (800×480, 1280×720, 1920×1080, 1920×720) с панелью карточек. Отладочная камера жестами — только в отладке: один палец — осмотреться, два — идти, щипок — приблизить, кнопки «Выше/Ниже», «Сбросить камеру»; текущие значения камеры копируются в буфер в формате `city.json`.
- **Настройки** — город (список из `CityRegistry` с картинками `preview.png`; тот же выбор — чипами на вкладке «Превью»), анимация на стоянке, источник погоды (моё место / город сцены), единицы. Общий DataStore с машиной: город, выбранный на телефоне, сразу меняется и в машине.
- **Отладка** (только debug) — переопределения: код WMO, температура, облачность, дата (сезон), время суток, `MotionState`, уровень нагрева. Показ FPS и времени кадра. Кнопка «Прогнать все состояния» — каждая строка таблицы «Погода → сцена» по 3 с. Переопределения действуют и в Android Auto, что удобно для DHU.
- **Диагностика** — последняя сводка `CarInfo` из машины, последние 10 запросов погоды, лог нагрева.
- **О приложении** — источники данных: Open-Meteo (CC BY 4.0), PLATEAU, лицензии моделей и HDRI из `LICENSES.md`.
- При первом запуске на телефоне запрашивается доступ к геолокации; разрешения на данные машины — через `PermissionScreen` в Android Auto.

## Этапы и критерии приёмки

Шесть этапов по порядку. После каждого — коммит и короткий отчёт; к следующему — только когда выполнены критерии. Вопросы, которые не решаются из постановки, записывать в `OPEN_QUESTIONS.md` и идти дальше с разумным допущением.

- [ ] **M1 · Каркас Android Auto**
  - Сделать: проект и манифест, `CarAppService`, `Session`, `MainScreen` с `MapWithContentTemplate` и карточками-заглушками, `HostValidator`. `SceneRenderer` рисует тестовый куб, `CameraRig` ставит его в центр свободной области.
  - Готово, когда: приложение открывается в DHU при 800×480, 1280×720 и 1920×1080; куб не закрыт карточками; в машине приложение видно через Unknown sources.
- [ ] **M2 · Данные машины и погода**
  - Сделать: `CarDataRepository`, `PermissionScreen`, `DiagnosticsScreen`, `LocationProvider`, `WeatherRepository` с кэшем; карточки по правилам обновления.
  - Готово, когда: команды DHU `speed`, `fuel`, `range`, `odometer` меняют карточки; 30 минут работы без ошибок лимита шаблонов; без сети видна погода из кэша с возрастом; диагностика показывает статусы полей.
- [ ] **M3 · Сцена Осаки**
  - Сделать: скрипты Blender, `city.json`, `CityRegistry`, асинхронная загрузка .glb, IBL, пресеты времени суток, режим `ON_DEMAND`, постобработка, превью на телефоне. Пока настоящей модели нет — тестовый квартал из простых блоков с теми же именами материалов и узлов.
  - Готово, когда: первый кадр ≤ 3 с; в статике видеочип простаивает; превью на телефоне совпадает с картинкой в DHU; все пять фаз суток переключаются через отладку.
- [ ] **M4 · Погода меняет сцену**
  - Сделать: `SceneStateMapper`, `MaterialController`, снежные слои, туман, облачность, ночная подсветка, экран отладки с переопределениями, unit-тесты.
  - Готово, когда: каждая строка таблицы «Погода → сцена» видна в превью; при температуре около 0 °C снег не мигает; тесты проходят.
- [ ] **M5 · Живой режим на стоянке**
  - Сделать: `MotionDetector`, режим `ANIMATED`, `ThermalGovernor`. Осадки — один меш из сотен квадратов внутри `FX_PRECIP_VOLUME` со своим материалом (`matc`): падение считается в вершинном шейдере по времени, один вызов отрисовки. Лёгкое покачивание деревьев — свой материал листвы с тем же параметром оттенка.
  - Готово, когда: анимация включается только через 5 с стоянки; команда DHU `speed 10` мгновенно останавливает её; без данных о скорости анимации нет; тест на прогрев пройден.
- [ ] **M6 · Несколько городов**
  - Сделать: выбор города в настройках Android Auto и телефона, шаблон `_template`, второй тестовый город (копия с другой палитрой; сделан генератором с `--palette`, лежит в debug-ассетах — см. OPEN_QUESTIONS, M6).
  - Готово, когда: новый город добавляется только папкой ассетов, без правок кода; смена города без перезапуска приложения.

## Запуск и тестирование

Сначала всё проверяется в эмуляторе магнитолы (DHU) на компьютере — он умеет подставлять скорость, топливо и пробег, — потом в машине.

**DHU** ([документация](https://developer.android.com/training/cars/testing/dhu))

1. Android Studio → SDK Manager → SDK Tools → Android Auto Desktop Head Unit Emulator. Ставится в `SDK_LOCATION/extras/google/auto/`.
2. На телефоне: настройки Android Auto → несколько раз нажать на версию → меню разработчика: включить Unknown sources и запустить Start head unit server.
3. `adb forward tcp:5277 tcp:5277`, затем `./desktop-head-unit -c tools/dhu/machi.ini` (в Windows — `desktop-head-unit.exe`).
4. Данные датчиков DHU принимает, только если датчик включён в конфиге:

```
[general]
resolution = 1280x720

[sensors]
location = true
fuel = true
odometer = true
speed = true
night_mode = true
driving_status = true
```

5. Команды в консоли DHU: `speed 13.4` (м/с), `fuel 65`, `range 420`, `lowfuel on`, `odometer 23517`, `location 34.652 135.506`, `day` / `night`, `restrict all` / `restrict none`.
6. Экраны: `resolution` 800x480, 1280x720 и 1920x1080, плюс широкий экран через `marginheight`.

**В машине**

1. Поставить APK через Android Studio или `adb install`; в Android Auto должны быть включены Unknown sources, иначе приложение не появится.
2. Первый запуск — на стоянке: выдать разрешения на телефоне, открыть «Диагностику» и записать, какие поля `CarInfo` машина отдаёт.
3. В движении: картинка статична, карточки обновляются. На стоянке (после M5) через 5 с включается анимация.

**Автотесты**

- JVM unit-тесты: маппер сцены, коды WMO, гистерезис, `MotionDetector`, форматирование и троттлинг карточек.
- `androidx.car.app:app-testing`: при обновлении данных тип шаблона, число карточек и их заголовки не меняются.

## Источники

- [Build a weather app](https://developer.android.com/training/cars/apps/weather) — категория WEATHER, `MapWithContentTemplate`, разрешения
- [Car app quality: Weather](https://developer.android.com/docs/quality-guidelines/car-app-quality?category=weather) — правила SA-1, WE-1…WE-5
- [Car App Library releases](https://developer.android.com/jetpack/androidx/releases/car-app) — версии библиотеки
- [Test using the Desktop Head Unit](https://developer.android.com/training/cars/testing/dhu) — команды и конфиг DHU
- [Filament](https://github.com/google/filament) — возможности движка и расширения glTF
- [Open-Meteo: условия](https://open-meteo.com/en/terms) — лимиты бесплатного API
- [PLATEAU GIS Converter](https://www.mlit.go.jp/plateau/learning/tpc30/) — конвертация 3D-моделей городов
