# Telegram Files contributor guide

These rules apply to people and agents throughout the repository.

## Project map

- `api/` uses Java 25, the Gradle wrapper and Vert.x 5. In `src/main/java/telegram/files/`, start at `Start` for lifecycle, `HttpVerticle` for HTTP/WebSocket routes, `TelegramVerticle` for account lifecycle and `DataVerticle` for persistence. See `repository/`, `security/` and the matching tests under `src/test/java/`.
- `api/src/main/java/org/drinkless/tdlib/` contains upstream bindings. Keep them compatible with the native libraries under `tdlib/`. Follow `BUILD_TDLIB.md` for upgrades. Exclude bindings from routine style changes.
- `web/` uses Node 22, npm, Next.js 16, React 19, strict TypeScript and Tailwind. Routes live in `src/app/`, UI in `src/components/`, state and requests in `src/hooks/`, shared helpers in `src/lib/` and browser tests in `e2e/`. The static export in `out/` needs a separate API.
- Root `VERSION`, `.env.example`, `entrypoint.sh`, `nginx.conf.template` and the deployment files connect the two applications. Keep documented defaults, proxy behavior and runtime settings in sync.

## Development

- Keep changes focused. Match neighboring code, use four spaces and same-line opening braces in Java, and follow ESLint and Prettier in Web. Avoid repository-wide formatting. Use npm and commit lockfile updates with dependency changes.
- Keep blocking work off Vert.x event loops. Preserve account isolation, download pause/resume and recovery after interruption. Handle retries and duplicate updates without creating duplicate file records or reporting unfinished files as complete.
- Keep migrations safe for existing data and queries compatible with SQLite, MySQL and PostgreSQL. Test affected database paths. Use disposable test data, never a live account directory.
- Preserve administrator session checks for management routes, previews and WebSockets. Keep bootstrap and recovery restrictions, origin checks and secret redaction intact. Never commit credentials, sessions, local env files or downloaded data.
- Keep API payloads and Web consumers in sync. Preserve static export support. Use English fallback text and named placeholders with `useI18n().t()`. Update the relevant catalogs in `web/src/i18n/` and keep user data out of translations.
- Add regression tests for behavior changes. Describe user-visible changes and necessary configuration or migration steps.

## Setup and verification

From the repository root, select JDK 25 with `JAVA_HOME` and Node 22 on PATH, then run once per clone:

```sh
git config --local core.hooksPath .githooks
(cd web && npm ci)
```

- Stage the intended files and run `.githooks/pre-commit`. To check the index against a branch point, run `node scripts/lint-changed.mjs "$(git merge-base origin/dev HEAD)"`. Both commands use the index, including partial staging. They leave unstaged edits alone.
- Checkstyle checks changed Java files and both source sets when its rules or Gradle build change. Run `(cd api && ./gradlew checkstyleMain checkstyleTest)` for a full scan.
- The hook checks changed Web files with ESLint and Prettier and runs project-wide TypeScript checks for Web changes, including deletions. Fix only affected files with `(cd web && npx prettier --write src/path/to/file.ts)`. `npm run format:check` is a broader audit and may flag historical files.
- For API behavior run `(cd api && ./gradlew test)` or `(cd api && ./gradlew build)`. Native tests need compatible TDLib libraries and a local `.env.test` as shown in `.github/workflows/ci.yml`.
- For Web behavior run `(cd web && npm run check)` for ESLint, types, Vitest and preview tests. Check browser changes with `(cd web && npx playwright install chromium && npm run test:e2e)`. Use `web/.env.example` for the export settings and run `(cd web && npm run build)`.
- Report commands run, failures and any checks skipped with reasons.

## Commits and pull requests

Use `gitmoji type(scope): description`, for example `🐛 fix: reconcile interrupted Telegram downloads`. Scope and a trailing PR number such as `(#161)` are optional. Put an optional breaking-change `!` before the colon. Use a literal [Gitmoji](https://gitmoji.dev/) and one of `feat`, `fix`, `docs`, `style`, `refactor`, `perf`, `test`, `build`, `ci`, `chore` or `revert`. Git-generated merge and revert subjects are accepted.

Branch from `dev` and target `dev` for contributions. Only maintainers release from this repository's `dev` to `main`. A fork branch named `dev` does not qualify. Complete the PR template and use the same subject format for squash titles.

## Maintainer setup for merge enforcement

1. Publish `.github/workflows/lint.yml` and let **Lint and PR target** run successfully on a PR to `dev`. Verify that open PRs also report it before requiring it.
2. In GitHub **Settings → Rules → Rulesets**, create or update an active branch ruleset targeting `dev` and `main`. Enable **Require a pull request before merging** and **Require status checks to pass**. Add **Lint and PR target** with GitHub Actions as the source. Review bypass permissions before saving. See [GitHub ruleset options](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/available-rules-for-rulesets).
3. Verify a feature PR to `main` fails and cannot merge. Retarget it to `dev` and verify the check reruns. The workflow checks PR merge results against the target and pushes to `dev` against the previous tip. Only the first release uses the commit introducing the lint workflow as its baseline to avoid reformatting older changes. Later releases compare against `main`. Existing build and test jobs remain separate.
