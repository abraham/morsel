import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import MarkdownIt from 'markdown-it';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, '../../../..');

const md = new MarkdownIt({
  html: false,
  linkify: true,
  typographer: false,
});

export default function () {
  const filePath = path.join(repoRoot, 'CHANGELOG.md');
  if (!fs.existsSync(filePath)) {
    throw new Error(`Required root changelog document not found: ${filePath}`);
  }
  const markdown = fs.readFileSync(filePath, 'utf8');
  return {
    html: md.render(markdown),
  };
}
