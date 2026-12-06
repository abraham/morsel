# Marketing Website Specification

## 1. Purpose & Principles

This specification defines the marketing and legal website for **Morsel** at **`https://morsel.fyi`**, located in `apps/web/` per [`monorepo-layout.md`](./monorepo-layout.md), built with **Eleventy (`@11ty/eleventy`)**, and deployed to **Firebase Hosting**.

The key words **MUST**, **MUST NOT**, **SHOULD**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Core Principles

1. **Calm brand parity:** The website carries Morsel's warm, editorial, non-judgmental identity from [`ui-style.md`](./ui-style.md)—Warm Sage & Stone palette, light/dark parity, and sentence-case copy—without diet-app clichés or hype.
2. **Strict privacy by default:** Zero analytics scripts, tracking pixels, advertising tags, cookies, or third-party font/script CDNs. All assets are self-hosted and statically served.
3. **Static-first, zero required JavaScript:** Pages MUST render and function completely without client-side JavaScript.
4. **Single source of truth for legal pages:** `/privacy` and `/terms` MUST render directly from root [`PRIVACY.md`](../PRIVACY.md) and [`TERMS.md`](../TERMS.md) at build time without duplicating files or altering their Markdown syntax.
5. **Accessible & fast:** Semantic HTML, keyboard navigability, WCAG 2.2 AA contrast, responsive layout from `320px` upward, and minimal asset weight.

---

## 2. Routes & Content

| Route        | Source                                 | Purpose                                                                                             |
| ------------ | -------------------------------------- | --------------------------------------------------------------------------------------------------- |
| `/`          | `apps/web/src/index.*`                 | Marketing landing page: value proposition, primary Android download CTA, key features, privacy card |
| `/changelog` | Root [`CHANGELOG.md`](../CHANGELOG.md) | Release history and notable updates linked from the header, download CTA, and footer                |
| `/privacy`   | Root [`PRIVACY.md`](../PRIVACY.md)     | Privacy Policy linked from the app (`LegalDocument.PRIVACY_POLICY`) and footer                      |
| `/terms`     | Root [`TERMS.md`](../TERMS.md)         | Terms of Service linked from the app (`LegalDocument.TERMS_OF_SERVICE`) and footer                  |
| `/404.html`  | `apps/web/src/404.*`                   | Branded not-found page linking back to `/`                                                          |

The build MUST also emit `/robots.txt`, `/sitemap.xml`, favicons, and basic Open Graph / `<meta name="description">` metadata (using self-hosted static images).

### Landing Page Structure (`/`)

- **Header:** Brand wordmark/icon and quiet navigation links (features anchor, Privacy, GitHub/download).
- **Hero:** Concise headline, short summary explaining Morsel as a calm, private, offline-first Android food journal, primary download CTA (configured via site data so it can point to GitHub Releases, Play Store, or a pre-release link without template edits), and optional static app visual.
- **Core features:** Concise sections covering fast photo/text logging, day/week/month calendar log, meal planning & shopping list, Healthy Eating Plate balance highlights, optional on-device AI, and optional end-to-end encrypted WebDAV device sync.
- **Privacy & encryption callout:** Plain-language summary of on-device encryption, EXIF stripping, zero accounts/cloud servers, and offline-first defaults, linking to `/privacy`.
- **Footer:** Links to `/privacy`, `/terms`, and the source repository.

---

## 3. Visual Design & Accessibility

- **Color tokens:** Define CSS custom properties mirroring the Warm Sage & Stone palette in [`ui-style.md`](./ui-style.md) (`#2E5E4E` primary / `#FBF9F5` surface / `#F5F3EE` cards in light mode; `#97D4BC` primary / `#121513` surface / `#1A1D1B` cards in dark mode) using `@media (prefers-color-scheme: dark)`.
- **Typography:** System sans-serif stack (`system-ui, -apple-system, Roboto, sans-serif`)—zero external font requests. Headings, navigation, and buttons use sentence case.
- **Layout & motion:** Fluid responsive layout with readable line length (`max-width` prose measure on legal pages), tonal card separation over heavy drop shadows, and `@media (prefers-reduced-motion: reduce)` honored for any transitions.
- **Accessibility:** Single `<h1>` per page, ordered headings, skip-to-content link, visible `:focus-visible` outlines, descriptive `alt` text for images, and `>= 4.5:1` body text contrast in both themes.

---

## 4. Eleventy Architecture (`apps/web/`)

`apps/web/` is a self-contained Node/Eleventy project adhering to [`monorepo-layout.md`](./monorepo-layout.md):

```text
apps/web/
├── eleventy.config.js       # Eleventy config (input: src, output: _site, passthrough assets)
├── firebase.json            # Firebase Hosting config (public: _site, cleanUrls, headers)
├── .firebaserc              # Firebase project alias mapping
├── package.json             # engines.node: "26" (matching repo root), pinned Eleventy deps
├── package-lock.json        # Committed lockfile for apps/web
├── src/
│   ├── _data/               # Site metadata (URL, CTA links) & root legal Markdown loader
│   ├── _includes/           # Base layout, legal page layout, header/footer partials
│   ├── assets/              # Self-hosted CSS, SVG icons, optimized images/favicons
│   ├── index.njk            # Landing page
│   ├── privacy.njk          # Renders root PRIVACY.md at /privacy/index.html
│   ├── terms.njk            # Renders root TERMS.md at /terms/index.html
│   ├── 404.njk              # Not-found page
│   ├── robots.njk           # Emits /robots.txt
│   └── sitemap.njk          # Emits /sitemap.xml
└── _site/                   # Gitignored generated static output
```

