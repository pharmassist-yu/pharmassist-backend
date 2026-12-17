# SCRUM-133 kabul ve dağıtım

[Jira kabul ölçütleri](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-133) ve Sprint 6 S6-07 planı. SoW sınırlamalarında seçili ilaç alt kümesi öngörülür. SCRUM-119 20 ürünlük doğrulama kapsamıdır.

| Jira kabul ölçütü | SoW | Uygulama ve API/DB kanıtı | Test kanıtı ve kalan iş |
| --- | --- | --- | --- |
| TCKN kayıtlı hasta alanları kaydedebilir, düzenleyebilir ve okuyabilir | FR-1.12, FR-1.8 | ProfileAccessFilter, ProfileAccount, ProfileRepository, GET /api/v1/profile, V7 | AuthenticationFlowTest, ProfileSecurityHttpTest, EncryptedProfilePersistenceTest. TCKN, demografi ve etken madde alerjisi akışı gerçek oturumları kullanır. |
| Doğum tarihinden yaş ve demografik alanların kaydı | FR-1.6, FR-1.7, FR-1.9 | DemographicsInput, ProfileDemographicsService, ProfileConfiguration, PUT /demographics | ProfileDomainTest, DemographicsInputTest, ProfileControllerHttpTest. |
| Hastalık ekleme, düzenleme, silme | FR-1.3 | WhoIcdConditionCatalog, ProfileListService, /conditions | WhoIcdConditionCatalogTest, ProfileCatalogUnavailableHttpTest. Canlı WHO sürüm kontrolü için servis sahibi kimlik bilgisi sağlar. |
| Etken ve yardımcı madde alerjisi ekleme, düzenleme, silme | FR-1.4 | ActiveIngredientCatalog, ExcipientDictionary, ExcipientImport, /allergies, V8 | ExcipientImportIntegrationTest ve EncryptedProfilePersistenceTest sentetik. Veri sahibi TİTCK kullanım koşullarını doğrular. Bağımsız ekip inceleyeni 20 ürünün bileşimini onaylar. |
| İlaç ve kullanım rejimi ekleme, düzenleme, silme | FR-1.5 | ProfileMedicationService, ProfileRepository, /medications, profile-api.yaml | ProfileControllerHttpTest, MedicationInputTest, EncryptedProfilePersistenceTest. SCRUM-137 istemcide entryId ile liste üyeliğini korumalı. |
| Geçersiz giriş kaydı bozmaz, ikinci hasta erişemez | FR-1.3–1.9 | ProfileInput, ProfileAccount, ProfileRepository. Oturum sahipliği, sürüm koşulları ve işlem içi doğrulama | ProfileSecurityHttpTest, ProfileControllerHttpTest, EncryptedProfilePersistenceTest. |
| Saklanan hassas veriler korumalı | NFR-3.2 | EnvironmentProfileKeyProvider, ProfileEncryptionService, V7 AES-256-GCM zarf biçimi | EnvironmentProfileKeyProviderTest ve EncryptedProfilePersistenceTest. Operasyon sahibi ayrı ortamda yedekten geri yükleme tatbikatını tamamlar. |

## Kararlar

- K7 teknik aralık 0,001–9.999.999,999 ve en çok üç ondalık basamak. Sıklık sayısı ve aralığı pozitif 32 bit tamsayı. Doz ve sıklık hasta beyanıdır.
- K9 medicationId katalog ürününü, entryId hasta rejimini tanımlar. Aynı ürüne birden fazla rejim eklenebilir. Her ekleme ayrı üyelik yaratır ve mevcut sürüm kontrollerine tabidir. İstemci güncelleme ve silmede entryId kullanır. SCRUM-134 ürün bazında değerlendirme yapıyorsa aynı ürüne ait rejimleri koruyarak ürün kimliğine göre gruplar.
- K11 mevcut API kodları FEMALE, MALE ve belirtilmediyse null.
- K12 ve K13 dört demografi anahtarı PUT isteğinde yer alır. Gebelik ve emzirme ayrı nullable boolean değerlerdir. false açık olumsuz beyandır.
- K14 yaş Europe/Istanbul gününe göre doğum tarihinden türetilir. Tarih yoksa null. Listelerde NOT_RECORDED ve NONE_REPORTED ayrı kalır.

