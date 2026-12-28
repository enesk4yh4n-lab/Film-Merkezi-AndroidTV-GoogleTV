# Yeni eklenti sistemi — ortak ağ politikası

Durum: v2 paket akışı Film Merkezi 0.13.8 / versionCode 47 ile üretime alınmıştır. Eklenti deposu revizyon 103, ortak ağ politikası revizyon 2'dir. Eski P/R paketleri kullanımdan kaldırılmıştır; geçiş adımları uygulama ve eklenti README'lerinde yer alır. Güncel teknik sözleşme [SDK v2 belgesidir](android-plugin-sdk-v2.md). Ayrıntılı QA sonuçları yerel `tools/Derleme ve Deneme Çıktıları/Test ve Doğrulama/` altında tutulur.

## Kararlar

- Yeni eklenti tek P paketi olacaktır; katalog ve çözümleme aynı kurulum birimidir. Eski P/R paketlerini desteklemek yeni sözleşmenin gereksinimi değildir.
- Bütün etkin eklentiler aynı ortak ağ izinlerini kullanır. Eklenti başına CDN profili seçimi veya ayrı CDN izni yoktur.
- Ağ izni çözümleyici desteği değildir. Yeni çözümleme davranışı kod güncellemesi gerektirebilir.
- Cookie, token, Referer ve kaynak oturumu ortak izin listesinden ayrı kalır. Yetki ortak, oturumlar ayrıdır.

## Politika sözleşmesi, ilk uygulama

`CommonNetworkPolicy.kt` bağımsız JSON doğrulayıcısını ve URL eşleştirmesini sağlar. Android framework API'sine bağlı değildir. Yeni bağımlılık eklenmedi.

```json
{
  "schemaVersion": 1,
  "revision": 1,
  "rules": [
    {
      "id": "blueflix-media",
      "host": "blueflix.top",
      "match": "subdomains",
      "uses": ["media"]
    },
    {
      "id": "jquery-script",
      "host": "code.jquery.com",
      "match": "exact",
      "uses": ["script"],
      "exactPaths": ["/jquery-3.7.1.min.js"]
    }
  ]
}
```

Bu küçük örnek bütün mevcut eklentilere yeterli bir üretim listesi değildir. Güncel envanter `tools/Derleme ve Deneme Çıktıları/Test ve Doğrulama/common-network-policy-draft/` altındadır; statik envanter çalışma zamanı politikası diye yüklenemez.

- `match`: `exact`, `subdomains`, `numbered`. Subdomains kök alan adını kapsamaz. Numbered alanında bir veya iki `{n}` yer tutucusu kullanılabilir; her biri bağımsız olarak 1–6 rakamı eşler. Örneğin `ok{n}-{n}.vkuser.net`, `ok6-31.vkuser.net` ve `ok21-987.vkuser.net` adreslerini kapsar; ilk sayı 20 ile sınırlanmaz. Diğer karakterler normal metindir.
- `uses`: `site`, `image`, `player`, `script`, `api`, `media`, `subtitle`. Bunlar eklenti bazında yetki ayırmaz; isteğin görevini belirtir.
- Ek eşleşme türü `suffix-wildcard`: `vidmoly.*`, `*.vidmoly.*`, `vidmoly.*.*` ve `*.vidmoly.*.*`. Sondaki bir veya iki wildcard'ın her biri 2–63 küçük ASCII harften oluşan tek uzantı bölümünü eşler. Baştaki `*.` bir veya daha fazla alt alan adı gerektirir. Örneğin `srt.vidmoly.com.tr` yalnız iki uzantılı alt alan adı kuralıyla eşleşir. Bunlar public suffix doğrulaması değil, belirtilen sayıda alan adı bölümünü eşleyen kurallardır. Farklı uzantıların aynı işletmeciye ait olması doğrulanmaz; kapsam kullanıcı talimatıyla genişletilmiştir. Taslağa yalnız kullanıcının istediği `*.vidmoly.*.*` eklenmiştir; iki uzantılı kök izni otomatik eklenmez.
- Ek eşleşme türü `numbered-label`: `host: "s{n}-*.97bf1.com"` veya `s{n}-*.s1q2105.com`. `{n}` 1–6 rakamı, aynı DNS bölümü içindeki `*` en az bir harf/rakam/tireyi eşler; nokta aşılmaz ve toplam DNS bölümü 63 karakteri geçemez. Sabit kök alan adı korunur. Örneğin `s10-s501740.97bf1.com` ve `s11-s1001604.97bf1.com` ilk kuralla kapsanır.
- Ek eşleşme türü `label-wildcard`: `host: "delta.*.click"` gibi bir kalıpta `*` yalnız bir DNS bölümünü (1–63 karakter) eşler. `delta.a.click` kabul edilir; `delta.a.b.click`, `delta.click` ve `delta.a.click.evil.com` kabul edilmez. `epsilon.*.click` ve `gamma.*.click` aynı biçimdedir. Bu, kullanıcının onayladığı geniş kapsamlı alan adı ailesidir; sahiplik doğrulaması sağlamaz. `*.click` gibi yalnız public suffix üzerinde kök wildcard bu türde kabul edilmez.
- HTTPS, standart 443 portu ve kullanıcı bilgisi/fragment bulunmaması gerekir.
- IP, localhost, public suffix, bilinmeyen alanlar, yinelenen kural kimliği ve desteklenmeyen sürüm/eşleşme türleri reddedilir.
- En çok 256 KiB belge, 1024 kural ve yol sınırlı kuralda 64 tam yol kabul edilir. Regex çalıştırılacak veri olarak alınmaz.
- İmza SHA256withRSA ile özgün UTF-8 baytları üzerinde doğrulanır. Anahtar belgeden alınmaz; çağıran katmanın sabitlediği yayıncı anahtarı kullanılır.
- Yeni belge mevcut revizyondan büyük olmalıdır. Aynı revizyondaki mevcut önbellek yeniden güncelleme gibi kabul edilmez; önbellek geri yükleme işlemi ayrıca tasarlanacaktır.

## Entegrasyon kapsamı

1. İndeksin politika dosyası/hash/imza bağlantıları ve eklentinin minimum politika revizyonu sözleşmesi.
2. İndirme, sabitlenmiş yayıncı doğrulaması, atomik kalıcı depolama, son geçerli kopya ve işlem kesintisi toparlanması.
3. SDK HTTP, yönlendirme/DNS, görsel yükleyici, WebView, ExoPlayer playlist/parça/anahtar ve altyazı yollarının aynı politika anlık görüntüsüne bağlanması. URL eşleştirmesi DNS veya yerel ağ korumasının yerine geçmez.
4. JWPlayer script dosyası kalıplarının ve P021 medya yol/token şartlarının ayrı oynatıcı davranış sözleşmesinde korunması. Ortak alan adı izni bu koşulları kaldırmaz.
5. Tek P paketi yükleme, atomik etkinleştirme, yeniden başlatma ve Güncelleme Merkezi entegrasyonu.
6. İlgili HTTP/yönlendirme/oynatma ve emülatör kabul testleri.

Dağıtım kontrolü tek P paket kurulumu, DEX başlatma, politika-only güncelleme, imza/geri dönüş reddi ve yeniden yükleme davranışlarını kapsar. Ayrıntılı QA sonuçları yerel `tools/Derleme ve Deneme Çıktıları/Test ve Doğrulama/` altında tutulur.
