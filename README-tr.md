<div align="center">
  <h1>ByeDieDPI Android</h1>
  <p>
    <a href="README.md">Русский</a> |
    <a href="README-en.md">English</a> |
    Türkçe
  </p>
</div>

ByeDieDPI, [ByeByeDPI](https://github.com/romanvht/ByeByeDPI) uygulamasının bir çatalıdır. [ByeDPI](https://github.com/hufrea/byedpi)'yi yerel olarak çalıştırır ve Android'in VPN modunu kullanarak trafiği onun üzerinden yönlendirir; ayrıca DNS filtreleme, uygulama güvenlik duvarı, harici proxy'ler, Telegram proxy'si ve daha fazlasını ekler.

Bu bir VPN hizmeti değildir: kendi sunucusu yoktur, trafiğinizi şifrelemez ve IP adresinizi gizlemez. Seçtiğiniz bir sunucuyla konuşan özellikleri (harici proxy, şifreli DNS, engelleme listesi indirmeleri, Telegram WebSocket yolu) açarsanız trafik oraya gider.

Kararlı çalışma için ayarları düzenlemeniz gerekebilir. Seçenekler için [ByeDPI belgelerine](https://github.com/hufrea/byedpi/blob/main/README.md) bakın.

---

### Özgün uygulamanın özellikleri

* Cihaz açıldığında hizmeti otomatik başlatma
* Komut satırı parametre listelerini kaydetme
* Android TV/BOX ile geliştirilmiş uyumluluk
* Uygulama bazında bölünmüş tünelleme
* Ayarları içe ve dışa aktarma

### Bu çatalda eklenenler

**DNS** (VPN modu)
* Yerleşik DNS motoru: düz DNS, DNS-over-TLS ve DNS-over-HTTPS sunucuları, birincil ve yedek sunucular, önbellek, zaman aşımı ve sunucu hız testi. Şifreli DNS ByeDPI üzerinden gidebilir, böylece el sıkışması DPI atlatmadan yararlanır.
* Engelleme listeleri: 13 yerleşik liste ve kendi bağlantılarınız, hosts, alan adı, joker karakter ve AdBlock biçimleri, otomatik güncelleme, CNAME gizleme denetimi. En özel kural geçerli olur ve değişiklikler yeniden bağlanmadan uygulanır.
* Hosts düzenleyici: ana bilgisayarları eşleme, engelleme veya izin verme, joker karakterler, hosts dosyası içe aktarma.
* Android Özel DNS bir ana bilgisayar adına ayarlıyken etkin değildir, çünkü sistem VPN DNS'ini atlar.

**Uygulama güvenlik duvarı** (VPN modu): seçilen uygulamaların internetini tamamen keser. Engellenen uygulamalar atlatma listesinden bağımsız olarak her zaman VPN'den geçer ve IPv6 engeli aşmak için kullanılamaz.

**Harici proxy'ler** (VPN modu)
* İsteğe bağlı oturum açmalı HTTP, HTTPS ve SOCKS5 proxy'leri; uygulamalara ve alan adlarına atanır, bağlantı testi vardır. Proxy'nin kendisine ByeDPI üzerinden bağlanılabilir.
* Proxy çalışmazsa bağlantı doğrudan çıkmak yerine başarısız olur. Proxy'nin atlanmaması için bu uygulamaların UDP ve IPv6 trafiği engellenir. Alan adı kuralları DNS motorunu gerektirir.
* Parolalar Android Keystore ile şifrelenir (Android 6+) ve yedeklere girmez.

**Telegram WebSocket proxy'si**: Telegram'ı TLS WebSocket ile `kws*.web.telegram.org` adresine taşıyan yerel bir MTProto proxy'si. Hizmet çalışırken, VPN ve Proxy modunda çalışır ve tek düğmeyle Telegram'a eklenir. Sertifikalar her zaman doğrulanır.

**YouTube WS** (`googlevideo.com`): disabled, ws-fake, ws-disorder (varsayılan) ve ws-disorder2 modları, sunucu IP'leri yerine alan adına göre eşleşir. İsteğe bağlı başlangıç TCP penceresi sınırı, zapret2'nin paket düzeyindeki `wssize` özelliğine yalnızca yaklaşır; bir Android uygulaması bunu yapamaz.

**Temalar**: AMOLED, vurgu renkleri (veya resminize göre seçilen), ayarlanabilir karartmalı özel arka plan resmi. Özgün temalar değişmemiştir.

**Uyumluluk ve düzeltmeler**: ayarlar özgün ByeByeDPI ile iki yönlü içe ve dışa aktarılabilir. Strateji testi artık bağımsız değişkenleri gerçek bir çalıştırmayla aynı şekilde oluşturur ve test edilen bir stratejiyi uygulamak uygulamayı komut moduna geçirir.

**Altyapı**: proxy ağ geçidi ve Telegram motoru Rust ile (tokio, rustls) yazılmıştır ve JNI ile yüklenir.

### Kullanım

* Otomatik başlatmanın çalışması için ayarlardaki ilgili seçeneği etkinleştirin.
* İzin isteğini kabul etmek için VPN'e bir kez bağlanmanız önerilir.
* Bundan sonra uygulama, cihaz açıldığında hizmeti seçilen modda (VPN/Proxy) otomatik başlatır.
* Yeni özellikler ayarlardadır. DNS, güvenlik duvarı ve harici proxy'ler VPN modunda çalışır.
* Özgün uygulama için topluluk rehberi: [ByeByeDPI rehberi](https://byebyedpi.xyz)

### Lisans

GPLv3, bkz. [LICENSE](LICENSE). Üçüncü taraf bildirimleri [NOTICE.md](NOTICE.md) dosyasındadır.

### Kaynaklar

**Dayandığı projeler**
* [romanvht/ByeByeDPI](https://github.com/romanvht/ByeByeDPI), o da [dovecoteescapee/ByeDPIAndroid](https://github.com/dovecoteescapee/ByeDPIAndroid) üzerine kuruludur
* [hufrea/byedpi](https://github.com/hufrea/byedpi): DPI atlatma motoru
* [heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel): tünel ile SOCKS5 arasındaki köprü

**Fikirler ve biçimler** (kod kopyalanmadı)
* [personalDNSfilter](https://github.com/IngoZenz/personaldnsfilter): DNS sunucusu ve özel hosts kural sözdizimi, liste kaynakları
* [zapret2](https://github.com/bol-van/zapret2) ve [Flowseal/zapret-discord-youtube](https://github.com/Flowseal/zapret-discord-youtube): `GooglevideoWS` profili
* [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy), [amurcanov/tg-ws-proxy-android](https://github.com/amurcanov/tg-ws-proxy-android) ve [tg-ws-proxy-rs](https://crates.io/crates/tg-ws-proxy-rs): WebSocket üzerinden Telegram
* [EwenLoy/ByeByeDPI-x-tg](https://github.com/EwenLoy/ByeByeDPI-x-tg): ByeDPI ile Telegram WebSocket proxy'sini birlikte çalıştırma

**Kütüphaneler**: [tokio](https://tokio.rs), [rustls](https://github.com/rustls/rustls), [webpki-roots](https://crates.io/crates/webpki-roots) ve [RustCrypto](https://github.com/RustCrypto) paketleri.
