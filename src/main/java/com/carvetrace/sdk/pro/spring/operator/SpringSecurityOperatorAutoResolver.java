/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.operator;

import com.carvetrace.protocol.ai.proto.OperatorIdentity;
import com.carvetrace.protocol.ai.proto.OperatorType;
import com.carvetrace.sdk.operator.OperatorAutoResolver;
import com.carvetrace.sdk.operator.OperatorIdentityBuilder;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Auto-resolves the current Article 12.2(a) operator from Spring Security's {@link
 * SecurityContextHolder}.
 *
 * <p>Mapping :
 *
 * <ul>
 *   <li>{@code Authentication.getName()} → pseudonymized → {@code operator_pseudonym}
 *   <li>First {@link GrantedAuthority} → {@code operator_role}
 *   <li>{@code OperatorType.HUMAN_INDIVIDUAL} unless the principal is anonymous (then the
 *       configured {@code fallbackType} is used)
 * </ul>
 *
 * <p>When the principal is anonymous or no security context exists, returns {@link
 * Optional#empty()} so the caller can apply its fallback policy.
 */
public final class SpringSecurityOperatorAutoResolver implements OperatorAutoResolver {

    private final CarveOperatorProperties props;
    private volatile byte[] saltCache;

    public SpringSecurityOperatorAutoResolver(CarveOperatorProperties props) {
        this.props = props;
        // Salt resolution is deferred until first authenticated call ; an unauthenticated
        // application that never resolves a real operator must not be forced to set the env var.
    }

    private byte[] requireSalt() {
        byte[] s = saltCache;
        if (s != null) {
            return s;
        }
        String hex = System.getenv(props.getSaltEnvVar());
        if (hex == null || hex.isBlank()) {
            throw new IllegalStateException(
                    "operator pseudonymization is enabled but env var "
                            + props.getSaltEnvVar()
                            + " is not set");
        }
        s = HexFormat.of().parseHex(hex.trim());
        saltCache = s;
        return s;
    }

    @Override
    public Optional<OperatorIdentity> resolveCurrent() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return Optional.empty();
        }
        String name = auth.getName();
        if (name == null || name.isBlank() || "anonymousUser".equals(name)) {
            return Optional.empty();
        }

        byte[] salt = props.isPseudonymize() ? requireSalt() : new byte[16];

        String role =
                auth.getAuthorities().stream()
                        .findFirst()
                        .map(GrantedAuthority::getAuthority)
                        .orElse("");

        OperatorIdentityBuilder b =
                new OperatorIdentityBuilder(salt)
                        .type(OperatorType.OPERATOR_TYPE_HUMAN_INDIVIDUAL)
                        .orgId(props.getOrgId())
                        .role(role)
                        .authMethod("spring-security")
                        .authSessionId(auth.getDetails() == null ? "" : auth.getDetails().toString());

        if (props.isPseudonymize()) {
            b.identifier(name);
        } else {
            // Operator opted out of pseudonymization — store the raw name (Privacy WARNING).
            // The verify-side OperatorSessionAudit will flag this as a clear-text identifier.
            b.pseudonymHex(padTo64Hex(name));
        }
        return Optional.of(b.build());
    }

    // When pseudonymize == false we still need a 64-char hex string to satisfy the builder
    // contract ; we hex-encode the raw name (and the audit will flag it as not opaque-pseudonym).
    private static String padTo64Hex(String name) {
        String hex = HexFormat.of().formatHex(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (hex.length() >= 64) {
            return hex.substring(0, 64);
        }
        return hex + "0".repeat(64 - hex.length());
    }
}
