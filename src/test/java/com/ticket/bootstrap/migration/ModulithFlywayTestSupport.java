package com.ticket.bootstrap.migration;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.flywaydb.core.Flyway;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.tool.schema.spi.ContributableMatcher;
import org.hibernate.tool.schema.spi.ExceptionHandler;
import org.hibernate.tool.schema.spi.ExecutionOptions;
import org.hibernate.tool.schema.spi.SchemaManagementTool;
import org.springframework.modulith.core.ApplicationModuleIdentifier;
import org.springframework.modulith.core.ApplicationModuleIdentifiers;
import org.springframework.modulith.runtime.flyway.MigrationFilter;
import org.springframework.modulith.runtime.flyway.SpringModulithFlywayMigrationStrategy;
import org.springframework.test.util.ReflectionTestUtils;

import com.ticket.testsupport.PostgreSqlTestDatabase;

/**
 * {@code spring.modulith.runtime.flyway-enabled=true}가 실제로 등록하는 {@link SpringModulithFlywayMigrationStrategy}를 테스트에서
 * 재사용하기 위한 헬퍼다. 운영 코드와 같은 class를 직접 호출해, 테스트가 실제 module-aware Flyway split mechanism과 어긋나지 않게 한다.
 *
 * <p>접속 대상은 {@link PostgreSqlTestDatabase}의 컨테이너다. 테스트마다 {@link PostgreSqlTestDatabase#newSchemaUrl}로 받은 schema URL을
 * 넘긴다.
 */
public final class ModulithFlywayTestSupport {
    private ModulithFlywayTestSupport() {}

    /** {@code db/migration-vendor/postgresql}의 {@code __root}와 주어진 module migration을 운영과 같은 module-aware 전략으로 적용한다. */
    public static void applyMigrations(final String url, final List<String> moduleIdentifiers) {
        final Flyway baseFlyway = Flyway.configure()
                .dataSource(url, PostgreSqlTestDatabase.username(), PostgreSqlTestDatabase.password())
                .locations("classpath:db/migration-vendor/postgresql")
                // 운영 spring.flyway.postgresql.transactional-lock=false와 같다. 기본값이면 CREATE INDEX CONCURRENTLY가 멈춘다.
                .configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
                .load();

        final ApplicationModuleIdentifiers identifiers = ApplicationModuleIdentifiers.of(
                moduleIdentifiers.stream().map(ApplicationModuleIdentifier::of).toList());

        new SpringModulithFlywayMigrationStrategy(identifiers, MigrationFilter.USE_ALL).migrate(baseFlyway);
    }

    /**
     * module slicing schema 테스트의 뼈대다. {@code __root}와 {@code module}의 migration만(다른 module 없이) 적용한 schema가
     * {@code entityClasses} 매핑과 운영의 {@code ddl-auto=validate} 기준으로 맞는지 확인하고, 그 schema에 붙은 {@link Session}으로
     * {@code body}(CRUD·제약 확인)를 돌린다. Spring context 없이 순수 Hibernate로 검증한다.
     */
    public static void withValidatedModuleSchema(
            final String url, final String module, final Consumer<Session> body, final Class<?>... entityClasses) {
        applyMigrations(url, List.of(module));

        final StandardServiceRegistry registry = hibernateRegistry(url);
        try {
            final MetadataSources sources = new MetadataSources(registry);
            for (final Class<?> entityClass : entityClasses) {
                sources.addAnnotatedClass(entityClass);
            }
            final Metadata metadata = sources.buildMetadata();
            validateSchema(registry, metadata);

            try (SessionFactory sessionFactory = metadata.buildSessionFactory();
                    Session session = sessionFactory.openSession()) {
                body.accept(session);
            }
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }

    /**
     * 감사 필드를 채워 {@code entity}를 저장하고 commit한다. {@code shared.jpa.AuditedEntity}의 감사 필드는 Spring Data JPA auditing이
     * 채우는데, slicing 테스트는 Spring context가 없어 직접 채운다. 제약 위반이면 rollback하고 예외를 그대로 던진다.
     */
    public static void persistAudited(final Session session, final Object entity) {
        ReflectionTestUtils.setField(entity, "createdAt", LocalDateTime.now());
        ReflectionTestUtils.setField(entity, "createdBy", "module-slicing-schema-test");
        inTransaction(session, () -> session.persist(entity));
    }

    /** {@code work}를 트랜잭션 하나로 flush·commit한다. 실패하면 rollback하고 예외를 그대로 던진다. */
    public static void inTransaction(final Session session, final Runnable work) {
        session.getTransaction().begin();
        try {
            work.run();
            session.flush();
            session.getTransaction().commit();
        } catch (final RuntimeException exception) {
            session.getTransaction().rollback();
            throw exception;
        }
    }

    /** Spring Boot와 같은 naming 전략으로 {@code url}에 붙는 Hibernate registry다. */
    private static StandardServiceRegistry hibernateRegistry(final String url) {
        return new StandardServiceRegistryBuilder()
                .applySetting("hibernate.connection.url", url)
                .applySetting("hibernate.connection.driver_class", "org.postgresql.Driver")
                .applySetting("hibernate.connection.username", PostgreSqlTestDatabase.username())
                .applySetting("hibernate.connection.password", PostgreSqlTestDatabase.password())
                .applySetting(
                        "hibernate.implicit_naming_strategy",
                        "org.springframework.boot.hibernate.SpringImplicitNamingStrategy")
                .applySetting(
                        "hibernate.physical_naming_strategy",
                        "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl")
                .build();
    }

    /** 운영의 {@code ddl-auto=validate}와 같은 검증이다. 스키마가 매핑과 다르면 예외를 던지고, 그대로 반환하면 통과다. */
    private static void validateSchema(final StandardServiceRegistry registry, final Metadata metadata) {
        final SchemaManagementTool tool = registry.getService(SchemaManagementTool.class);
        final Map<String, Object> configValues = Map.of();

        final ExecutionOptions options = new ExecutionOptions() {
            @Override
            public Map<String, Object> getConfigurationValues() {
                return configValues;
            }

            @Override
            public boolean shouldManageNamespaces() {
                return true;
            }

            @Override
            public ExceptionHandler getExceptionHandler() {
                return exception -> {
                    throw exception;
                };
            }
        };
        tool.getSchemaValidator(configValues).doValidation(metadata, options, ContributableMatcher.ALL);
    }

    public static Connection connect(final String url) throws SQLException {
        return DriverManager.getConnection(url, PostgreSqlTestDatabase.username(), PostgreSqlTestDatabase.password());
    }
}
