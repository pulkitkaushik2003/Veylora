package com.example.veylora;

import com.example.veylora.Model.Device;
import com.example.veylora.Model.User;
import com.example.veylora.Repository.DeviceRepository;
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

import jakarta.servlet.http.Cookie;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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

	@Autowired
	private DeviceRepository deviceRepository;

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

	@Test
	@Transactional
	void exotelSettingsAndCampaignEndpointsValidateRequests() throws Exception {
		User user = new User();
		user.setName("Exotel Test");
		user.setEmail("exotel-" + UUID.randomUUID() + "@example.com");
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

		MvcResult csrfResult = mockMvc.perform(get("/api/v1/auth/csrf").session(session))
				.andExpect(status().isOk())
				.andReturn();
		Cookie xsrfCookie = csrfResult.getResponse().getCookie("XSRF-TOKEN");

		mockMvc.perform(put("/api/v1/exotel-settings")
						.session(session)
						.cookie(xsrfCookie)
						.header("X-XSRF-TOKEN", xsrfCookie.getValue())
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"accountSid":"sid1","apiKey":"key1","apiToken":"tok1","subdomain":"evil.example.com"}
								"""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value(
						"Subdomain must be api.in.exotel.com (Mumbai) or api.exotel.com (Singapore)"));

		mockMvc.perform(post("/api/v1/exotel-settings/test-sms")
						.session(session)
						.cookie(xsrfCookie)
						.header("X-XSRF-TOKEN", xsrfCookie.getValue())
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"to":"+919876543210","body":"Hello","dltTemplateId":"123"}
								"""))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.message").value("Exotel is not set up. Save your Exotel details first."));

		mockMvc.perform(post("/api/v1/campaigns")
						.session(session)
						.cookie(xsrfCookie)
						.header("X-XSRF-TOKEN", xsrfCookie.getValue())
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"name":"Exotel SMS Smoke","type":"SMS","provider":"EXOTEL","dltTemplateId":"1107160000000012345","messageBody":"Hi {{name}}"}
								"""))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.provider").value("EXOTEL"))
				.andExpect(jsonPath("$.dltTemplateId").value("1107160000000012345"));

		Device device = new Device();
		device.setDeviceUid("uid-" + UUID.randomUUID());
		device.setName("Test Phone");
		device.setStatus(Device.DeviceStatus.ONLINE);
		device.setLastSeenAt(LocalDateTime.now());
		device.setUser(user);
		deviceRepository.saveAndFlush(device);

		mockMvc.perform(get("/api/v1/devices").session(session))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].lastSeenAt").value(matchesPattern(".*(Z|[+-]\\d{2}:\\d{2})$")))
				.andExpect(jsonPath("$[0].createdAt").value(matchesPattern(".*(Z|[+-]\\d{2}:\\d{2})$")));
	}
}
