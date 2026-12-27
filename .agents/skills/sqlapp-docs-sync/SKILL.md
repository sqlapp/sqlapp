---
name: sqlapp-docs-sync
description: Update sqlapp documentation and keep the Japanese translations and the translation manifest in step. Use after changing any page under docs/, a module README or the root README, and for requests such as "ドキュメントを更新して", "日本語訳を同期して", "翻訳のSTALEを直して" or "manifestを更新して". Covers which pages are translated, the drift rules for code and identifiers, accepting hashes without accepting the work of others, and the documentation checks.
metadata:
  internal: true
---

# Synchronize documentation and translations

English pages are the source. Japanese pages are at the same path under
`site/translations/ja/`. `site/translations/manifest.json` records the SHA-256 of the
English text that each translation was reviewed against. `site/README.md` has the details.

## 1. Change the English page

- Describe what the code does now. Check names, defaults and versions in the source.
- Keep the path and the existing headings: links use them.
- Before 1.0 an incompatible change also needs an entry in `docs/upgrading.md`.
- A new page needs a link from its section `README.md`, and from `docs/README.md` where the
  section lists its pages. A new user guide also needs an entry in `site/config.mjs`.

## 2. Find out whether the page is translated

| Page | Japanese page |
|---|---|
| `docs/**` except `docs/development/` and `docs/compatibility-history.md`, and the root pages | Required |
| `docs/development/`: `README.md`, `architecture.md`, `build-and-test.md`, `design-principles.md`, `roadmap.md`, `ai-guide.md` | Required |
| Other pages in `docs/development/` | Not published and not checked. If a Japanese file exists, update it too; do not create one |
| `sqlapp-*/README.md`, `sqlapp-*/DATA_TYPES.md` | Optional; one that exists must be current |

`site/scripts/source-documents.mjs` decides this. Check it if in doubt.

## 3. Translate the change

Edit only the parts that changed in English: `git diff HEAD -- <page>`. The check fails with
`CODE/IDENTIFIER DRIFT` unless both pages have:

- the same fenced code blocks, in the same order and byte for byte, comments included;
- the same inline code spans, **each the same number of times**. Do not repeat an
  identifier for clarity, drop one, or put backticks around a word that has none in
  English.

Also:

- Add the English id to a translated heading: `## 設定 {#settings}`.
- Keep relative links as they are; both pages have the same path.
- Write natural Japanese in the style of the page. Translate the meaning, not word by word,
  and keep the limits: "not tested on ..." must not get weaker.

## 4. Check, then accept only your pages

```shell
cd site
node scripts/translations.mjs
```

This needs Node.js but no `npm install`. `STALE` on your page is expected now: it means that
the code matches and the hash is old.

`node scripts/translations.mjs --accept` accepts **every** translation whose code matches,
also a page that somebody else changed in English and has not translated yet. The error is
then hidden. So:

1. If the check lists only your pages as `STALE`, `--accept` is safe.
2. Otherwise change only your entries in `manifest.json`:

   ```shell
   python -B .agents/skills/sqlapp-docs-sync/scripts/accept_pages.py docs/gradle-plugin/index-usage.md
   ```

   Run it from the repository root. It writes the entries of the named pages and leaves
   the others alone.

Run the check again. Your pages must no longer be listed. Report `STALE` pages of others;
do not accept them.

## 5. Other checks

```shell
python -B scripts/check_documentation.py
```

It checks links, heading anchors and that every page can be reached from `docs/README.md`.
For changes in `site/` itself also run `npm test` in `site`. `npm run build` needs the
demo output and is only necessary for navigation or layout changes.

When a task, property or page that `skills/sqlapp` names has changed, update the skill and
run `./gradlew :sqlapp-gradle-plugin:test --tests '*SkillExamplesTest'`. When `sqlapp-jdbc` or its
guide has changed, do the same with `skills/sqlapp-jdbc` and
`./gradlew :sqlapp-jdbc-spring-boot-starter:test --tests '*SkillExamplesTest'`.

## Working tree

- Files can have CRLF or LF. Keep the ending that the file has. In Git Bash on Windows,
  `sed -i` silently changes CRLF to LF.
- `manifest.json` is often changed by several people at once. When you commit, include only
  your own entries.

## Report

Name the changed English pages, the translated pages, the result of each check, and the
stale or missing translations that remain.
