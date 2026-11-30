# Утилиты Filament

Версия утилит должна совпадать с библиотекой (`gradle/libs.versions.toml` → `filament = "1.81.0"`):
материалы и KTX старой или новой версии движок может не принять.

Бинарники в git не кладутся (`tools/filament/*/bin/` в `.gitignore`), их нужно скачать один раз:

```bash
mkdir -p /tmp/filament-dl && cd /tmp/filament-dl
curl -fLO https://github.com/google/filament/releases/download/v1.81.0/filament-v1.81.0-mac.tgz   # 45,6 МБ
tar -xzf filament-v1.81.0-mac.tgz filament/bin/cmgen filament/bin/matc
mkdir -p "<repo>/tools/filament/1.81.0/bin" && cp filament/bin/cmgen filament/bin/matc "<repo>/tools/filament/1.81.0/bin/"
```

- `cmgen` — наборы IBL из HDRI (M3).
- `matc` — свои материалы (M5: осадки и листва).

## IBL (M3)

Три набора освещения из HDRI Poly Haven (CC0, разрешение 1k). Используются только для освещения:
фон сцены — сплошной цвет из пресета, поэтому `*_skybox.ktx` в приложение не кладём.

| Набор | HDRI |
| --- | --- |
| `day_clear` | `kloofendal_48d_partly_cloudy_puresky_1k.hdr` |
| `day_overcast` | `overcast_soil_puresky_1k.hdr` |
| `night` | `moonless_golf_1k.hdr` |

HDRI: `https://dl.polyhaven.org/file/ph-assets/HDRIs/hdr/1k/<name>_1k.hdr`.
Имя выходного файла `cmgen` берёт из имени папки `--deploy`, поэтому HDRI кладётся в файл с именем набора:

```bash
B=tools/filament/1.81.0/bin
OUT=app/src/main/assets/cities/_shared/ibl
for pair in day_clear:kloofendal_48d_partly_cloudy_puresky day_overcast:overcast_soil_puresky night:moonless_golf; do
  name=${pair%%:*}; src=${pair#*:}
  mkdir -p /tmp/ibl/$name /tmp/ibl-out/$name
  cp /tmp/hdri/${src}_1k.hdr /tmp/ibl/$name/$name.hdr
  $B/cmgen --quiet --format=ktx --size=256 --deploy=/tmp/ibl-out/$name /tmp/ibl/$name/$name.hdr
  cp /tmp/ibl-out/$name/${name}_ibl.ktx $OUT/
done
```

Результат: `day_clear_ibl.ktx`, `day_overcast_ibl.ktx`, `night_ibl.ktx` (по ~2 МБ: кубическая карта 256² с
мип-уровнями для отражений и сферические гармоники в метаданных KTX). Приложение грузит их через
`KTX1Loader.createIndirectLight` (`render/IblLibrary.kt`). Лицензии — `app/src/main/assets/cities/_shared/ibl/LICENSES.md`.

Яркость наборов разная (HDRI `kloofendal…puresky` содержит само солнце, поэтому днём его
`iblIntensity` в `city.json` заметно ниже, чем «по учебнику»): подбирается в превью на телефоне.
