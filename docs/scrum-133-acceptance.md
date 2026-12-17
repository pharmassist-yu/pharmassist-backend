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
- Gerçek aktarım öncesi, dosya dışında referans verilen 10 üst maddenin hedef katalogda ve 20 KÜB URL'sinin `source_document` tablosunda `SMPC_KUB` olarak birer kez bulunduğunu doğrulayın. İzole yerel MySQL 8.4.13'te bu koşullar sağlanıp aktarım tamamlandı (aşağıda "İzole MySQL 8.4.13 veri aktarımı"). Hedef ortamdaki durum doğrulanmadı.
- Doğrulanan aktarım dosyasının SHA-256 özeti `9654855877ff522890388189f589fdd6b654b449fc9cd40d1b15051cefac97a5`.

## V9 etken madde emekliliği

V9, `active_ingredient_retirement` tablosunda mevcut etken madde kimliğini ve emeklilik kararının veri sürümünü saklar. Etken madde satırı ve ürün ilişkileri yerinde kalır. Hasta profilinde daha önce seçilmiş kimlik okunabilir ve silinebilir. Katalog araması ve yeni seçimler emekli kimliği dışarıda bırakır.

Dağıtım sırasında runtime hesabına yeni tablo için yalnız SELECT verin. Katalog veri sahibi onaylı sürümü veri tabanına aldıktan sonra, katalog yönetim yetkisi olan ayrı hesapla doğrulanmış `ingredient_id` ve `dataset_version_id` çiftini yeni tabloya bir işlem içinde ekleyin. Mevcut emeklilik satırında aynı sürümü doğrulayın. Farklı bir sürüm kayıtlıysa uzlaştırma yapılana kadar işlemi durdurun. Emeklilik kararının düzeltilmesi aynı yetkili hesapla yapılır ve denetim kaydında gerekçe tutulur. Katalog listesini, eski alerjinin okunmasını ve yeni seçimin reddini izole ortamda sınayın.

V9 son doğrulamasında izole MySQL 8.4 ile 1.198 Maven testi ve 106 altyapı kontrolü geçti. AuthenticationFlowTest kapsamındaki tek senaryo, demografi ile hastalık, her iki alerji türü ve ilaç rejimini gerçek oturumlarda kaydetme, geri okuma, ikinci hesabın erişimini reddetme ve silmenin kalıcılığını kapsıyor. Hastalık seçimi bu senaryoda sentetik katalog bağdaştırıcısıyla yapıldı. Canlı WHO doğrulaması için yetkili test erişimi bekleniyor.

EncryptedProfilePersistenceTest, emeklilik sonrası eski alerjinin okunmasını, yeni seçimin reddini ve geçmiş kaydın kaldırılmasını doğruladı. Sentetik şifreli profil satırı MySQL'e yedekten geri yazıldı, özgün anahtarla okundu ve yanlış anahtarla güvenli biçimde reddedildi. Dağıtım ortamındaki tam DB geri yükleme tatbikatı ayrıca yürütülür.

## Bağımsız doğrulama (17 Aralık 2026)

Taban commit `201ccfc`. Aşağıdaki sonuçlar bu commit ile commit'lenmemiş yerel değişiklikleri (yeni geri yükleme testi, V9 yetki kontrolleri, CI workflow'u) birlikte kapsar. Ortam: Windows 11, OpenJDK 21.0.11, Docker Engine 29.4.3, `mysql:8.4@sha256:32e5836c…` (8.4.13). Testler sentetik veriyle çalıştı. Paylaşılan, staging veya bulut veritabanına bağlanılmadı.

### Kabul ölçütleri

