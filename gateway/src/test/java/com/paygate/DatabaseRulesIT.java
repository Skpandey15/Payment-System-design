package com.paygate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.utility.MountableFile;

class DatabaseRulesIT extends IntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transaction;

    /** Runs db/test/rules.sql, one check for each rule the database enforces. */
    @Test
    void everyDatabaseRuleHolds() throws Exception {
        Path script = Path.of("..", "db", "test", "rules.sql");
        long expected = Files.readAllLines(script).stream()
                .filter(line -> line.startsWith("SELECT pg_temp.must_"))
                .count();
        var postgres = TestPostgres.CONTAINER;
        postgres.copyFileToContainer(MountableFile.forHostPath(script), "/tmp/rules.sql");

        var result = postgres.execInContainer("psql", "-U", postgres.getUsername(),
                "-d", postgres.getDatabaseName(), "-v", "ON_ERROR_STOP=1", "-q", "-f", "/tmp/rules.sql");

        String output = result.getStderr();
        assertThat(result.getExitCode()).as(output).isZero();
        assertThat(output.lines().filter(line -> line.contains("NOTICE:  PASS")).count())
                .isEqualTo(expected)
                .isGreaterThanOrEqualTo(30);
    }

    /** The balance rule is checked at commit, so it needs a real one. */
    @Test
    void anUnbalancedPostingIsRefusedAtCommit() {
        UUID posting = UUID.randomUUID();

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            jdbc.sql("INSERT INTO ledger.ledger_txn (id, event_ref) VALUES (?, ?)")
                    .params(posting, "unbalanced-" + posting).update();
            jdbc.sql("INSERT INTO ledger.ledger_entry (txn_id, account, amount_minor) VALUES (?, 'bank_receivable', 100)")
                    .params(posting).update();
        })).hasStackTraceContaining("does not balance");

        assertThat(jdbc.sql("SELECT count(*) FROM ledger.ledger_txn WHERE id = ?")
                .params(posting).query(Long.class).single()).isZero();
    }
}
