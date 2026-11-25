package com.example.veylora;

import com.example.veylora.Model.User;
import com.example.veylora.Repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class VeyloraApplicationTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private UserRepository userRepository;

	@Test
	void contextLoads() {
	}

	@Test
	void csrfEndpointReturnsTokenAndSetsCookie() throws Exception {
		mockMvc.perform(get("/api/v1/auth/csrf"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.token").isNotEmpty())
				.andExpect(cookie().exists("XSRF-TOKEN"));
	}

	@Test
	void unauthenticatedApiRequestsReturnUnauthorized() throws Exception {
		mockMvc.perform(get("/api/v1/contacts"))
				.andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/v1/exotel-settings"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	@Transactional
	void authenticatedSessionCanAccessProtectedGetEndpoints() throws Exception {
		User user = new User();
		user.setName("Smoke Test");
		user.setEmail("smoke-" + UUID.randomUUID() + "@example.com");
		user.setPasswordHash("unused");
		user.setRole(User.Role.USER);
		user.setActive(true);
		userRepository.saveAndFlush(user);

		SecurityContext context = SecurityContextHolder.createEmptyContext();
		context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
				user.getEmail(), "N/A", AuthorityUtils.createAuthorityList("ROLE_USER")));
		MockHttpSession session = new MockHttpSession();
		session.setAttribute(
				HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);

		mockMvc.perform(get("/api/v1/call-logs").session(session))
				.andExpect(status().isOk());
		mockMvc.perform(get("/api/v1/workspace-data").session(session))
				.andExpect(status().isOk());
		mockMvc.perform(get("/api/v1/exotel-settings").session(session))
				.andExpect(status().isOk());
		// SimCardController now resolves user from session (@CurrentUserId), not ?userId=.
		mockMvc.perform(get("/api/v1/devices/999999/sim-cards").session(session))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value("Device not found for this user"));
	}
}
