/*
 * Copyright (c) 2026 Aryamind SARL. All rights reserved.
 * Proprietary commercial license.
 */
package com.carvetrace.sdk.pro.spring.tamper;

import com.carvetrace.verify.tsa.TsaAnchorService;
import java.nio.file.Path;
import java.util.Optional;
import java.util.logging.Logger;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * USER.REPORT.UPGRADE.V2 D2 — Spring auto-configuration for the {@link CarveTamperReportEmitter}.
 *
 * <p>Activates only when both conditions hold :
 *
 * <ul>
 *   <li>{@code carvetrace.integrity.tamper-reports.enabled=true}
 *   <li>{@code carvetrace.integrity.tamper-reports.signing-key-path} points at a readable
 *       PKCS#8 PEM EC private key
 * </ul>
 *
 * <p>Without the key path, the bean logs an INFO line and registers nothing — the same graceful
 * pattern as {@code CarveTsaAutoConfiguration}.
 */
@AutoConfiguration
@EnableConfigurationProperties(CarveTamperReportProperties.class)
@ConditionalOnProperty(
        prefix = "carvetrace.integrity.tamper-reports",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = false)
public class CarveTamperReportAutoConfiguration {

    private static final Logger LOG =
            Logger.getLogger(CarveTamperReportAutoConfiguration.class.getName());

    @Bean
    @ConditionalOnMissingBean
    public CarveTamperReportEmitter carveTamperReportEmitter(
            CarveTamperReportProperties props, ObjectProvider<TsaAnchorService> tsaService) {
        if (props.signingKeyPath() == null || props.signingKeyPath().isBlank()) {
            LOG.info(
                    "carvetrace.integrity.tamper-reports : signing-key-path not configured ;"
                            + " no TamperReportEmitter bean registered. Set the property to a"
                            + " PKCS#8 PEM EC private key to enable signed alerts.");
            return null;
        }
        try {
            CarveTamperReportEmitter.KeyMaterial km =
                    CarveTamperReportEmitter.loadKeyMaterial(Path.of(props.signingKeyPath()));
            return new CarveTamperReportEmitter(
                    props,
                    km.privateKey(),
                    km.fingerprint(),
                    Optional.ofNullable(tsaService.getIfAvailable()));
        } catch (Exception e) {
            LOG.warning(
                    "could not load signing key at "
                            + props.signingKeyPath()
                            + " ("
                            + e.getMessage()
                            + ") — TamperReportEmitter not registered");
            return null;
        }
    }
}
