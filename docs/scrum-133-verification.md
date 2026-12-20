# SCRUM-133 doğrulama ve entegrasyon notları

## Tamamlama fazı (16 Aralık 2026)

| Madde | Değişiklik | Durum |
|---|---|---|
| NFR-3.2 | `EnvironmentProfileKeyProvider`: `PHARMASSIST_PROFILE_KEK` (Base64, tam 32 rastgele bayt) ile AES-256-GCM DEK sarma. Biçim 1 bayt sürüm, 12 bayt IV, 32 bayt sarılmış DEK, 16 bayt etiket. AAD `pharmassist:profile:kek:v1`. Değişken yoksa bean yoktur ve profil 503 kalır. Değişken geçersizse ya da TCKN veya rate-limit anahtarıyla aynıysa uygulama açılmaz. KMS veya Key Vault gerekmez. | Tamamlandı |
| FR-1.9 | K11 kararı: `FEMALE` ve `MALE`, birebir eşleşme. null "belirtilmedi" anlamına gelir. Diğer değerler 400 döner (`field=sex`). | Tamamlandı |
| FR-1.4 (ACTIVE) | `GET /api/v1/profile/catalog/active-ingredients`, `active_ingredient` tablosundan `activeIngredientId` ve `name` (name_tr) döndürür. Yazma kontrolüyle aynı küme kullanılır. | Tamamlandı |
| FR-1.3 | `WhoIcdConditionCatalog`: canlı WHO ICD-API v2 (OAuth2 client credentials, `icdapi_access`), MMS 2026-01, `tr`. `GET /api/v1/profile/catalog/conditions?q=` WHO aramasını döndürür; yalnızca sayısal URI'li ve kodlu kategoriler gelir, postkoordineli ve `/other`·`/unspecified` artıkları elenir. Hastalık filtresi WHO hiyerarşisine dayanır: aramada WHO'nun `chapter` alanı, seçimde `parent` zinciriyle bulunan bölüm 01–20 olmalıdır. Bölüm 21–26, V ve X (belirtiler, yaralanma, dış nedenler, maruziyet gibi sağlık durumunu etkileyen faktörler) elenir; bölüm bilgisi eksik, çoklu ebeveynli ya da tutarsızsa kayıt hastalık sayılmaz. Yazma sırasında `find` ile yeniden doğrulanır. Kod, başlık ve URI değiştirilmeden saklanır ve döndürülür; yanıtta WHO atfı vardır. Kimlik bilgisi yoksa ya da WHO kesintideyse 503 döner. | Tamamlandı (canlı doğrulandı) |
| FR-1.4 (EXCIPIENT) | V8 `excipient` ve `excipient_source` tabloları, `ExcipientDictionary` ve `GET /api/v1/profile/catalog/excipients` (isteğe bağlı `q`, Türkçe büyük/küçük harf duyarsız alt dize araması) eklendi. Tablolar **boş** oluşturulur. Aday liste `docs/data/excipient-candidates-p13b.csv`: P-13b gold verisinde 16 KÜB'ün 6.1 bölümünden gelen 93 ham ad, kaynak URL'leri ve 61 öneri. Öneriler klinik olarak doğrulanmadı. | Kod tamamlandı. Veri yüklemesi lisans nedeniyle bloke: titck.gov.tr yalnızca "Tüm hakları saklıdır" der, yeniden kullanım koşulu yayımlamaz (16 Aralık 2026 kontrolü). TİTCK yazılı izni ve eczacı onayı gerekir |

V8 migration eklendi (checksum 1975835585). Mevcut migration'lar değişmedi. Anahtar kaybolursa saklanan profiller okunamaz; anahtar ortam bazında sabit tutulmalı ve yedeklenmelidir. Anahtar döndürme bu fazın kapsamında değil, çünkü biçimdeki sürüm baytı bunun için ayrıldı.

Kanıt:
- Çevrimdışı: `verify-profile-offline.ps1` (`profile-11df14df36024df3af02f6f608e5883d`), 44 sınıf, 1008 vaka, 0 hata.
- MySQL 8.4: `verify-privilege-separation.ps1 -Image pharmassist-backend:scrum133-complete -RunMaven`, betik kontrolleri 104 PASS ve 0 FAIL. `clean verify` 1137 vaka ve 0 hata ile bitti. AuthenticationFlowTest (42 vaka) FEMALE değerini kaydediyor, çıkış ve yeniden girişten sonra aynı değeri geri okuyor, OTHER değerini reddediyor ve ikinci hastanın profilini değişmeden bırakıyor. EncryptedProfilePersistenceTest (8 vaka) etken madde listesini gerçek tablodan okuyor.
- İmaj ağ bağlantısı olmadan oluşturuldu: önceki yerel imajın üzerine çevrimdışı derlenmiş jar kondu.
- MySQL testleri profil şifrelemesini test anahtarıyla çalıştırıyor. Gerçek KEK yolu yalnızca `EnvironmentProfileKeyProviderTest` ile sınandı. Staging'de çalıştırılmadı.

## Kabul kanıtları ve açık kontroller

| Kapsam | Mevcut kanıt | Kapanış için gereken doğrulama |
|---|---|---|
| FR-1.3 ve FR-1.4 | ProfileCatalogResolverTest ve ProfileControllerHttpTest seçimleri ve ayrı alerji türlerini denetler. | Lisanslı Türkçe ICD-11 ve EXCIPIENT sağlayıcılarıyla kayıt, yeniden giriş ve silme. ACTIVE için MySQL sorgusu. |
| FR-1.5 | ProfileControllerHttpTest doz, birim, sıklık ve K9 tek rejim kuralını sınar. | EncryptedProfilePersistenceTest ile ürün geri çekme, birim ve sürüm doğrulaması. K7 kararı. |
| FR-1.6, FR-1.7 ve FR-1.9 | ProfileDomainTest yaş, bilinmeyen değer ve açık olumsuz yanıt ayrımını sınar. | K11 değer kümesi ve K12–K14 özgün kararları. Onaylı alanlarla oturumlar arası okuma. |
| FR-1.8 ve FR-1.12 | ProfileControllerHttpTest 24 işlemi ve iki hesabı sınar. ProfileAccessWiringTest varsayılan erişim engelini denetler. | SCRUM-130 ile kayıt öncesi ve sonrası erişim, gerçek SCRUM-137 hesap geçişi ve başarısız kaydetmede taslak koruması. |
| NFR-3.2 | ProfileEncryptionServiceTest ve ProfileRepositoryTest bütünlük, anahtar değişimi ve geri alma davranışını sınar. | Gerçek sağlayıcı, eski yedek kurtarma ve MySQL üzerinde başarısız güncellemeden sonra önceki kaydın korunması. |

Bölüm ETag değeri yalnız aynı hesaptaki yazma sürümüdür. Erişim kontrollerinden sonra GET ve HEAD isteklerinde dolu gövde veya If-None-Match 400 INVALID_REQUEST üretir. HEAD yanıtında gövde yoktur. HEAD için 8192 baytı aşan gövde daha önce 413 ile reddedilir. Yaş, kayıt sürümü değişmeden güncellenebilir. SCRUM-137 tarafında JSON ayrıştırıcı ve serileştiricinin 9007199254740993 değerini yuvarlamadan koruduğunu ayrıca sınayın. JavaScript Number bu değeri tam temsil edemez. API kimlikleri JSON tamsayısı olarak bekler.

## Çevrimdışı Maven doğrulaması

Depo kökünde Windows PowerShell, JDK 21 ve keytool gerekir. Wrapper ayarındaki Maven 3.10.1 dağıtımı, proje ve eklenti bağımlılıkları yerel önbellekte bulunmalıdır. Temiz bir terminalde harici Spring profil ve DB ayarları olmadan çalıştırın.

    powershell -NoProfile -File .\scripts\verify-profile-offline.ps1

