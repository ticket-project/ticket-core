package com.ticket.bootstrap.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

class FlywayConfigurationTest {
    private final YamlPropertySourceLoader yamlLoader = new YamlPropertySourceLoader();

    /**
     * 공통 설정에서 migration은 꺼져 있고 위치는 PostgreSQL 폴더다. clean 막기와 migrate 전 검증은 Spring Boot 기본값(둘 다 true)이라 적지 않는다 — 끄는 값을
     * 넣지 않았는지만 본다.
     */
    @Test
    void common_flyway_settings_disable_accidental_migration_by_default() throws Exception {
        final PropertySource<?> application = loadYaml("application.yml");

        assertThat(application.getProperty("spring.flyway.enabled")).isEqualTo(false);
        assertThat(application.getProperty("spring.flyway.locations"))
                .isEqualTo("classpath:db/migration-vendor/postgresql");
        assertThat(application.getProperty("spring.flyway.clean-disabled")).isNotEqualTo(false);
        assertThat(application.getProperty("spring.flyway.validate-on-migrate")).isNotEqualTo(false);
        // 트랜잭션 잠금이면 CREATE INDEX CONCURRENTLY migration이 잠금 트랜잭션을 기다리며 기동이 멈춘다.
        assertThat(application.getProperty("spring.flyway.postgresql.transactional-lock"))
                .isEqualTo(false);
    }

    @Test
    void modulith_runtime_flyway_is_enabled_to_split_migrations_per_module() throws Exception {
        final PropertySource<?> application = loadYaml("application.yml");

        assertThat(application.getProperty("spring.modulith.runtime.flyway-enabled"))
                .isEqualTo(true);
    }

    /** 스키마 원본은 migration이다(ADR 0020). DB를 쓰는 profile은 모두 Flyway로 스키마를 만들고 Hibernate는 검증만 한다. */
    @ParameterizedTest
    @ValueSource(strings = {"application-local.yml", "application-prod.yml"})
    void db_profiles_build_schema_with_flyway_and_hibernate_only_validates(final String resourceName) throws Exception {
        final PropertySource<?> profile = loadYaml(resourceName);

        assertThat(profile.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
        assertThat(profile.getProperty("spring.flyway.enabled")).isEqualTo(true);
        assertThat(profile.getProperty("spring.flyway.locations"))
                .as("공통 설정의 PostgreSQL migration 위치를 그대로 쓴다")
                .isNull();
        assertThat(profile.getProperty("spring.jpa.database-platform")).isNull();
        assertThat(profile.getProperty("spring.flyway.clean-disabled")).isNotEqualTo(false);
        assertThat(profile.getProperty("spring.flyway.validate-on-migrate")).isNotEqualTo(false);
        assertNoIgnoredBaselineSettings(profile);
    }

    /**
     * {@code SpringModulithFlywayMigrationStrategy}는 {@code __root}와 module마다 Flyway를 새로 만들면서
     * {@code baselineOnMigrate=true}, {@code baselineVersion=0}을 강제한다. 이 두 값을 yml에 적어도 적용되지 않으므로, 적용되는 것처럼 보이는 설정이 다시
     * 들어오지 않게 막는다.
     */
    private void assertNoIgnoredBaselineSettings(final PropertySource<?> profile) {
        assertThat(profile.getProperty("spring.flyway.baseline-on-migrate")).isNull();
        assertThat(profile.getProperty("spring.flyway.baseline-version")).isNull();
    }

    private PropertySource<?> loadYaml(final String resourceName) throws IOException {
        final List<PropertySource<?>> propertySources =
                yamlLoader.load(resourceName, new ClassPathResource(resourceName));
        assertThat(propertySources).hasSize(1);
        return propertySources.getFirst();
    }
}