## Yedek, dağıtım ve geri dönüş

1. Azure DB yedeğinin geri yüklenebilirliğini izole ortamda doğrulayın. Veritabanı anlık görüntüsünü ve uygulama sürümünü kayıt altına alın. Profil KEK ve TCKN şifreleme/arama anahtarlarını, DB yedeğinden ayrı bir gizli kasada sürümleriyle saklayın. Anahtarları yeni ortam için güvenli üreteçten bağımsız 32 rastgele bayt olarak üretin ve Base64 kodlayın.
2. İzole geri yüklemede yedeklenen anahtarların sürümlerini süreç ortamına gizli kasadan yükleyin. Sentetik hesabın profil değerlerini ve kayıt sürümlerini API üzerinden karşılaştırın. Yanlış profil KEK ile okunamadığını, eksik KEK ile profilin kullanılamadığını, geçersiz biçimle başlatmanın reddedildiğini doğrulayın. DB yedeği ve anahtarları erişim denetimli saklayın.
3. WHO lisansı, sorgunun WHO'ya gittiğini açıklayan gizlilik bildirimi, üretim kimlik bilgileri ve ağ çıkışı doğrulansın. Testte yalnız sentetik arama kullanın. Onaylı katalog veri seti ve kontrollü uzak içe aktarma yolu kabul edilmeden örnek veya ham çıkarım yüklemeyin.
4. Azure'da Flyway geçmişini doğrulayın ve hedef şemada V7–V9'i yalnız migrator kullanıcısıyla uygulayın. Render runtime hesabı gerekli DML yetkileriyle çalışır. Şema ve profil şifreleme ayarları doğrulandıktan sonra değişmez imajı yayınlayın.
5. İzole ortamda profil kaydetme, oturum yenileme, silme, ikinci hesap izolasyonu ve iki katalog seçimini sınayın. Uygulama hatasında bir önceki uyumlu imaja dönün ve yazıları durdurun. Şema geri dönüşü gerekiyorsa önceden doğrulanmış yedeği ayrı veritabanına geri yükleyip anahtar sürümlerini eşleştirin. Kesim sonrası yazıları koruma stratejisini onaylamadan trafiği geri taşımayın.


## Yerel doğrulama sonucu

- Kabul dalındaki son test düzeltmesiyle çevrimdışı paket yeniden çalıştırıldı. 48 test sınıfında 1.060 test geçti. Hata, başarısızlık ve atlama yok.
- Birleşik Maven clean verify ve ayrıştırılmış MySQL 8.4, 1.196 test geçti. Hata, başarısızlık veya atlanan test yok. Docker doğrulaması 106 kontrolü geçti. V1–V8 ve ara V2.1 migration geçmişi, TLS, kısıtlı roller ve dolu V5 yükseltmesi sınandı.
- AuthenticationFlowTest 42 test. Etken madde alerjisi gerçek oturumlarda ekleme, yabancı kayıt erişiminin reddi, yeniden girişte okuma, silme ve yeniden girişte silinmiş durum doğrulaması.
- EncryptedProfilePersistenceTest 9 test. Aynı ürünün iki rejimi ayrı kaydedilir. Yabancı hesap okuyamaz ve bir rejim silindiğinde diğeri kalır. EnvironmentProfileKeyProviderTest 12 test. Sentetik zarf yedeklenen anahtarla geri okunur ve yanlış anahtar reddedilir.
- ExcipientImportIntegrationTest 6 test ve WhoIcdConditionCatalogTest 13 test geçti. Canlı WHO ve onaylı yardımcı madde verisiyle işletim doğrulaması açık. Bu koşu V8 tabanını doğruladı. Etken madde emekliliği sonraki V9 değişikliğidir.
- Veri deposu `sample_import` paketinde 15 test geçti. 20 ürüne ait 40 resmî TİTCK KÜB/KT dosyasının özetleri yeniden hesaplandı ve kaynak kayıtlarıyla eşleştirildi. Belge incelemesinde 175 satırın 173'ü belge kapsamıyla sınırlı onay aldı, 2'si reddedildi. Bağımsız ekip incelemesi ve hedef ortamda aktarım doğrulaması açık.

