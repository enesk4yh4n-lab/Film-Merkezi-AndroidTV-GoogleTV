# Android eklenti SDK v3

V3 Kotlin/DEX paketleri yalnız `pluginApi` üzerinden Android kabuğuyla konuşur. Ayrı Gradle yapısı uygulamanın `classes.jar` çıktısını kullanmaz. `PluginApiParent`, Java ve Android platform sınıfları ile yayımlanmış `pluginapi` sınıflarını paylaşır. İmzalı kod aynı uygulama UID’si altında, eklenti sürecinde çalışır. Bu süreç bir güvenlik sandbox’ı değildir.

Film Merkezi 0.13.10, Kotlin/DEX v3 paketlerini destekler.

## İndeks ve kurulum

- `schemaVersion` 3, `platform` `android`, `runtime` `kotlin-dex-v3`. Manifestte `sdkMin: 3` ve üst sınır hariç `sdkMax: 4` kullanılır.
- `type: site` eklentileri mevcut P kodunu ve `site.id` alanını korur. `type: resolver` olan `component-*` kayıtları aynı yayıncının imzalı indeksinden gelen yönetilen bağımlılıklardır. Kullanıcı P satırından kurar. Eklenti, bileşenin uyumlu sürüm aralığını bildirir.
- V3 biçimine geçen P paketleri ve bu biçimde yayımlanan her yeni P paketi **3.0.0** ile başlar. Sonraki değişikliklerde paketin sürümü artırılır. İndeks revizyonu, APK sürümü ve yönetilen bileşen sürümleri kendi sıralarını izler.
- `plugin.jar`, manifest ve ortak ağ politikası SHA-256 ile imzalı zincire bağlanır. V3 JAR’ları sıkıştırılmış 4 MiB ve açılmış 12 MiB sınırına tabidir. İçerik özetine göre saklanır. Birden çok P aynı bileşeni gerektirirse tek kopya kurulur.
- Yeni biçim için `v3/filmmerkezi-android-repository.json` yolu kullanılabilir. Kayıtlı eski depodan geçişte aynı yayıncı anahtarı, depo kimliği ve artan revizyon doğrulanır. Geçiş adresinde indeks yoksa kayıtlı adres kullanılır. V3 indeksinden eski şemaya dönüş reddedilir.
- Eklenti sürümü değişmeden uyumlu bileşen güncellemesi bulunursa Güncelleme Merkezi bunu ilgili P satırında gösterir. Kurulumun etkinleştirilmesi mevcut atomik paket seti ve açılış kontrolünden geçer. Kapalı eklentinin tercihi korunur.

## Çalışma yetenekleri

- Site kodu katalog, detay, bölüm ve kaynak sonuçlarını mevcut JSON alanlarıyla döndürür. Ortak kimlik ve birleştirme kararı uygulamada kalır. `site.episodeNumbering: continuous` numarasız veya düz bölüm arşivi için mevcut arşiv akışını seçer. Varsayılan `seasoned` olur.
- `site.episodeNumbering: mixed` destekleyen APK’da numaralı bölümleri korur ve yalnız numaralı bölüm dönmeyen dizi için numarasız arşivi ister. `browse` isteği dizi adresini ve `page: 1` imlecini taşır. Eklenti aynı diziye bağlı, `episodeNumber` içermeyen `EPISODE` kartlarını döndürür. Bu yeteneği kullanan paket, hem manifestte hem depo indeksinde özelliği içeren minimum uygulama sürümünü bildirmelidir.
- V3 tarayıcı hazırlığı `embeddedPlayback.profile: browser-hls-v1` ile tanımlanır. `recipe`, kesin giriş yolu veya tek slug ile sınırlı yol öneki, izin verilen sorgu alanları, isteğe bağlı playlist dosyası ve en fazla 16 KiB imzalı betik alır. `sameOriginPostSuffix` bildirildiyse betik aynı kökendeki tek alt adresin gövdesini ağ köprüsüne verebilir. POST gövdesi en fazla 16 KiB olabilir ve yönlendirme izlenmez. HLS yanıtı uygulama tarafından doğrulandıktan sonra normal ExoPlayer kaynağı olur. Oturum çerezleri hazırlık kapsamında tutulur.
- Aynı bölüme ait sıralı HLS VOD kaynaklarında `resolve`, ilk kaynak nesnesine `followingParts` ekleyebilir. Bu sıra 1–11 tam kaynak nesnesi içerir. Alt nesneler kendi başlıklarını ve altyazılarını taşır. İç içe parça, süreli URL, alternatif kalite listesi ve ayrı ses dosyası bu biçimde kabul edilmez. Eklenti, parçaları yalnız sitenin içerik sayfasında açıkça bildirdiği sırayla ve aynı bölüm kimliğini doğrulayarak döndürür. APK tek medya zaman çizelgesinde oynatır ve birleşik konumu kaydeder. Bu yetenek için deneme APK sürüm kodu 51 gerekir.
- P018 için `interactive-episode-hls-v1` profili, kaynak menüsündeki **Tarayıcı ile hazırla** seçeneğini etkinleştirir. WebView yalnız seçilen bölüm sayfasını ana sayfa olarak açar. Kullanıcı site oynatıcı kontrollerini kullanır. Uygulama, imzalı ortak ağ politikası kapsamındaki ana HLS isteğine verilen yanıtı kendi ağ istemcisiyle doğrular. Geçerli bir oynatma listesi geldiğinde WebView kapanır ve ExoPlayer oturumu başlar. Başarısız CDN isteğinde WebView oturumu açık kalır. Süreli adres yalnız bellekte kalır. Yerel deneme için minimum APK kodu 52’dir.
- YouTube kullanan eklentiler `component-youtube` bağımlılığını bildirir. Bileşen NewPipe’ı ve kendi çalışma zamanı bağımlılıklarını taşır. Eski kurulumların çalışma yolu önceki host çözümleyicisini kullanabilir.

## Yerel paket üretimi

`Android-Eklentiler` klasöründe `:standalone:assembleDebug` ve `:standalone:standaloneRuntimePaths` çalıştırılır. `tools/package-standalone-adapter.py` AAR’ı ve özel bağımlılıkları DEX JAR’a dönüştürür. D8/L8, Android 23 hedefi için uyumluluk kodunu pakette derler. `-PwithYoutube=true` bileşen girişini ve NewPipe bağımlılıklarını dahil eder. `tools/build-standalone-qa.cjs` üretim anahtarını reddeder ve yeni bir `reports/` alt dizinine yazar. P kodları sürüm argümanı olmadan verilirse **3.0.0** kullanılır. `FM_QA_YOUTUBE_JAR` bileşen dosyasını seçer. Bileşen sürümü `FM_QA_YOUTUBE_VERSION` ile ayrı verilebilir.

Medya motorunun sürümünü değiştirecek çalışma zamanı, native codec yükleme, DRM entegrasyonu ve bağımsız varlık deposu için ayrı sözleşme gerekir. Bu belge o özellikleri v3’ün mevcut yetenekleri olarak tanımlamaz.
