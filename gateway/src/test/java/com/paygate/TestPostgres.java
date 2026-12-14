package com.paygate;

import java.util.UUID;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** One real PostgreSQL for all integration tests, set up by the same script as Compose uses. */
final class TestPostgres {

    static final String OWNER_PASSWORD = UUID.randomUUID().toString();
    static final String APP_PASSWORD = UUID.randomUUID().toString();

    static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer("postgres:18-alpine")
            .withDatabaseName("paygate")
            .withUsername("paygate_owner")
            .withPassword(OWNER_PASSWORD)
            .withEnv("APP_DB_PASSWORD", APP_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath("../db/init/01-app-user.sh", 0755),
                    "/docker-entrypoint-initdb.d/01-app-user.sh");

    static {
        CONTAINER.start();   // removed by Testcontainers when the test run ends
    }

    private TestPostgres() {
    }
}
