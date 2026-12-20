package com.pharmassist.backend.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import com.pharmassist.backend.auth.AuthSecurityTestSupport;
import com.pharmassist.backend.auth.TcknRegistrationStatus;
import com.pharmassist.backend.medication.ActiveIngredientCatalog;
import com.pharmassist.backend.medication.ConditionCatalog;
import com.pharmassist.backend.medication.ExcipientCatalog;
import com.pharmassist.backend.medication.ProfileMedicationCatalog;

/**
 * FR-1.3 and FR-1.4 without catalog adapters, as in an environment without WHO ICD-API credentials:
 * the real resolver and controller answer the documented 503 body. No network and no database.
 */
@WebMvcTest(ProfileController.class)
@Import({AuthSecurityTestSupport.class, ProfileConfiguration.class, ProfileReadService.class,
		ProfileDemographicsService.class, ProfileListService.class, ProfileMedicationService.class,
		ProfileRepository.class, ProfileEncryptionService.class, ProfileEncryptionServiceTest.TestKeys.class,
		ProfileCatalogResolver.class})
class ProfileCatalogUnavailableHttpTest {
	private static final String BASE = "/api/v1/profile";
	@Autowired MockMvc mvc;
	@Autowired ApplicationContext context;
	@Autowired TcknRegistrationStatus registration;
	@MockitoBean JdbcTemplate jdbc;
	@MockitoBean PlatformTransactionManager transactions;
	@MockitoBean ActiveIngredientCatalog ingredients;
	@MockitoBean ProfileMedicationCatalog products;
	private MockHttpSession patient;

	@BeforeEach
	void setup() {
		reset(registration);
		patient = AuthSecurityTestSupport.patient(context, 10);
		when(registration.isRegistered(10)).thenReturn(true);
		when(transactions.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
		when(jdbc.update(anyString(), any(PreparedStatementSetter.class))).thenReturn(1);
	}

	private MockHttpServletRequestBuilder write(MockHttpServletRequestBuilder builder, String body) {
		return builder.session(patient).with(csrf().asHeader()).contentType("application/json").content(body)
				.header("If-Match", "\"0\"");
	}

	private static void assertUnavailable(ResultActions result) throws Exception {
		result.andExpect(status().isServiceUnavailable())
				.andExpect(header().string("Cache-Control", containsString("no-store")))
				.andExpect(jsonPath("$.code").value(ProfileError.PROFILE_UNAVAILABLE.name()))
				.andExpect(jsonPath("$.message").value(ProfileError.PROFILE_UNAVAILABLE.message))
				.andExpect(jsonPath("$.field").isEmpty())
				.andExpect(content().string(not(containsString("ağrı"))));
	}

	@Test
	void noCatalogAdapterIsRegistered() {
		assertThat(context.getBeanNamesForType(ConditionCatalog.class)).isEmpty();
		assertThat(context.getBeanNamesForType(ExcipientCatalog.class)).isEmpty();
	}

	@Test
	void conditionSearchAndSelectionFailClosedWithTheDocumentedBody() throws Exception {
		assertUnavailable(mvc.perform(get(BASE + "/catalog/conditions").param("q", "ağrı").session(patient)));
		assertUnavailable(mvc.perform(write(post(BASE + "/conditions"), "{\"conditionId\":3}")));
		verify(jdbc, never()).update(contains("INSERT"), any(PreparedStatementSetter.class));
	}

	@Test
	void queryValidationStillComesFirst() throws Exception {
		mvc.perform(get(BASE + "/catalog/conditions").param("q", "a").session(patient))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
				.andExpect(jsonPath("$.field").value("q"));
	}

	@Test
	void excipientOptionsAndSelectionFailClosedWithTheDocumentedBody() throws Exception {
		assertUnavailable(mvc.perform(get(BASE + "/catalog/excipients").session(patient)));
		assertUnavailable(mvc.perform(get(BASE + "/catalog/excipients").param("q", "ağrı").session(patient)));
		assertUnavailable(mvc.perform(write(post(BASE + "/allergies/excipient"), "{\"type\":\"EXCIPIENT\",\"excipientId\":3}")));
	}

	@Test
	void activeIngredientAllergiesDoNotDependOnTheMissingCatalogs() throws Exception {
		when(ingredients.contains(3)).thenReturn(true);
		mvc.perform(write(post(BASE + "/allergies/active"), "{\"type\":\"ACTIVE\",\"activeIngredientId\":3}"))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.items[0].activeIngredientId").value(3));
	}
}