Betik wrapper'ın URL özetine karşılık gelen önceden indirilmiş Maven'ı çağırır. Ağdan indirme yapmaz. Maven -o -B ile test aşamasına kadar kaynakları işler, derler ve Surefire üzerinden 47 sınıfı çalıştırır (16 Aralık 2026 itibarıyla allowlist; sayılar `$minimum` tablosundadır). Her çalıştırmada target/surefire-reports/TEST-*-profile-<run>.xml altında ayrı rapor üretir. Eksik sınıf, düşük vaka sayısı, hata, başarısız veya atlanan test kabul edilmez. Yeni çevrimdışı sınıfları açık listeye ekleyin. Raporları paylaşmadan önce kişisel yollar ve ortam bilgileri açısından inceleyin.

Faz 6'daki doğrudan JUnit koşusu Maven yaşam döngüsünü ve Surefire raporlamasını doğrulamadı. Windows kısıtlı hesabında wrapper .m2 Target[0] çözümlemesi, Maven dosya kilitleri ve Java toRealPath erişimi sorun çıkardı. Sistem Maven 3.9.12 farklı depo kimlikleriyle önbellekteki Surefire bağımlılıklarını çözemedi. Normal kullanıcı hesabıyla yazılabilir Maven önbelleği, TEMP ve target gerekir. Proje bağımlılıklarını değiştirmek gerekmedi. StagingConfigurationTest yerel ayarları, TestDatabaseIsolationTest bağlantı öncesi retleri ve kayıt yapan test doubles ile izolasyonu sınar. ProfileAccessWiringTest geçici yerel Tomcat kullanır. Bu seçim MySQL veya kabul testi içermez.

## Ayrı onay gerektiren MySQL doğrulaması

**Durum — 16 Aralık 2026'da yerel olarak çalıştırıldı ve geçti.** Sonuçlar aşağıdaki "Yerel MySQL 8.4 doğrulaması" bölümündedir. Betik 11 sınıf için en az 129 vaka arar. Bu sayılar sonuç değil, XML doğrulama eşikleridir. Tümü `@IsolatedDatabaseTest` ile aynı migration kümesine ihtiyaç duyar. Tabloda her testin doğrudan kullandığı nesneler belirtilir.

| Sınıf | Vaka | Doğrudan kullanılan tablo veya kontrol | Sürüm ve uygulama hesabı |
|---|---:|---|---|
| BackendApplicationTests | 1 | Bağlam açılışı, veri kaynağı ve şema başlangıcı. Testte doğrudan SQL yok. | Tam şema, hasta yok |
| HealthEndpointTest | 2 | Actuator sağlık ve erişim kontrolleri. Doğrudan iş tablosu sorgusu yok. | Tam şema, anonim HTTP |
| DatabaseMigrationTest | 9 | MySQL metadata, flyway_schema_history, information_schema, connection_check yazma, V2 çekirdek tabloları, sample_medication_import, izlenebilirlik FK, V5 ve V6 tablo adları | V1–V6 ve V2.1, hasta yok |
| MedicationTraceabilityServiceTest | 8 | pharmaceutical_form, dataset_version, source_document, medication_product, medication_source, medication_active_ingredient, medication_route, medication_section_coverage, validation_record | V2, V3, V4. İşlem sonunda geri alınan test ürünü |
| AuthenticationFlowTest | 42 | user_account, spring_session, spring_session_attributes, auth_session_activity, auth_rate_limit, patient_tckn, tckn_rate_limit ve profil tabloları | V5–V7. Web ve native oturumlar. İki hasta, gerçek kayıt servisi ve test anahtarıyla profil kaydı, geçersiz güncelleme, NONE_REPORTED ve NOT_RECORDED ayrımı, yeniden giriş ve izolasyon |
| TcknSchemaTest | 9 | user_account, patient_tckn, tckn_rate_limit şema kısıtları | V5–V6. Sentetik hesaplar |
| TcknRateLimitIntegrationTest | 7 | user_account, tckn_rate_limit | V5–V6. Kalıcı kayıt denemeleri |
| TcknServiceIntegrationTest | 12 | user_account, patient_tckn, tckn_rate_limit | V5–V6. Şifreleme, kayıt ve işlem bütünlüğü |
| SessionPersistenceTest | 2 | user_account, spring_session, spring_session_attributes, auth_session_activity | V5. Oturum ID yenileme ve silme zinciri |
| SchemaCompatibilityTest | 29 | information_schema, flyway_schema_history, APPLICATION_TABLES listesinin tamamı. Çekirdek tablolara ek olarak route_of_administration, unit, active_ingredient, V2.1 aktarımı, V3–V6 ve üç profil tablosu | 26 eski + 3 yeni. Tam şema, yerel test hesapları. V6 ve V7 dahil sekiz sürümün sırası zorunlu |
| EncryptedProfilePersistenceTest | 8 | user_account, patient_health_profile, patient_profile_list_state, patient_profile_entry, active_ingredient, unit, pharmaceutical_form, dataset_version, source_document, medication_product, medication_source, medication_active_ingredient ve validation_record | V2, V4, V5, V7. İki ayrı hasta, test anahtarı, kontrollü kayıt durumu. ICD ve yardımcı madde gerçek sağlayıcı testi içermez |

**Ortak fixture ve sürüm.** On bir sınıfın tamamı aynı çalıştırmada gerçek MySQL 8.4 kullanır. DatabaseMigrationTest ana sürüm 8'i, SchemaCompatibilityTest ayrıca betiğin verdiği 8.4 değerini karşılaştırır. Diğer sınıflarda ayrı bir 8.4 sürüm koşulu yoktur. TestDatabaseIsolation bağlantıdan önce yerel URL, manifest ve sertifikayı, ardından sunucu UUID'si, şema ve TLS'i doğrular. Doğrulanmış PHARMASSIST_TEST_DB_SERVER_UUID değeri içeride PHARMASSIST_TEST_MYSQL_SERVER_UUID olarak sabitlenir.

**Onay sonrası çalıştırma sırası**

1. Yerel Docker bağlamını, önceki kaynakların listesini, çalışma ağacı sürümünü ve geri alınabilir target yedeğini kaydedin. Mevcut ağ, konteyner ve volume'ları kullanmayın. Güncel kaynaklarla üretilen image kimliğini saklayın.
2. Ayrı izinle `powershell -NoProfile -File .\scripts\verify-privilege-separation.ps1 -Image <yerel-image-etiketi> -RunMaven` çalıştırın. Bu bir plan komutudur. Etiketi gerçekten hazırlanan image ile değiştirin. Betik tüm normal testler için clean verify çalıştırır. Yalnız DB sınıflarını seçmez.
3. Önce admin, pharmassist_migrator ve pharmassist_app ayrımını kontrol edin. Migrator için şemada SELECT, INSERT, CREATE, INDEX, REFERENCES ve history üzerinde UPDATE beklenir. Uygulama yalnız izin verilen tablolarda DML ve history üzerinde SELECT alır. ALTER, şema dışı erişim ve kilitli migrator girişi reddedilmeli. Başlangıçta runtime migration çalıştırmamalı. Bozuk history ve eksik migration denemeleri HTTP açılmadan reddedilmeli.
4. Maven ayrı, SSL zorunlu pharmassist_test kullanıcısıyla çalışır. Test şemasında SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, INDEX, REFERENCES ve DROP izinleri vardır. Benzer isimli şemaya erişim reddedilmeli. Bu yetkili test kullanıcısının başarısı runtime yetkilerini kanıtlamaz.
5. A'nın kaydını B ile okumayı ve aynı UUID ile aynı sürümlerde silmeyi deneyen EncryptedProfilePersistenceTest sonucunu kontrol edin. B'nin ve A'nın listeleri değişmemeli. HTTP PUT ve DELETE için eşit sürümlü oturum testini de eşleyin. AuthenticationFlowTest içindeki registeredProfileSurvivesReloginAndRejectsInvalidAndForeignWrites vakasının XML sonucunu ayrıca kontrol edin.
6. On bir sınıfın yeni XML dosyaları ve en az yukarıdaki sayılar, toplam hata/başarısız/atlanan sıfır, Maven çıkış kodu sıfır, history ve yetki kanıtları ile başlangıç ve bitiş Docker kaynak farkını saklayın. Yalnız bu koşunun geçici kaynakları temizlenmeli. Eksik kanıtı başarı saymayın.

