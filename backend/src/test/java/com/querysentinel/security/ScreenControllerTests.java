package com.querysentinel.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ScreenControllerTests {

	@Test
	void everyScreenOpensByItsAddress() throws Exception {
		MockMvc mvc = MockMvcBuilders.standaloneSetup(new ScreenController()).build();
		List<String> screens = Pattern.compile("<Route path=\"(/\\w[^\"]*)\"")
			.matcher(Files.readString(Path.of("../frontend/src/App.jsx")))
			.results()
			.map(route -> route.group(1).replace(":id", "1"))
			.toList();
		assertThat(screens).contains("/diagnose", "/diagnose/1", "/queries/import");
		for (String screen : screens) {
			mvc.perform(get(screen)).andExpect(forwardedUrl("/index.html"));
		}
	}

}
