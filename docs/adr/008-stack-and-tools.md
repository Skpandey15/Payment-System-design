# ADR-008: Stack and tools

**Status:** Accepted (14 December 2026)

## Decision
| Need | Choice | Note |
|---|---|---|
| Language | Java, compiled with `--release 25` | Long-term support release |
| Framework | Spring Boot 4.2 | 4.2.0 is the newest release on Maven Central on 14 December; use 4.1 if a library is not ready |
| Build | Maven with its wrapper | Gradle is faster; Maven is simpler to read |
| Schema changes | Flyway | |
| Local services | Docker Compose on Colima: PostgreSQL, Kafka (no ZooKeeper) | |
| Integration tests | Testcontainers | Real PostgreSQL and Kafka, not imitations |

## Consequences
- Maven and Docker Compose must be installed before implementation.
- Testcontainers needs two extra settings to work with Colima.
- Exact image versions are fixed when the project is created.
