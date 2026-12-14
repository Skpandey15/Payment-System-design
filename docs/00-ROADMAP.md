# Payment gateway app: roadmap

**Goal:** a working mini payment gateway on your laptop, and a complete picture of how such a system is designed and built with Claude.

This is a learning project: a fake bank, no real money, no card numbers.

## The picture

```text
Stage 1            Stage 2              Stage 3               Stage 4
WHAT and HOW BIG   HOW it works         PREPARE Claude        BUILD
requirements  -->  ADRs, design,   -->  test plan, rules, --> code, test, review,
estimation         API, DB, LLD,        small slices          CI, run, drills
                   threat model
```

**Rule for every step:** Claude drafts, you review, you approve, then the next step. No code before its design is approved.

## All the steps

| # | Step | Claude produces | You check | File | Status |
|---|---|---|---|---|---|
| 1 | Requirements | Scope, features, "done when" for each | Is the scope right? | `docs/01-REQUIREMENTS.md` | Approved 14 Dec |
| 2 | Estimation | Traffic, storage, laptop targets | Can you derive the numbers yourself? | `docs/02-ESTIMATION.md` | Approved 14 Dec |
| 3 | ADRs | One page per big decision: options, choice, cost | You make the call | `docs/adr/` | Approved 14 Dec |
| 4 | System design | Components, flows, failures and fixes | Can you redraw it from memory? | `docs/03-DESIGN.md` | Approved 14 Dec |
| 5 | API contract | OpenAPI file, errors | Names and error codes | `api/openapi.yaml` | Approved 14 Dec |
| 6 | Database design | Tables, constraints, migrations | Which rule stops which bug? | `db/migration/` | Approved 14 Dec |
| 7 | Low-level design | Modules, classes, states, sequences | Is each pattern needed? | `docs/04-LLD.md` | Approved 14 Dec |
| 8 | Threat model | How it can be attacked, and controls | Which risks you accept | `docs/05-THREATS.md` | Approved 14 Dec |
| 9 | Test and eval plan | A test for each requirement, failure drills, AI evals | What counts as done | `docs/06-TEST-PLAN.md` | Approved 14 Dec |
| 10 | Project rules for Claude | Stack, commands, conventions, never-do list | Edit to your taste | `CLAUDE.md` | Approved 14 Dec |
| 11 | Implementation plan | Small slices, each with "done when" | The order | `docs/07-PLAN.md` | Approved 14 Dec |
| 12 | Implementation | Code and tests, one slice at a time | Read the change, run it | `gateway/`, `simulator/` | S0 done; S1 built, for your review |
| 13 | CI | Build and tests on every change | It fails when it should | `.github/` | |
| 14 | Operations | Logs, metrics, alerts, runbooks | Would these help at 2 am? | `docs/runbooks/` | |
| 15 | Final check | Security review, load test, failure drills, README, demo | Demo it aloud | `README.md` | |

## What to ask Claude at each step

| Step | Example request |
|---|---|
| Requirements | "Ask me what you need, then write requirements with acceptance criteria and out-of-scope." |
| Estimation | "Estimate peak traffic and storage. Show the arithmetic and every assumption." |
| ADR | "Give two or three options for this decision, with costs. Recommend one. I will decide." |
| Design | "Design it from the approved requirements. For each box, say what fails and how we recover." |
| API and DB | "Write the API contract and schema. Say which constraint protects which requirement." |
| Threat model | "Attack this design as a dishonest merchant and a fake bank." |
| Test plan | "For every requirement, name the test that proves it." |
| Plan | "Split into slices that each run and can be reviewed in one sitting." |
| Build | "Build slice 3 only. Write the failing test first. Show the test output." |
| Review | "Review this change in a fresh session. Look for money and concurrency bugs." |

## Tests and evals are different

- **Tests** check that code behaves. Same input, same result. Most of this app needs tests.
- **Evals** score AI behaviour, which can vary between runs, against a set of labelled cases. This app needs them only for its AI feature.

## Habits that keep you in control

- One slice at a time, and a plan before code.
- Do not accept code you cannot explain.
- When Claude repeats a mistake, add a line to `CLAUDE.md`.
- Never give Claude real keys or production data.