## Yardımcı madde içe aktarma denemesi

- 20 üründen hazırlanan içe aktarma CSV'si, aracın salt doğrulama kipinde 99 yardımcı madde ve 171 KÜB referansı üretti. Hata sayısı 0. Araç iki reddedilmiş kaydı atladı. Veritabanı bağlantısı açılmadı.
- PEDİFEN COLD&FLU'nun türü belirtilmeyen şeker beyanı inceleme dosyasında duruyor ve tekil yardımcı madde aktarımına alınmadı. LANSOR'da aynı KÜB ve kaynak metnine sahip iki titanyum dioksit satırı, aktarımda tek kaynak bağlantısına indirildi.
- Gerçek aktarım öncesi, dosya dışında referans verilen 10 üst maddenin hedef katalogda ve 20 KÜB URL'sinin `source_document` tablosunda `SMPC_KUB` olarak birer kez bulunduğunu doğrulayın. Yerel örnek listesi 14 URL ile eşleşti. S17–S22 URL'lerinin ve üst maddelerin hedef veritabanındaki durumu henüz doğrulanmadı.
- Doğrulanan aktarım dosyasının SHA-256 özeti `9654855877ff522890388189f589fdd6b654b449fc9cd40d1b15051cefac97a5`.

## V9 etken madde emekliliği

V9, `active_ingredient_retirement` tablosunda mevcut etken madde kimliğini ve emeklilik kararının veri sürümünü saklar. Etken madde satırı ve ürün ilişkileri yerinde kalır. Hasta profilinde daha önce seçilmiş kimlik okunabilir ve silinebilir. Katalog araması ve yeni seçimler emekli kimliği dışarıda bırakır.

Dağıtım sırasında runtime hesabına yeni tablo için yalnız SELECT verin. Katalog veri sahibi onaylı sürümü veri tabanına aldıktan sonra, katalog yönetim yetkisi olan ayrı hesapla doğrulanmış `ingredient_id` ve `dataset_version_id` çiftini yeni tabloya bir işlem içinde ekleyin. Mevcut emeklilik satırında aynı sürümü doğrulayın. Farklı bir sürüm kayıtlıysa uzlaştırma yapılana kadar işlemi durdurun. Emeklilik kararının düzeltilmesi aynı yetkili hesapla yapılır ve denetim kaydında gerekçe tutulur. Katalog listesini, eski alerjinin okunmasını ve yeni seçimin reddini izole ortamda sınayın.

V9 son doğrulamasında izole MySQL 8.4 ile 1.198 Maven testi ve 106 altyapı kontrolü geçti. AuthenticationFlowTest kapsamındaki tek senaryo, demografi ile hastalık, her iki alerji türü ve ilaç rejimini gerçek oturumlarda kaydetme, geri okuma, ikinci hesabın erişimini reddetme ve silmenin kalıcılığını kapsıyor. Hastalık seçimi bu senaryoda sentetik katalog bağdaştırıcısıyla yapıldı. Canlı WHO doğrulaması için yetkili test erişimi bekleniyor.

EncryptedProfilePersistenceTest, emeklilik sonrası eski alerjinin okunmasını, yeni seçimin reddini ve geçmiş kaydın kaldırılmasını doğruladı. Sentetik şifreli profil satırı MySQL'e yedekten geri yazıldı, özgün anahtarla okundu ve yanlış anahtarla güvenli biçimde reddedildi. Dağıtım ortamındaki tam DB geri yükleme tatbikatı ayrıca yürütülür.