Yalnızca Docker ve migration için ayrıca izin verildikten sonra scripts/verify-privilege-separation.ps1 betiğini güncel çalışma ağacından oluşturulmuş yerel backend image ile -Image ve -RunMaven kullanarak çalıştırın. -DataRepository vermeyin, bu seçenek acceptance akışını açar. Ön koşullar yerel Linux Docker motoru, betikte sabitlenmiş MySQL 8.4 ve yardımcı image'lar, JDK 21, wrapper, yeterli disk, boş loopback portu ve yazılabilir kanıt dizinidir. Ağ yasaksa bütün image ve bağımlılıkların önceden hazır olması ayrıca doğrulanmalıdır. Betik clean verify ile target içeriğini yeniler. Gerekli önceki kanıtları önce yedekleyin.

Betik geçici ağ, volume, sertifika, kullanıcı ve şemalar oluşturur. Test hedefi yalnızca jdbc:mysql://127.0.0.1:<port>/pharmassist_test_<nonce-prefix>?sslMode=VERIFY_IDENTITY biçimindedir. Test hesabı SSL zorunlu ve izinler tek şemayla sınırlıdır. Geçici kaynakların finally temizliğini ve kanıtları kontrol edin. Elle ortam değişkeni ayarlamak fixture doğrulamasının yerini tutmaz.

- PHARMASSIST_TEST_DB_URL ve DB_URL birebir eşleşir. PHARMASSIST_TEST_DB_NONCE, PHARMASSIST_TEST_DB_SERVER_UUID ve PHARMASSIST_TEST_DB_MANIFEST aynı çalıştırmaya aittir. Manifest dört saatlik süre ve CA ile truststore SHA-256 özetlerini içerir. PHARMASSIST_TEST_MYSQL_VERSION 8.4 olur.
- DB_USERNAME, DB_PASSWORD, DB_TRUSTSTORE_URL, DB_TRUSTSTORE_PASSWORD, DB_TRUSTSTORE_TYPE (PKCS12), PHARMASSIST_RATE_LIMIT_HMAC_KEY, PHARMASSIST_TCKN_ENCRYPTION_KEY, PHARMASSIST_TCKN_LOOKUP_HMAC_KEY ve PHARMASSIST_CORS_ALLOWED_ORIGINS betikten gelir. SPRING_PROFILES_ACTIVE yerel fixture içinde staging yapılandırmasını seçer. SPRING_FLYWAY_ENABLED test adımında kaldırılır. Harici staging bağlantısı gerekmez.
- Başarı için şema geçmişi ve checksum, TLS, migrator ve runtime yetkileri, güncel XML, sıfır başarısız/hatalı/atlanmış vaka ve fixture temizliği kanıtlanmalıdır. Testlerdeki anahtar ve kayıt kontrolleri gerçek KMS veya TCKN kanıtı değildir.

## Yerel MySQL 8.4 doğrulaması (16 Aralık 2026)

`fabb670` ve commit edilmemiş çalışma ağacından derlenen yerel image ile `verify-privilege-separation.ps1 -Image <image> -RunMaven` çalıştırıldı. `-DataRepository` verilmedi. Image içindeki sekiz migration dosyası çalışma ağacıyla bayt düzeyinde aynıydı. Fixture `mysql:8.4@sha256:32e5836c…` (8.4.13) image'ıyla yalnız loopback üzerinde, sentetik CA, VERIFY_IDENTITY ve TLSv1.3 ile çalıştı. Bulut bağlantısı yapılmadı.

| Kontrol | Sonuç |
|---|---|
| Betik kontrolleri | 105/105 geçti |
| Flyway geçmişi | V1, V2, V2.1, V3, V4, V5, V6 (-605039843), V7 (-553852777), tümü `success=1` |
| Yükseltme senaryoları | V1/V2 tabanında yalnız V2.1–V7 uygulandı. Dolu V5 fixture'ında yalnız V6 ve V7 uygulandı. V5 hesap, parola özeti, oturum ve limit satırları değişmedi. TCKN tabloları boş oluştu. Mevcut oturum kayıtsız TCKN durumuyla kullanılabilir kaldı |
| Hazır olmayan şema | Eksik, bekleyen, ileri, başarısız ve checksum uyumsuz geçmişte, bekleyen V2.1–V7 ve V6/V7 yükseltmesinde `SCHEMA_NOT_READY`, doğrulanamayan bağlantıda `DATABASE_UNAVAILABLE`. Bu dokuz senaryonun hiçbirinde HTTP portu açılmadı |
| Yetkiler | Runtime: 24 tabloda 96 DML ve history SELECT. Şema, global, rol veya GRANT OPTION yok. Migrator: beş şema yetkisi, DROP ve global yetki yok, migration sonrasında yeniden kilitli. TLS'siz ve yanlış hostname bağlantıları reddedildi |
| Anahtar politikası | Rate-limit, TCKN şifreleme ve TCKN lookup anahtarları eksik, geçersiz, yeniden kullanılmış veya özdeş olduğunda runtime açılmadı |
| Maven `clean verify` | 1121 vaka, 0 başarısız, 0 hata, 0 atlanan |

| Sınıf | Vaka | Sonuç |
|---|---:|---|
| AuthenticationFlowTest | 42 | Geçti |
| SchemaCompatibilityTest | 29 | Geçti |
| TcknServiceIntegrationTest | 12 | Geçti |
| TcknSchemaTest | 9 | Geçti |
| DatabaseMigrationTest | 9 | Geçti |
| EncryptedProfilePersistenceTest | 8 | Geçti |
| MedicationTraceabilityServiceTest | 8 | Geçti |
| TcknRateLimitIntegrationTest | 7 | Geçti |
| SessionPersistenceTest | 2 | Geçti |
| HealthEndpointTest | 2 | Geçti |
| BackendApplicationTests | 1 | Geçti |
| **Toplam** | **129** | 129 vakalık eşik karşılandı |

Geçici konteyner, volume ve network'ler betiğin `finally` bloğunda silindi. Önceden var olan Docker kaynakları değişmedi.

Bu sonuç şunları kanıtlamaz:

- Gerçek KMS. Profil şifrelemesi yalnız test anahtarıyla sınandı.
- ICD-11 veya EXCIPIENT sağlayıcısı.
- SCRUM-137 istemcisi.
- Azure veya staging migration'ı.
- Acceptance testleri.

### Acceptance testleri

`Scrum119TraceabilityAcceptance`, `MedicationSearchAcceptance` ve `MedicationDetailsAcceptance` Surefire adlandırmasına uymaz. Yalnız `-DataRepository` ile çalışır. Bunlar ilaç arama, detay ve izlenebilirlik testleridir; profil akışını sınamaz. 16 Aralık 2026'da yerel veri deposunda iki ön koşul eksikti, bu yüzden çalıştırılmadılar:

- `samples/scrum-119` örnekleri yoktu.
- Python `mysql-connector-python` paketi kurulu değildi.

