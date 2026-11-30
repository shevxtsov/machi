# Сторонние данные и ресурсы

| Что | Где | Источник | Лицензия |
| --- | --- | --- | --- |
| Погода | запрос из приложения | [Open-Meteo.com](https://open-meteo.com/) | CC BY 4.0 (атрибуция на экране «О приложении») |
| Освещение (IBL) | `app/src/main/assets/cities/_shared/ibl/` | HDRI [Poly Haven](https://polyhaven.com/): kloofendal_48d_partly_cloudy_puresky, overcast_soil_puresky, moonless_golf | CC0 |
| Рендер | зависимость Gradle | [Filament](https://github.com/google/filament) 1.81.0 | Apache 2.0 |
| Утилиты `cmgen`, `matc` | `tools/filament/1.81.0/bin/` (не в git) | релиз Filament 1.81.0 | Apache 2.0 |
| Сцена Осаки | `app/src/main/assets/cities/osaka/` | тестовый квартал, построен `tools/scene/make_test_scene.py` | часть проекта |

Подробности по каждому городу — в `app/src/main/assets/cities/<id>/LICENSES.md`.
Когда появится модель по данным Project PLATEAU (MLIT), её источник добавляется в `city.json`
(`scene.attribution`) и в `LICENSES.md` города.
