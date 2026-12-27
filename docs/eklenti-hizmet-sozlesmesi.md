# Bağımsız eklenti hizmetleri — yerel geliştirme sözleşmesi

Durum: genel hizmet altyapısı yerelde uygulandı; bağımsız sağlayıcı/bileşen ve tarayıcı POST hazırlığı dondurulmuş QA APK'sında doğrulandı. Yayımlanmış 1.0.2 APK bu yeni ABI'yi içermez. Üretim minimum sürümü yayın onayında belirlenecek; yerel QA sürüm kodu üretim uyumluluğu vaadi değildir.

## ABI

Mevcut `Plugin` ve `PluginHost` Java arayüzleri değişmez. Yeni kabuk `PluginServiceHost extends PluginHost` sağlar:

```java
String capabilities();
String service(String service, int version, String method, String payload) throws Exception;
```

Yanıtlar ve istekler JSON'dur. Eklenti `instanceof PluginServiceHost` ile varlığını kontrol edebilir. Eklentinin ana uygulamanın iç sınıflarına, Activity'ye, oynatıcıya veya veritabanına erişmesi gerekmez.

## Mevcut hizmetler

| Hizmet | Sürüm | Yöntem | İşlev |
|---|---|---|---|
| network | 1 | request | Mevcut imzalı ağ kapısından HTTP isteği. Eski request JSON sözleşmesi korunur. |
| storage | 1 | get / put / remove | Eklentiye ait anahtar/değer alanı. İstek key/value, yanıt value. |
| components | 1 | call | Bildirilmiş bileşene id/operation/payload çağrısı. |
| cancellation | 1 | status | Çağrının iptal durumunu cancelled alanında bildirir. |
| browser | 1 | evaluate / prepare | Eklentinin verdiği adres/betikle geçici WebView; DOM/JS sonucu veya doğrulanmış HLS kaynağı. |
| assets | 1 | read | İmzalı JAR içindeki assets/ dosyasını UTF-8 veya Base64 okur; çıkarma yapmaz. |
| preferences | 1 | get / set | Manifestte tanımlı, türü denetlenen eklenti ayarlarını okur/yazar. |
| media | 1 | capabilities | Desteklenen kaynak türlerini, sıralı parça/istek yenileme ve genel HTTP taşıma bildirimlerini açıklar; codec donanımı garantisi değildir. |

Oynatma yenileme sözleşmesi ve paket nesli/oturum sabitlemesi yerelde uygulandı. Sürüm değişimi, worker yeniden açılması ve yerel Media3 oynatması hedefli testlerle doğrulandı. Mevcut tarayıcı tarifleri geçiş köprüsünde de çalışır. Yeni hizmetler yerel geliştirme APK'sındadır; 1.0.2 uyumluluğu veya bütün kaynakların güncel erişilebilirliği iddia edilmez.

## İmzalı manifest bildirimi

V3 manifestte isteğe bağlı `extensionApi` alanı:

```json
{
  "version": 1,
  "requires": { "network": 1, "components": 1 },
  "optional": { "future.browser": 1 },
  "operations": { "suggest": 7000, "catalog.enrich": 12000 }
}
```

- `requires` içindeki hizmet/sürüm yoksa manifest anlamlı bir uyumsuzlukla reddedilir.
- `optional` içinde olmayan bir hizmet paketin temel işlevini engellemez. Eklenti capabilities sonucuna göre karar verir.
- `operations`, eklentinin sunduğu ek yöntemler ve milisaniye cinsinden çağrı bütçeleridir. 1–120 saniye sınırı vardır. `describe`, standart katalog/çözümleme yöntemleri ve mevcut v3 oturum yöntemleri alan olmadan çalışır.
- `liveCatalog/liveResolve` canlı yetenek bildirimi gerektirir; ek operasyon bildirimi bu koşulu kaldırmaz.
- Bir bileşenin yeni işlemi APK kaynaklarına eklenmez: bileşenin kendi imzalı manifestinde bildirilir. Çağıranın imzalı bağımlılığı, yayıncı ve sürüm aralığı doğrulanır.
- Yeni hizmet sürümü mevcut APK'nın sağlamadığı platform yeteneğini otomatik yaratmaz. Gerekli/isteğe bağlı ayrımı bunun içindir.
- Eklenti sürecindeki ağ izinleri, iptal, süreç kurtarma ve depolama kapsamı korunur. Kontrol mesajları medya baytı taşımaz.

## Bağımsız örnekler ve kanıt

`android/pluginApi/examples/IndependentProvider.java` ve `IndependentComponent.java`, yalnız SDK, Java ve Android JSON API'sine karşı derlenen örneklerdir. Üretim P kodu atanmamıştır.

`IndependentPluginCompileTest`, APK sınıfları derleyici classpath'inde olmadan bu kaynakları derler; APK iç sınıflarını göremeyen bir classloader ile sağlayıcı → ağ hizmeti → yeni bileşen işlemi yolunu çalıştırır. Bu JVM düzeyinde sınır kanıtıdır; Android DEX/emülatör/oynatma kabulünün yerine geçmez.

