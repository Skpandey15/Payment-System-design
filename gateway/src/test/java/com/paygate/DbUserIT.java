package com.paygate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The database rules only protect us if the running app cannot switch them off. */
class DbUserIT extends IntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Test
    void theAppIsNeitherAnOwnerNorASuperuser() {
        assertThat(jdbc.sql("SELECT current_user").query(String.class).single())
                .isEqualTo("paygate_service");
        assertThat(jdbc.sql("SELECT count(*) FROM pg_tables WHERE tableowner = current_user")
                .query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT rolsuper FROM pg_roles WHERE rolname = current_user")
                .query(Boolean.class).single()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "TRUNCATE ledger.ledger_entry",
            "DELETE FROM payments.payment",
            "UPDATE ledger.ledger_entry SET amount_minor = 1",
            "ALTER TABLE ledger.ledger_entry DISABLE TRIGGER ledger_entry_is_final"})
    void theAppCannot(String statement) {
        Throwable failure = catchThrowable(() -> jdbc.sql(statement).update());

        assertThat(failure).as("accepted: %s", statement).isNotNull();
        assertThat(NestedExceptionUtils.getMostSpecificCause(failure))
                .isInstanceOfSatisfying(SQLException.class,
                        sql -> assertThat(sql.getSQLState()).isEqualTo("42501"));   // no permission
    }
}
