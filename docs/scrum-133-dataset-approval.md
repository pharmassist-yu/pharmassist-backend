# SCRUM-133 yardımcı madde veri seti onay kaydı

Bu dosya, SCRUM-133 yardımcı madde veri setinin onaylarını denetlenebilir biçimde kaydetmek içindir. Ham TİTCK belgeleri, inceleme CSV'leri ve paket ZIP'i yeniden dağıtım izni doğrulanmadığı için Git'e eklenmez. Bu dosya yalnız özetleri, sayıları ve kararları taşır.

## Onaylanan veri seti

| Alan | Değer |
| --- | --- |
| İçe aktarma CSV'si SHA-256 | `9654855877ff522890388189f589fdd6b654b449fc9cd40d1b15051cefac97a5` |
| Paket | `pharmassist-scrum119-scrum133-yerel-veri.zip`, SHA-256 `f513f13d…396ae`; `SHA256SUMS.txt` 32/32 eşleşti |
| İnceleme satırı | 175 (173 APPROVED, 2 REJECTED, 0 PENDING_REVIEW) |
| İçe aktarma satırı | 173 (171 APPROVED, 2 REJECTED) |
| Yardımcı madde / KÜB bağlantısı | 99 / 171 |
| Kaynak belge | 20 SMPC_KUB + 20 PIL_KT; 40 URL ve SHA-256, ürün JSON'ları ve indirilen resmî PDF'lerle eşleşti |
| Reddedilen kayıtlar | S03 etanol (işlem çözücüsü), S17 "Kapsül yapısındaki yardımcı maddeler:" (başlık satırı) |
| İçe aktarmada dışarıda kalan | S11 türü belirtilmeyen şeker; S17'de yinelenen titanyum dioksit tek bağlantıya indirildi |

## Ekip tarafından tanımlanan üst maddeler

CSV'de `parent_standard_name` olarak geçen ve dosyada tanımlanmayan 10 üst madde katalogda ayrıca oluşturulur. Standart adlar CSV'den gelir. Türkçe adlar KÜB 6.1 metnindeki alt madde ifadesinden alınmıştır.

| Standart ad | Türkçe ad | Kaynak durumu |
| --- | --- | --- |
| Acetic acid | Asetik asit | KÜB: "Glasiyel asetik asit" |
| Agar | Agar | KÜB: "Agar BPC 54 PDR" |
| Gelatin | Jelatin | KÜB: "Jelatin (sığır jelatini)" |
| Hard fat | Sert yağ | **Kaynakta yok.** Ekip tarafından İngilizce standart adın Türkçe karşılığı olarak tanımlandı. KÜB'de yalnız "massupol 15" geçer. Kaynakta doğrulanmış ifade değildir. |
| Kaolin | Kaolin | KÜB: "Kaolin (Sterilize hafif)" |
| Lactose monohydrate | Laktoz monohidrat | KÜB: "Laktoz monohidrat (sığır sütü)" |
| Macrogol | Makrogol | KÜB: "Makrogol 4000", "Makrogol 6000" |
| Polysorbate | Polisorbat | KÜB: "Polisorbat" |
| Sodium starch glycolate | Sodyum nişasta glikolat | KÜB: "Sodyum nişasta glikolat tip A" |
| Sorbitol | Sorbitol | KÜB: "Sorbitol çözeltisi (%70 non-kristalize)" |

Üst maddeler için `excipient_source` satırı yazılmaz. KÜB'lerde üst ad olarak geçmezler.

## Onay durumu

Paketteki 173 `APPROVED` kararının `final_reviewer` alanı "Otomatik belge doğrulaması", kapsamı `DOCUMENT_VERIFICATION_ONLY`. Bu, belge eşleşmesinin otomatik doğrulamasıdır; farmasötik veya ekip onayı yerine geçmez.

17 Aralık 2026'da atanan geliştirici, gerekli farmasötik ve ekip onaylarının verildiğini bildirdi. Onaylayan kişilerin adları, rolleri, tarihleri ve onay kayıtları bu depoda yoktur. Aşağıdaki tablo onaylayanlar tarafından doldurulur; boş satır, o onayın bu depoda kanıtlanmadığı anlamına gelir.

| Onay | Onaylayan (ad, rol) | Tarih | Kapsam (CSV SHA-256) | Kanıt bağlantısı |
| --- | --- | --- | --- | --- |
| Farmasötik inceleme (99 madde, 171 bağlantı, 2 ret) | | | | |
| "Sert yağ" Türkçe karşılığı | | | | |
| Ekip / ürün sahibi kabulü | | | | |
| TİTCK yeniden dağıtım izni | | | | |

Hedef ortama aktarım bu tablo doldurulmadan yapılmaz. CSV değişirse yeni SHA-256 ile yeni onay gerekir.
