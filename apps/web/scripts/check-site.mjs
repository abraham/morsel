import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const siteDir = path.resolve(__dirname, '../_site');

const featureScreenshots = [
  'feature-logging',
  'feature-calendar-log',
  'feature-meal-planning',
  'feature-meal-balance',
  'feature-on-device-ai',
  'feature-device-sync',
].flatMap((name) => [`assets/screenshots/${name}-light.webp`, `assets/screenshots/${name}-dark.webp`]);

const requiredFiles = [
  'index.html',
  'changelog/index.html',
  'privacy/index.html',
  'terms/index.html',
  '404.html',
  'robots.txt',
  'sitemap.xml',
  'assets/styles.css',
  'assets/favicon.svg',
  'assets/og-image.png',
  ...featureScreenshots,
];

const errors = [];

for (const rel of requiredFiles) {
  const full = path.join(siteDir, rel);
  if (!fs.existsSync(full) || fs.statSync(full).size === 0) {
    errors.push(`Missing or empty output file: ${rel}`);
  }
}

function collectHtmlFiles(dir) {
  const results = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      results.push(...collectHtmlFiles(full));
    } else if (entry.name.endsWith('.html')) {
      results.push(full);
    }
  }
  return results;
}

function resolvesInSite(urlPath) {
  const clean = urlPath.split('#')[0].split('?')[0];
  if (!clean || clean === '/') {
    return fs.existsSync(path.join(siteDir, 'index.html'));
  }
  const trimmed = clean.replace(/^\/+/, '').replace(/\/+$/, '');
  return (
    fs.existsSync(path.join(siteDir, trimmed)) ||
    fs.existsSync(path.join(siteDir, `${trimmed}.html`)) ||
    fs.existsSync(path.join(siteDir, trimmed, 'index.html'))
  );
}

if (errors.length === 0) {
  const siteData = JSON.parse(fs.readFileSync(path.resolve(__dirname, '../src/_data/site.json'), 'utf8'));
  const indexHtml = fs.readFileSync(path.join(siteDir, 'index.html'), 'utf8');
  if (!indexHtml.includes(`href="${siteData.download.href}"`)) {
    errors.push(`index.html is missing download CTA link to ${siteData.download.href}`);
  }
  const expectedOgImage = `${siteData.url}${siteData.socialImage.path}`;
  if (!indexHtml.includes(`property="og:image" content="${expectedOgImage}"`)) {
    errors.push(`index.html is missing og:image meta tag pointing to ${expectedOgImage}`);
  }
  if (!indexHtml.includes('name="twitter:card" content="summary_large_image"')) {
    errors.push('index.html is missing summary_large_image twitter:card meta tag');
  }

  const changelogHtml = fs.readFileSync(path.join(siteDir, 'changelog/index.html'), 'utf8');
  if (!changelogHtml.includes('<h1>Changelog</h1>')) {
    errors.push('changelog/index.html is missing expected Changelog heading from root CHANGELOG.md');
  }

  const privacyHtml = fs.readFileSync(path.join(siteDir, 'privacy/index.html'), 'utf8');
  if (!privacyHtml.includes('<h1>Privacy Policy</h1>')) {
    errors.push('privacy/index.html is missing expected Privacy Policy heading from root PRIVACY.md');
  }

  const termsHtml = fs.readFileSync(path.join(siteDir, 'terms/index.html'), 'utf8');
  if (!termsHtml.includes('<h1>Terms of Service</h1>')) {
    errors.push('terms/index.html is missing expected Terms of Service heading from root TERMS.md');
  }

  const attrRe = /\b(?:href|src|srcset)="(\/[^"]*)"/g;
  for (const htmlFile of collectHtmlFiles(siteDir)) {
    const rel = path.relative(siteDir, htmlFile);
    const html = fs.readFileSync(htmlFile, 'utf8');

    const h1Matches = html.match(/<h1\b/gi) ?? [];
    if (h1Matches.length !== 1) {
      errors.push(`${rel}: expected exactly 1 <h1>, found ${h1Matches.length}`);
    }

    if (/<script\b/i.test(html)) {
      errors.push(`${rel}: contains a <script> tag (site must remain zero-JS static HTML)`);
    }

    for (const match of html.matchAll(attrRe)) {
      const target = match[1];
      if (!resolvesInSite(target)) {
        errors.push(`${rel}: broken internal target "${target}"`);
      }
    }
  }
}

if (errors.length > 0) {
  console.error('Site verification failed:');
  for (const error of errors) {
    console.error(`  - ${error}`);
  }
  process.exit(1);
}

console.log(`Verified ${requiredFiles.length} required outputs and all internal links in _site/.`);
