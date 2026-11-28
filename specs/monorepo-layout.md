# Monorepo Layout Specification

## 1. Purpose & Principles

This specification defines the monorepo organization for **Morsel** as it expands from a single Android application (`fyi.morsel`) to include a static-generated website (`https://morsel.fyi`). Static site generator (SSG) selection, website design, and hosting/deployment are intentionally deferred to a separate specification.

The key words **MUST**, **MUST NOT**, **SHOULD**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Core Principles

1. **Self-contained apps under `apps/`:** Each deployable application lives in `apps/<name>/` and owns its build system, dependencies, static analysis config, tests, and local configuration.
2. **Thin, language-neutral root:** The repository root holds only cross-cutting docs, legal source files, specs, repo-wide editor/formatting/commit configs, shared scripts, and GitHub automation—never app-specific build files or artifacts.
3. **Independent per-app toolchains:** Each app manages its own build tool, dependencies, and lockfiles without coupling to other apps. Root [`package.json`](../package.json) stays scoped strictly to repo-wide tooling (`prettier`, `commitlint`).
4. **Single source of truth for shared docs:** [`PRIVACY.md`](../PRIVACY.md) and [`TERMS.md`](../TERMS.md) remain at the repository root and are consumed at build time by both apps without duplicating copy.

---

## 2. Directory Layout & Ownership

```text
morsel/
├── .github/             # CI workflows, actions.lock, Dependabot
├── .vscode/             # Shared workspace tasks and launch configs
├── apps/
│   ├── android/         # Self-contained Android Gradle project (fyi.morsel)
│   └── web/             # Self-contained static website (tech stack TBD)
├── features/            # Platform-agnostic Cucumber (.feature) behavior specs
├── scripts/             # Thin repo-level developer entrypoints
├── specs/               # Technical & design specifications (repo, Android, web)
├── PRIVACY.md           # Single source of truth for Privacy Policy
├── TERMS.md             # Single source of truth for Terms of Service
├── README.md            # Monorepo overview
├── CONTRIBUTING.md      # Setup, build, and test guide for all apps
├── AGENTS.md            # AI agent guidelines and validation checklist
├── .editorconfig        # Repo-wide editor defaults
├── .gitignore           # Repo-wide and per-app artifact/local ignores
├── .prettierrc.json     # Repo-wide Prettier config
├── .prettierignore      # Generated outputs and incompatible template exclusions
├── commitlint.config.mjs
└── package.json         # Repo-wide tooling only (Prettier, commitlint)
```

| Path          | Scope           | Belongs Here                                                            | Must Not Contain                                       |
| ------------- | --------------- | ----------------------------------------------------------------------- | ------------------------------------------------------ |
| `/` (root)    | Repository-wide | Governance docs, legal docs, repo tooling, formatting/editor/CI config  | App source, Gradle/SSG configs, build outputs          |
| `apps/<app>/` | Single app      | App source, build files, pinned toolchain/lockfiles, linters, tests     | Other apps' files, generated outputs, duplicated legal |
| `features/`   | Cross-project   | Platform-agnostic Cucumber `.feature` behavior specs                    | Platform-specific step code or UI mechanics            |
| `specs/`      | Cross-project   | Specifications for repo organization, Android features, and website/SSG | Source code or build artifacts                         |
| `scripts/`    | Developer UX    | Thin convenience wrappers delegating into `apps/<app>/`                 | App business logic, secrets, keystores                 |

---

## 3. App Boundaries & Contracts

Every application under `apps/<name>/` MUST follow these rules:

- **Direct usability:** Each app directory MUST build, lint, and test cleanly from inside `apps/<name>/` (e.g., opening `apps/android/` directly in Android Studio).
- **Pinned toolchains:** Every app MUST pin its build/runtime toolchain and dependency versions (e.g., Gradle wrapper + version catalog in `apps/android/`, pinned toolchain/lockfile in `apps/web/`).
- **Gitignored outputs & local config:** Generated build directories (Gradle `build/`, static site output) and machine-local configs (`local.properties`) MUST stay gitignored and excluded from Prettier.
- **Shared legal consumption:** Both `apps/android/` and `apps/web/` MUST consume root [`PRIVACY.md`](../PRIVACY.md) and [`TERMS.md`](../TERMS.md) at build time rather than committing copies.
- **Layered formatting:** Root `.editorconfig` and Prettier format shared text/data files across the repo. Language- or framework-specific formatting and static analysis remain owned by each app, and any template syntax incompatible with Prettier MUST be listed in [`.prettierignore`](../.prettierignore).
- **Shared values:** All apps in the monorepo uphold Morsel's privacy-first stance (no third-party analytics, tracking beacons, or ad scripts).

---

## 4. CI, Dependency Updates & Commits

- **Always-run CI behind one gate:** All repo-wide, Android, and website check jobs run unconditionally on every `push` to `main`, `pull_request`, and `merge_group` in [`.github/workflows/ci.yml`](../.github/workflows/ci.yml) (no path-based skipping). Every check job feeds into the single `ci-required` gate job.
- **Isolated job scopes:** Repo-wide checks (`actions.lock`, Prettier, `commitlint`) run at repo root; app check jobs execute with their working directory set to `apps/<app>`.
- **Separate deploy workflows:** App deployments (such as future website deploys) live in dedicated workflows separate from `ci.yml`, with least-privilege permissions, concurrency control, and environment URLs.
- **Scoped Dependabot:** [`.github/dependabot.yml`](../.github/dependabot.yml) points each package ecosystem at its owning directory (`/` for GitHub Actions and root `npm`; `/apps/android` for Gradle; `/apps/web` if the future SSG uses a supported ecosystem).
- **Commit conventions:** Conventional Commits remain enforced by `commitlint`. Scopes stay optional; recommended scopes are `android`, `web`, `specs`, `ci`, and `repo`.
