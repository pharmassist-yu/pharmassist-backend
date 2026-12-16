package com.pharmassist.backend.auth;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;

/**
 * Runtime-only TCKN cryptographic configuration.
 * No default keys and no plaintext identifiers exposed.
 */
@Configuration(proxyBeanMethods = false)
class TcknCryptoConfiguration {

    @Bean
    @Lazy(false)
    TcknCrypto tcknCrypto(Environment environment) {
        return TcknKeyPolicy.createCrypto(
                environment.getProperty(
                        TcknKeyPolicy.ENCRYPTION_VARIABLE),
                environment.getProperty(
                        TcknKeyPolicy.LOOKUP_VARIABLE),
                environment.getProperty(
                        RateLimitKeyPolicy.VARIABLE));
    }
}