`PluginServicesTest`, manifest/yetenek, isteğe bağlı gelecek hizmet, bilinmeyen işlem, bileşen export'u, sürüm uyumsuzluğu, bütçe ve hizmet yönlendirmesini doğrular.

## Genel tarayıcı adres tarifleri

Mevcut `browser-hls-v1` tarifinde `entryPath` yerine `entryTemplates` dizisi kullanılabilir. Örneğin `/watch/{segment}`, `/series/{segment}/season/{number}/episode/{number}` ve `/archive/{path}`. `{segment}` tek adres parçası, `{number}` rakam, sonda kullanılan `{path}` en fazla sekiz adres parçasıdır. En fazla 16 şablon bildirilir. Köken ve sorgu denetimleri korunur.

Bu alanla yeni site yollarını APK'ya profil eklemeden tanımlamak mümkündür. Tarifi olan paketlerde `mediaPathPrefix: "/"` kökteki veya farklı alt yollardaki listeleri kapsayabilir; ortak CDN denetimi devam eder. Bu alan yalnız adres tarifidir; doğrudan worker hizmeti aşağıda ayrıca tanımlanır.

## Worker tarayıcı hizmeti

`browser.evaluate` veya `browser.prepare` isteği `url`, en fazla 16 KiB `script`, isteğe bağlı `timeoutMs` (1–90 sn) ve `pollMs` (100–2000 ms) alır. Eklenti HTML'yi zaten kendi HTTP isteğiyle almışsa en fazla 1 MiB `document` verebilir; belge aynı izinli kökenle yüklenir ve tekrar indirilmez.

`evaluate`, betiğin null olmayan JSON sonucunu `result` alanında döndürür. `prepare`, `match.pathPrefix` ve isteğe bağlı `match.playlistFile` ile eşleşen, HLS yanıtı doğrulanmış kaynağı normal kaynak JSON'u olarak döndürür. Alan adı, yol veya site kodu APK'ya yazılmaz. Ortak ağ politikası ve yönlendirme denetimleri geçerlidir.

İsteğe bağlı `sameOriginPostSuffix` tek bir `/start` benzeri adres eki bildirir. Betik sayfa kodundan önce kurulur; `X-Fm-Prepare-Body` başlığında URL kodlanmış gövde taşıyan GET isteği yalnız giriş sayfasının aynı kökenindeki, giriş yoluna bu ek eklenip sorgusu çıkarılarak oluşturulan uç noktada POST'a çevrilir. Gövde 16 KiB, başlık taşıması 48 KiB sınırındadır; yalnız form/JSON/düz metin desteklenir. POST yönlendirmesi izlenmez. Giriş belgesi eklenti tarafından verilmişse erken betik aynı belgeye eklenir. Diğer POST istekleri açılmaz. Bu, yayımlanmamış ilk hizmet SDK'sının parçasıdır; önceki QA APK'larının bu alanı desteklediği varsayılmaz.

WebView ana iş parçacığında, eklenti sürecinde ve tek hazırlık yuvasıyla çalışır. Android 9+ için ayrı WebView veri dizini kullanılır. Tamamlanma, iptal, hata ve zaman aşımında görünüm, zamanlayıcı ve ağ kaynakları kapatılır. Video yine Media3'te oynar. Her sitenin otomatik hazırlanacağı garantisi verilmez.

## Varlıklar ve ayarlar

`assets.read` isteği `path` (assets/ altında) ve isteğe bağlı `encoding` (utf8/base64) alır; en fazla 512 KiB döndürür. Yanıt body/encoding/size içerir. Dosya yola çıkarılmaz ve APK kaynaklarına eklenmez.

`extensionApi.settings` en fazla 32 alan tanımlar. Her alan key/label/type taşır. `toggle` Boolean, `choice` value/label seçenekleri, `text` maxLength ve isteğe bağlı secret kullanır. Varsayılanın türü ve seçim değeri doğrulanır. Ayarlar Güncelleme Merkezi → kurulu eklenti → Eklenti ayarları yolunda Klasik native görünümle çizilir.

`preferences.get` values nesnesi döndürür. `set`, key/value alır. Kaydetme bitmeden başarı gösterilmez. Ayarlar yayıncı/paket kimliğiyle adlandırılan atomik dosyada tutulur; süreçler arası kilit ve her okumada disk erişimi eski SharedPreferences önbelleği sorununu önler. Paket kaldırma/yayından çekme kullanıcı tercihlerini silmez.

## Eklentinin yönettiği katalog bölümü

`extensionApi.operations` içinde `catalog.section` ve `extensionApi.catalogSections` içinde mevcut bölüm adları bildirilebilir. Kabuk section ve next gönderir; eklenti kendi ağ isteklerini ve opak sayfalama verisini yönetip standart CatalogPage döndürür. APK kategori URL'si üretmez. Kart ve devam imleci site kimlikleri denetlenir. Eski manifest yolları geçiş süresince çalışır.

Mevcut imleç `siteId/url/page/fields` zarfıdır. Sağlayıcının API token'ı veya serileştirilmiş devam verisi `fields` içindeki metin değerlerinde tutulabilir; kabuk bunu yorumlamadan sonraki çağrıya taşır. Zarfın kaynak site ve adres denetimleri sürer. Bu, sınırsız biçimde keyfî JSON kabul edildiği anlamına gelmez.

