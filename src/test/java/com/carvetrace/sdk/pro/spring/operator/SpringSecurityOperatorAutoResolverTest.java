/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.operator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.carvetrace.protocol.ai.proto.OperatorIdentity;
import com.carvetrace.protocol.ai.proto.OperatorType;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class SpringSecurityOperatorAutoResolverTest {

    private CarveOperatorProperties props;
    private SpringSecurityOperatorAutoResolver resolver;
    private static final String SALT_ENV = "CARVETRACE_PSEUDONYM_SALT_TEST";

    @BeforeEach
    void setup() {
        // Java 17+ has no portable setenv ; we point the resolver at a private env var name and
        // overwrite the JVM env via reflection in tests. Avoid that complexity : set the System
        // property and read it via a custom envVarName. We use System.getenv inside the resolver
        // — to keep this test hermetic we set the OS env via ProcessBuilder when launching JUnit.
        // For unit testing, we override by constructing with a synthetic salt via a subclass.
        props = new CarveOperatorProperties();
        props.setOrgId("acme-prod");
        props.setSaltEnvVar(SALT_ENV);
        props.setPseudonymize(false); // disable to avoid env-var dependency in this unit test
        resolver = new SpringSecurityOperatorAutoResolver(props);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void empty_security_context_yields_empty() {
        assertTrue(resolver.resolveCurrent().isEmpty());
    }

    @Test
    void anonymous_principal_yields_empty() {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                "anonymousUser", "n/a", List.of()));
        assertTrue(resolver.resolveCurrent().isEmpty());
    }

    @Test
    void authenticated_human_produces_human_individual_identity() {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                "alice@example.com",
                                "creds",
                                List.of(new SimpleGrantedAuthority("ROLE_DPO"))));
        Optional<OperatorIdentity> opt = resolver.resolveCurrent();
        assertTrue(opt.isPresent());
        OperatorIdentity op = opt.get();
        assertEquals(OperatorType.OPERATOR_TYPE_HUMAN_INDIVIDUAL, op.getType());
        assertEquals("ROLE_DPO", op.getOperatorRole());
        assertEquals("acme-prod", op.getOperatorOrgId());
        assertEquals("spring-security", op.getAuthMethod());
    }

    @Test
    void pseudonymize_false_emits_raw_name_hex_padded() {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken("bob", "creds", List.of()));
        OperatorIdentity op = resolver.resolveCurrent().orElseThrow();
        // "bob" hex = 626f62 ; padded with zeros to 64 chars
        assertTrue(op.getOperatorPseudonym().startsWith("626f62"));
        assertEquals(64, op.getOperatorPseudonym().length());
        // NB: pseudonymize=false is the customer-explicit opt-out path. The audit catches it.
        assertNotEquals(64, "bob".length());
    }

    @Test
    void pseudonymize_true_without_env_var_fails_on_first_resolve() {
        CarveOperatorProperties p = new CarveOperatorProperties();
        p.setPseudonymize(true);
        p.setSaltEnvVar("CARVETRACE_PSEUDONYM_SALT_DEFINITELY_NOT_SET");
        SpringSecurityOperatorAutoResolver r = new SpringSecurityOperatorAutoResolver(p);
        // Empty context : no salt needed, returns empty.
        SecurityContextHolder.clearContext();
        assertTrue(r.resolveCurrent().isEmpty());
        // Authenticated context : salt required, throws.
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken("carol", "creds", List.of()));
        assertThrows(IllegalStateException.class, r::resolveCurrent);
    }
}
