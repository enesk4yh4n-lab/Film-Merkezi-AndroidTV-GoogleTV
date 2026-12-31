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

## Son sürüm: 2.1.1

- IPTV listelerinde Canlı, Film ve Dizi türü seçilebiliyor; içerikler ilgili bölümlerde gösteriliyor.
- Dosyadan liste yükleme 64 MiB ve 250 bin kaydı destekliyor; büyük listeler parçalı işleniyor.
- Liste senkronizasyonu arka planda sürdürülebiliyor; CANLI ekranında ilerleme ve kayıt sayısı gösteriliyor.
- Liste türü değişikliklerinde kayıtlı indeks yeniden düzenleniyor; iptal ve hata durumunda önceki liste korunuyor.

Mevcut sürümün üzerine kurulabilir. Bazı yayın sunucularında HTTP 403 erişim sorunu sürebilir.

## Sürüm güncellemeleri

### [1.0.0](https://github.com/enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV/releases/tag/v1.0.0)

- Katalog daha az bellek kullanıyor ve ilk görünür rafa öncelik veriyor.
- Katalog, oynatıcı ve Güncelleme Merkezi'nde kumanda odağı düzeltildi.
- Eklenti kurulumu ve yeniden başlatma ekranı iyileştirildi.
- IPTV araması ve liste ekleme yenilendi. Uygulama içi dosya tarayıcısı ve daha büyük canlı yayın listeleri destekleniyor.
- Destek QR kodunun başlığı “Beğendiyseniz Destek olun” olarak güncellendi.

### [0.13.12](https://github.com/enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV/releases/tag/v0.13.12)

- Film Merkezi'ne uygulamanın üst çubuğundan, Seçenekler ve Hakkında ekranlarından destek olabilirsiniz.
- Uygulama ve oynatıcı çıkış pencerelerine destek QR kodu eklendi.

### [0.13.11](https://github.com/enesk4yh4n-lab/Film-Merkezi-AndroidTV-GoogleTV/releases/tag/v0.13.11)

- CANLI ekranı yenilendi. Kategoriler, kanallar ve yayın önizlemesi aynı ekranda.
- M3U/M3U8 listeleri dosyadan, adresten veya GitHub aramasından eklenebiliyor. Arama sonuçları liste açık kalırken genişliyor.
- Xtream Codes ve yayın rehberi desteği eklendi. Büyük kanal listeleri kategori bazında önbelleğe alınıyor.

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