Profil uçtan uca senaryoları MySQL üzerinde `AuthenticationFlowTest` ve `EncryptedProfilePersistenceTest` ile sınanır.

## SCRUM-130 ve V6

V5 user_account.account_id işaretli BIGINT anahtarını V6 patient_tckn ve tckn_rate_limit ile V7 patient_health_profile ve patient_profile_list_state kullanır. V7 patient_profile_entry ise (account_id, list_kind) ile listeye bağlıdır. SQL incelemesinde isim çakışması bulunmadı. TCKN kaydı profil tablolarında tutulmaz.

Beklenen sıra 1 → 2 → 2.1 → 3 → 4 → 5 → 6 → 7. Yerel SQL içeriğinden hesaplanan V6 (-605039843) ve V7 (-553852777) CRC32 değerleri scriptlerle eşleşti. V7 başlığındaki koordinasyon notu geçmiş tasarıma aittir. Checksum korunması için SQL değiştirilmedi. Temiz kurulum, V1/V2 tabanından yükseltme ve dolu V5 üzerinden V6 ile V7'nin sırayla uygulanması 16 Aralık 2026'da yalnız yerel, geçici MySQL 8.4.13 fixture'ında doğrulandı. Azure ve staging'e uygulanmadı.

verify-privilege-separation.ps1 önceki kullanıcı ve oturum satırlarını, boş TCKN tablolarını, migrator kilidini ve uygulama erişimini kontrol eder. verify-staging.ps1 iki checksum ile birlikte 24 uygulama tablosuna ait 96 DML ve history için tek SELECT bekler. Bu doğrulamalar ayrı izin gerektirir.

### SCRUM-130 kayıt ve erişim sözleşmesi

Hasta için login ve GET /api/v1/auth/me yanıtları tcknRegistered döndürür. PUT /api/v1/profile/tckn isteği 4096 bayt sınırına tabidir. İlk kayıt için önceden TCKN aranmaz. Kimlik, rol ve web CSRF denetimleri korunur. [Auth sözleşmesi](openapi/authentication-api.yaml) ve [profil sözleşmesi](openapi/profile-api.yaml) birlikte kullanılmalıdır.

- Bağımlılık yönü `profile → auth`. AuthSessionGuard oturumdan kimlik, rol, aktiflik ve süreyi doğrular. Auth içindeki ProfileEndpoints.hasPatientSession aynı hesabın PATIENT olduğunu kontrol eder. Auth modülü profil sınıflarını içe aktarmaz. Sağlayıcı yalnız oturumdan türetilen pozitif accountId ile çalışır. TCKN veya şifreli kimlik profil DTO'suna girmez.
- PatientTcknGate ve TcknService aynı TcknRepository kaynağını kullanır. ProfileAccessFilter yalnızca o istek için üretilen hesap kanıtını oturumla karşılaştırır ve tek durum sağlayıcısı arar. ProfileRepository her işlemde sahipliği ve kayıt durumunu yeniden doğrular. Birleşik GET beş bölümü tek REPEATABLE_READ işleminde ve tek repository kayıt denetimiyle okur.
- Doğrulanmamış kayıt 403 TCKN_REQUIRED, gate veri erişim hatası 503 AUTH_UNAVAILABLE, beklenmeyen gate hatası 500 INTERNAL_ERROR döndürür. Sağlık kaydı erişiminde sağlayıcı hatası 503 PROFILE_UNAVAILABLE olur. Hiçbiri yazmaya izin vermez.
- Sadece tanımlı profil yollarında, oturum, CSRF, rol ve TCKN kontrolleri geçilirse PATCH 405 döndürür. TCKN kayıt yolunda PATCH ve kayıtlı hasta için tanımsız yollar 403 döndürür.

| Senaryo | Beklenen gözlem ve kanıt |
|---|---|
| Oturum yok, süresi dolmuş veya başka rol | Sırasıyla 401, 401, 403. Yazılarda geçerli CSRF kullanarak rolü ayrıca sınayın. Profil sorgusu yapılmamalı. |
| A ve B kayıt öncesi | Okuma ve geçerli CSRF ile yazma 403 TCKN_REQUIRED. Profil satırları değişmemeli. |
| Yalnız A kaydını tamamlar | Auth durum yanıtı A için kayıtlı, B için kayıtsız. Gerçek KMS ile A'nın boş profili 200, geçerli demografi PUT 200, çıkış ve yeniden girişte aynı veri. B hâlâ 403. KMS yokken 503 alınması uçtan uca başarı değildir. |
| B ayrıca kaydolur | B kendi profilini görür. A'nın entryId değeriyle PUT ve DELETE geçerli ama eşit sürümlerde 412. Her iki hastanın sonraki GET sonucu değişmemeli. |
| Eksik, çift, kesintili veya değişen kayıt sağlayıcısı | Eksik veya çift sağlayıcıda ve ikinci kontrolde kayıt kaybında 403, erişim hatasında 503. Yazma yok. HTTP kodları, maskeli durum ve değişmeyen profil sürümleri saklanır. |

ProfileAccessWiringTest bileşen ve filtre sırasını, ProfileControllerHttpTest hesap ve kayıt kontrollerini DB olmadan sınar. AuthenticationFlowTest gerçek V6/V7 MySQL akışını hedefler. Mevcut TestKeys yalnız test kapsamındadır ve production KMS kanıtı sağlamaz.

## Katalog teslimi ve lisans

Mevcut giriş noktaları src/main/java/com/pharmassist/backend/medication altındaki ConditionCatalog.java ve ExcipientCatalog.java dosyalarıdır. Her biri için veri modülünde tek uygulama gerekir. Mevcut yerel veri deposunda docs/Medication Data Schema/Medication Data Schema Report.docx tasarımı ile source/p13b_extraction ve source/sample_import bulunuyor. KÜB metninden çıkarılan yardımcı madde adları kararlı ID sağlamaz. Tasarımdaki isteğe bağlı icd10_code alanından ICD-11 türetilmez.

Aşağıdaki dosya isimleri ve aktarım biçimi öneridir. Veri ekibinin yayınlanmış dosya adları veya onaylı tablo adları değildir. Eşdeğer sürümlü servis ya da SQL görünümü de aynı anlamları sağlamalıdır. Profil modülüne ikinci katalog yüklenmez.

- icd11-mms-2026-01-tr.csv, UTF-8 başlıklı CSV. conditionId pozitif işaretli 64 bit kalıcı anahtar, system tam olarak http://id.who.int/icd/release/11/mms, release metin 2026-01, language tr, code metin, classKind metin, stemCode, published ve selectable boolean. Türkçe görüntüleme için titleTr ve sürümler arası kaynak izlenebilirliği için yayıncı URI'si ayrıca gereklidir. find(id, release, language) yalnız istenen kaydı getirir. Seçim için category, üç doğru bayrak ve tek stem kod gerekir. Extension, birleşik kod, farklı yayın ve ICD-10 reddedilir.
- excipients.csv, UTF-8 başlıklı CSV. Tasarımdaki excipient_id pozitif 64 bit PK, standard_name benzersiz, name_tr zorunlu, parent_excipient_id nullable FK. Veri sahibi ayrıca yayın sürümünü, seçim uygunluğu kuralını ve kullanımdan kaldırılan ID'lerin yeniden atanmayacağını doğrulamalıdır. isSelectable(long) hasta yazma işlemi içinde kontrol edilir. ACTIVE ile ID alanları bağımsızdır.
- manifest.json için önerilen alanlar system, release, language, publishedAt, sha256, sourceUri, licenseUri ve attribution. Kimlik eşlemesi, yinelenen anahtarlar, geri çekilen kayıtlar ve eski sürümden okuma test edilmelidir. Bilinmeyen veya seçilemeyen ID 400, sağlayıcı yokluğu veya kesinti 503 üretir. Eski kaydı silmek yeni katalog gerektirmez.