### Toolchain & Build Rules

- **Node version parity:** `apps/web/package.json` MUST set `"engines": { "node": "26" }`, matching the root [`package.json`](../package.json).
- **Independent dependencies:** `apps/web/` maintains its own `package.json` and `package-lock.json` (no root npm workspaces).
- **Legal document ingestion:** Eleventy reads `../../PRIVACY.md` and `../../TERMS.md` at build time (failing the build if either file is missing) and renders them into `/privacy` and `/terms` using Markdown rendering without modifying the root files or breaking Android's `LegalMarkdownParser`.
- **Standard scripts in `apps/web/package.json`:**
  - `start` — local Eleventy dev server with live reload (`eleventy --serve`).
  - `build` — clean production static build into `_site/`.
  - `check` — builds `_site/` and verifies required outputs (`/index.html`, `/privacy/index.html`, `/terms/index.html`, `/404.html`, `/sitemap.xml`, `/robots.txt`) and internal links.
- **Ignores:** Add `apps/web/_site/` to root [`.gitignore`](../.gitignore), and add `apps/web/_site/`, `apps/web/package-lock.json`, and `apps/web/src/**/*.njk` to [`.prettierignore`](../.prettierignore) so Prettier formats CSS/JS/JSON/MD in `apps/web/` while skipping generated output and Nunjucks templates.

---

## 5. Firebase Hosting Configuration

`apps/web/firebase.json` configures Firebase Hosting for `morsel.fyi`:

- **`public: "_site"`**, **`cleanUrls: true`**, **`trailingSlash: false`** — ensures `https://morsel.fyi/privacy` and `https://morsel.fyi/terms` resolve directly without `.html` suffixes, matching the URLs embedded in the Android app.
- **Security headers** on all routes (`/**`):
  - `Content-Security-Policy`: `default-src 'none'; style-src 'self'; img-src 'self' data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'` (strict zero-script static policy; tighten/adjust only if an interactive feature explicitly requires it).
  - `X-Content-Type-Options: nosniff`
  - `Referrer-Policy: no-referrer`
  - `Permissions-Policy: camera=(), geolocation=(), microphone=(), interest-cohort=()`
- **Cache headers:** Long-lived caching for static assets under `/assets/**`; `no-cache` (or short revalidation) for HTML pages so legal and release updates propagate promptly.
- **Custom domain:** `morsel.fyi` (with `www.morsel.fyi` redirecting to `morsel.fyi`) configured in Firebase Hosting with automatic TLS.

---

## 6. CI, Deployment & Dependency Updates

### 6.1 Continuous Integration ([`.github/workflows/ci.yml`](../.github/workflows/ci.yml))

Add a `web-build` job that runs unconditionally on every `push` to `main`, `pull_request`, and `merge_group`, and add it to `ci-required`'s `needs` list:

- `defaults.run.working-directory: apps/web`
- `actions/setup-node` with `node-version-file: apps/web/package.json`, `cache: npm`, and `cache-dependency-path: apps/web/package-lock.json`
- Runs `npm ci --no-audit --no-fund` and `npm run check` (build + output/link verification).

### 6.2 Deployment (`.github/workflows/deploy.yml` & `.github/workflows/preview.yml`)

Create dedicated deployment workflows separate from `ci.yml` that authenticate with **`abraham/firebase-wif`** (pinned to a full release tag, using Workload Identity Federation — never `FIREBASE_TOKEN` or service account key secrets):

- **Shared setup:** `defaults.run.working-directory: apps/web`, `permissions: { contents: read, id-token: write }`, `actions/setup-node` reading `apps/web/package.json`, `npm ci --no-audit --no-fund`, `npm run build`, and `abraham/firebase-wif` using `vars.FIREBASE_WIF_PROVIDER` and `vars.FIREBASE_WIF_SERVICE_ACCOUNT`.
- **Production (`deploy` job):** Runs on `push` to `main`, `environment: { name: production, url: https://morsel.fyi }`, `concurrency: { group: deploy-production, cancel-in-progress: false }`, and runs `firebase-tools deploy --only hosting --non-interactive`.
- **Pull request previews (`preview` job):** Runs on `pull_request` when `github.event.pull_request.head.repo.full_name == github.repository` (skipping untrusted forks), `environment: { name: preview, url: ${{ steps.deploy.outputs.url }} }`, `concurrency: { group: deploy-preview-${{ github.event.pull_request.number }}, cancel-in-progress: true }`, and deploys an expiring channel (`hosting:channel:deploy "pr-${{ github.event.number }}" --expires 7d`).

### 6.3 Actions Lockfile & Dependabot

- Run `gh actions-lock` and verify with `gh actions-lock --verify` whenever workflow files change.
- Add an `npm` update entry scoped to `directory: '/apps/web'` in [`.github/dependabot.yml`](../.github/dependabot.yml).
