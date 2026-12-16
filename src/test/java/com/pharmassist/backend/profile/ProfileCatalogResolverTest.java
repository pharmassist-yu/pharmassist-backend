package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileRecords.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import com.pharmassist.backend.auth.TcknRegistrationStatus;
import com.pharmassist.backend.medication.ActiveIngredientCatalog;
import com.pharmassist.backend.medication.ConditionCatalog;
import com.pharmassist.backend.medication.ConditionCatalog.Category;
import com.pharmassist.backend.medication.ExcipientCatalog;

/** Synthetic contract and transaction tests. No imported data or WHO service. */
class ProfileCatalogResolverTest {
	private final ActiveIngredientCatalog active = mock(ActiveIngredientCatalog.class);
	private final StaticListableBeanFactory beans = new StaticListableBeanFactory();

	private record LegacyCondition(long catalogId) {}

	@Test
	void legacyEncryptedIdsRemainReadableWithoutGuessingTheIcdVersion() {
		var crypto = ProfileEncryptionServiceTest.encryption(new ProfileEncryptionServiceTest.TestKeys());
		var binding = new ProfileEncryptionService.Binding(8, "ENTRY/CONDITION", UUID.randomUUID(), 1);
		byte[] old = crypto.seal(binding, new LegacyCondition(7));
		assertThat(crypto.open(binding, old, Condition.class)).isEqualTo(new Condition(7, null, null));
	}

	private ProfileCatalogResolver resolver() {
		return new ProfileCatalogResolver(beans.getBeanProvider(ConditionCatalog.class),
				beans.getBeanProvider(ExcipientCatalog.class), active);
	}

	@AfterEach
	void clear() { SecurityContextHolder.clearContext(); }

	@Test
	void resolvesRequestedReleaseAndPreservesTheEncryptedCoding() {
		beans.addBean("catalog", (ConditionCatalog) (id, release, language) -> {
			assertThat(release).isEqualTo("2026-01");
			assertThat(language).isEqualTo("tr");
			return Optional.of(new Category(id, ConditionCatalog.MMS, release, language, "1A00", "category", true, true, true));
		});
		var reference = resolver().resolve(Kind.CONDITION, 41);
		assertThat(reference).isEqualTo(new Condition(41, "2026-01", "1A00"));
		var crypto = ProfileEncryptionServiceTest.encryption(new ProfileEncryptionServiceTest.TestKeys());
		var binding = new ProfileEncryptionService.Binding(8, "ENTRY/CONDITION", UUID.randomUUID(), 1);
		assertThat(crypto.open(binding, crypto.seal(binding, reference), Condition.class)).isEqualTo(reference);
		assertThat(reference.toString()).doesNotContain("1A00");
	}

	@ParameterizedTest
	@CsvSource({
			"2025-01,tr,1A00,category,true,true,true",
			"2026-01,en,1A00,category,true,true,true",
			"2026-01,tr,X123,category,true,true,true",
			"2026-01,tr,1A00&X123,category,true,true,true",
			"2026-01,tr,1A00,block,true,true,true",
			"2026-01,tr,1A00,chapter,true,true,true",
			"2026-01,tr,1A00,category,false,true,true",
			"2026-01,tr,1A00,category,true,false,true",
			"2026-01,tr,1A00,category,true,true,false"
	})
	void rejectsIneligibleCoding(String release, String language, String code, String kind,
			boolean stem, boolean published, boolean selectable) {
		beans.addBean("catalog", (ConditionCatalog) (id, r, l) -> Optional.of(
				new Category(id, ConditionCatalog.MMS, release, language, code, kind, stem, published, selectable)));
		assertThatThrownBy(() -> resolver().resolve(Kind.CONDITION, 41)).hasMessage("INVALID_REFERENCE");
	}

	@Test
	void neverConvertsIcd10OrSubstitutesAnotherId() {
		var old = new Category(41, "ICD-10", "2026-01", "tr", "A00", "category", true, true, true);
		var other = new Category(42, ConditionCatalog.MMS, "2026-01", "tr", "1A00", "category", true, true, true);
		assertThat(old.allowsSelection(41)).isFalse();
		assertThat(other.allowsSelection(41)).isFalse();
	}

	@Test
	void missingProvidersDifferFromUnknownReferences() {
		assertThatThrownBy(() -> resolver().resolve(Kind.CONDITION, 1)).hasMessage("CATALOG_UNAVAILABLE");
		assertThatThrownBy(() -> resolver().resolve(Kind.EXCIPIENT, 1)).hasMessage("CATALOG_UNAVAILABLE");
		beans.addBean("conditions", (ConditionCatalog) (id, r, l) -> Optional.empty());
		beans.addBean("excipients", (ExcipientCatalog) id -> false);
		for (Kind kind : new Kind[]{Kind.CONDITION, Kind.ACTIVE, Kind.EXCIPIENT}) {
			assertThatThrownBy(() -> resolver().resolve(kind, 1)).hasMessage("INVALID_REFERENCE");
		}
	}