Yerel kaynaklarda bu yayın ve Türkçe içerik için geçerli lisans metni doğrulanmadı. İndirme, yerel saklama, dönüştürme, Türkçe gösterim, API üzerinden dağıtım, atıf ve güncelleme haklarını WHO yayın belgesiyle, yardımcı madde kaynağının kullanım haklarını veri sahibiyle belgeleyin. Bu liste izin verildiği anlamına gelmez. Lisans doğrulanana kadar veri dağıtmayın.

### Veri ekibi için eşleme ve kabul

| Teslimat | Backend bağlantısı ve sürüm | Zorunlu kabul kanıtı |
|---|---|---|
| ICD-11 MMS | ConditionCatalog.find(conditionId, "2026-01", "tr") → Category → ProfileCatalogResolver → ProfileRecords.Condition. POST ve PUT conditionId alır, GET conditionId, catalogRelease ve code döndürür. Eski yalnız ID içeren kaydın iki kodlama alanı null kalır. | Yayın manifesti, doğrulanmış dosya özeti, lisans ve kalıcı ID eşleme listesi. Gerçek yayından seçilebilir kategori kaydedilip tekrar okunmalı. Yanlış ID, dil, yayın, blok, bölüm, extension ve seçim dışı kategori reddedilmeli. |
| EXCIPIENT | ExcipientCatalog.isSelectable(excipientId) → ProfileCatalogResolver → ExcipientAllergy. Girdi ve çıktı type=EXCIPIENT ile excipientId kullanır. ProfileListService bu alanı ACTIVE girişinden ayırır. | Sürümlü lookup, kimlik sürekliliği ve kullanım hakkı. Seçilebilir, geri çekilen ve bilinmeyen ID'lerle sonuçlar, ACTIVE ile sayı çakışmasında bağımsızlık, yeni yayından sonra eski kaydın okunup silinmesi. |
| ACTIVE ve ilaç | ActiveIngredientCatalog mevcut active_ingredient.ingredient_id değerini, ProfileMedicationCatalog ürünün medication_id, dataset_version_id ve unit.unit_id değerlerini kullanır. İlaç adı ve birim kodu kayıt anından korunur. | Gerçek MySQL lookup, geri çekilen ürün, geçersiz birim ve K9 tekrar testleri. Dataset değişiminde aynı ID'nin başka ürüne atanmadığına dair veri sahibi kanıtı gerekir. |

Önerilen aktarımda kimlikler kayıpsız ondalık tamsayıdır. Boole alanları true veya false olmalı. EXCIPIENT için release ve selectable değerlerini satırda ya da sürümlü manifest ve uygunluk görünümünde sağlayın. Bunlar bugün yayınlanmış tablo kolonları değildir. parent_excipient_id doluysa aynı sözlükte geçerli bir satıra bağlanmalıdır. ID yeniden kullanımına, yinelenen kimliğe veya eksik yayın bilgisine izin vermeyin. Kaynağın kuralları ve lisansta tarih, dil, dağıtım kapsamı ile atıf biçimine ilişkin doğrulama belgesi teslim edilmelidir.

Sağlayıcı uygunluk kontrolünü yazma işlemi içinde yapar. Bulunamayan kayıt için Optional.empty veya false, erişilemeyen ya da lisansı doğrulanmamış kaynak için sağlayıcı yokluğu veya istisna beklenir. Geçerli oturum, TCKN ve KMS ile ilk durum 400 INVALID_CATALOG_REFERENCE, ikinci durum 503 PROFILE_UNAVAILABLE olmalıdır. Reddedilen işlemde sürüm değişmemeli. Kod biçimi kontrolü tek başına WHO üyeliğini doğrulamaz.

Mevcut DTO'lar kimliklerin anlamı değişmedikçe korunabilir. EXCIPIENT kaydında yayın sürümü saklanmaz. Sürüm bazlı geçmiş gösterimi istenirse ek sözleşme gerekir. ConditionCatalog ve ExcipientCatalog arama veya seçenek listeleme sunmaz. SCRUM-137 için Türkçe ad ve kararlı ID döndüren seçim kaynağının sahibi ve istemciye teslim biçimi ayrıca belirlenmelidir.

## Anahtar yönetimi ve istemci

ProfileKeyProvider.java tek sağlayıcı ister. Yapılandırma girdileri hizmet adresi, uygulama kimliği, profil için ayrılmış ana anahtar kimliği, aktif sürüm, geçmişte izin verilen sürümler, TLS güveni ve zaman aşımıdır. Depoda ürün veya ortam değişkeni adı tanımlı değildir. En az yetkiyle yalnız wrap ve unwrap verin. Anahtar oluşturma, döndürme ve silme yetkileri ayrı tutulmalıdır. Anahtarları, açık veya şifreli profil verisini loglamayın.

wrap 32 baytlık DEK'i kimliği doğrulanmış ve sürüm bilgili opak baytlara dönüştürür. unwrap yeni bir 32 bayt dizisi döndürür. Sağlayıcı girdileri saklamaz. Yeni kayıtlar aktif sürümü kullanır. Yazmadan önce geri açma kontrolü yapılır. AES-256-GCM sahip, amaç, UUID ve kayıt sürümünü doğrular. Anahtar yokluğunda açık metin yolu yoktur. Liste türü, satır sayısı ve sürüm gibi teknik metadata açıktır.

Eski sürümleri tüm canlı kayıtlar ve saklanan yedekler için gereken süre boyunca açılabilir tutun. Sürüm karışımlı manifest ve üyeleri, yetki kaybını, zaman aşımını, geri yüklemeyi ve eski anahtar iptalini gerçek sağlayıcıda doğrulayın. Toplu yeniden sarma işi tanımlanmamıştır. Anahtar silmeden önce envanter, geri yükleme kanıtı ve gerekiyorsa eşzamanlı güncellemeleri koruyan ayrı bir dönüştürme planı gerekir.

SCRUM-137 için docs/openapi/profile-api.yaml bağlayıcı backend sözleşmesidir. GET /api/v1/profile sonucunda her bölümün sürümü ayrıdır. Yazarken If-Match, kayıt güncelleme ve silmede ek olarak X-Entry-Version kullanılır. Oturum değişiminde eski yanıtları iptal edin. 412 veya 503 sonrasında taslağı koruyun. 64 bit kimlikleri kayıpsız işleyin. Etiketler için ICD-11 ve alerjen seçim kaynağı, sex değerleri ve gerçek iki hesaplı ekran testi bekleniyor. Hesap A ile kaydetme, çıkış, B ile boş veya farklı profil, A'nın gecikmiş yanıtının reddi ve A ile yeniden girişte eski verinin geri gelmesi doğrulanmalıdır.

### KMS ekibinin teslimatı

