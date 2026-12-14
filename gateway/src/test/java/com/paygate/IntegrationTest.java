package com.paygate;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The whole application against a real database, with Flyway run as it is in production. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
abstract class IntegrationTest {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", TestPostgres.CONTAINER::getJdbcUrl);
        registry.add("POSTGRES_PASSWORD", () -> TestPostgres.OWNER_PASSWORD);
        registry.add("APP_DB_PASSWORD", () -> TestPostgres.APP_PASSWORD);
    }
}