## Oynatma oturumu ve yenileme

Sağlayıcı, çözümleme yanıtında `navigation.pluginSession` verebilir:

```json
{
  "siteId": "provider-id",
  "id": "opaque-session-id",
  "statusOperation": "playback.status",
  "renewOperation": "playback.renew",
  "closeOperation": "playback.close",
  "pollIntervalMs": 10000,
  "renewIntervalMs": 60000
}
```

İşlem adları paketin imzalı `extensionApi.operations` alanında bildirilir. Eski sessionStatus/sessionClose adları da desteklenir. Site kimliği sahibiyle eşleşir; opak oturum kimliği en fazla 512 karakterdir. Durum aralığı 1–60 saniye, yenileme aralığı 1 saniye–1 saattir. `renewOperation` isteğe bağlıdır. Kabuk bu yöntemlere site ve sessionId gönderir.

Durum/yenileme yanıtı isteğe bağlı `requestUpdates` taşıyabilir:

```json
{
  "match": { "hosts": ["cdn.example.com"], "pathPrefix": "/media/" },
  "headers": { "X-Playback-Session": "new-value" },
  "query": { "token": "new-value" },
  "urlPrefixes": [
    { "from": "https://cdn.example.com/media/", "to": "https://new-cdn.example.com/media/" }
  ]
}
```

Bu kurallar sonraki eşleşen medya isteklerine atomik uygulanır; Media3 yeniden oluşturulmaz ve medya baytları Binder'dan geçmez. Alan adları açık listedir; en fazla 32 alan, 32 başlık/parametre ve 16 adres öneki vardır. URL yönlendirme önekleri HTTPS ve standart port kullanır. Yeni hedef de ortak ağ politikasına tabidir. Cookie/Host/Content-Length gibi küresel başlık değiştirmeleri kabul edilmez. Çerezler ayrı sessionCookies alanıyla alan adı/yol/süre kapsamını koruyan bellekteki kavanoza eklenir. Bu bilgiler kalıcı tercih dosyasına yazılmaz.

Host, çözümleme sırasında sahibin ve bütün bildirilmiş bileşenlerinin doğrulanmış dosyalarını sabitler; `navigation.pluginGeneration` alanını kendisi ekler. Eklenti bu alanı üretmez. Oynayan kaynak nesli sahiplenir; yeni paket sürümü yeni çağrılarda kullanılırken mevcut oturumun yöntemleri eski DEX ve bağımlılık kapanışına gider. Eski oturum için gereken ağ politikası da kapanana kadar korunur. Kapatma yöntemi bittikten sonra nesil serbest bırakılır; sahiplenilmeyen hazırlıklar 90 saniyede, sahibi ölen nesiller sonraki temizlikte kaldırılır. Kalıcı nesil kaydı medya URL'si, Cookie veya opak oturum kimliği içermez.

Durum tutan DEX nesneleri normal LRU temizliğinde korunur. Worker gerçekten kapanırsa eklenti kendi opak oturumunu yeniden kurabilmelidir; host bunun her sağlayıcı için otomatik mümkün olduğunu iddia etmez. `IndependentGenerationProvider` bu geri kurmayı yalnız kendi yerel fixture oturumu için gösterir.

## Görseller ve medya taşıma tercihleri

`site.imageHeaders`, afiş isteklerinde kullanılacak en fazla 16 statik başlığı tanımlar. Başlıklar paket imzasıyla doğrulanır ve User-Agent, Referer veya özel X başlıkları için APK'ya site kodu eklenmez. Adlar büyük/küçük harften bağımsız tekil olmalıdır. Değerler en fazla 2048 karakterdir; kontrol karakterleri, Cookie/Authorization/Host ve bağlantı yönetim başlıkları kabul edilmez. Kullanıcı oturumu veya geçici anahtar manifestte saklanmaz. Güncel çalışma kapsamındaki paketlerin mevcut User-Agent davranışları açık olarak taşınmıştır; yeni hizmetleri içeren imzalı üretim manifestleri henüz yayımlanmamıştır.

Kaynak `playbackRequirements` içinde `http1` veya `http1-api-max-25` gibi `http1-api-max-{api}` bildirebilir. İkinci biçimde üst API 23–100 aralığındadır. Bu istek yalnız o kaynağın medya istemcisini etkiler; çerez kavanozu, bağlantı havuzu ve oynatıcı korunur. Site/CDN adı APK'da aranmaz. Küçük heap için genel MP4 taşıma önlemi ayrıca korunur. `http-referer-from-subtitles` açık bildirimi, mevcut kapsamlı referer yeniden denemesini etkinleştirir; kaynak kimliğinin Rapidrame ile başlaması artık kabukta örtülü yetenek değildir. Bu özellikleri kullanan yeni paket/bileşen `requires.media: 1` bildirir. Eski ortak YouTube bileşeniyle sessiz eşleştirme yapılmaması için yeni dağıtımda bileşen ve bağımlılık alt sürümü birlikte yükseltilir.