- Tek ProfileKeyProvider uygulaması ve gizli değer içermeyen yapılandırma şeması gerekir. Profil KEK kimliği, etkin sürüm ve geçmiş sürüm izin listesi ortama özel olmalı. Kimlik doğrulama biçimini, anahtar algoritmasını, çağrı süresini, kota ve hata davranışını sağlayıcı ekibi belirlemelidir. Kullanıcıdan veya şifreli kayıttan gelen key ID serbestçe bir uzak adrese yönlendirilmemelidir.
- ProfileEncryptionService dış zarfı format 1, iki baytlık işaretsiz uzunluk, 1–65535 bayt sarılmış anahtar, 12 bayt IV ve 16 baytlık etiket içeren şifreli içerik olarak işler. Sağlayıcıya ait opak alan kimliği doğrulanmış anahtar kimliği ve değişmez sürümünü içermelidir. Yeni sürümle yazma eski kaydın anahtarını değiştirmez. Eski zarf kendi izinli geçmiş sürümüyle açılır. Her yeni DEK için wrap ve doğrulama amaçlı unwrap çağrısı yapılır.
- Kabul kanıtı olarak gerçek KMS denetiminde izinli anahtar sürümleri ile işlem sonuçlarını, anonimleştirilmiş test raporunu ve geri yükleme tutanağını verin. Eski üyeler ile yeni liste manifestini birlikte açın. Eski yedeği yeni etkin sürüm varken geri yükleyin. Geçmiş sürümü erişilemez yaptığınızda eski kayıt boş görünmemeli ve değiştirilememeli. Yeni sürümdeki bağımsız kayıt okunabilmeli.
- Sağlayıcı yoksa veya birden fazlaysa ProfileRepository boş profil için bile 503 verir. Anahtar erişim kesintisi 503, bozuk zarf veya geçersiz GCM etiketi 500 üretir. Sağlayıcı nesnesinin varlığı uzak hizmet sağlığını kanıtlamaz. Şifreleme gerektirmeyen doz birimi lookup'ı KMS kontrolü değildir. Başarısız yazmada iki sürümün de değişmediğini ve anahtar, kimlik, şifreli içerik ya da çözülmüş verinin loglara çıkmadığını sınayın.

### SCRUM-137 istemci teslimatı

İstemci ekibi [profil sözleşmesi](openapi/profile-api.yaml) ve [oturum sözleşmesi](openapi/authentication-api.yaml) sürümleriyle eşleşen API katmanını, iki hesaplı ekran akışını ve istemci test raporunu teslim etmelidir. ProfileController, ProfileResponse ve ProfileReadService bölüm sürümlerini sağlar. Frontend kaynak kodu yerel çalışma alanında bulunmadı.

1. Yanıtı metin olarak alıp tamsayı belirteçlerini yuvarlamadan okuyabilen bir JSON ayrıştırıcı kullanın. ID ve sürümleri uygulama içinde BigInt veya tam ondalık metin olarak taşıyın. Gövdeye kayıpsız JSON sayı belirteci yazan bir serileştirici kullanın. Standart JSON.parse ile Number'a dönüşmüş değeri sonradan BigInt yapmak kaybı gidermez. Standart JSON.stringify doğrudan BigInt kabul etmez. Tırnaklı JSON kimliği backend reddeder.
2. If-Match değerini bölüm sayacının çift tırnaklı ondalık gösterimiyle gönderin. X-Entry-Version düz ondalık başlıktır. entryId UUID metnidir. GET ve HEAD için gövde ve koşullu önbellek başlığı göndermeyin. Tarayıcı tarafında no-store kullanın. Web yazılarında oturumun CSRF başlığını, native isteklerde yalnız ilgili token taşımasını kullanın.
3. Çıkışta veya hesap değişiminde oturum neslini değiştirin, istekleri iptal edin, bellek ve kalıcı cache, taslak, ETag ve bekleyen yazıları temizleyin. Her yanıtı uygulamadan önce oturum neslini tekrar kontrol edin. A'nın gecikmiş başarı ve hata yanıtları B'nin ekranını değiştirmemelidir.
4. Aynı oturumda 412 alınca taslağı ve başladığı sürümü koruyun. Güncel bölümü ayrı alın, çakışmayı gösterin ve kullanıcı düzenlemeyi onaylarsa yeni sürümlerle gönderin. Silinmiş bir kaydı otomatik yeniden oluşturmayın. 428 eksik önkoşul, 409 liste veya tekrar çakışmasıdır. Başarısız kaydı başarılı göstermeyin. TCKN_REQUIRED halinde profil verisini göstermeyin.
5. Kanıt için büyük kimliğin çift yönlü tam aktarımını, aynı sürümlü A/B geçişini, gecikmiş yanıtı, eşzamanlı düzenleme sırasında taslak korunmasını ve son silmenin NOT_RECORDED dönmesini sınayın. İstemci yokken backend testleri bu davranışları doğrulamaz.

## Ürün karar matrisi

Aşağıdaki seçenekler onay bekler. Bugünkü davranış onay gelene kadar korunur. Her kararda kabul ve ret örnekleri, null davranışı, eski kayıtların nasıl düzenleneceği ve hata alanı belirtilmelidir. Kural değişirse docs/openapi/profile-api.yaml ve ProfileControllerHttpTest de aynı değişiklikte güncellenmelidir.

| Karar | Mevcut davranış ve kararsızlık sonucu | Seçenek, öneri ve etkisi | Backend dosyaları |
|---|---|---|---|
| K7 | Doz 0,001–9.999.999,999 ve en fazla üç ondalık. Sayı ve aralık 1–2.147.483.647. REGULAR üç sıklık alanını gerektirir. AS_NEEDED alanların tamamını veya üç null kabul eder. | Teknik sınırları korumak ya da onaylı birim ve aralık kuralları eklemek mümkün. Klinik kanıt gelene kadar teknik doğrulama önerilir. Yeni sınırlar eski kayıtların okunmasını engellememeli. | MedicationInput.java, ProfileMedicationService.java, ProfileStorageLimits.java, MedicationInputTest.java |
| K11 | sex null kaydedilebilir. Tek SexValues politikası yoksa dolu giriş 503, politikada bulunmayan değer 400 olur. | Sabit enum veya onaylı kod kümesi. Mevcut SexValues ile değişmez kodlar ve ayrı çevrilen etiketler önerilir. Böylece dil değişince kayıt değişmez. | ProfileDemographicsService.java, ProfileConfiguration.java, DemographicsInput.java, ProfileDomainTest.java |
| K12 | Demografi PUT dört anahtarı da ister. Alanlar tek tek doğrulanır, çapraz kural yoktur. | Bağımsız doğrulama veya onaylı kombinasyon tablosu. İstisna ve bilinmeyen durumlar belirlenene kadar bağımsızlık önerilir. Ret varsa yazmadan önce tüm gövde reddedilmeli. | DemographicsInput.java, ProfileDemographicsService.java, DemographicsInputTest.java |
| K13 | pregnant ve breastfeeding ayrı nullable boolean alanlarıdır. Biri değişince diğeri otomatik değişmez. | Bağımsız bırakma, uyarı veya belirli kombinasyonları reddetme. Bilgi kaybını önlemek için açık kullanıcı beyanını koruyun. Uyarı seçilirse ayrıca istemci sözleşmesi gerekir. | DemographicsInput.java, ProfileResponse.java, ProfileDomainTest.java |
| K14 | Doğum tarihi 1000-01-01 ile İstanbul'daki bugün arasındadır. Yaş Period ile hesaplanır, saklanmaz. Tarih bilinmiyorsa yaş null olur. Klinik yaş eşiği yoktur. | Yalnız tarih tutarlılığı veya onaylı yaş kuralları. Klinik eşik onaylanana kadar ilk seçenek önerilir. Eşik eklenirse doğum günü, artık gün ve bilinmeyen tarih davranışı açıkça sınanmalıdır. | ProfileConfiguration.java, ProfileDemographicsService.java, DemographicsInput.java, ProfileDomainTest.java |

K9 geçici olarak medicationId başına tek rejimdir. Doz ve sıklık değişikliği mevcut entryId üzerinden yapılır. İkinci kayıt 409 verir. Bu fazda karar değişmedi.

## SCRUM-130 birleşimi sonrası çevrimdışı kanıt

fabb670 çalışma ağacında `profile-e223a92a46204525b1ecdb765ff87ad7` son koşusu Maven offline BUILD SUCCESS üretti. 43 yeni XML raporunda 992 başarılı, 0 başarısız, 0 hata ve 0 atlama var. Sınıf ve vaka adı karşılaştırması 990 eski vakanın tamamını doğruladı. Her vakanın sonucu `target/surefire-reports/TEST-*-profile-e223a92a46204525b1ecdb765ff87ad7.xml` dosyalarındadır. Bu sonuç MySQL, gerçek KMS veya istemci doğrulaması içermez.

