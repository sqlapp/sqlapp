import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../.generated/.vitepress/dist');
function walk(dir) {
  return fs.readdirSync(dir, { withFileTypes: true }).flatMap(e => e.isDirectory() ? walk(path.join(dir, e.name)) : [path.join(dir, e.name)]);
}
let references = 0;
const errors = [];
const ids = new Map();
// Inspect markup, not displayed/escaped source or raw script/style contents.
// Quoted attributes may contain >, and comments/CDATA are not elements.
function* openingTags(text) {
  const tokens = /<!--[\s\S]*?-->|<!\[CDATA\[[\s\S]*?\]\]>|<(script|style|textarea|title)\b(?:"[^"]*"|'[^']*'|[^'">])*?>[\s\S]*?<\/\1\s*>|<[A-Za-z][\w:.-]*(?:"[^"]*"|'[^']*'|[^'">])*?>/gi;
  for (const match of text.matchAll(tokens)) {
    if (match[0].startsWith('<!')) continue;
    yield match[0].match(/^<[A-Za-z][\w:.-]*(?:"[^"]*"|'[^']*'|[^'">])*?>/)[0];
  }
}
function attributes(tag) {
  return [...tag.matchAll(/\s+([\w:.-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))/g)]
    .map(match => [match[1].toLowerCase(), match[2] ?? match[3] ?? match[4]]);
}
function anchors(file) {
  if (!ids.has(file)) ids.set(file, new Set([...openingTags(fs.readFileSync(file, 'utf8'))]
    .flatMap(attributes).filter(([name]) => name === 'id').map(([, value]) => value)));
  return ids.get(file);
}
for (const file of walk(root).filter(f => /\.(html|svg)$/.test(f))) {
  const text = fs.readFileSync(file, 'utf8');
  if (/[A-Z]:\\Users\\|\/home\/runner\/work\/|jdbc:[^<>"\s]*password=/i.test(text)) errors.push(`Private path/connection in ${file}`);
  const links = [...openingTags(text)].flatMap(attributes)
    .filter(([name]) => name === 'href' || name === 'src' || name === 'xlink:href');
  for (const [, value] of links) {
    const href = value.replaceAll('&amp;', '&');
    if (/^(?:[a-z][a-z\d+.-]*:|\/\/)/i.test(href)) continue;
    const pathname = decodeURIComponent(href.split(/[?#]/)[0]);
    let target;
    if (pathname.startsWith('/')) {
      if (!pathname.startsWith('/sqlapp/')) { errors.push(`${file}: outside base ${href}`); continue; }
      target = path.join(root, pathname.slice('/sqlapp/'.length));
    } else target = pathname ? path.resolve(path.dirname(file), pathname) : file;
    if (pathname.endsWith('/')) target = path.join(target, 'index.html');
    references++;
    if (!fs.existsSync(target)) errors.push(`${file}: missing ${href}`);
    else if (/\.(html|svg)$/.test(target) && href.includes('#')) {
      const fragment = decodeURIComponent(href.slice(href.indexOf('#') + 1));
      if (fragment && !anchors(target).has(fragment)) errors.push(`${file}: missing anchor ${href}`);
    }
  }
}
if (errors.length) { console.error(errors.join('\n')); process.exitCode = 1; }
else console.log(`PASS: ${references} local HTML/SVG asset and page references under /sqlapp/.`);
