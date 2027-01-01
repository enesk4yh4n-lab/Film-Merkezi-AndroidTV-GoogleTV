# Film Merkezi — Android TV ve Google TV

Film Merkezi Klasik, TV kumandası veya dokunmatik ekranla kullanılan Türkçe bir katalog ve oynatma uygulamasıdır. Ortak film ve dizi araması, Listem, izleme geçmişi, kaldığı yerden devam ve dizi takibi sunar.

**[Güncel APK’yı indir](https://github.com/enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV/releases/latest)** · **[Ekran görüntülü kurulum kılavuzu](docs/kurulum-kilavuzu.md)** · **[Resimli IPTV ayarlar kılavuzu](docs/iptv-ayarlar-kilavuzu.md)**

## Uygulamadan ekran görüntüleri

| Ana sayfa | Diziler |
|---|---|
| [![Film ve dizi raflarıyla ana sayfa](docs/images/arayuz/ana-sayfa.png)](docs/images/arayuz/ana-sayfa.png) | [![Afişler ve dizi kataloğu](docs/images/arayuz/diziler.png)](docs/images/arayuz/diziler.png) |
| **Ayarlar** | **Güncelleme Merkezi** |
| [![Klasik ayarlar ekranı](docs/images/arayuz/ayarlar.png)](docs/images/arayuz/ayarlar.png) | [![Uygulama ve eklenti güncellemeleri](docs/images/arayuz/guncelleme-merkezi.png)](docs/images/arayuz/guncelleme-merkezi.png) |

Görsellere tıklayarak büyütebilirsiniz. Ekranlar 2.1.0 sürümünden alınmıştır; katalog içeriği yüklü eklentilere göre değişir.

## Son sürüm: 2.1.2

- M3U listelerinde aynı ad ve yıldaki filmler tek satırda toplanıyor. Alternatif kaynaklar korunuyor.
- IPTV’de kaynak hata verirse küçük oynatıcı ve tam ekran sıradaki seçeneği deniyor. Tam ekrandaki Kaynak düğmesiyle elle geçiş yapılabiliyor.
- Adres ve telefon üzerinden M3U aktarımı 64 MiB’a kadar destekleniyor. Liste başına 200.000 benzersiz kayıt alınabiliyor.
- IPTV oynatıcı, uzantısız MP4, MKV ve HLS adreslerini ayırt ediyor ve her kaynağın kendi oynatma başlıklarını kullanıyor.

Mevcut sürümün üzerine kurulabilir. Kayıtlı IPTV listeleri yeniden indirilmeden düzenlenir.

## TV’ye kurulum

Film Merkezi Android TV ve Google TV’de çalışır. Android telefonlarda da mevcut Klasik yatay arayüz dokunmatik olarak kullanılabilir. Android 6.0 (API 23) ve üzeri gerekir.

### Downloader ile kurulum

**Film Merkezi kurulum kodu [`8177790`](https://aftv.news/8177790)**

1. TV mağazasından [Downloader by AFTVnews](https://play.google.com/store/apps/details?id=com.esaba.downloader) uygulamasını yükleyin.
2. Downloader’da **8177790** kodunu girip **Go**’ya basın. Birkaç saniye sonra güncel sürüm sayfası açılır.
3. **Assets** bölümünden `Film-Merkezi-Android-TV` ile başlayıp `.apk` ile biten dosyayı seçin.
4. Android isterse Downloader’a uygulama yükleme izni verin. Kurulum ekranında **Yükle**’yi seçin.

APK’yı [güncel sürüm sayfasından](https://github.com/enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV/releases/latest) telefonunuza veya bilgisayarınıza indirip TV’ye de aktarabilirsiniz.

### İlk açılış

**[İndirmeden ana sayfaya kadar bütün adımları ekran görüntüleriyle izleyin →](docs/kurulum-kilavuzu.md)**

1. Arayüz dilini ve Kumanda / Dokunmatik / Otomatik kullanım biçimini seçin.
2. Sihirbazın otomatik bulduğu [Film Merkezi eklenti deposunu](https://github.com/enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV-Eklentiler) seçip yayıncıyı doğrulayın.
3. Katalog tercihlerini geçip **Yükle**’yi seçin. Kurulabilir eklentiler hazır seçili gelir.
4. İşlem tamamlanınca **Yeniden başlat**’ı seçin; uygulama tekrar açılınca ana sayfaya ulaşırsınız.

Depo eklemeyi atlarsanız daha sonra **Seçenekler → Güncelleme Merkezi** üzerinden ekleyebilirsiniz.

Güncelleme Merkezi yeni APK ve eklentileri gösterir. APK kurulumu Android’in onay ekranından tamamlanır. Eski deneme imzasıyla kurulan uygulamalar için [kayıt aktarımı kılavuzunu](docs/android-signing-migration.md) kullanın.

### Kumanda ve dokunmatik kullanım

**Seçenekler → Kumanda → Kullanım biçimi** bölümünden Kumanda, Dokunmatik veya Otomatik seçilebilir. Varsayılan Otomatik seçeneği son kullanılan girişe göre geçiş yapar. Aynı seçim ilk kurulum sihirbazında da bulunur.

### Eklenti sistemi

Her site tek P eklentisi olarak dağıtılır. Güncel eklentiler için **Film Merkezi 1.0.1 veya üzerini** kurun; ardından Güncelleme Merkezi’nden site deponuzu ve P paketlerini güncelleyin. Listem, geçmiş ve izleme kayıtları korunur.

Önceki P/R paketleri kullanımdan kaldırılmıştır. Eski P/R kurulumu kullanıyorsanız bu paketleri kaldırıp güncel P eklentilerini yükleyin.

## Canlı TV

**CANLI → IPTV ayarları** bölümünden M3U/M3U8 listelerini bağlantıyla veya dosyadan ekleyebilir, GitHub’da liste arayabilir ve Xtream Codes hesabıyla giriş yapabilirsiniz.

**[Liste ekleme, Xtream girişi ve kanal kullanımını 20 resimli adımla öğrenin →](docs/iptv-ayarlar-kilavuzu.md)**

## Film Merkezi’ne destek ol

<a href="https://www.buymeacoffee.com/destekfilmmerkezi"><img alt="Film Merkezi’ne destek ol — Buy me a coffee" src="https://img.buymeacoffee.com/button-api/?text=Buy%20me%20a%20coffee&amp;emoji=%E2%98%95&amp;slug=destekfilmmerkezi&amp;button_colour=FFDD00&amp;font_colour=000000&amp;font_family=Cookie&amp;outline_colour=000000&amp;coffee_colour=ffffff" /></a>

## Geliştirme

Native Kotlin, Leanback ve Media3 kullanılır. Derleme için JDK 25, Android SDK platform 37 ve Build Tools 36.1.0 gerekir. Eklenti kaynakları komşu `Android-Eklentiler` dizininden veya `FM_ADDONS_DIR` üzerinden bulunur.

- [Eklenti SDK’sı](docs/android-plugin-sdk.md)
- [Ayrı IPTV SDK’sı](https://github.com/enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV-Eklentiler-IPTV/blob/main/iptv-sdk/README.md)
- [Katalog ve içerik birleştirme kuralları](docs/eklenti-veri-ve-birlestirme-kurallari.md)
- [APK güncelleme kılavuzu](docs/android-app-updates.md)
- [GitHub yayın kuralları](docs/github-yayin-kurallari.md)

Üçüncü taraf lisansları uygulamanın Hakkında bölümünde bulunur.
