package com.tomatolive;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "app.eval.enabled=false")
class EvalDisabledIntegrationTests {

	@Autowired
	private MockMvc mockMvc;

	@Test
	void evalActorsReturnsConsistentNotFoundWhenDisabled() throws Exception {
		mockMvc.perform(post("/api/eval/actors")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"riders":0,"restaurants":0,"customers":0,"near":{"lat":0,"lng":0},"rider_capacity":2}
								"""))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.error.code").value("not_found"))
				.andExpect(jsonPath("$.error.details").isMap())
				.andExpect(jsonPath("$.trace").doesNotExist());
	}
}