	@Test
	void whoTitleIsStoredAndOldPayloadsWithoutTitleStayReadable() {
		beans.addBean("catalog", (ConditionCatalog) (id, release, language) -> Optional.of(new Category(id,
				ConditionCatalog.MMS, release, language, "ZZ00", "category", true, true, true, "Sentetik")));
		var reference = resolver().resolve(Kind.CONDITION, 41);
		assertThat(reference).isEqualTo(new Condition(41, "2026-01", "ZZ00", "Sentetik"));
		var crypto = ProfileEncryptionServiceTest.encryption(new ProfileEncryptionServiceTest.TestKeys());
		var binding = new ProfileEncryptionService.Binding(8, "ENTRY/CONDITION", UUID.randomUUID(), 1);
		record Untitled(long catalogId, String release, String code) {}
		assertThat(crypto.open(binding, crypto.seal(binding, new Untitled(41, "2026-01", "ZZ00")), Condition.class))
				.isEqualTo(new Condition(41, "2026-01", "ZZ00"));
	}

	@Test
	void optionListsValidateQueriesAndMapOutagesToUnavailable() {
		assertThatThrownBy(() -> resolver().conditions("ağrı")).hasMessage("CATALOG_UNAVAILABLE");
		assertThatThrownBy(() -> resolver().excipients()).hasMessage("CATALOG_UNAVAILABLE");
		var seen = new java.util.ArrayList<String>();
		beans.addBean("conditions", new ConditionCatalog() {
			public Optional<Category> find(long id, String release, String language) { throw new IllegalStateException("down"); }
			public java.util.List<Option> search(String query) {
				seen.add(query);
				return java.util.List.of(new Option(5, "ZZ05", "Beş"));
			}
		});
		beans.addBean("excipients", (ExcipientCatalog) id -> { throw new org.springframework.dao.QueryTimeoutException("down"); });
		for (String invalid : new String[]{null, "", " a ", "x".repeat(101), "a\u0000b"}) {
			assertThatThrownBy(() -> resolver().conditions(invalid)).isInstanceOf(ProfileInputException.class);
		}
		assertThat(resolver().conditions("  Baş  ")).extracting(ConditionCatalog.Option::conditionId).containsExactly(5L);
		assertThat(seen).containsExactly("Baş");
		assertThatThrownBy(() -> resolver().resolve(Kind.CONDITION, 5)).hasMessage("CATALOG_UNAVAILABLE");
		assertThatThrownBy(() -> resolver().resolve(Kind.EXCIPIENT, 5)).hasMessage("CATALOG_UNAVAILABLE");
		assertThatThrownBy(() -> resolver().excipients()).hasMessage("CATALOG_UNAVAILABLE");
	}

	@Test
	void excipientSearchFiltersTheDictionaryWithTurkishCaseFolding() {
		beans.addBean("excipients", new ExcipientCatalog() {
			public boolean isSelectable(long id) { return true; }
			public java.util.List<Option> options() {
				return java.util.List.of(new Option(1, "İzomalt"), new Option(2, "Laktoz monohidrat"), new Option(3, "Mısır nişastası"));
			}
		});
		assertThat(resolver().excipients(" izo ")).extracting(ExcipientCatalog.Option::excipientId).containsExactly(1L);
		assertThat(resolver().excipients("LAKTOZ")).extracting(ExcipientCatalog.Option::excipientId).containsExactly(2L);
		assertThat(resolver().excipients("MISIR")).extracting(ExcipientCatalog.Option::excipientId).containsExactly(3L);
		assertThat(resolver().excipients("zz")).isEmpty();
		for (String invalid : new String[]{null, "a", "x".repeat(101), "a\u0000b"}) {
			assertThatThrownBy(() -> resolver().excipients(invalid)).isInstanceOf(ProfileInputException.class);
		}
	}

	@Test
	void ingredientNamespacesAreIndependentEvenWhenIdsCoincide() {
		when(active.contains(9)).thenReturn(true);
		beans.addBean("excipients", (ExcipientCatalog) id -> id == 9);
		assertThat(resolver().resolve(Kind.EXCIPIENT, 9)).isEqualTo(new ExcipientAllergy(9));
		verifyNoInteractions(active);
		assertThat(resolver().resolve(Kind.ACTIVE, 9)).isEqualTo(new ActiveAllergy(9));
	}

	@Test
	void noLookupBeforeAuthorizationOrStaleWriteCheckAndNoWriteOnRejection() {
		var jdbc = mock(JdbcTemplate.class);
		var manager = mock(PlatformTransactionManager.class);
		var tx = mock(TransactionStatus.class);
		when(manager.getTransaction(any())).thenReturn(tx);
		beans.addBean("registration", (TcknRegistrationStatus) id -> id == 17);
		var repo = new ProfileRepository(jdbc, ProfileEncryptionServiceTest.encryption(new ProfileEncryptionServiceTest.TestKeys()),
				beans.getBeanProvider(TcknRegistrationStatus.class), manager, resolver());
		ProfileRepositoryTest.login(18, "ROLE_PATIENT");
		assertThatThrownBy(() -> repo.add(0, new ActiveAllergy(4))).hasMessage("DENIED");
		ProfileRepositoryTest.login(17, "ROLE_PATIENT");
		assertThatThrownBy(() -> repo.add(2, new ActiveAllergy(4))).hasMessage("CONFLICT");
		verifyNoInteractions(active);
		assertThatThrownBy(() -> repo.add(0, new ActiveAllergy(4))).hasMessage("INVALID_REFERENCE");
		verify(manager, times(2)).rollback(tx);
		verify(manager, never()).commit(any());
		verify(jdbc, never()).update(anyString(), any(org.springframework.jdbc.core.PreparedStatementSetter.class));
	}
}