| Ölçüt | Durum | Test ve kanıt |
| --- | --- | --- |
| TCKN kayıtlı hasta kaydeder, düzenler, yeniden okur; sahiplik oturumdan gelir | VERIFIED | AuthenticationFlowTest (42), ProfileSecurityHttpTest; MySQL 8.4 koşusu |
| Yaş doğum tarihinden, Europe/Istanbul günüyle; K11–K14 | VERIFIED | ProfileDomainTest, DemographicsInputTest, ProfileControllerHttpTest; ProfileDemographicsService ve DemographicsInput incelemesi |
| Hastalık ekleme, düzenleme, silme; katalog kesintisi 503 | VERIFIED | WhoIcdConditionCatalogTest (13), ProfileCatalogUnavailableHttpTest (5) |
| Canlı WHO ICD | VERIFIED (sentetik sorgu) | Canlı deneme 16/16: OAuth token, "astım" araması CA23, find() ile yeniden doğrulama, üst blok seçilemez, boş sonuç, 401 sonrası token yenileme, hatalı kimlik, erişilemeyen sunucu, 10 sn zaman aşımı, dört bozuk yanıt |
| Etken ve yardımcı madde alerjileri, emekli etken madde | VERIFIED | EncryptedProfilePersistenceTest; altyapı kontrolü "Runtime account runs the V9 retirement locking reads"; MySQL 8.4.13'te emeklilik eklemesinin ana satır kilidini beklediği ayrıca sınandı |
| Aynı ürüne birden çok rejim (K9), entryId ile güncelleme ve silme | VERIFIED | ProfileControllerHttpTest, EncryptedProfilePersistenceTest |
| Geçersiz giriş kaydı bozmaz, ikinci hasta erişemez, sürüm kontrolleri | VERIFIED | ProfileSecurityHttpTest, ProfileControllerHttpTest, EncryptedProfilePersistenceTest |
| NOT_RECORDED ve NONE_REPORTED ayrımı | VERIFIED | EncryptedProfilePersistenceTest.independentListsPreserveStatesAndItemVersions |
| AES-256-GCM saklama; yanlış veya eksik anahtar güvenli hata | VERIFIED (yerel sentetik) | ProfileEncryptionServiceTest, EnvironmentProfileKeyProviderTest, EncryptedProfilePersistenceTest |
| Yedekten geri yükleme (yerel, sentetik) | VERIFIED | EncryptedProfilePersistenceTest.restoresAFullSyntheticProfileWithoutLosingOwnershipOrVersions: üç profil tablosu yedeklenip geri yazılır; doğru anahtarla tüm profil aynen okunur; eksik anahtar UNAVAILABLE, yanlış anahtar reddedilir; başka hesaba taşınan satır CORRUPT; eski sürümle yazım CONFLICT |
| Dağıtım ortamında yedekten geri yükleme | BLOCKED | Dağıtım ortamı erişimi yok |
| 10 üst madde, 20 KÜB kaydı ve yardımcı madde aktarımı (izole yerel MySQL 8.4.13) | VERIFIED | "İzole MySQL 8.4.13 veri aktarımı": 99 madde, 171 bağlantı, tekrar koşusu 0 ekleme |
| Hedef DB'de 10 üst madde ve 20 KÜB kaydı | BLOCKED | Hedef DB salt okunur erişimi yok |
| Yardımcı madde veri seti ekip onayı | BİLDİRİLDİ, KAYIT BEKLİYOR | Paketteki 173 onay otomatik belge doğrulamasıdır. Farmasötik ve ekip onayının verildiği bildirildi; onaylayan, tarih ve kanıt [onay kaydına](scrum-133-dataset-approval.md) işlenmedi |
| CI | GitHub sonucu PR'da | `.github/workflows/ci.yml` yerelde aynı fikstür ve komutlarla çalıştı; GitHub Actions koşusu PR #18 kontrollerinde görülür |

### Komutlar ve sonuçlar (koşular ayrı sayılır)

