# Eklenti yaşam döngüsü — yerel geliştirme

Durum: imzalı kullanım kararı, etkinlik denetimleri, oturum nesli sabitlemesi ve tek seferlik bildirim yerelde uygulandı. Hedefli emülatör kabulü, gerçek paket seti etkinleştirmesinde kayıt koruması ve worker yeniden açılması doğrulandı. Bu belge yeni SDK'nın üretimde yayımlandığı anlamına gelmez.

## İmzalı kullanım kararı

Depo indeksinde isteğe bağlı `packageStates` bulunur:

```json
[
  {"id":"p016","state":"withdrawn","reason":"Bu eklentinin desteği sona erdi."},
  {"id":"p009","state":"withdrawn","beforeVersion":"3.0.5","reason":"Eski sürümler kullanımdan kaldırıldı."}
]
```

Karar o deponun yayıncısıyla sınırlıdır. `beforeVersion` varsa yalnız daha düşük sürümler durdurulur. Açık `{"id":"p016","state":"available"}` kararı kaldırılmayı geri alır. Önceki withdrawn kaydı sonraki indeksten sessizce çıkarılamaz; yayımlayıcı aynı kararı veya açık geri alma kararını taşır.

İndekste paket bulunmaması, ağ hatası veya güncelleme kontrolünün kapalı olması otomatik kaldırılma değildir. Listelenmeyen kurulu paket ayrı durumla gösterilir. Son doğrulanmış indeks diskte bulunduğu için karar çevrimdışı açılışta da uygulanır.

## Etkisi

- Doğrulanmış karar kurulu paket dosyasını veya kullanıcının etkinleştirme tercihini silmez; etkili çalışma durumunu engeller.
- Paket katalog/arama/kaynak/live kayıtlarına katılmaz. Bağımlı bileşen kaldırılmışsa ona bağlı sağlayıcılar da devre dışı kalır.
- Worker yeni işlemi reddeder; önbellekte kalmış bir kart kararı atlayamaz.
- İndirme/kurulum planı ve güncelleme kataloğu engellenmiş sürümleri sunmaz. Düzeltilmiş, izin verilen sürüm güncelleme olabilir.
- Güncelleme Merkezi kaldırılma durumunu ve varsa kısa nedenini gösterir.
- Listem, geçmiş, devam, elle işaretler, ortak eser kimlikleri ve tercihler korunur.
- Başlangıç doğrulaması etkili olarak kapalı modülleri çalıştırmaz; sırf kaldırılmış paket yüzünden bütün kurulum geri alınmaz.

Mevcut video, URL'si hâlâ çalışıyorsa sadece katalog kaydı kaldırıldı diye durdurulmaz. Mevcut oturumun dosyaları ve bağımlılıkları ayrı nesilde korunur; durum/yenileme/kapatma çağrıları o nesle gider. Ayrıntılar [hizmet sözleşmesinde](eklenti-hizmet-sozlesmesi.md). İmzalı kaldırma kararı yeni nesil oluşturmayı engeller; önce açılan nesli silmez.

Ana ekranda, oynatma veya başka pencereyi bölmeden, etkilenen kurulu P kodları ve kısa neden gösterilir. Tamam/Geri ile kabul edilince kararın ve kurulu sürümün kimliği yerel bildirim deposuna yazılır. Denetleyici yeniden açılsa da aynı karar tekrarlanmaz. Yazma başarısızsa pencere başarılı kapanmış gibi gösterilmez; yeniden deneme sunulur. İndekste görünmeyen paket veya başarısız bağlantı bildirim üretmez. Paket ve kütüphane kayıtları silinmez.

## Kontroller

`PackageAvailabilityTest`: imzalı karar, kapsamlı sürüm aralığı, açık geri alma, bozuk/değiştirilmiş imza, bağımlı kapatma ve durumun kullanıcı verisini değiştirmemesi.

`PluginGenerationDeviceTest`: bağımsız DEX üzerinde v3.0.0 oturumu açıkken v3.0.1 kurulumu, yeni çağrının yeni sürüme gitmesi, eski artifact temizliği, worker yeniden açılması ve eski oturumun kapanması. Fixture oturum testidir; video oynatmaz.

`PluginSessionPlaybackDeviceTest`: yerel 720p HLS, gerçek worker yenileme yanıtı ve Media3 üzerinde ilk görüntü + en az 22 saniye ilerleme; motor kimliği korunur, yenilenen başlık/parametre sonraki segment isteğinde görülür. Yerel medya istemcisi yalnız emülatör loopback sunucusuna açılır; üretimdeki özel IP engeli değiştirilmez. Canlı site testi değildir.

`WithdrawalNoticeUiTest`: imzalı QA kaldırma kararı, Klasik pencere, kumanda Geri ile kalıcı kabul, denetleyici yeniden açıldığında tekrar bildirmeme ve kurulu paketlerin korunması. Android 9 x86 1080p/Normal ve Android 6 x86 720p/Büyük yazı kontrolleri geçti; yerel ekran görüntüleri incelendi.
