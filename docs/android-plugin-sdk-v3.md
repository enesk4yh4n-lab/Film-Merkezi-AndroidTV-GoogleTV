# Android eklenti SDK v3

V3 Kotlin/DEX paketleri yalnız `pluginApi` üzerinden Android kabuğuyla konuşur. Ayrı Gradle yapısı uygulamanın `classes.jar` çıktısını kullanmaz. `PluginApiParent`, Java ve Android platform sınıfları ile yayımlanmış `pluginapi` sınıflarını paylaşır. İmzalı kod aynı uygulama UID’si altında, eklenti sürecinde çalışır. Bu süreç bir güvenlik sandbox’ı değildir.

## İndeks ve kurulum

- `schemaVersion` 3, `platform` `android`, `runtime` `kotlin-dex-v3`. Manifestte `sdkMin: 3` ve üst sınır hariç `sdkMax: 4` kullanılır.
- `type: site` eklentileri mevcut P/C kodunu ve `site.id` alanını korur. C kodları genellikle canlı yayın ve TV kanalı siteleri için ayrılır; ilk kod C001'dir. Ayrı bir APK veya eklenti SDK'sı gerektirmez. `type: resolver` olan `component-*` kayıtları aynı yayıncının imzalı indeksinden gelen yönetilen bağımlılıklardır. Kullanıcı site satırından kurar. Eklenti, bileşenin uyumlu sürüm aralığını bildirir.
- V3 biçimine geçen P paketleri ve bu biçimde yayımlanan her yeni P paketi **3.0.0** ile başlar. Sonraki değişikliklerde paketin sürümü artırılır. İndeks revizyonu, APK sürümü ve yönetilen bileşen sürümleri kendi sıralarını izler.
- `plugin.jar`, manifest ve ortak ağ politikası SHA-256 ile imzalı zincire bağlanır. V3 JAR’ları sıkıştırılmış 4 MiB ve açılmış 12 MiB sınırına tabidir. İçerik özetine göre saklanır. Birden çok P aynı bileşeni gerektirirse tek kopya kurulur.
- Yeni biçim için `v3/filmmerkezi-android-repository.json` yolu kullanılabilir. Kayıtlı eski depodan geçişte aynı yayıncı anahtarı, depo kimliği ve artan revizyon doğrulanır. Geçiş adresinde indeks yoksa kayıtlı adres kullanılır. V3 indeksinden eski şemaya dönüş reddedilir.
- Eklenti sürümü değişmeden uyumlu bileşen güncellemesi bulunursa Güncelleme Merkezi bunu ilgili P satırında gösterir. Kurulumun etkinleştirilmesi mevcut atomik paket seti ve açılış kontrolünden geçer. Kapalı eklentinin tercihi korunur.

## Çalışma yetenekleri

- Site kodu katalog, detay, bölüm ve kaynak sonuçlarını mevcut JSON alanlarıyla döndürür. Ortak kimlik ve birleştirme kararı uygulamada kalır. `site.episodeNumbering: continuous` numarasız veya düz bölüm arşivi için mevcut arşiv akışını seçer. Varsayılan `seasoned` olur.
- `site.episodeNumbering: mixed` destekleyen APK’da numaralı bölümleri korur ve yalnız numaralı bölüm dönmeyen dizi için numarasız arşivi ister. `browse` isteği dizi adresini ve `page: 1` imlecini taşır. Eklenti aynı diziye bağlı, `episodeNumber` içermeyen `EPISODE` kartlarını döndürür. Bu yeteneği kullanan paket, hem manifestte hem depo indeksinde özelliği içeren minimum uygulama sürümünü bildirmelidir.
- V3 tarayıcı hazırlığı `embeddedPlayback.profile: browser-hls-v1` ile tanımlanır. `recipe`, kesin giriş yolu veya tek slug ile sınırlı yol öneki, izin verilen sorgu alanları, isteğe bağlı playlist dosyası ve en fazla 16 KiB imzalı betik alır. `sameOriginPostSuffix` bildirildiyse betik aynı kökendeki tek alt adresin gövdesini ağ köprüsüne verebilir. POST gövdesi en fazla 16 KiB olabilir ve yönlendirme izlenmez. HLS yanıtı uygulama tarafından doğrulandıktan sonra normal ExoPlayer kaynağı olur. Oturum çerezleri hazırlık kapsamında tutulur.
- Aynı bölüme ait sıralı HLS VOD kaynaklarında `resolve`, ilk kaynak nesnesine `followingParts` ekleyebilir. Bu sıra 1–11 tam kaynak nesnesi içerir. Alt nesneler kendi başlıklarını ve altyazılarını taşır. İç içe parça, süreli URL, alternatif kalite listesi ve ayrı ses dosyası bu biçimde kabul edilmez. Eklenti, parçaları yalnız sitenin içerik sayfasında açıkça bildirdiği sırayla ve aynı bölüm kimliğini doğrulayarak döndürür. APK tek medya zaman çizelgesinde oynatır ve birleşik konumu kaydeder. Bu yetenek için deneme APK sürüm kodu 51 gerekir.
- P018'e özel tarihî `interactive-episode-hls-v1` deneme profili yeni geliştirme kabuğundan çıkarıldı. P018 yayından kaldırılmıştır; bu kod yeniden kullanılmaz. Yeni hazırlıklar genel hizmet sözleşmesini kullanır.
- YouTube kullanan eklentiler `component-youtube` bağımlılığını bildirir. Bileşen NewPipe'ı ve kendi çalışma zamanı bağımlılıklarını taşır. Yeni geliştirme kabuğu NewPipe'ı üretim APK'sına paketlemez; eski P/R paketinin yerleşik YouTube çözümleyicisini istemesi açık uyumsuzlukla sonuçlanır. Yeni bileşen için gerekli genel medya yetenekleri ve uygun alt sürüm birlikte bildirilir.

