# Android Canlı TV SDK v1

Canlı TV, film ve dizi kataloğundan ayrı bir ekrandır. Paket kodları `iptv001`, `iptv002` biçiminde ilerler. `p001` biçimindeki katalog kimlikleri yerinde kalır.

## İmzalı veri paketi

IPTV deposunun indeksi ve paket manifesti `schemaVersion: 1`, `platform: "android"` ve `runtime: "iptv-m3u-v1"` kullanır. İndeks yalnız `type: "iptv"` kayıtlarını kabul eder. Manifestte `sdkMin: 1`, `sdkMax: 2` ve Android API 23 sınırı kullanılır. APK uyumluluğu `minAppVersionCode` ile bildirilir. IPTV SDK v1 desteği Film Merkezi 0.13.10 ile başlar. Bu sürümün APK kodu 54’tür.

Kurulum dosyası `packages/<kod>/<sürüm>/channels.zip` yolundadır. ZIP'in kökünde yalnız UTF-8 `channels.m3u` bulunur. Liste en çok 512 KiB ve 1.500 kanal içerir. Manifest paket özetini ve boyutunu taşır. Depo, manifest ve IPTV ağ politikası RSA imzalarıyla doğrulanır. Site metadatası, çalıştırılabilir giriş sınıfı ve çözümleyici bağımlılığı kabul edilmez.

Doğrudan yayınlar HTTPS üzerinde HLS, DASH, MP4 veya TS olabilir. Ana yayın, yönlendirmeler ve medya parçaları yalnız paketin bağlı olduğu IPTV deposunun imzalı medya kurallarına tabidir. HTTP, kullanıcı bilgisi gömülü adresler ve liste içinden gelen HTTP başlığı talimatları kullanılmaz. Her `#EXTINF` satırı adı ve varsa `tvg-id` ile `group-title` alanlarını taşır. Favori kimliği yayın adresine bağlı değildir.

Resmî bir canlı yayın sayfası için `#EXTINF` ile HTTPS adresinin arasına `#EXTFM-WEB` yazılabilir. Satır tarayıcıda açılır ve uygulama içi doğrudan yayın olarak gösterilmez. Bu yöntem bir site ayrıştırıcısı veya yayın erişim kontrollerini değiştiren bir mekanizma değildir.

GitHub dağıtımı için ayrı depo adresi `iptv/filmmerkezi-android-repository.json` biçimindedir. Eşleşen `.sig` dosyası, manifestler ve ağ politikası aynı dizin kapsamından okunur. Ayrı depo kimliği seçilir ve Güncelleme Merkezi’ne doğrudan HTTPS indeks adresiyle eklenir. Normal eklenti indeksleri kendi Kotlin SDK biçiminde kalır.

## Yerel pilot

`python iptv-sdk/build-package.py <liste.m3u> <reports/yeni-klasör> <depo-dışında/deneme.pem>` komutu yerel imzalı deneme paketi üretir. Deneme girdileri, paketleri, kanıtlar ve imzalama anahtarı yerel kalır.

## Yayın dosyalarını hazırlama

Yayın onayından sonra `--release`, `--repository-id`, `--repository-name`, `--min-app`, `--revision` ve `--version` ile seçilmiş kanal listesinden imzalı çıktı üretilebilir. Mevcut yayın anahtarı depo dışında sağlanır. Medya alt listelerinde veya yönlendirmelerde doğrulanan ek HTTPS alanları `--media-host` ile ayrı ayrı eklenebilir. Komut çıktı dosyalarını yerel `reports/` dizinine yazar.
