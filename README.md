<div align="center">
  <h1>ByeDieDPI Android</h1>
  <p>
    Русский |
    <a href="README-en.md">English</a> |
    <a href="README-tr.md">Türkçe</a>
  </p>
</div>

ByeDieDPI — форк [ByeByeDPI](https://github.com/romanvht/ByeByeDPI). Приложение локально запускает [ByeDPI](https://github.com/hufrea/byedpi) и перенаправляет через него трафик с помощью VPN-режима Android, а также добавляет DNS-фильтрацию, файрвол для приложений, внешние прокси, прокси для Telegram и другое.

Это не VPN-сервис: у него нет собственного сервера, он не шифрует трафик и не скрывает ваш IP-адрес. Включённые вами функции, которые обращаются к выбранному вами серверу (внешний прокси, шифрованный DNS, загрузка списков блокировки, WebSocket-путь Telegram), отправляют трафик туда.

Для стабильной работы может потребоваться настройка. Описание параметров — в [документации ByeDPI](https://github.com/hufrea/byedpi/blob/main/README.md).

---

### Возможности оригинального приложения

* Автозапуск сервиса при старте устройства
* Сохранение списков параметров командной строки
* Улучшена совместимость с Android TV/BOX
* Раздельное туннелирование приложений
* Импорт/экспорт настроек

### Добавлено в этом форке

**DNS** (режим VPN)
* Встроенный DNS-движок: обычные серверы, DNS-over-TLS и DNS-over-HTTPS, основной и резервные серверы, кэш, таймаут и проверка скорости серверов. Шифрованный DNS может идти через ByeDPI, и его рукопожатие получает обход DPI.
* Списки блокировки: 13 встроенных и ваши ссылки, форматы hosts, domain, wildcard и AdBlock, автообновление, проверка CNAME-маскировки. Действует самое точное правило, изменения применяются без переподключения.
* Редактор hosts: привязка, блокировка и разрешение хостов, подстановки, импорт файлов hosts.
* Не работает, если в Android включён Приватный DNS с именем хоста: система тогда обходит DNS VPN.

**Файрвол для приложений** (режим VPN): полностью отключает интернет выбранным приложениям. Заблокированные приложения всегда идут через VPN независимо от списка обхода, а IPv6 не позволяет обойти блокировку.

**Внешние прокси** (режим VPN)
* HTTP, HTTPS и SOCKS5 с необязательным логином, назначаются приложениям и доменам, есть проверка соединения. К самому прокси можно подключаться через ByeDPI.
* Если прокси не работает, соединение не устанавливается, а не уходит напрямую. UDP и IPv6 таких приложений блокируются, чтобы трафик не обходил прокси. Правила для доменов требуют DNS-движок.
* Пароли шифруются ключом Android Keystore (Android 6+) и не попадают в резервные копии.

**WebSocket-прокси для Telegram**: локальный MTProto-прокси, который передаёт Telegram через TLS WebSocket на `kws*.web.telegram.org`. Работает, пока запущен сервис, в режимах VPN и Proxy, добавляется в Telegram одной кнопкой. Сертификаты всегда проверяются.

**YouTube WS** (`googlevideo.com`): режимы disabled, ws-fake, ws-disorder (по умолчанию) и ws-disorder2, выбор по домену, а не по IP серверов. Необязательное ограничение начального TCP-окна лишь приближает пакетный `wssize` из zapret2, который приложение Android выполнить не может.

**Темы**: AMOLED, цвета акцента (или подобранный по вашей картинке) и своя картинка на фоне с настраиваемым затемнением. Исходные темы не изменены.

**Совместимость и исправления**: настройки можно экспортировать и импортировать в обе стороны с оригинальным ByeByeDPI. Проверка стратегий теперь формирует аргументы так же, как реальный запуск, а применение проверенной стратегии переключает приложение в режим командной строки.

**Внутри**: прокси-шлюз и движок Telegram написаны на Rust (tokio, rustls) и подключаются через JNI.

### Использование

* Для работы автозапуска активируйте пункт в настройках.
* Рекомендуется подключиться один раз к VPN, чтобы принять запрос.
* После этого при загрузке устройства приложение автоматически запустит сервис в выбранном режиме (VPN/Proxy).
* Новые функции находятся в настройках. DNS, файрвол и внешние прокси работают в режиме VPN.
* Инструкция от сообщества для оригинального приложения: [руководство ByeByeDPI](https://byebyedpi.xyz)

### Лицензия

GPLv3, см. [LICENSE](LICENSE). Уведомления о сторонних компонентах — в [NOTICE.md](NOTICE.md).

### Ссылки

**Основа**
* [romanvht/ByeByeDPI](https://github.com/romanvht/ByeByeDPI), в свою очередь основан на [dovecoteescapee/ByeDPIAndroid](https://github.com/dovecoteescapee/ByeDPIAndroid)
* [hufrea/byedpi](https://github.com/hufrea/byedpi) — движок обхода DPI
* [heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) — мост между туннелем и SOCKS5

**Идеи и форматы** (код не копировался)
* [personalDNSfilter](https://github.com/IngoZenz/personaldnsfilter): синтаксис DNS-серверов и своих правил hosts, источники списков
* [zapret2](https://github.com/bol-van/zapret2) и [Flowseal/zapret-discord-youtube](https://github.com/Flowseal/zapret-discord-youtube): профиль `GooglevideoWS`
* [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy), [amurcanov/tg-ws-proxy-android](https://github.com/amurcanov/tg-ws-proxy-android) и [tg-ws-proxy-rs](https://crates.io/crates/tg-ws-proxy-rs): Telegram через WebSocket
* [EwenLoy/ByeByeDPI-x-tg](https://github.com/EwenLoy/ByeByeDPI-x-tg): совместный запуск ByeDPI и WebSocket-прокси для Telegram

**Библиотеки**: [tokio](https://tokio.rs), [rustls](https://github.com/rustls/rustls), [webpki-roots](https://crates.io/crates/webpki-roots) и крейты [RustCrypto](https://github.com/RustCrypto).