### Canlı TV girdileri

Yeni Canlı TV ekranını içeren uygulamalar, etkin v3 site manifestindeki isteğe bağlı `site.liveChannels` dizisini okuyabilir. Bu alanı kullanan paketin minimum APK kodu ilgili resmî sürüm yayımlanırken belirlenir.

`site.liveCatalog: true` bildiren v3 site eklentileri canlı listeyi çalışma sırasında sağlayabilir. `liveCatalog` en fazla 128 `channels` satırı döndürür. Her satır kararlı `id`, `name`, `kind`, aynı siteye ait HTTPS yayın sayfası `url` ve varsa `group` ile `logo` taşır. `liveResolve` çağrısı seçilen satırın `url` değerini alır, güncel medya adresini ve gerekiyorsa `referer` bilgisini döndürür. Uygulama imzalı ağ izinlerini doğrular ve medyayı ExoPlayer’da açar.

Depo, imzalı indeksinde `publicLiveMedia: true` bildirirse canlı medya ve alt isteklerinde CDN alan adı listesi yerine herkese açık HTTPS denetimi kullanılır. Bu yetenek CDN izni dışındaki kapsamı değiştirmez. Canlı eklenti, HLS listesini doğrulayan GET isteğinde SDK ağ köprüsüne `liveMedia: true` ile imzalı site kök adresini `referer` olarak verebilir. Bu işaret yalnız `liveCatalog` ve `liveResolve` çağrılarında değerlendirilir. API, katalog, EPG ve görseller mevcut ağ kurallarını kullanır. Desteklemeyen APK’larda eski CDN kuralları uygulanır.

```json
[
  {
    "id": "live",
    "name": "Örnek Kanal",
    "group": "Ulusal",
    "kind": "channel",
    "mode": "media",
    "url": "https://media.example.com/live/master.m3u8"
  }
]
```

