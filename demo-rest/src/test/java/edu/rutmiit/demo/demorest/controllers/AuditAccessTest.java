package edu.rutmiit.demo.demorest.controllers;

import edu.rutmiit.demo.demorest.config.OAuthSecurityConfig;
import edu.rutmiit.demo.demorest.exception.AuditUpstreamException;
import edu.rutmiit.demo.demorest.exception.GlobalExceptionHandler;
import edu.rutmiit.demo.demorest.service.AuditClientService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringJUnitConfig(AuditAccessTest.Config.class)
@WebAppConfiguration
class AuditAccessTest {
    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({OAuthSecurityConfig.class, AuditProxyController.class, GlobalExceptionHandler.class})
    static class Config {
        @Bean AuditClientService client() { return mock(AuditClientService.class); }
        @Bean JwtDecoder decoder() {
            return token -> Jwt.withTokenValue(token).header("alg", "test")
                    .claim("preferred_username", token)
                    .claim("realm_access", Map.of("roles", List.of(token))).build();
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired FilterChainProxy security;
    @Autowired AuditClientService client;
    MockMvc mvc;

    @BeforeEach
    void setup() {
        reset(client);
        when(client.getAuditLog()).thenThrow(new AuditUpstreamException(
                AuditUpstreamException.Reason.CIRCUIT_OPEN, "Аудит временно недоступен", null));
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
    }

    @Test
    void authenticationAndRoleChecksPrecedeOpenCircuit() throws Exception {
        mvc.perform(get("/api/audit")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/audit").header("Authorization", "Bearer reader")).andExpect(status().isForbidden());
        verifyNoInteractions(client);
        mvc.perform(get("/api/audit").header("Authorization", "Bearer editor"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.reason").value("CIRCUIT_OPEN"));
        verify(client).getAuditLog();
    }
}
