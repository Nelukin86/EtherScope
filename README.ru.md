<div align="center">

# EtherScope

**Мультисенсорный 3D/AR-радиопеленгатор, декодер БПЛА Open Drone ID, магнитно-акустический пинпоинтер и автономный радар для Wear OS**

[English](README.md) | [Русский](README.ru.md)

[![Platform Android](https://img.shields.io/badge/Android-12%2B%20(API%2031--35)-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
[![Platform Wear OS](https://img.shields.io/badge/Wear%20OS-4%2F5%2B%20Standalone%20(API%2030--35)-4285F4?logo=wearos&logoColor=white)](https://developer.android.com/wear)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0%20%7C%20Compose%20M3-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![License](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)

</div>

---

**EtherScope** — полностью автономный мультисенсорный программный комплекс радиомониторинга, пространственной локализации и контактного досмотра для **смартфонов Android (`:app`)** и **самостоятельных смарт-часов Wear OS (`:wear`)**, построенный на едином безаллокационном вычислительном ядре (`:core`).

Комплекс объединяет пассивный перехват и побайтовый разбор кадров BLE и Wi-Fi (`2,4 / 5 / 6 ГГц`), декодирование открытой телеметрии БПЛА `Open Drone ID (ASTM F3411)`, 3D-фильтр частиц на плоских массивах `FloatArray SoA`, двухдиапазонный детектор стеновых преград, 6DoF AR-видоискатель `CameraX + ARCore`, контактный магнитно-акустический пинпоинтер (`GCC-PHAT` TDOA) и опциональный кооперативный режим второго приёмника (`2-RX`) — со **100% локальной обработкой на устройстве без отправки данных в облако**.

---

## Обзор интерфейса

### Смартфон Android (`:app` — проверено на Google Pixel 10)
![EtherScope Android Showcase](docs/showcase/pixel10_showcase.png)

### Автономные смарт-часы Wear OS (`:wear` — проверено на Google Pixel Watch 4, 41 мм)
![EtherScope Wear OS Showcase](docs/showcase/pixelwatch4_showcase.png)

---

## Ключевые возможности

- **Многодиапазонный радиоперехват и турбо-опрос Shizuku:**
  Низколатентный приём Bluetooth LE (`SCAN_MODE_LOW_LATENCY`), сканирование Wi-Fi `2,4 / 5 / 6 ГГц`, времяпролётная дальнометрия IEEE `802.11mc` FTM / `Wi-Fi Aware NAN` и отключение системного лимита сканирований Wi-Fi в одно касание через **Shizuku** (цикл `1,5 с`).
- **Протокольная идентификация и слияние ротируемых RPA:**
  Побайтовый разбор **Apple Continuity** (AirTag / FindMy, AirPods, iPhone / Mac Nearby, Handoff, AirDrop), **Microsoft Swift Pair**, **Google Fast Pair**, элементов IEEE `802.11k/v` (BSS Load, TPC Report, LCI) и сигнатурно-пространственная дедупликация сменяемых приватных MAC-адресов BLE (`0x40..0x7F`).
- **Декодер БПЛА Open Drone ID (`ASTM F3411 / ASD-STAN`):**
  Приём телеметрии беспилотных воздушных судов по BLE (`0xFFFA`) и Wi-Fi (`OUI FA:0B:BC`) с отображением координат, высоты, скорости дрона и точки нахождения наземного оператора (`DRONE <-> PILOT`).
- **Zero-GC 3D-локализация и двухдиапазонный детектор стен:**
  - `SpatialEngine` сопровождает каждую цель трёхмерным облаком частиц в плоских массивах `FloatArray SoA` (`N = 300` на смартфоне, `N = 200` на часах) с линейным сеточным поиском моды `12×12` за `O(N)` и классификацией эшелона высоты (`Пол / Стол / Потолок`).
  - `DualBandWallAnalyzer` спаривает интерфейсы `2,4 ГГц` и `5/6 ГГц` одного роутера, вычитает поправку свободного пространства Фрииса, определяет тип преграды (`LOS`, `Перегородка / дверь`, `1 кап. стена`, `Железобетон`) и адаптирует показатель затухания $n \in [2{,}0;\; 3{,}6]$.
  - `BodyShadowCalibrator` позволяет определять пеленг на месте поворотом на `360°` за счёт радиотени торса оператора (36 угловых корзин).
- **Радар 60/120 FPS (Material 3), сонар MW2 120° и 3D/AR-видоискатель:**
  Круговой обзор `360°`, секторный тактический сонар `120°` с процедурным синтезом звука (`16-бит PCM WAV`), полноэкранный режим `Immersive HUD` (с изоляцией курса IMU строго внутри `DrawScope`) и оптический видоискатель `CameraX + ARCore 6DoF`.
- **Контактный магнитно-акустический пинпоинтер (`1–50 см`):**
  Чтение некалиброванного 3D-магнитометра (`TYPE_MAGNETIC_FIELD_UNCALIBRATED`) с векторным обнулением `Tare` для поиска скрытых динамиков, магнитов, катушек и камер, дополненное `48 кГц` БПФ-анализатором (`2,5–4,5 кГц` пьезо и `17,5–22,0 кГц` ультразвук) и двухмикрофонным фазовым пеленгатором `GCC-PHAT 2048`.
- **100% автономный модуль часов Wear OS (`:wear`):**
  Работает на запястье без смартфона (`com.google.android.wearable.standalone = true`), используя собственные BLE, Wi-Fi (с принудительным пробуждением чипа через `ConnectivityManager.requestNetwork`), IMU/PDR, магнитометр и микрофон часов. Круговой интерфейс Material 3 во весь безель, изогнутая телеметрия `CurvedLayout`, пошаговый храповик заводной головки (`2m / 5m / 15m / 30m`), хронограф-пинпоинтер и опциональный режим якоря `2-RX` (Wearable Data Layer + UDP Multicast `239.255.77.88:47788`).
- **Анализатор спектра Wi-Fi, «Чистый эфир» и отчёты:**
  Маски загруженности каналов `2,4 / 5 / 6 ГГц` с автовыбором лучшего свободного канала, отсечка фонового эфира в 1 касание (`Baseline`), переключение языка `RU / EN` на лету и выгрузка `JSON / CSV`.

---

## Архитектура проекта

Комплекс разделён на три модуля Gradle без дублирования вычислительного кода:

| Модуль | Пакет | Назначение |
| :--- | :--- | :--- |
| **`:core`** | `com.etherscope.core` | Платформенно-независимое Zero-GC ядро: парсеры BLE / Wi-Fi IE / Open Drone ID, дедупликатор RPA, `Kalman1D`, `DualBandWallAnalyzer`, `SpatialEngine` 3D SoA, `BodyShadowCalibrator`, `AcousticDsp` (БПФ + GCC-PHAT), синтезатор WAV и `WearSyncCodec`. |
| **`:app`** | `com.etherscope` | Мобильный терминал для Android (Jetpack Compose Material 3, CameraX + ARCore 6DoF, Shizuku AIDL, стерео TDOA, анализатор спектра, экспорт JSON/CSV, мост `2-RX`). |
| **`:wear`** | `com.etherscope.wear` | Автономный терминал для смарт-часов Wear OS (Wear Compose Material, полярный безель-UI, `RotaryStepController`, собственные драйверы BLE/Wi-Fi/IMU/щупа, опциональный `AnchorService` `2-RX`). |

<details>
<summary>Показать структурно-функциональную схему комплекса</summary>

![Структурно-функциональная схема EtherScope](docs/images/fig1_architecture.png)

</details>

---

## Требования к устройствам

| Компонент | Требования | Примечание |
| :--- | :--- | :--- |
| **Смартфон Android (`:app`)** | Android 12+ (`minSdk 31`, `targetSdk 35`) | Проверено на **Google Pixel 10** (Android 16). ARCore и Shizuku (`>= 13.1`) опциональны. |
| **Часы Wear OS (`:wear`)** | Wear OS 4/5+ (`minSdk 30`, `targetSdk 35`) | Проверено на **Google Pixel Watch 4 (41 мм)**. Работают полностью автономно без телефона. |
| **Разрешения** | BLE / Wi-Fi / Точная геолокация / Шагомер | `CAMERA` и `RECORD_AUDIO` запрашиваются строго **по требованию** при открытии AR-видоискателя или акустического щупа. |

---

## Установка готовых APK из раздела Releases

1. Откройте раздел [**Releases**](https://github.com/Nelukin86/EtherScope/releases) и скачайте подписанные релизные пакеты:
   - `app-release.apk` — смартфон Android (`:app`)
   - `wear-release.apk` — смарт-часы Wear OS (`:wear`, автономный режим + опциональный `2-RX`)
   - `SHA256SUMS.txt` — контрольные суммы SHA-256
2. *(Рекомендуется)* Проверьте целостность файлов перед установкой:
   ```bash
   sha256sum -c SHA256SUMS.txt
   ```
3. Установите на **смартфон Android** (напрямую на устройстве или через ADB):
   ```bash
   adb install -r app-release.apk
   ```
4. Установите на **смарт-часы Wear OS** по беспроводной отладке ADB:
   ```bash
   adb connect <IP_ЧАСОВ>:<ПОРТ>
   adb -s <IP_ЧАСОВ>:<ПОРТ> install -r wear-release.apk
   ```
5. *(Опционально — ускорение опроса Wi-Fi)* На смартфоне включите **Турбо-сканирование (Shizuku)** в настройках. Без Shizuku или на часах системный троттлинг Wi-Fi можно снять командой ADB:
   ```bash
   adb shell cmd wifi set-scan-throttle-enabled false
   # Для часов Wear OS:
   adb -s <IP_ЧАСОВ>:<ПОРТ> shell cmd wifi set-scan-throttle-enabled false
   ```

> **Примечание о связке `2-RX`:** Оба официальных пакета `app-release.apk` и `wear-release.apk` имеют единый `applicationId = "com.etherscope"` и подписаны одним релизным ключом, что обеспечивает штатную работу канала `Google Wearable Data Layer`.

---

## Сборка из исходного кода

### Необходимые инструменты
- **JDK 17** (например, Eclipse Temurin 17)
- **Android SDK** с `compileSdk = 35` (`platforms;android-35` и `build-tools;35.0.0`)

### Клонирование, тесты и сборка
```bash
git clone https://github.com/Nelukin86/EtherScope.git
cd EtherScope

# Запуск всех 28 модульных и нагрузочных JVM-тестов (:core, :app, :wear)
./gradlew :core:test :app:testDebugUnitTest :wear:testDebugUnitTest

# Сборка оптимизированных R8 релизных APK (без релизного ключа автоматически используется debug-подпись)
./gradlew :app:assembleRelease :wear:assembleRelease
```

Собранные пакеты сохраняются в:
- `app/build/outputs/apk/release/app-release.apk`
- `wear/build/outputs/apk/release/wear-release.apk`

### Подпись релизных сборок (без хардкода паролей)
Модули `:app` и `:wear` автоматически подхватывают общий релизный ключ из одного из двух источников:
1. **Переменные окружения** (рекомендуется для CI / GitHub Actions):
   `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`
2. **Локальный `keystore.properties`** (исключён из Git): скопируйте [`keystore.properties.example`](keystore.properties.example) в `keystore.properties` и укажите путь к вашему `.jks`-файлу.

Если ключ не задан, сборка автоматически переключается на локальную `debug`-подпись, чтобы сторонние разработчики могли без проблем собирать проект из исходников.

---

## Приватность и правомерное применение

- **100% локальная работа:** в приложении отсутствуют трекеры, реклама и внешние облачные серверы. Все данные радиоэфира, магнитометра, микрофонов и камеры обрабатываются строго локально.
- **Ответственное использование:** комплекс предназначен для диагностики беспроводных сетей, радиочастотного планирования, обучения, личной проверки на несанкционированные трекеры и проведения авторизованного аудита ИБ / ТСПИ с соблюдением применимого законодательства.

---

## Лицензия

Copyright (c) 2026 Nelukin86

Проект распространяется под лицензией **Apache License, Version 2.0** — подробности в файлах [LICENSE](LICENSE) и [NOTICE](NOTICE).
