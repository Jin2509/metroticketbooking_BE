package com.metroticket_api.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.StandardEnvironment;

/** Khoá trong .env ở máy lập trình viên không được lọt vào test. */
class TestSecretsIsolationTest {

    @Test
    void externalServicesAreOffAndKeysBlank() {
        StandardEnvironment env = new StandardEnvironment();
        ConfigDataEnvironmentPostProcessor.applyTo(env);
        for (String key : new String[] { "app.ai.gemini.api-key", "app.external.geoapify.api-key",
                "app.payment.sepay.webhook-api-key", "app.payment.sepay.webhook-hmac-secret",
                "app.payment.vnpay.hash-secret", "app.push.fcm.service-account-json" }) {
            assertThat(env.getProperty(key).isEmpty()).as(key + " phải rỗng khi chạy test").isTrue();
        }
        for (String key : new String[] { "app.ai.gemini.enabled", "app.payment.sepay.enabled", "app.payment.vnpay.enabled",
                "app.push.fcm.enabled", "app.storage.s3.enabled" }) {
            assertThat(env.getProperty(key, Boolean.class)).as(key).isFalse();
        }
    }
}
