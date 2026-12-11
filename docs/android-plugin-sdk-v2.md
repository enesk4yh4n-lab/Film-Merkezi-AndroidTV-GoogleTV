# Tek P paketi ve ortak ağ politikası — SDK v2

APK iç sınıf bağımlılıklarını, siteye özel tarayıcı profillerini ve oynatma motoru bağımlılığını kaldırmaya yönelik [analiz ve geçiş planı](eklenti-bagimsizligi-plani.md) hazırlanmıştır. Bu öneri aşağıdaki yürürlükteki v2 yeteneklerini henüz değiştirmez.

Üretim sözleşmesi Film Merkezi 0.13.8 / versionCode 47 ile başlar. v2 deposu en az bu sürümü ister. Eski P/R paket biçimi kullanımdan kaldırılmıştır. Mevcut kullanıcılar eski P ve R eklentilerini kaldırıp yeni tek P paketlerini kurmalıdır; Listem, geçmiş ve izleme kayıtları korunur.

## Paket

Bir site = bir P paketi. Katalog, arama, detay, sezon/bölüm, koleksiyon ve kaynak çözümleme aynı `plugin.jar` / `entryClass` içinde çalışır. R paketi, resolver bağımlılığı veya paket başına `origins` bulunmaz. Kalıcı `site.id` değişmez.

```json
{
  "schemaVersion": 2,
  "platform": "android",
  "runtime": "kotlin-dex-v2",
  "sdkMin": 2,
  "sdkMax": 3,
  "id": "p002",
  "type": "site",
  "version": "2.0.0",
  "name": "P002",
  "minAppVersionCode": 47,
  "minSdk": 23,
  "minNetworkPolicyRevision": 2,
  "dependencies": [],
  "entryClass": "app.filmmerkezi.addon.BuiltinEntry",
  "site": { "id": "p002", "name": "P002", "base": "https://example.com" },
  "artifact": {
    "path": "packages/p002/2.0.0/plugin.jar",
    "size": 100,
    "sha256": "DOSYANIN_GERCEK_SHA256_DEGERI"
  }
}
```

Paket üreticisi site metadata ve giriş sınıfını korur, runtime kodunu tek DEX/JAR paketine derler. APK'da sağlayıcı veya resolver kodu yüklenmez. `describe` yanıtındaki `sdk: 1`, mevcut JSON çağrı sözleşmesinin sürümüdür; dağıtım biçiminin v2 olmasıyla çelişmez.

`resolve` çağrısı doğrudan site paketine gider. Ayrı resolver seçimi ve `_resolverId` yönlendirmesi v2'de kullanılmaz. Yerleşik YouTube çağrısı çekirdeğin yeteneği olarak kalır. SDK dışı iç ABI yardımcılarına bağımlılık bu sürümde kaldırılmamıştır.

## Depo

İndekste `schemaVersion: 2`, `runtime: kotlin-dex-v2` bulunur. `packages` yalnız P site paketlerini içerir. Üretim geçiş indeksi revizyon 103, ortak ağ politikası revizyon 2'dir:

```json
{
  "networkPolicy": {
    "path": "network-policy/2/network-policy.json",
    "sha256": "DOSYANIN_GERCEK_SHA256_DEGERI",
    "size": 12345,
    "revision": 2
  }
}
```

Politika dosyasının aynı yolda `.sig` karşılığı vardır. Özgün baytlar, imzalı indeksteki hash/boyut/revizyon ve sabitlenmiş depo yayıncı anahtarı ile doğrulanır. İndeks ve politika tek işlemde kaydedilir. Bozuk veya yarım indirme mevcut kaydı değiştirmez. Düşük revizyon veya aynı revizyonda farklı politika reddedilir. Ağ yoksa son kayıtlı doğrulanmış politika kullanılır.

Politika-only güncellemede eklenti DEX/manifesti değişmez ve yeniden kurulum gerekmez. Depo yenilemesi politikayı getirir. Yeni eklenti, ihtiyaç duyduğu minimum politika revizyonu indirilmeden etkinleştirilemez.

## Ortak izinlerin kullanımı

Bütün v2 eklentiler aynı güvenilen depo politikalarının ortak havuzuna erişir. Paket başına CDN sınırı yoktur. Kapalı depo, zaten kurulu paketleri veya kayıtlı doğrulanmış politikayı kendiliğinden silmez.

- SDK HTTP ve yönlendirmeleri, katalog istekleri, afiş yükleyici, gömülü WebView ve ExoPlayer veri kaynağı ortak kapıya bağlanır.
- Kurulu sitenin native Site Yönetimi üzerinden onaylanan tam adresi ve kayıtlı alias'ları site izni olarak korunur. Kullanıcının site adresini değiştirmesi CDN JSON güncellemesi gerektirmez.
- Plugin HTTP çağrısı site/API/player/media/subtitle/script/image izinlerinin ortak birleşimini kullanır. Afiş yükleyici `image`; oynatıcı medya/altyazı/önizleme izinlerini kullanır.
- Eski `origins` alanında görev ayrımı bulunmadığından ithal edilen manifest izinleri tüm görevlerle hazırlanmıştır. Bu, canlı trafik üzerinden kesin sınıflandırma değildir. Ayrı bildirilen medya/script kısıtları korunur.
- DNS yerel ağ koruması, yönlendirme kontrolü ve Cookie oturum ayrımı korunur. Ortak izin listesi ortak Cookie deposu değildir. Çapraz host yönlendirmesinde ilk isteğin açık Cookie/Authorization başlığı aynı değerle taşınıyorsa kaldırılır.
- Gömülü oynatıcı bildirimi `embeddedPlayback.commonNetwork: true` kullanır, `mediaOrigins` içermez. Profil, medya yolu ve token-parametresi koşulları çekirdekte uygulanır.
- JWPlayer'ın çekirdekteki bileşen dosyası kuralları korunur. Yeni çözümleme davranışı sırf izin eklemekle oluşmaz.

Desteklenen alan adı biçimleri [ortak politika sözleşmesinde](ortak-ag-politikasi-v2.md) açıklanır.

## Üretim paketi hazırlama

Üretim üreticisi uygulama kodunu ve yayıncı anahtarını doğrular; v2 imzalı paketlerini mevcut eklenti deposuna yazmadan, `reports/` altındaki yeni yerel klasöre hazırlar:

```text
node tools/build-production-addons-v2.cjs --key <depo-disinda>/publisher.pem --out reports/<yeni-yayin-klasoru>
```

Hazırlanan indeks, manifest, imzalar ve DEX doğrulanıp APK sürümüyle uyumu sınandıktan sonra eklenti deposuna alınır. Yayımlanmış eski paket dosyaları değiştirilmez; yeni imzalı indeks yalnız v2 tek P paketlerini listeler.

## Yerel QA

QA üreticisi ayrı anahtar ve izole uygulama kimliğiyle çalışır; resmi yayıncı anahtarını ve mevcut çıktı klasörünü reddeder:

```text
node tools/build-unified-addons.cjs <reports-altinda-yeni-klasor> <depo-disinda-QA-anahtari> <birlesik-runtime-plugin.jar>
```

QA indeksi üretim güncelleme merkezinde kullanılmaz. `single-packages/<P-kodu>/source.json` ve `shared/network-policy.source.json` yetkili geliştirme girdileridir. `reports/` envanteri inceleme içindir; QA fixture'ları üretim politikasına dahil edilmez.
