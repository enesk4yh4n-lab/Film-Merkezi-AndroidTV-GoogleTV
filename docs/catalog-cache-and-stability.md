# Katalog önbelleği ve kararlılık

- Otomatik katalog tazeliği dört saattir. Saat her sağlayıcı/sorgunun başarılı yanıtından başlar; belleğe tekrar okumak süreyi uzatmaz. Elle yenileme süreyi beklemez.
- Kalıcı ilk sayfalar yedi güne kadar eski içerik gösterebilir. Eski sonuç önce gösterilir; gerekli yenileme görünür katalog için yapılır. Ağ veya ayrıştırma hatası başarılı kaydın yerine boş sayfa yazmaz. Başarılı boş yanıt ise geçerli yeni sonuçtur.
- Sağlayıcı anahtarı sorgu, adres ve ilgili eklentinin katalog revizyonunu taşır. Başka eklentinin güncellenmesi bu kaydı geçersizleştirmez. Yetişkin/birleştirme ayarları sunumda yeniden uygulanır.
- Activity ilk sayfaları ve devam eden okumaları paylaşır. Tamamlanmış okuma sağlayıcının tazelik süresini aşamaz; hata veya kısmi sonuç dört saat boyunca tekrar denemeyi engellemez. Bunlar içerik JSON sözleşmesine veya kalıcı eser kimliğine eklenen alanlar değildir.
- Birleştirmede yalnız değişen girdiler gözlemlenir. Yeni hesaplanan gruplar bütün mevcut girdileri kapsamıyorsa SQLite'taki güncel gruplar yeniden okunur; eksik grup veya kimlik çelişkisi hız için atlanmaz.
- Liste 20 kartlık gruplarla açılır. Elde bulunan kartlar tüketilmeden sonraki sayfa istenmez. Odak kart kimliğiyle korunur; yükleniyor ve daha fazla eylemleri ayrı kontrollerdir.
- Medya parçaları katalog kuyruğundan geçmez. Oynatma hazırlanırken katalog taraması ve afiş işleri mevcut önceliklendirme yoluyla bekletilir; ikinci oynatıcı oluşturulmaz.
- APK devam indirmesinde sunucu tam yanıt verirse eski kısım üzerine baştan yazılır. Geçersiz aralık/416 yanıtı tam indirmeye döner. Kullanıcıya yeniden başlandığı gösterilir; tamamlanan APK boyut, hash, paket ve imza doğrulamasından geçmeden kuruluma hazır sayılmaz.
- Gömülü WebView sonucu alındığında veya işlem iptal olduğunda zamanlayıcılar, istemci, görünüm ve WebView bırakılır. Tarayıcı video oynatıcısı uygulamanın medya motorunun yerine geçmez.

Ölçümler, komut çıktıları, QA APK'ları ve test sınırlamaları yerel `tools/Derleme ve Deneme Çıktıları/Test ve Doğrulama/` altında tutulur. Emülatör sonuçları gerçek ARM TV sonucu değildir.
