package com.querysentinel.team;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.querysentinel.common.ApiException;
import org.junit.jupiter.api.Test;

class SecretBoxTests {

	private static final String KEY = "0123456789abcdef0123456789abcdef";

	private final SecretBox box = new SecretBox(KEY);

	@Test
	void opensOnlyWithTheSameKeyAndPlace() {
		String sealed = box.seal("비밀 pw'\"", "team:2:target");

		assertThat(sealed).doesNotContain("pw").isNotEqualTo(box.seal("비밀 pw'\"", "team:2:target"));
		assertThat(new SecretBox(KEY).open(sealed, "team:2:target")).isEqualTo("비밀 pw'\"");
		assertThatThrownBy(() -> box.open(sealed, "team:3:target")).isInstanceOf(ApiException.class);
		assertThatThrownBy(() -> new SecretBox(KEY + "x").open(sealed, "team:2:target")).isInstanceOf(ApiException.class);
		assertThatThrownBy(() -> new SecretBox("").open(sealed, "team:2:target")).isInstanceOf(ApiException.class);
	}

	@Test
	void refusesToStoreWithoutAKeyAndToStartWithAWeakOne() {
		assertThatThrownBy(() -> new SecretBox("").seal("pw", "x")).isInstanceOf(ApiException.class)
			.hasMessageContaining("QS_SECRET_KEY");
		assertThatThrownBy(() -> new SecretBox("short")).isInstanceOf(IllegalStateException.class);
	}

}
