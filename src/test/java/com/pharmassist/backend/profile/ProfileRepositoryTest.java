package com.pharmassist.backend.profile;

import static com.pharmassist.backend.profile.ProfileEncryptionServiceTest.encryption;
import static com.pharmassist.backend.profile.ProfileRecords.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import com.pharmassist.backend.auth.TcknRegistrationStatus;
import com.pharmassist.backend.profile.ProfileEncryptionServiceTest.TestKeys;

/** No datasource. Verify the transaction boundary and bound statement parameters. */
class ProfileRepositoryTest {
	private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
	private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
	private final TransactionStatus tx = mock(TransactionStatus.class);
	private final ProfileEncryptionService crypto = encryption(new TestKeys());

	static void login(long account, String role) {
		SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
				Long.toString(account), null, List.of(new SimpleGrantedAuthority(role))));
	}

	static ProfileRepository repository(JdbcTemplate jdbc, PlatformTransactionManager manager,
			ProfileEncryptionService crypto, TcknRegistrationStatus registration) {
		var factory = new StaticListableBeanFactory();
		factory.addBean("registration", registration);
		// Storage-only tests use synthetic references. No catalog integration is asserted here.
		var catalogs = mock(ProfileCatalogResolver.class);
		when(catalogs.resolve(any(), anyLong())).thenAnswer(call -> {
			long id = call.getArgument(1);
			return switch (call.getArgument(0, Kind.class)) {
				case CONDITION -> new Condition(id);
				case ACTIVE -> new ActiveAllergy(id);
				case EXCIPIENT -> new ExcipientAllergy(id);
				case MEDICATION -> throw new AssertionError();
			};
		});
		return new ProfileRepository(jdbc, crypto, factory.getBeanProvider(TcknRegistrationStatus.class), manager, catalogs);
	}

	private ProfileRepository patient() {
		login(73, "ROLE_PATIENT");
		when(manager.getTransaction(any())).thenReturn(tx);
		return repository(jdbc, manager, crypto, id -> id == 73);
	}

	@AfterEach
	void clear() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void authenticationRoleAndRegistrationAreRequiredBeforeStorage() {
		var repo = repository(jdbc, manager, crypto, id -> id == 73);
		SecurityContextHolder.clearContext();
		assertThatThrownBy(repo::demographics).hasMessage("DENIED");
		login(73, "ROLE_ADMIN");
		assertThatThrownBy(repo::demographics).hasMessage("DENIED");
		login(74, "ROLE_PATIENT");
		assertThatThrownBy(() -> repo.add(0, new Condition(5))).hasMessage("DENIED");
		verifyNoInteractions(jdbc, manager);
	}

	@Test
	void noProviderMeansNoReadEvenForAnAbsentProfile() {
		login(73, "ROLE_PATIENT");
		var repo = repository(jdbc, manager, encryption(), id -> true);
		assertThatThrownBy(repo::demographics).hasMessage("UNAVAILABLE");
		verifyNoInteractions(jdbc, manager);
	}

	@Test
	void staleListVersionRejectsWithoutWriting() {
		var repo = patient();
		assertThatThrownBy(() -> repo.add(1, new Condition(5))).hasMessage("CONFLICT");
		verify(jdbc, never()).update(anyString(), any(PreparedStatementSetter.class));
		verify(manager).rollback(tx);
	}

	@Test
	void failedEntryInsertRollsBackManifestAndSuppressesDriverDetails() {
		var repo = patient();
		when(jdbc.update(anyString(), any(PreparedStatementSetter.class))).thenReturn(1)
				.thenThrow(new org.springframework.dao.DataIntegrityViolationException("secret driver payload"));
		assertThatThrownBy(() -> repo.add(0, new Condition(97))).hasMessage("UNAVAILABLE").hasNoCause();
		verify(manager).rollback(tx);
		verify(manager, never()).commit(any());
	}

	@Test
	void staleEntryCasRollsBackManifest() throws Exception {
		var repo = patient();
		var entry = new Entry(UUID.randomUUID(), 2, new ActiveAllergy(7));
		var list = new Snapshot(Kind.ACTIVE, 3, Status.PRESENT, List.of(entry));
		returnRow("patient_profile_list_state", 3, null, crypto.seal(
				new ProfileEncryptionService.Binding(73, "LIST/ACTIVE", new UUID(0, 0), 3), list.manifest()));
		returnRow("patient_profile_entry", 2, entry.id(), crypto.seal(
				new ProfileEncryptionService.Binding(73, "ENTRY/ACTIVE", entry.id(), 2), entry.item()));
		when(jdbc.update(anyString(), any(PreparedStatementSetter.class))).thenReturn(1, 0);
		assertThatThrownBy(() -> repo.remove(Kind.ACTIVE, 3, entry.id(), 2)).hasMessage("CONFLICT");
		verify(manager).rollback(tx);
		verify(jdbc).update(startsWith("DELETE FROM patient_profile_entry"), any(PreparedStatementSetter.class));
	}

	@Test
	void authenticatedOwnerScopesEveryInsertAndOnlySealedBytesReachJdbc() throws Exception {
		var repo = patient();
		var manifest = mock(PreparedStatement.class);
		var item = mock(PreparedStatement.class);
		when(jdbc.update(anyString(), any(PreparedStatementSetter.class))).thenAnswer(call -> {
			PreparedStatementSetter setter = call.getArgument(1);
			setter.setValues(call.getArgument(0, String.class).contains("list_state") ? manifest : item);
			return 1;
		});
		Snapshot saved = repo.add(0, new Condition(817));
		assertThat(saved.status()).isEqualTo(Status.PRESENT);
		for (var statement : List.of(manifest, item)) {
			verify(statement).setLong(3, 73);
			verify(statement).setString(4, "CONDITION");
			verify(statement).setBytes(eq(2), any(byte[].class));
			verify(statement, never()).setLong(anyInt(), eq(817L));
		}
		verify(manager).commit(tx);
	}

	@Test
	void primaryRegistrationBeanCannotMaskAnAmbiguousRollout() {
		login(73, "ROLE_PATIENT");
		try (var context = new org.springframework.context.support.GenericApplicationContext()) {
			context.registerBean("first", TcknRegistrationStatus.class, () -> id -> true, bd -> bd.setPrimary(true));
			context.registerBean("second", TcknRegistrationStatus.class, () -> id -> false);
			context.refresh();
			var registrations = context.getBeanProvider(TcknRegistrationStatus.class);
			assertThat(registrations.getIfUnique().isRegistered(73)).isTrue();
			var repo = new ProfileRepository(jdbc, crypto, registrations, manager, mock(ProfileCatalogResolver.class));
			assertThatThrownBy(repo::demographics).hasMessage("DENIED");
			verifyNoInteractions(jdbc, manager);
		}
	}

	@Test
	void unavailableKeyDuringManifestWriteCannotLeaveAPartialEntry() throws Exception {
		login(73, "ROLE_PATIENT");
		when(manager.getTransaction(any())).thenReturn(tx);
		var keys = spy(new TestKeys());
		doCallRealMethod().doThrow(new java.security.GeneralSecurityException("provider detail")).when(keys).wrap(any());
		var repo = repository(jdbc, manager, encryption(keys), id -> id == 73);
		assertThatThrownBy(() -> repo.add(0, new ActiveAllergy(1))).hasMessage("UNAVAILABLE").hasNoCause();
		verify(keys, times(2)).wrap(any());
		verify(jdbc, never()).update(anyString(), any(PreparedStatementSetter.class));
		verify(manager).rollback(tx);
	}

	@Test
	void corruptPriorDemographicsCannotBeOverwritten() throws Exception {
		var repo = patient();
		returnRow("patient_health_profile", 1, null, new byte[3]);
		assertThatThrownBy(() -> repo.saveDemographics(1, new DemographicsInput.Demographics(null, null, null, null)))
				.hasMessage("CORRUPT");
		verify(jdbc, never()).update(anyString(), any(PreparedStatementSetter.class));
		verify(manager).rollback(tx);
	}

	private void returnRow(String table, long version, UUID id, byte[] bytes) throws Exception {
		var row = mock(ResultSet.class);
		if (id != null) when(row.getString(1)).thenReturn(id.toString());
		when(row.getLong(id == null ? 1 : 2)).thenReturn(version);
		when(row.getBytes(id == null ? 2 : 3)).thenReturn(bytes);
		doAnswer(call -> {
			RowMapper<?> mapper = call.getArgument(2);
			return List.of(mapper.mapRow(row, 0));
		}).when(jdbc).query(contains("FROM " + table), any(PreparedStatementSetter.class), any(RowMapper.class));
	}
}