| Komut | Sonuç |
| --- | --- |
| `scripts/verify-profile-offline.ps1` (taban commit) | 48 sınıf, 1.060 test geçti; 0 başarısız, 0 hata, 0 atlanan |
| `scripts/ci/mysql-test-fixture.sh start …` + `./mvnw -B -ntp clean verify` (CI yolu) | 1.199 test geçti; 0 başarısız, 0 hata, 0 atlanan |
| Aynı CI yolu, WHO düzeltmesinden sonra (60 sınıf) | 1.199 test geçti; 0 başarısız, 0 hata, 0 atlanan. İlk koşuda `WhoIcdConditionCatalogTest.beanRequiresBothCredentials` kabuktaki gerçek WHO kimlik bilgisi değişkenlerini okuduğu için başarısızdı; test ortam değişkenlerinden yalıtıldı, assertion'lar aynı |
| `scripts/verify-privilege-separation.ps1 -Image pharmassist-backend:scrum133-201ccfc` (Maven'sız) | 93 PASS, 0 FAIL; V1–V9 checksum'ları |
| `javac -Xlint:all` (main + test) | 0 hata, 25 uyarı: serialVersionUID, kullanılmayan try kaynağı, testlerde unchecked/deprecation |
| SpotBugs 4.9.8.2 (tek seferlik, Max/Medium) | 50 bulgu: 35 EI_EXPOSE_REP/REP2, 8 format satır sonu, 7 tekil. Profil kodundaki iki null bulgusu yanlış alarm (null gövde önce reddedilir; bozuk UUID bilinçli olarak CORRUPT) |
| `scripts/verify-privilege-separation.ps1 -Image <yerel imaj> -RunMaven` | Maven clean verify 1.199 test geçti; 108/108 altyapı kontrolü geçti |
| OpenAPI 3.1 (`openapi-spec-validator` 0.7.1) | 0 hata; 18 yol, 27 işlem controller ile aynı |
| `git diff --check` | Temiz |

Geçişler: boş şemada V1–V9; V1/V2'den ve dolu V5 fikstüründen V9'a yükseltme; mevcut hesap, parola özeti, oturum ve hız sınırı satırları değişmedi; Flyway checksum sabitlemeleri; kısıtlı migrator; runtime hesabının emeklilik tablosunda yalnız SELECT yetkisi ve yazamaması.

### Yardımcı madde veri seti

- `pharmassist-data` `origin/feature/SCRUM-133-catalog` (`c4f4c84`) akışıyla resmî PDF'lerden yeniden üretildi: 20 ürün, 40 belge, 175 aday (157 metin eşleşmesi, 18 kontrol). 40 belgenin SHA-256 özeti SCRUM-119 kayıtlarıyla eşleşti; 40 URL benzersiz ve titck.gov.tr alan adında.
- Yeniden üretilen dosyada 175 aday PENDING_REVIEW durumundadır; backend dry-run'ı bunları satır numarasıyla reddetti, veritabanına bağlanmadı.
- Daha sonra ekipten gelen veri paketi (`SHA256SUMS.txt` 32/32 eşleşti) incelenmiş CSV'yi (`9654855877ff…`) içerir. Paketten yeniden hesaplanan sayılar: 175 inceleme satırı (173 APPROVED, 2 REJECTED), 173 içe aktarma satırı, 99 benzersiz yardımcı madde, 171 bağlantı, 29 etken madde eşleştirmesi, 14 üst madde (4'ü dosyada, 10'u katalogda). 175 − 2 − 1 − 1 = 171. 40 belge URL'si ve SHA-256 özeti ürün JSON'ları ve resmî PDF'lerle eşleşti.
- 173 onayın inceleyeni "Otomatik belge doğrulaması", kapsamı `DOCUMENT_VERIFICATION_ONLY`. Farmasötik ve ekip onayı [onay kaydında](scrum-133-dataset-approval.md) tutulur.
- İnceleme paketi Git dışında tutulur (TİTCK metni içerir, yeniden dağıtım izni doğrulanmadı).

### Yerel veri aktarımı

- Kaynak: `pharmassist-data` commit `abc652d` (`feature/SCRUM-127-cloud-sample-import`). Commit veri dosyası içermez; SCRUM-119 örneklerini aktaran aracı içerir. Araç, yalnız yerelde tutulan 20 `samples/scrum-119/*.json` dosyasıyla çalıştırıldı; bu dosyalar `feature/SCRUM-133-catalog` dalındakilerle bayt bayt aynıdır.
- Hedef: yerel Docker konteyneri `pharmassist-mysql`, `127.0.0.1:3307`, veritabanı `pharmassist` (MySQL 8.0.46). Araç `--remote` olmadan yalnız `127.0.0.1`'e bağlanır.
- Önce tam yedek alındı. Dry-run 20/20 dosyayı doğruladı. Gerçek çalıştırma iki kez yapıldı: 19 örnek "already imported" (aynı medication_id), S01 "different file content" ile reddedildi (veritabanında S01'in düzeltme öncesi sürümü kayıtlı). Yeni satır yazılmadı; veri içeriği yedekle aynı. `dataset_version` AUTO_INCREMENT sayacı geri alınan denemeler nedeniyle 61'den 101'e ilerledi.
- Sonrası: 21 ürün (20 `scrum-119`, 1 `scrum-111-test`), 18 etken madde, 30 ürün–etken madde, 42 kaynak (21 SMPC_KUB, 21 PIL_KT), 21 aktarım kaydı. Yetim FK, kaynaksız ürün, yinelenen etken madde adı ve yinelenen (dataset, sample) yok. S01 KÜB URL'si iki veri sürümünde birer kez bulunur.
- Bu yerel veritabanının Flyway geçmişi güncel V4/V5 checksum'larıyla uyuşmaz ve V6–V9'u içermez; güncel uygulama bu veritabanında doğrulamadan geçmez. Şema değiştirilmedi.

### İzole MySQL 8.4.13 veri aktarımı

- Hedef: ayrı yerel konteyner, `127.0.0.1:3310`, şema `pharmassist_excipient_test_31e46798b66f1444`, yalnız TLS. Eski 8.0.46 veritabanına dokunulmadı. Migrator, ürün aktarımı ve yardımcı madde aktarımı için ayrı, en az yetkili hesaplar kullanıldı.
- Flyway V1–V9 (V2.1 dahil 10 geçiş) projenin migrator'ıyla uygulandı; checksum'lar sabitlemelerle aynı.
- Ürünler: dry-run 20/20; gerçek aktarım 20 ürün; ikinci koşu 20 "already imported", aynı kimlikler. Eski S01 (`3db1c7…`) aynı veri sürümüne "different file content" ile reddedildi; düzeltilmiş S01 (`d775f3…`) kayıtlı. Bölüm kapsamı 60 satır, ikinci koşuda değişmedi.
- Üst maddeler: [onay kaydındaki](scrum-133-dataset-approval.md) 10 üst madde tek işlemde eklendi; ikinci koşu 0 ekleme. "Hard fat" için "Sert yağ" kaynakta yoktur, ekip tarafından tanımlanmıştır.
- Yardımcı maddeler: CLI dry-run 99 madde, 171 kaynak, 2 ret, 0 hata. Gerçek aktarım tek işlemde 99 madde ve 171 kaynak ekledi; aynı komutun tekrarı 0 ekleme, 99 ve 171 mevcut.
- Sonuç: 20 ürün, 18 etken madde, 29 ürün–etken madde, 40 kaynak belge (20 SMPC_KUB, 20 PIL_KT), 109 yardımcı madde (99 + 10 üst), 171 yardımcı madde–KÜB bağlantısı. Bağlantıların tamamı CSV'deki 171 onaylı satırla birebir eşleşti. Yetim FK, iki kademeli üst madde, yinelenen ad veya bağlantı, reddedilmiş kayıt yok; `CHECK TABLE` OK. Kullanıcı ve hasta profili tabloları boş.

### Bilinen sınırlamalar

- Zarf biçimi ve sağlayıcı arayüzü sürümlü anahtarları destekler (ProfileEncryptionServiceTest.rotationSupportsRestoreUntilTheRetiredVersionIsRevoked); üretimdeki EnvironmentProfileKeyProvider tek KEK taşır, rotasyon için sürümlü bir sağlayıcı gerekir.
- WHO bağdaştırıcısı yalnız 401 sonrası bir kez token yeniler; istemci tarafı hız sınırı yoktur. Canlı denemede JWT biçiminde olmayan geçersiz bearer için WHO 500 döndürdü; bağdaştırıcı bu durumda güvenli biçimde hata verir.
- Lint, biçim veya statik analiz eklentisi build'e bağlı değildir; javac lint ve SpotBugs elle çalıştırıldı. Kalıcı kapı eklenmesi ayrı iş olarak önerilir.

### Yeniden üretme

    powershell -NoProfile -File scripts/verify-profile-offline.ps1
    bash scripts/ci/mysql-test-fixture.sh start <dizin> <env-dosyası>   # ardından env dosyasını yükleyip ./mvnw -B clean verify
    bash scripts/ci/mysql-test-fixture.sh stop <dizin>
    powershell -NoProfile -File scripts/verify-privilege-separation.ps1 -Image <imaj> -RunMaven