- combinedReadRechecksRegistrationBeforeReadingAnySection ikinci denetimde kayıt doğrulanamadığında profil bölümlerinin okunmadığını gösterir.
- registeredPatientCannotReadOrWriteWithoutProfileKeys kayıtlı hasta için sağlayıcı yokken GET ve PUT isteklerinin 503 döndürdüğünü ve yalnızca kayıt sorgusunun çalıştığını doğrular. İlk test isteğindeki CSRF parametresi reddedildi. Son koşuda sözleşmedeki başlık kullanıldı.

| Kapsam | Geçen | Sınıflar ve vaka sayıları |
|---|---:|---|
| Profil, şifreleme, alan ve erişim denetimleri | 241 | FailClosedTcknRegistrationStatusTest (1), ProfileAccessWiringTest (6), ProfileSecurityHttpTest (18), JsonNumberHandlingTest (3), DemographicsInputTest (35), ListItemInputTest (12), MedicationInputTest (46), ProfileAccountTest (18), ProfileCatalogResolverTest (15), ProfileConfigurationTest (2), ProfileControllerHttpTest (56), ProfileDomainTest (8), ProfileEncryptionServiceTest (9), ProfileOpenApiContractTest (3), ProfileRepositoryTest (9) |
| TCKN kayıt, kapı, limit, anahtar ve doğrulama | 114 | PatientTcknGateHttpTest (18), TcknControllerHttpTest (33), TcknCryptoTest (17), TcknKeyPolicyTest (19), TcknRateLimiterTest (15), TcknValidatorTest (12) |
| İlaç arama ve detay | 170 | MedicationDetailsHttpContractTest (20), MedicationDetailsUnitTest (40), MedicationSearchHttpContractTest (19), MedicationSearchUnitTest (91) |
| Ayarlar, izolasyon, CORS ve erişilebilirlik | 301 | CorsConfigTest (4), StagingConfigurationTest (215), PingControllerTest (1), TestDatabaseIsolationTest (81) |
| Oturum, CSRF, auth sözleşmesi ve kimlik doğrulama | 166 | AccountInputTest (31), AuthControllerHttpTest (40), AuthenticationOpenApiContractTest (11), AuthRequestBodyLimitFilterTest (11), AuthServiceTest (8), AuthSessionGuardTest (3), AuthTimeTest (3), AuthTransportTest (6), ClientAddressTest (7), PasswordHashingTest (3), PasswordPolicyTest (15), RateLimitTest (20), SessionBoundCsrfTokenRepositoryTest (4), SessionTableConfigurationTest (4) |

## Faz 10 çevrimdışı kontrolü

Faz 9'un son 37 XML dosyasında 848 vaka ve sıfır hata, başarısızlık veya atlama tekrar sayıldı. Aşırı büyük pozitif üs içeren doz girdisi düzeltme öncesinde 500 veriyordu. Basamak hesabı artık ölçek normalizasyonundan önce taşmasız yapılıyor. HTTP testi 400 DOSE_OUT_OF_RANGE, doseValue alanı ve JDBC erişimi olmadığını doğruladı. phase10-checked ekli dört XML raporunda MedicationInputTest 46, ProfileControllerHttpTest 53, ProfileEncryptionServiceTest 9 ve ProfileOpenApiContractTest 3 olmak üzere 111 vaka geçti. Tam paket ve MySQL bu fazda çalıştırılmadı.

## Faz 9 çevrimdışı kanıtı (16 Aralık 2026)

5e2d6e6 üzerindeki commit edilmemiş çalışma ağacında scripts/verify-profile-offline.ps1 iki başarılı koşu üretti.
target/surefire-reports/TEST-*-profile-<kimlik>.xml dosyaları koşu bazında sayıldı.

| Koşu | Kimlik | XML | Benzersiz vaka | Hata / başarısız / atlanan |
|---|---|---:|---:|---|
| Faz 8 tabanı | ff1a5fee178a4ccbbe052746a6dd0f51 | 37 | 845 | 0 / 0 / 0 |
| Faz 9 son | fe54134909224bfb8ced2a4fb055c512 | 37 | 848 | 0 / 0 / 0 |

Koşu eki çıkarıldığında sınıf ve vaka adlarına göre 845 vakanın tümü korundu. Yeni üç vaka HTTP okuma matrisi, eşit sürümlü iki sahip ve yerel Tomcat doğrulamasıdır. Tomcat 7 yolda GET ve HEAD için boş, boşluk, JSON ve chunked bozuk JSON olmak üzere 56 istek işledi. Dolu isteklerde JDBC çağrısı yoktu. HEAD gövdesizliği ağ yanıtında kontrol edildi. Geçici test anahtarı ve taklit JDBC, oturum deposu ve TCKN kontrolü kullanıldı. MySQL, acceptance ve SCRUM-137 bu kanıta dahil değildir.

Bölüm sayacı bir yetki kanıtı değildir. Aynı sürüme sahip diğer hesabın kendi kaynağında aynı sayı geçerli olabilir. Hesap değişince önbelleği ve taslakları temizleyin, önceki oturumun bekleyen yanıtlarını atın. Yabancı kayıt kimliğiyle PUT ve DELETE 412, desteklenmeyen PATCH geçerli erişim ve CSRF ile 405 döndü. Hesaba özel ETag hesaplar arası çakışmayı azaltır ancak hesaplanan yaşın değişimini tek başına izlemez ve sayısal If-Match sözleşmesini değiştirir.

## Katalog kaynakları ve lisans (16 Aralık 2026)

