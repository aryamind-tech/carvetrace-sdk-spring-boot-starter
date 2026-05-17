/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.operator;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * CARVETRACE.ARTICLE_12_2A.OPERATOR_IDENTIFICATION — configuration for the operator auto-resolver.
 *
 * <p>YAML :
 *
 * <pre>{@code
 * carvetrace:
 *   operator:
 *     auto-resolve: true
 *     pseudonymize: true
 *     org-id: my-company-prod
 *     fallback-type: AUTOMATED_SYSTEM
 * }</pre>
 *
 * <p>The pseudonymization salt is intentionally NOT a YAML property — it MUST come from the
 * {@code CARVETRACE_PSEUDONYM_SALT} environment variable (hex-encoded, ≥ 16 bytes / 32 hex chars).
 * Storing the salt in YAML would defeat the purpose of pseudonymization.
 */
@ConfigurationProperties(prefix = "carvetrace.operator")
public class CarveOperatorProperties {

    /**
     * When {@code true} and Spring Security is on the classpath, automatically resolves the current
     * operator from the {@code SecurityContextHolder}.
     */
    private boolean autoResolve = true;

    /**
     * When {@code true}, runs the resolved subject identifier through HMAC-SHA-256 with the salt
     * from {@code CARVETRACE_PSEUDONYM_SALT}. When {@code false}, the raw identifier is stored
     * (WARNING : PII in the chain — only acceptable for closed systems with no auditor access).
     */
    private boolean pseudonymize = true;

    /** Env var name from which the pseudonymization salt is read. */
    private String saltEnvVar = "CARVETRACE_PSEUDONYM_SALT";

    /** Organisation identifier embedded in every emitted OperatorIdentity. */
    private String orgId = "";

    /**
     * Fallback operator type when no authentication context is present (e.g. a scheduler thread).
     * Allowed values match {@code OperatorType} enum names.
     */
    private String fallbackType = "AUTOMATED_SYSTEM";

    public boolean isAutoResolve() {
        return autoResolve;
    }

    public void setAutoResolve(boolean autoResolve) {
        this.autoResolve = autoResolve;
    }

    public boolean isPseudonymize() {
        return pseudonymize;
    }

    public void setPseudonymize(boolean pseudonymize) {
        this.pseudonymize = pseudonymize;
    }

    public String getSaltEnvVar() {
        return saltEnvVar;
    }

    public void setSaltEnvVar(String saltEnvVar) {
        this.saltEnvVar = saltEnvVar;
    }

    public String getOrgId() {
        return orgId;
    }

    public void setOrgId(String orgId) {
        this.orgId = orgId;
    }

    public String getFallbackType() {
        return fallbackType;
    }

    public void setFallbackType(String fallbackType) {
        this.fallbackType = fallbackType;
    }
}
