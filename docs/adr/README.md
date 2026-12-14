# Architecture decision records

An ADR records one decision: the situation, the options, the choice and what it costs. Old ADRs are not rewritten; a new one replaces them.

| ADR | Decision | Status |
|---|---|---|
| [001](001-one-app-in-modules.md) | One application in modules, plus a separate fake bank | Accepted |
| [002](002-postgresql.md) | PostgreSQL is the source of truth | Accepted |
| [003](003-outbox-and-kafka.md) | Events go through an outbox to Kafka | Accepted |
| [004](004-no-double-charge-in-database.md) | The database prevents double charges | Accepted |
| [005](005-unknown-is-checked.md) | An unknown bank result is checked, never sent elsewhere | Accepted |
| [006](006-virtual-threads.md) | Bank calls are blocking calls on virtual threads | Accepted |
| [007](007-sql-not-jpa.md) | Plain SQL with JdbcClient, not JPA | Accepted |
| [008](008-stack-and-tools.md) | Stack and tools | Accepted |
