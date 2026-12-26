import fs from 'node:fs';
import path from 'node:path';

// Keep staging and translation validation on the same source inventory.
// Contributor-only pages, internal design/parity notes and dated history logs
// stay on GitHub only: links to them from published pages are rewritten to
// GitHub links.
const INTERNAL_MODULE_PAGES = new Set(['AGENTS.md', 'CLAUDE.md', 'ENHANCEMENT_STATUS.md', 'INTEGRATION_TESTS.md']);
const INTERNAL_MODULES = new Set(['sqlapp-core-dialect-test']);
const PUBLISHED_DEVELOPMENT_PAGES = new Set([
  'README.md',
  'architecture.md',
  'build-and-test.md',
  'design-principles.md',
  'roadmap.md',
  'ai-guide.md'
]);
const GITHUB_ONLY_DOCS = new Set(['docs/compatibility-history.md']);

export function sourceDocuments(repo) {
  const walk = dir => fs.readdirSync(dir, { withFileTypes: true }).flatMap(entry =>
    entry.isDirectory() ? walk(path.join(dir, entry.name)) : [path.join(dir, entry.name)]);
  const sources = walk(path.join(repo, 'docs')).filter(file => {
    if (!file.endsWith('.md')) return false;
    const relative = path.relative(repo, file).replaceAll('\\', '/');
    if (GITHUB_ONLY_DOCS.has(relative)) return false;
    if (relative.startsWith('docs/development/')) {
      return PUBLISHED_DEVELOPMENT_PAGES.has(path.posix.basename(relative));
    }
    return true;
  });
  for (const entry of fs.readdirSync(repo, { withFileTypes: true })) {
    if (entry.isDirectory() && entry.name.startsWith('sqlapp-') && !INTERNAL_MODULES.has(entry.name)) {
      for (const name of fs.readdirSync(path.join(repo, entry.name)).filter(file => file.endsWith('.md') && !INTERNAL_MODULE_PAGES.has(file))) {
        sources.push(path.join(repo, entry.name, name));
      }
    }
  }
  for (const name of ['README.md', 'README.ja.md', 'CONTRIBUTING.md', 'LICENSE.md']) {
    const file = path.join(repo, name);
    if (fs.existsSync(file)) sources.push(file);
  }
  return sources;
}
