---
name: codebase-onboarding
description: "Use when exploring an unfamiliar repository — reading README/docs/config first, identifying stack and entry points, running the app and tests, tracing one feature end to end, mapping modules, data models and external dependencies, mining git history and ownership, and producing an architecture summary or onboarding notes."
license: MIT
---

# Codebase Onboarding

## When to Use This Skill
- First days on a new team or open-source project
- Asked to change code in an area you've never seen
- Producing documentation for future newcomers

## 1. Orient (30 minutes)
- README, CONTRIBUTING, `docs/`, ADRs.
- Manifests: `package.json`, `pyproject.toml`, `go.mod`, `Cargo.toml`, `Gemfile` — stack, scripts, key dependencies.
- Config: `Dockerfile`, `docker-compose.yml`, CI workflows (they show the real build/test commands), `.env.example`.
- Top-level directory layout.

```bash
git ls-files | sed 's|/[^/]*$||' | sort | uniq -c | sort -rn | head -30   # where the code is
git log --since="6 months ago" --name-only --pretty=format: | sort | uniq -c | sort -rn | head -20   # hot files
```

## 2. Run it
- Get the app and the test suite running locally before changing anything.
- Note every undocumented step you needed — that's your first contribution.

## 3. Find entry points
- Web: router/route definitions, `main`/`server` files, middleware.
- CLI: argument parser setup.
- Jobs/consumers: scheduler config, queue subscriptions.
- Frontend: app root, routes, state store.

## 4. Trace one flow end to end
Pick a core feature (e.g., "create order") and follow it:
UI event → API route → validation → service → database → side effects
(events, emails) → response. Use "go to definition" and search for
string literals from the UI or error messages.

## 5. Map the system
- Data model: schema files, migrations, ORM models — the nouns of the domain.
- External dependencies: databases, queues, third-party APIs (search for SDK imports and env vars).
- Module boundaries and who calls whom.
- Tests: they document intended behaviour and edge cases.

## 6. Use history
- `git log -p --follow <file>` and `git blame` explain why odd code exists.
- Linked PRs and issues hold design discussion.
- `CODEOWNERS` / frequent committers tell you whom to ask.

## Output: onboarding notes
```markdown
# <Project> — how it fits together
- Stack / how to run / how to test
- Request lifecycle (diagram)
- Key modules and responsibilities
- Data model summary
- External services
- Gotchas and tribal knowledge
```

## Rules
- Read before you write; make your first change small.
- Verify your understanding with a test or a log line, not assumption.
- Ask specific questions after you've looked ("I see X calls Y; why does Z bypass it?").
