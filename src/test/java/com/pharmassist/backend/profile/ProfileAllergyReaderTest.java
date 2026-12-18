package com.pharmassist.backend.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** SCRUM-134 approved logging for the profile read: the exception class name only. Values are synthetic. */
@ExtendWith(OutputCaptureExtension.class)
class ProfileAllergyReaderTest {

	@Test
	void unavailableListLogsOnlyTheExceptionClassName(CapturedOutput output) {
		ProfileRepository repository = mock(ProfileRepository.class);
		when(repository.list(ProfileRecords.Kind.ACTIVE))
				.thenThrow(new IllegalStateException("account 640064 tckn 10000000146 allergy 919191 secret-host"));
		assertThatThrownBy(() -> new ProfileAllergyReader(repository).activeIngredientAllergies())
				.isInstanceOf(ProfileAllergyReader.Unavailable.class).hasNoCause();
		assertThat(output.getAll()).contains("Active allergy list unavailable: IllegalStateException")
				.doesNotContain("640064").doesNotContain("10000000146").doesNotContain("919191")
				.doesNotContain("secret-host");
	}
}
