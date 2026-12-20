# SCRUM-134 kabul: kural tabanlı etken madde alerjisi değerlendirmesi

[SCRUM-134](https://stu-team-mnqnew35.atlassian.net/browse/SCRUM-134) – P-24a. Hasta, kimliğini doğruladığı tek bir katalog ürünü için profilindeki **etken madde** alerjileriyle karşılaştırma ister. Sonuç bilgilendirme amaçlıdır; tıbbi karar değildir.

- Endpoint: `POST /api/v1/profile/risk-assessment/active-ingredient-allergy`
- Sözleşme: [profile-api.yaml](openapi/profile-api.yaml), `assessActiveIngredientAllergy`
- Kod: `com.pharmassist.backend.riskassessment`, `profile/ProfileAllergyReader`

## Kabul ölçütleri

| Jira kabul ölçütü | Uygulama | Test kanıtı | Durum |
| --- | --- | --- | --- |
| Doğrulanmamış veya bilinmeyen ürün hiçbir zaman `COMPLETE` olmaz | Bilinmeyen ve gizli ürün aynı `200 NOT_ASSESSED / PRODUCT_NOT_AVAILABLE` yanıtını alır. Görünür ama `VERIFIED` olmayan kayıt `PRODUCT_RECORD_NOT_VERIFIED` ile `INCOMPLETE` olur. Doğrulanmamış veya kaynaksız bileşen de `INCOMPLETE` olur. | `ActiveAllergyRulesTest`, `ActiveAllergyAssessmentHttpTest`, `ActiveAllergyAssessmentIntegrationTest` (SCRUM-111/112 kuralları gerçek MySQL üzerinde) | Karşılandı |
| Doğrulanmış eşleşme risk türü ve kaynağı içerir | Uyarıda `riskType=ACTIVE_INGREDIENT_ALLERGY`, `matchBasis=SAME_INGREDIENT`, bileşen doğrulama durumu, güncel KÜB kaynağı (`sourceId`, başlık, URL, bölüm), `sourceStatus: CURRENT_KUB` ve sabit uyarı metni (`message`) bulunur. Güncel KÜB yoksa uyarı `CURRENT_KUB_NOT_FOUND` ile kaynakla doğrulanmamış olarak işaretlenir (karar 13). | `completeWarningCarriesRiskTypeSourceAndScope`, `combinationProductWarnsOnTheMatchingComponentFromTheEncryptedProfile`; HTTP üzerinden uçtan uca: `AuthenticationFlowTest.activeAllergyAssessmentUsesTheSessionPatientsProfileOverNativeAndWeb` | Karşılandı |
| Kullanılamayan kontrol bilinen uyarıyı bastırmaz | Tam kimlik eşleşmesi moiety verisine bakmadan uyarı üretir. Belirsiz başka çiftler yalnızca sonucu `INCOMPLETE` yapar. Doğrulanmamış ürün veya bileşen ve eksik güncel KÜB de uyarıyı kaldırmaz. | `missingCurrentKubKeepsTheWarningSaysSoAndIsIncomplete`, `missingCurrentKubKeepsTheWarningAndSaysTheMatchIsNotSourceConfirmed`, `supersededKubKeepsTheWarningButMarksItNotSourceConfirmed`, `o3OneUnknownPairMakesTheResultIncompleteButKeepsTheExactWarning`, `unresolvedPairDoesNotSuppressAKnownWarning`, `knownWarningSurvivesAnUnresolvedPairInACombinationProduct`, `currentDataShapeWithEmptyMoietiesKeepsTheWarningButIsIncomplete` | Karşılandı |
| "Eşleşme yok" ifadesi kontrol edilen veriyle sınırlı | `noMatch` yalnızca `COMPLETE` sonuçta ve uyarı yokken döner. İki sabit mesajı var (`NO_MATCHING_INGREDIENT`, `NONE_REPORTED`). Kapsam `checkedScope` içinde, kontrol edilmeyenler `notChecked` içinde. | `ActiveAllergyAssessmentResponseTest`, `noMatchIsScopedAndOnlyForComplete` | Karşılandı |
| Her yanıtta bilgilendirme notu | **Değerlendirme yanıtları:** Bu işlemin ürettiği, değerlendirme sonucu veya değerlendirme hatası taşıyan 200, 400, 415, 500 ve 503 yanıtlarında `notice` var. **Güvenlik ve filtre yanıtları:** 401, 403, 413 ve filtre seviyesindeki 503 (`PROFILE_UNAVAILABLE`, `AUTH_UNAVAILABLE`) değerlendirme başlamadan ortak filtrelerce üretilir, ortak `Error` şemasını korur ve not içermez (karar 7). | `documented(...)` değerlendirme yanıtlarını OpenAPI şemasına karşı doğrular. 401, 403, 413 ve kapı 503'ünde `notice` yokluğu `ActiveAllergyAssessmentHttpTest` içinde assert edilir. | **Karşılandı** (karar 7 kapsamıyla). Jira'daki kriter notun varlığını ister, metnin onayını istemez. Not metni taslak (`draft-1`, `approved=false`); ekip onaylı metni ayrı bir takip maddesidir (Bağımlılıklar) ve bu kriteri engellemez |
| İncelenmiş üç vaka ve kombinasyon regresyonu | Kombinasyon regresyonu sentetik veriyle yazıldı. SCRUM-144 paketi (`risk-scenarios.v1.json`, fikstür 1.0.0) byte byte `src/test/resources/scrum-144/` altına alındı; `ActiveAllergyReferenceCasesTest` üç vakayı gerçek MySQL fikstüründe her `clean verify` koşusunda çalıştırır (kararlar 9–11). TC-01 ve TC-02 paket beklentisiyle uyumlu. TC-03'te paketin mantıksal beklentisi `NO_MATCH`; bugünkü veriyle API karşılığı `INCOMPLETE` olarak paket sahibi ve bağımsız inceleyen tarafından kabul edildi (karar 9, 12). **Bağımsız inceleme:** Aycan Kurt (paketin yazarı ve kural geliştiricisi değil), PR #11'de 15 Aralık 2026'da `APPROVED` review; üç beklenen sonuç orijinal KÜB belgelerine karşı doğrulandı, SHA-256 değerleri eşleşti (`review-record.md` §5 ve §11, commit `866ded2`). Vakalar bu incelemeden sonra kullanıldı. | Kombinasyon: `o7CombinationProductWarnsOnTheMatchingComponentAndIsComplete`, `combinationProductWarnsOnTheMatchingComponentFromTheEncryptedProfile`, `knownWarningSurvivesAnUnresolvedPairInACombinationProduct`. Referans vakalar: `ActiveAllergyReferenceCasesTest` (6 test: kaynak doğrulaması, inceleme durumu, KÜB SHA-256, `tc01MatchesTheDiflucortoloneComponentButStaysIncomplete`, `tc02UnknownAllergyHistoryIsIncompleteWithoutAWarning`, `tc03AgreedApiAdaptationIsIncompleteWithoutNoMatch`) | **Karşılandı.** Jira kriteri "reviewed cases" ve teknik gereksinim "independent review before using reference cases" bağımsız inceleme kanıtıyla sağlanır. Paketin kendi `review_status` değeri kaynak repoda hâlâ `PENDING_REVIEW` (değiştirilmedi); açık konular yalnızca belge tarihi meta verisidir (D-01, SCRUM-143) ve teyide göre üç vakanın sonucunu etkilemez (karar 12). 18 Aralık teyitlerinin yazılı kaydı SCRUM-144'te henüz yok (Bağımlılıklar) |

## Değerlendirme kuralları

1. İstek tam olarak `medicationId` (en fazla 18 haneli ondalık string) ve `confirmed` (JSON boolean) içerir. En fazla 1024 bayttır ve query parametresi kabul edilmez. `accountId` dahil her ek alan `400` döner. Hesap yalnızca oturumdan alınır.
2. `confirmed=false` ise katalog sorgusu, profil okuması ve şifre çözme yapılmaz.
3. Ürün yalnızca SCRUM-112 görünürlük kuralıyla okunur. Bilinmeyen ve gizli ürün aynı yanıtı alır ve profil okunmaz.
4. Profilden yalnızca etken madde listesi okunur ve çözülür. Yardımcı madde listesine dokunulmaz.
5. Her (alerji, bileşen) çifti sınıflandırılır:
   - Aynı kimlik: uyarı.
   - Moiety boş ya da zincirli: `MOIETY_MAPPING_MISSING`.
   - Aynı moiety ya da çapraz gösterim: `MOIETY_MATCH_NOT_EVALUATED`.
   - İki moiety de dolu ve farklı: sonucu etkilemez.

   Tek bir belirsiz çift sonucu `INCOMPLETE` yapar.
6. Boş `moiety_ingredient_id` alanı **bilinmiyor** sayılır. Şema "ana molekül" ile "eşlenmemiş" kaydı ayırmaz. Moiety üzerinden uyarı üretilmez ve kataloğa geri yazılmaz.
7. Bileşenin kaynağı yalnızca yerine yenisi gelmemiş (`superseded_by_source_id IS NULL`) bir `SMPC_KUB` belgesiyse sayılır:
   - Böyle bir kaynak yoksa `COMPONENT_SOURCE_MISSING` kodu döner ve sonuç `INCOMPLETE` olur. Bilinen uyarı korunur; uyarıda `source: null`, `sourceStatus: CURRENT_KUB_NOT_FOUND` ve güncel KÜB'ün bulunamadığını, eşleşmenin kaynakla doğrulanmadığını söyleyen sabit `message` bulunur (karar 13).
   - Kaynak varsa uyarıda `sourceStatus: CURRENT_KUB` ve buna ait sabit `message` bulunur.
   - KT (`PIL_KT`) belgesi ve yerine yenisi gelmiş KÜB, kaynak sayılmaz.
8. `COMPLETE` yalnızca `unavailableChecks` boşken döner.

## v3 sözleşmesinden uygulamada netleşenler

- **Ö6 örneği:** Kural sırası zincir kontrolünü moiety ilişkisinden önce yapar. Alerji `M(MM)` ile bileşen `B(M)` çifti `MOIETY_MAPPING_MISSING` olur. `MOIETY_MATCH_NOT_EVALUATED` yalnızca `M` kendini gösteren bir ana molekülse oluşur. İki durumda da sonuç `INCOMPLETE`.
- **Hata gövdesi:** 400/415/500 gövdesi ekipteki ortak `code`/`message`/`field` biçimini kullanır ve buna `notice` eklenir. v3'teki `error` alanı yerine `code` kullanıldı, çünkü istemci aynı hata ayrıştırıcısını kullanabilsin. Ekip bu biçimi kesinleştirdi (aşağıda karar 3); v3 `error` biçimine dönülmeyecek.
- **`documentType`:** Detay API'siyle aynı biçimde `KÜB` olarak döner.
- **Ek durum kodları:** v3 açık kararı 4 kapandı (aşağıda karar 7). Bu işleme düşen kısmı için yanlış içerik tipi `415 UNSUPPORTED_MEDIA_TYPE`, beklenmeyen hata `500 INTERNAL_ERROR` döner; ikisi de not içerir. 1025–8192 baytlık gövde controller'a ulaşır ve notlu `400 INVALID_REQUEST` döner. 8192 baytı aşan gövdeyi ortak gövde sınırı filtresi, oturum kontrolünden ve controller'dan önce `413 PAYLOAD_TOO_LARGE` ile reddeder; gövde ortak `Error` şemasındadır ve `notice` içermez (`no-store` ve `notice` yokluğu testte doğrulanır).
- **Diğer metotlar:** GET, PUT, PATCH ve DELETE erişim ve CSRF kontrollerinden sonra `405` döner (`Allow: POST`). Bu davranış OpenAPI işlem açıklamasında belgelendi. 405 gövdesi sözleşmenin parçası değil. Test durum kodunu ve `Allow` başlığını doğrular, gövdeyi doğrulamaz. CSRF başlığı olmayan web PUT, PATCH ve DELETE istekleri önce `403 CSRF_INVALID` alır (testli).

## Kesinleşen API sözleşmesi kararları

Ekip aşağıdaki kararları kesinleştirdi (7 ve 8: 18 Aralık 2026). Her karar mevcut implementasyonla karşılaştırıldı; çelişki bulunmadı.

| # | Karar | Implementasyon | Test kanıtı |
| --- | --- | --- | --- |
| 1 | `medicationId` JSON string. Frontend, integer kaynaklı değeri kayıpsız biçimde string'e çevirir. En fazla 18 hane: 999999999999999999 üzerindeki değer `400 INVALID_REQUEST` döner. | `ActiveAllergyAssessmentRequest.parse`: yalnızca `^[1-9][0-9]{0,17}$` string kabul edilir, JSON number `400` döner. 18 hane sınırı, SCRUM-113 ilaç detay API'siyle (`MedicationDetailsService`, aynı desen) tutarlılığı korumak için bilinçli olarak tutuldu; tam 64-bit aralığa genişletilmedi. Profil ilaç yazımı tam pozitif `long` aralığını kabul ettiği için 10¹⁸ ve üzeri bir kimlik profile kaydedilebilir ama değerlendirilemez. Bilinen kimlikler bu sınırın çok altında. | `ActiveAllergyAssessmentRequestTest` (`999999999999999999` kabul, `1000000000000000000` red), `invalidFieldIsNamed` |
| 2 | `confirmed` zorunlu JSON boolean. Eksik, `null` veya string kabul edilmez. | `parse`: alan yoksa veya `Boolean` değilse `400 INVALID_REQUEST`. | `ActiveAllergyAssessmentRequestTest`, `invalidFieldIsNamed` |
| 3 | Hata sözleşmesi `{code, message, field}`. v3 `error` biçimine dönülmez. | `ErrorBody(code, message, field, notice)`. Ek `notice` alanı "her yanıtta bilgilendirme notu" kabul ölçütünden gelir. | `documented(...)` ile 400/415/500 |
| 4 | `notice.text` her yanıttan dinamik okunur. `approved=false` iken metin onaylı gibi gösterilmez. | `AssessmentNotice.CURRENT` (`draft-1`, `approved=false`) her yanıtta döner. | `ActiveAllergyAssessmentResponseTest`, HTTP testleri |
| 5 | `INCOMPLETE` sonuçta uyarılar gösterilir. "Eşleşme yok" mesajı yalnızca `noMatch` doluysa gösterilir. `unavailableChecks` kullanıcıya açıklanır. | Uyarılar `INCOMPLETE` sonuçta da döner. `noMatch` yalnızca uyarısız `COMPLETE` sonuçta dolu. | `knownWarningSurvives…`, `noMatchIsScopedAndOnlyForComplete` |
| 6 | Native istemci `X-Auth-Token` kullanır, CSRF gerekmez. Hasta kimliği oturumdan alınır. | `AuthEndpoints.requiresCsrf` NATIVE transport'u muaf tutar. Hesap `ProfileRepository` içinde SecurityContext'ten alınır; gövdedeki `accountId` `400` döner. | Hesap: `invalidFieldIsNamed`. Native ve web transport: `AuthenticationFlowTest.activeAllergyAssessmentUsesTheSessionPatientsProfileOverNativeAndWeb` (gerçek oturum ve güvenlik zinciri, tek kullanımlık MySQL). Native istek CSRF olmadan `200` alır; token ile oturum çerezi birlikte `400 MIXED_AUTH_TRANSPORT`; web isteği CSRF başlığı olmadan `403 CSRF_INVALID`. İki hasta aynı ürün için yalnızca kendi profillerine göre değerlendirilir. |
| 7 | Açık karar #4 kapandı (18 Aralık 2026). 401, 403, 413 ve filtre seviyesindeki 503 yanıtları değerlendirme başlamadan üretilen güvenlik/filtre yanıtlarıdır; ortak `Error` şemasını korur ve `notice` içermez. KK3b'deki "her yanıt", bu işlemin ürettiği değerlendirme sonucu veya değerlendirme hatası taşıyan yanıtlar olarak uygulanır. | Davranış değişmedi; OpenAPI işlem açıklaması bu ayrımı belirtir. | `sessionCsrfRoleAndTcknAreEnforcedBeforeAnyDataAccess`, `nonPatientRolesAreForbidden`, `queryParametersOversizedBodiesAndWrongMediaTypeAreRejected`, `registrationStoreOutageIsTheSharedFilter503WithoutTheNotice` |
| 8 | 500 ve 503 durumlarında yalnızca sabit metin ve exception sınıf adı loglanır. Hasta kimliği, TCKN, ürün kimliği, istek gövdesi, alerji listesi, exception mesajı ve stack trace loglanmaz. | `ActiveAllergyAssessmentService` (katalog adımı ve sınıf adı, `warn`), `ProfileAllergyReader` (sınıf adı, `warn`), `ActiveAllergyAssessmentController.unexpected` (tam sınıf adı, `error`). | `failuresLogOnlyTheExceptionClassName`, `ProfileAllergyReaderTest` (sentetik kimlik, TCKN ve gizli değerlerin logda olmadığı doğrulanır) |
| 9 | TC-03 için A seçeneği (18 Aralık 2026). Kurallar değişmez: boş moiety bilinmeyen veridir, `DRAFT` kayıt doğrulanmamıştır, `noMatch` yalnızca `COMPLETE` sonuçta döner. TC-03 bu koşullarda `INCOMPLETE` verir ve "eşleşme yok" mesajı üretmez. B seçeneği (INCOMPLETE'te kapsamlı `noMatch`) uygulanmadı. Paket sahibi ve bağımsız inceleyen bu uyarlamayı 18 Aralık 2026'da kabul etti (karar 12). | Kural ve API değişikliği yok. | `tc03AgreedApiAdaptationIsIncompleteWithoutNoMatch` (fikstürün `NO_MATCH` mantıksal beklentisini ve kabul edilen API sonucunu birlikte sabitler; ikisinden biri değişirse test kırılır) |
| 10 | Referans vakalarında görünürlük için test-only ön koşul (18 Aralık 2026). Test, ürünün inceleme kaydı olmadan gizli olduğunu (`NOT_ASSESSED / PRODUCT_NOT_AVAILABLE`) her vakada önce doğrular; sonra `TEST-ONLY SCRUM-144 precondition (not a real review)` adlı bir `validation_record` ekler. Kayıt geri alınan test transaction'ında kalır; gerçek katalog, gerçek onay durumu veya görünürlük kuralı değişmez. | Kural değişikliği yok. | `ActiveAllergyReferenceCasesTest.build`, `unknownAndUnapprovedProductsAreNotVisible`, `hiddenProductAndMissingRegistrationAreNotAssessed` |
| 11 | SCRUM-144 paketinin aktarımı (18 Aralık 2026). `risk-scenarios.v1.json` değiştirilmeden kopyalandı; `.gitattributes` klasörü `-text` yapar. Test dosyanın SHA-256 değerini, kaynak commit'teki Git blob kimliğini, veri seti commit'ini ve her vakanın KÜB SHA-256 değerini doğrular. Paketin `PENDING_REVIEW` ve vakaların `READY_FOR_REVIEW` durumu testte sabitlenir; vakalar doğrulanmış referans olarak gösterilmez. Ham TİTCK belgeleri ve `scrum-119` örnek dosyaları repoya alınmadı. | `src/test/resources/scrum-144/` (`risk-scenarios.v1.json`, `PROVENANCE.md`), `.gitattributes` | `fixtureIsTheUnchangedFileFromTheSourceCommit`, `packageIsStillPendingReviewAndNoCaseIsVerified`, `eachCaseCitesTheKubShaRecordedInTheDatasetCommit` |
| 12 | SCRUM-144 teyitleri (18 Aralık 2026, paket sahibi Hatice Kübra Pay ve bağımsız inceleyen Aycan Kurt; SCRUM-134 geliştiricisine iletildi). (a) TC-03 için bugünkü veriyle beklenen API davranışı `INCOMPLETE` ve `noMatch` yok; uyarlama bağımsız inceleyen tarafından onaylandı. (b) D-01 ve SCRUM-143 kapsamındaki belge tarihi sorunları üç vakanın alerji değerlendirme sonucunu etkilemez; SCRUM-134 yanıtı belge tarihini içermez ve testler tarihi doğrulamaz. Yeni fikstür sürümü yayımlanmadı; paketin kaynak repodaki resmî durumu (`PENDING_REVIEW`) değiştirilmedi. Teyitlerin yazılı kaydı SCRUM-144'te henüz yok. | Kod değişikliği yok; TC-03 testi yeniden adlandırıldı ve uyarlama `PROVENANCE.md`'ye yazıldı. | `tc03AgreedApiAdaptationIsIncompleteWithoutNoMatch`, `packageIsStillPendingReviewAndNoCaseIsVerified` |
| 13 | PR #19 review geri bildirimi (Aycan Kurt, 18 Aralık 2026): güncel KÜB bulunamadığında bilinen uyarı korunur, sonuç `INCOMPLETE` olur ve uyarı kaynakla doğrulanmış gibi gösterilmez. Uyarıya iki zorunlu alan eklendi: `sourceStatus` (`CURRENT_KUB` / `CURRENT_KUB_NOT_FOUND`) ve duruma göre sabit Türkçe `message`. `CURRENT_KUB_NOT_FOUND` metni güncel KÜB kaynağının bulunamadığını ve eşleşmenin kaynakla doğrulanmadığını söyler. Response türü, `source` ile `sourceStatus`/`message` uyuşmayan bir uyarıyı ve `COMPONENT_SOURCE_MISSING` kodu olmadan kaynaksız uyarı taşıyan bir sonucu oluşturmaz. `componentVerification` yalnızca incelenmiş etken madde alanını gösterir, kaynak doğrulamasını göstermez. Kurallar, görünürlük ve güvenlik değişmedi. | `ActiveAllergyAssessmentResponse` (`SourceStatus`, `Warning.of`), `ActiveAllergyRules.warning`, OpenAPI `AssessmentWarning` | `sourceStatusAndWordingFollowTheSource`, `unsourcedWarningIsOnlyInAnIncompleteResultThatReportsTheMissingSource`, `missingCurrentKubKeepsTheWarningSaysSoAndIsIncomplete`, `missingCurrentKubKeepsTheWarningAndSaysTheMatchIsNotSourceConfirmed`, `supersededKubKeepsTheWarningButMarksItNotSourceConfirmed` |

Kararlar 1, 4 ve 5'teki istemci davranışı SCRUM-139 kapsamındadır ve bu repoda doğrulanamaz. Karar 7 bir uygulama yorumudur; Jira'daki kabul kriteri metni değiştirilmedi. Ekibin bunu Jira'da da kaydetmesi önerilir.

## Kapsam dışı

- **Değerlendirme alanları:** Yardımcı madde alerjileri, ilaç etkileşimleri, eşdeğer ürünler, doz ve sınıf içi çapraz reaksiyon. Her yanıt bunları `checkedScope.notChecked` içinde listeler.
- **Moiety eşleştirmesi:** Tuz ve ana molekül eşdeğerliğinden uyarı üretilmez.
- **AI ve kayıt:** AI veya serbest metin değerlendirmesi yapılmaz. Değerlendirme sonucu kaydedilmez ve denetim kaydı tutulmaz.
- **İlişkili işler:** SCRUM-139 (arayüz), SCRUM-128 (staging dağıtımı) ve SCRUM-145 (bu işin bağımsız testi; Jira'da SCRUM-134 onu bloklar) bu işin parçası değil. Staging dağıtımı yapılmadı.

## Bağımlılıklar ve açık işler

| Konu | Durum | Tamamlanması için |
| --- | --- | --- |
| **SCRUM-144 (P-38b) referans vakaları** | Paket `pharmassist-yu/pharmassist-data`, `fixtures/scrum-144/` (`risk-scenarios.v1.json`, `expected-results.md`, `review-record.md`), PR #11, merge commit `c37a1ec`, 15 Aralık 2026. Bağımsız inceleyen üç beklenen sonucu kapsam içinde doğru buldu (PR #11 `APPROVED`). Paket ve vakalar kaynak repoda `PENDING_REVIEW`/`READY_FOR_REVIEW`, D-01 (TC-02 belge tarihi) açık, Jira İNCELEMEDE. TC-03 uyarlaması ve D-01'in etkisizliği 18 Aralık 2026'da teyit edildi (karar 12); yeni fikstür sürümü yayımlanmadı. | SCRUM-134'ü engellemez. Önerilen takip: teyitlerin SCRUM-144'e (Jira yorumu veya `review-record.md`) yazılı olarak eklenmesi; paketin resmî durumu ve D-01 SCRUM-144/SCRUM-143 sahiplerinindir. |
| Bilgilendirme notu metni | Taslak `draft-1`, `approved=false` | Ekip onaylı metni `AssessmentNotice.CURRENT` içine yazılır ve `approved=true` olur. |
| Boş moiety alanının anlamı | Yerel aktarım veritabanında (aşağıdaki not) 18 etken maddenin hepsinde moiety boş. Alerji listesi `PRESENT` olan hastada tüm çiftler tam eşleşme değilse sonuç `INCOMPLETE` olur. | Veri kuralı veya ayrı bir alan (ekip kararı). |
| Katalog doğrulaması | Yerel aktarım veritabanında 20 ürün `DRAFT`/`UNVERIFIED` ve hiç `validation_record` yok; belgelenmiş SCRUM-111 inceleme betiği (`scripts/scrum-119-reviews.sql`) orada uygulanmadı. Bu veriyle bütün sonuçlar şimdilik `NOT_ASSESSED`; betik uygulanınca en fazla `INCOMPLETE` (kayıtlar `DRAFT` kalır). | Kayıt düzeyinde inceleme (`record`) ve moiety verisi. |
| SCRUM-133 profil altyapısı | SCRUM-133 PR #17, merge commit `8bb1642` ile 17 Aralık 2026'da main'e merge edildi. SCRUM-134 dalı bu commit'i içeriyor. `c7f0894` dahil SCRUM-133 commit'leri `origin/main` içinde (18 Aralık 2026 00:04'teki son fetch'e göre). | Açık kod bağımlılığı yok. PR #18 (SCRUM-133 kabul düzeltmeleri) 17 Aralık 2026'da SCRUM-133 dalına merge edildi (`c7f0894`) ve PR #17 ile main'e girdi; GitHub'daki main 18 Aralık'ta hâlâ `8bb1642`. |
| SCRUM-139 | API sözleşmesi kararları kesinleşti (yukarıda, kararlar 1–6). Arayüzün bunlara uyduğu bu repoda doğrulanamaz. | Arayüz implementasyonunda uygulanması ve doğrulanması. |

### SCRUM-144 vaka paketi: durum, eşleme ve entegrasyon

**Kaynak (18 Aralık 2026'da okundu):** `pharmassist-yu/pharmassist-data` PR #11 (`feature/SCRUM-144-verified-risk-scenarios`, merge commit `c37a1ec`, commit'ler `3dffce4` ve `866ded2`). Fikstür sürümü `1.0.0`, veri seti `scrum-119` (`d96cc47`). Paket `review_status: PENDING_REVIEW`; vakaların `case_status` değeri `READY_FOR_REVIEW`, hiçbiri `VERIFIED` değil. Bağımsız inceleyen (Aycan Kurt, 15 Aralık 2026) üç beklenen sonucu kapsam içinde doğru buldu ve SHA-256 değerlerini doğruladı; belge onay tarihleri doğrulanamadı ve D-01 açık. Paket, alanların "mantıksal beklenti" olduğunu ve API sözleşmesine uyarlanacağını belirtir.

**SCRUM-134 API'sine eşleme** (test-only görünürlük ön koşuluyla, karar 10; kayıt `DRAFT`, moiety alanları veri setinde boş). Sonuçlar `ActiveAllergyReferenceCasesTest` ile doğrulandı:

| Vaka | Paket beklentisi | Mevcut kurallarla sonuç | Uyum |
| --- | --- | --- | --- |
| TC-01 TRAVAZOL, alerji diflukortolon valerat | `MATCH`, uyarı, risk türü ve kaynak; kullanılamayan kontroller uyarıyı bastırmaz | `INCOMPLETE`; diflukortolon valerat bileşeninde `ACTIVE_INGREDIENT_ALLERGY` uyarısı ve KÜB kaynağı; `PRODUCT_RECORD_NOT_VERIFIED`, `MOIETY_MAPPING_MISSING` | Uyumlu |
| TC-02 AUGMENTİN, alerji geçmişi bilinmiyor | `INSUFFICIENT_DATA`; alerji kontrolü yapılamadı | `INCOMPLETE`; uyarı yok, `noMatch` yok; `ALLERGY_LIST_NOT_RECORDED` | Uyumlu |
| TC-03 PAROL, alerji amoksisilin | `NO_MATCH`; kapsam içinde doğrudan eşleşme yok bilgisi | `INCOMPLETE`; `noMatch` yok; `MOIETY_MAPPING_MISSING` (boş moiety bilinmiyor sayılır, kural 6) ve `PRODUCT_RECORD_NOT_VERIFIED` (`noMatch` yalnızca `COMPLETE` sonuçta, kural 8) | **Kabul edilmiş uyarlama** (kararlar 9 ve 12): backend güvenli sonucu korur; paket sahibi ve bağımsız inceleyen onayladı |

**Diğer farklar:**
- **Görünürlük (önceki tespit düzeltildi):** Örnek JSON dosyaları inceleme kaydı taşımaz. Ancak SCRUM-111 kapsamında belgelenmiş bir inceleme betiği var: `scripts/scrum-119-reviews.sql`, aktarılmış 20 örneğin (S01, S07, S18 dahil) her biri için `product_name`, `active_ingredients`, `pharmaceutical_form`, `routes` alanlarını kapsayan bir `APPROVED` kayıt ekler (bkz. `docs/scrum-111-acceptance.md`). Bu betik uygulanmış bir veritabanında üç ürün de `DRAFT` yoluyla görünür olur. Bu makinedeki yerel aktarım veritabanında betik uygulanmamıştır, dolayısıyla orada üç ürün de `NOT_ASSESSED / PRODUCT_NOT_AVAILABLE` verir. Test, gerçek incelemeyi kopyalamaz; açıkça test-only bir ön koşul kullanır (karar 10).
- **Kontrol edilmeyenler:** Paketteki `PREGNANCY_LACTATION` ve `CONTRAINDICATIONS`, `checkedScope.notChecked` listesinde yok (liste: excipient, etkileşim, eşdeğer, doz, çapraz reaksiyon).
- **Mesajlar:** Paketteki önerilen Türkçe mesajlar, taslak `notice` metniyle aynı değil; mesaj metni testte sabitlenmez.

**Entegrasyon (kararlar 9–11 ile yapıldı):**

1. **Konum:** `src/test/resources/scrum-144/risk-scenarios.v1.json` (değiştirilmemiş kopya) ve `PROVENANCE.md` (repo, PR, merge commit `c37a1ec4b0c263dd0eddac913aedf4dcba556063`, blob `91fc314`, SHA-256 `7222d3db…`). Ayrı sınıf `ActiveAllergyReferenceCasesTest` (`@IsolatedDatabaseTest`, geri alınan transaction).
2. **Kaynak doğrulaması:** Test dosyanın SHA-256 değerini ve Git blob kimliğini, veri seti commit'ini (`d96cc47`) ve her vakanın `dataset_recorded_sha256` değerini sabitler. Bu son değerler, `samples/scrum-119/S18|S07|S01.json` dosyalarının veri seti commit'indeki KÜB SHA-256 değerleriyle karşılaştırıldı (dosyaların blob kimlikleri GitHub'la eşleşti). Örnek dosyalar ve ham TİTCK belgeleri repoya alınmadı.
3. **Veri:** Ürün adı, etken maddeler, durumlar ve KÜB kaynağı (başlık, URL, tarih, SHA-256) paketten okunur. Moiety alanları veri setindeki gibi boş bırakılır. Hasta profilleri sentetiktir: TC-01'de diflukortolon valerat, TC-03'te amoksisilin aktif alerji olarak kaydedilir; TC-02'de liste hiç kaydedilmez (geçmiş bilinmiyor).
4. **Görünürlük:** Her vaka önce inceleme kaydı olmadan `NOT_ASSESSED / PRODUCT_NOT_AVAILABLE` sonucunu doğrular; ardından test-only kaydı ekler (karar 10).
5. **Beklenen sonuçlar:** `assessmentStatus`, uyarı bileşeni, adı, doğrulama durumu ve kaynağı, `unavailableChecks` kodları ve çiftleri, `allergyListStatus`, `noMatch` yokluğu ve `notice` varlığı doğrulanır. Not metni taslak olduğu için (`approved=false`) vaka beklentisi olarak sabitlenmez; paketteki önerilen mesajlar da sabitlenmez.
6. **İnceleme durumu:** `review_status: PENDING_REVIEW` ve vakaların `READY_FOR_REVIEW` durumu testte sabitlenir. Paket yeniden incelenip yeni sürüm çıktığında dosya bilinçli olarak güncellenmeli; vakalar o zamana kadar doğrulanmış referans sayılmaz.
7. **Otomasyon:** Sınıf `mvnw clean verify` kapsamında çalışır; CI her PR'da ve main'e her push'ta çalıştırır.
8. **TC-03 uyarlaması:** SCRUM-144 sahibine bildirildi ve kabul edildi (karar 12). Fikstür 1.0.0 değişmedi; `NO_MATCH` mantıksal beklentisi moiety verisi ve kayıt doğrulaması tamamlandığında karşılanabilir. Yeni bir fikstür sürümü yayımlanırsa dosya ve sabitlenen değerler güncellenir, uyarlama yeniden kontrol edilir.

**Yerel aktarım veritabanı:** Yukarıdaki 18 etken madde ve 20 ürün sayıları, SCRUM-133 veri aktarımı için bu makinede kurulan ayrı, yerel MySQL 8.4 veritabanından (port 3310) okundu. Bu veritabanı test fikstürü değildir; testler `scripts/ci/mysql-test-fixture.sh` ile her koşuda yeniden kurulan tek kullanımlık veritabanında sentetik verilerle çalışır. Paylaşımlı, staging veya production veritabanı da değildir. Sayılar bu yerel veritabanının o anki durumunu yansıtır.

## Yerel doğrulama sonucu (18 Aralık 2026)

- **Tam doğrulama:** `scripts/ci/mysql-test-fixture.sh` ile tek kullanımlık, TLS'li MySQL 8.4 fikstüründe `mvnw clean verify` çalıştı: 70 test sınıfı, 1.332 test, 0 başarısızlık, 0 hata, 0 atlanan; `BUILD SUCCESS`. Fikstür koşudan sonra kaldırıldı. Bu sonuç bu dokümandaki son değişikliklerden sonra alındı; GitHub CI bu dalda henüz çalışmadı.
- **SCRUM-134 testleri** (sayılar test sayısıdır):

  | Test sınıfı | Test |
  | --- | --- |
  | `ActiveAllergyRulesTest` | 26 |
  | `ActiveAllergyAssessmentRequestTest` | 26 |
  | `ActiveAllergyAssessmentResponseTest` | 14 |
  | `ActiveAllergyAssessmentServiceTest` | 8 |
  | `ActiveAllergyAssessmentHttpTest` | 31 |
  | `ActiveAllergyAssessmentOpenApiContractTest` | 4 |
  | `ActiveAllergyAssessmentIntegrationTest` | 12 |
  | `ProfileAllergyReaderIntegrationTest` | 4 |
  | `ProfileAllergyReaderTest` | 1 |
  | `AuthenticationFlowTest` içindeki uçtan uca SCRUM-134 testi | 1 |
  | `ActiveAllergyReferenceCasesTest` (SCRUM-144 vakaları, `PENDING_REVIEW`) | 6 |
  | **Toplam** | **133** |

- **OpenAPI:** `openapi-spec-validator` 0.7.1 ile 3.1 doğrulaması yapıldı. `profile-api.yaml` 19 yol, 0 hata; `authentication-api.yaml` 7 yol, 0 hata.
- **Güncellenen testler:** `ProfileControllerHttpTest` ve `ProfileOpenApiContractTest` yeni yol için güncellendi. Yol sayısı 18'den 19'a çıktı; `ProfileController` işlem matrisi aynı 27 işlemi kapsamaya devam ediyor. Yeni işlem aynı erişim kontrollerini `ActiveAllergyAssessmentHttpTest` içinde ayrıca geçiyor. `AuthenticationFlowTest`'e gerçek oturum, TCKN kapısı, şifreli profil ve katalogla native ve web transport üzerinden çalışan bir uçtan uca test eklendi. `ActiveAllergyAssessmentHttpTest`'e CSRF'siz PATCH/DELETE assertion'ları ile 403, 413 ve kapı seviyesindeki 503 (`AUTH_UNAVAILABLE`) yanıtlarında `notice` yokluğu assertion'ları eklendi. Hiçbir assertion gevşetilmedi.