- Bir site en fazla 128 benzersiz kanal kimliği bildirir. Kimlik URL'den bağımsız olmalı ve güncellemelerde korunmalıdır. `kind` açıkça `channel` veya `match` olur. `logo` isteğe bağlı HTTPS adresidir.
- CANLI listesine alınacak kaynak, Android oynatıcıda ilk görüntü ve zaman ilerlemesiyle doğrulanmalıdır. Süreli yayın bağlantısı manifestte kalıcı adres olarak kullanılmaz.
- Yayıncı sayfası süreli bir HLS bağlantısı ilan ediyorsa `playlistPage` aynı siteye ait HTTPS adresini, `url` ise beklenen HLS adresinin sorgusuz biçimini taşır. Android sayfayı kanal seçilirken, deponun `site` izniyle okur. Yalnız bildirilen sunucu ve yoldaki HLS bağlantısı güncel sorgusuyla oynatıcıya aktarılır.
- `media` doğrudan yayını mevcut oynatıcıyla açar. Manifest, yönlendirmeler ve alt istekler deponun imzalı ağ politikasındaki `media` izinlerini kullanır. Logo varsa imzalı `image` iznine tabidir. Eski imzalı paketlerdeki `web` kayıtları okunabilir ancak CANLI ekranında gösterilmez.
- İmzalı IPTV paketleri ile kullanıcının kendi M3U listeleri de aynı Canlı TV ekranında görünür. Kullanıcı listelerinin ağ istekleri imzalı site ve IPTV paketlerinin ağ izinlerine dahil edilmez.
- `logo` alanında resmî kanal logosu veya sitenin resmî simgesi kullanılır. İsteğe bağlı `guidePage` ve `guideFormat` birlikte bildirilir. Rehber adresi sitenin HTTPS kökeninde ve `site` izninde olmalıdır. `broadcast-event` açık tarihli BroadcastEvent ile yayın saatlerini, `dated-schedule` yayıncının tarihli program kayıtlarını işler. Rehber, kanal oynatmasından bağımsız yüklenir.

## Yerel paket üretimi

`Android-Eklentiler` klasöründe `:standalone:assembleDebug` ve `:standalone:standaloneRuntimePaths` çalıştırılır. `tools/package-standalone-adapter.py` AAR’ı ve özel bağımlılıkları DEX JAR’a dönüştürür. D8/L8, Android 23 hedefi için uyumluluk kodunu pakette derler. `-PwithYoutube=true` bileşen girişini ve NewPipe bağımlılıklarını dahil eder. `tools/build-standalone-qa.cjs` üretim anahtarını reddeder ve yeni bir `tools/Derleme ve Deneme Çıktıları/Test ve Doğrulama/` alt dizinine yazar. P kodları sürüm argümanı olmadan verilirse **3.0.0** kullanılır. `FM_QA_YOUTUBE_JAR` bileşen dosyasını seçer. Bileşen sürümü `FM_QA_YOUTUBE_VERSION` ile ayrı verilebilir.

Medya motorunun sürümünü değiştirecek çalışma zamanı, native codec yükleme, DRM entegrasyonu ve bağımsız varlık deposu için ayrı sözleşme gerekir. Bu belge o özellikleri v3’ün mevcut yetenekleri olarak tanımlamaz.


## IPTV oynatıcı sayfaları ve geçici yayın oturumları

Film Merkezi 1.0.1+ sözleşmesi: `site.iptvResolveHosts`, eklentinin IPTV listelerindeki hangi oynatıcı sayfası alan adlarını çözümlediğini bildirir. Alan adı ve gerçek alt alanları sınır kontrollü eşleşir. Bu bildirim genel ağ politikasını genişletmez; eklentinin imzalı ağ kuralları yine uygulanır. Devre dışı veya uyumsuz eklenti seçilmez.

`iptvResolve` isteği `site` ve `url` içerir; yanıt normal `ResolvedSource` sözleşmesidir. Başlıklar, altyazılar ve geçici oturum çerezleri normal çözümleme yoluyla taşınır. Çözümleyici yoksa doğrudan medya adreslerinin mevcut davranışı sürer. HTML sayfasının oynatılabilir yayın olduğu varsayılmaz.

İhtiyaç duyan çözümleyici, kaynak `navigation.pluginSession` alanında `siteId` ve geçici `id` döndürebilir. Kabuk etkin kaynak için `sessionStatus` çağırır; değişim veya kapanışta `sessionClose` çağrısını süre sınırlı olarak tamamlar. Her iki istekte `site` ve `sessionId` bulunur. Site uç noktaları, çerezler ve oturum protokolü eklentide kalır. Oturum kimliği ve imzalı medya adresi kalıcı tercihlere yazılmaz. Durum isteğinin geçici hatası oynayan videoyu kendiliğinden kesmez.

Kategori yollarında imzalı sabit sorgular kullanılabilir (`/filmler?genre=Animasyon`). Sayfalama, bu sorguları değiştiremez; ek veya yinelenen parametreler reddedilir. `page` ve `sayfa` sabit filtre olarak kullanılamaz; ilgili `pageParameter` alanıyla belirtilir.

Bu işlemleri kullanan paketler en az Film Merkezi 1.0.1 (versionCode 58) ister.