- **ICD-11:** WHO ICD-API v2 kullanılıyor, MMS 2026-01, dil `tr` (WHO'nun yayımladığı Türkçe çeviri). Lisans CC BY-ND 3.0 IGO (https://icd.who.int/docs/icd-api/license). WHO'nun lisans belgesine göre yazılım ve veri saklamada kod, başlık ve URI birlikte tutulmalı. Profil kaydı kod, başlık ve sürümü şifreli olarak saklar; URI sürüm ve ID'den türetilir. İçerik çevrilmez ve değiştirilmez. Yeni çeviri veya eşleme ayrı WHO izni gerektirir. Atıf metni: "International Classification of Diseases, Eleventh Revision (ICD-11), World Health Organization (WHO) 2019".
- WHO'nun lisans PDF'i otomatik okumada yalnızca kısmen okunabildi. Yerel önbellekleme ve yeniden dağıtım hükümleri doğrulanmadı. Bu yüzden katalog toplu kopyalanmıyor; her sorgu canlı API'ye gidiyor ve yalnızca seçilen kayıt profilde tutuluyor.
- Arama metni WHO'ya hesap kimliği olmadan gider. NFR-3.6 yalnızca yapay zekâ servislerini kapsar, ama bu veri akışı gizlilik bildiriminde belirtilmelidir.
- **Yardımcı madde:** Kaynak, TİTCK portalındaki resmî KÜB belgelerinin 6.1 bölümüdür (P-13b, `pharmassist-data/results/p13b/gold.json`). TİTCK içeriğinin yeniden kullanım koşulları doğrulanmadı. Bu yüzden belgeler toplu kopyalanmadı; aday listede yalnızca madde adları ve belge URL'leri var. Onaylanan satırlar ayrı bir veri migration'ı veya içe aktarma ile `dataset_version` ve `excipient_source` bağlantılarıyla yüklenmelidir. Satır silinmez, `retired=TRUE` yapılır.

Kanıt (katalog fazı):
- Çevrimdışı: 45 sınıf, 1022 vaka, 0 hata (`profile-d68d4c67b24345199b775d4307c2f9ee`).
- MySQL 8.4 (`pharmassist-backend:scrum133-catalogs`, ağsız oluşturulan imaj): 104 PASS ve 0 FAIL. V1–V8 geçmişi doğrulandı. V1/V2 tabanından V2.1–V8, dolu V5'ten V6–V8 uygulandı. `clean verify` 1152 vaka ve 0 hata ile bitti. EncryptedProfilePersistenceTest (9 vaka) gerçek V8 sözlüğüyle seçim, geri çekme, yinelenen ad ve kaynak FK davranışını sınıyor.
- Canlı WHO: `find(257068234)` gerçek API'den 1A00, `category` ve Türkçe başlık döndürdü; seçilebilir. "kolera" araması 15 ham sonuçtan 7 seçilebilir kategori döndürdü. Postkoordineli ve `/other` kayıtları elendi. Bu kontrol test paketinde değil, kimlik bilgisi gerektiriyor ve elle yapıldı.

## Son faz (16 Aralık 2026)

- **FR-1.3 filtresi:** `WhoIcdConditionCatalog` bölüm 01–20 dışındaki kayıtları göstermez ve seçtirmez. Canlı WHO 2026-01 kontrolü: 1A00 seçilebilir, QC90.00 (bölüm 24) seçilemez; `kolera` 1, `diyabet` 19, `astım` 20 sonuç verdi ve her sonuç `parent` zinciri kontrolünden de geçti.
- **FR-1.4 verisi:** TİTCK sitesinde kullanım koşulları sayfası yok (`/kullanim-kosullari` 404); alt bilgi yalnızca "© 2026 T.C. Sağlık Bakanlığı - Türkiye İlaç ve Tıbbi Cihaz Kurumu. Tüm hakları saklıdır." diyor. Toplu kullanım izni olmadığı için `excipient` tablosuna satır yüklenmedi. Aday liste değişmedi; belirsiz satırlar `PENDING_REVIEW` olarak kalır.
- **Staging için gerekenler (uygulanmadı, erişim yok):**
  1. Gizli yönetiminde `PHARMASSIST_ICD_CLIENT_ID`, `PHARMASSIST_ICD_CLIENT_SECRET` ve `PHARMASSIST_PROFILE_KEK` (32 bayt Base64, diğer anahtarlardan farklı) tanımlanır; değerler loglanmaz.
  2. Migration kullanıcısıyla V7–V8 uygulanır; runtime kullanıcısına `excipient` ve `excipient_source` için `verify-privilege-separation.ps1` içinde sınanan `SELECT, INSERT, UPDATE, DELETE` yetkileri verilir.
  3. Uygulamanın `icdaccessmanagement.who.int` ve `id.who.int` adreslerine 443 üzerinden çıkışı açılır.
  4. Ardından `GET /api/v1/profile/catalog/conditions?q=kolera` 200 ve `excipients` 200 (boş liste) beklenir.

## Yerel tamamlama ve Azure ayrımı (16 Aralık 2026)

Bu fazda Azure, staging, MySQL ve Docker kullanılmadı; migration çalıştırılmadı. Önceki fazlardaki test sayıları o koşuların kanıtıdır ve değiştirilmedi.

### Yerelde tamamlananlar

- **ICD kimlik bilgisi yokken davranış (FR-1.3):** `WhoIcdConfiguration` iki değişken de yoksa bean oluşturmaz (`WhoIcdConditionCatalogTest.beanRequiresBothCredentials`). Gerçek `ProfileCatalogResolver` ve controller ile `GET /catalog/conditions`, `POST /conditions`, `GET /catalog/excipients` ve `POST /allergies/excipient` `503 PROFILE_UNAVAILABLE` döner; gövde `{code, message, field:null}`, `Cache-Control: no-store`, sorgu metni yanıtta yok. Sorgu doğrulaması önce çalışır (400 `field=q`). Etken madde alerjisi etkilenmez (`ProfileCatalogUnavailableHttpTest`, 5 vaka).
- **OpenAPI:** `components.responses.CatalogUnavailable` eklendi ve altı işlemin 503 yanıtı buna bağlandı. `ProfileOpenApiContractTest` örneği ve bağlantıları denetler.
- **Eksipiyan import aracı (FR-1.4):** `medication/ExcipientImport` bean değildir, kendiliğinden çalışmaz. `plan(csv)` saf dry-run'dır; `apply(plan, datasetVersionId, jdbc, transactions)` tek transaction içinde yazar.
  - Girdi başlığı: `standard_name,name_tr,parent_standard_name,source_text,kub_url,reviewer_decision`.
  - Tek bir `PENDING_REVIEW` satırı bütün dosyayı reddeder; `REJECTED` atlanır; otomatik eşleştirme yoktur.
  - NFC ve kırpma, 255 karakter sınırı, kontrol karakteri yasağı, https URL, büyük/küçük harf belirsizliği, çelişen ad/üst kayıt, döngü ve yinelenen kaynak satırı reddedilir.
  - Mevcut kayıt değiştirilmez; farklı değerli veya `retired` kayıt, eksik `dataset_version`, eksik üst kayıt ya da tek olmayan KÜB `source_document` tüm planı geri alır. Yeniden çalıştırma yeni satır eklemez.
  - `ExcipientImportTest` (8 vaka) yalnızca sentetik veri ve bellek içi tablo kullanır.
- **Migration:** V1–V8 Flyway checksum'ları `verify-privilege-separation.ps1` beklenenleriyle aynı (V7 -553852777, V8 1975835585). Araç ve `ExcipientDictionary` yalnızca V8'de bulunan sütunları kullanır. Yeni migration gerekmedi.
- **Çevrimdışı koşu:** `verify-profile-offline.ps1` 47 sınıf, 1037 vaka, 0 hata (`profile-484f0eeef16348dcb9866d4471a4b7ca`). Allowlist MySQL ve acceptance sınıflarını içermez.

### Yerelde kalan

- Import aracını çağıracak işletim yolu (komut satırı veya yönetici ucu) ürün kararı bekliyor; şimdilik yalnızca kod ve test olarak hazır.
- Onaylı eksipiyan verisi yok: TİTCK lisansı doğrulanmadı. `docs/data/excipient-candidates-p13b.csv` KÜB 6.1 metinleri içerir ve lisans onayı olmadan commit kapsamına alınmamalıdır.
- K7 ve K12–K14 ürün kararları açık.

### Yalnızca Azure'da doğrulanabilenler

1. `flyway_schema_history`: V1–V8 sürümleri ve yukarıdaki checksum'lar, `success=1`.
2. V7 ve V8 tablolarının varlığı: `patient_health_profile`, `patient_profile_list_state`, `patient_profile_entry`, `excipient`, `excipient_source`.
3. Runtime kullanıcısının bu tablolarda yalnızca `SELECT, INSERT, UPDATE, DELETE` yetkisi; DDL ve GRANT yok.
4. `active_ingredient` satır sayısı (etken madde kataloğu buna bağlı) ve `excipient` tablosunun boş olduğu.
5. Render ortamında `PHARMASSIST_PROFILE_KEK`, TCKN anahtarları ve `PHARMASSIST_ICD_CLIENT_ID/SECRET` tanımlı (değerler gösterilmeden).
6. Uygulamanın `icdaccessmanagement.who.int` ve `id.who.int` adreslerine 443 çıkışı; ardından `GET /api/v1/profile/catalog/conditions?q=kolera` 200, kimlik bilgisi yoksa 503 `PROFILE_UNAVAILABLE`.
7. MySQL gerektiren 11 test sınıfı (`verify-privilege-separation.ps1 -RunMaven`) hedef ortama eşdeğer bir veritabanında.
