// Fails when messages/vi.json and messages/en.json do not have exactly the same keys,
// or when a value is empty. Run in CI: npm run i18n:check
import { readFileSync } from "node:fs";

const load = (lang) => JSON.parse(readFileSync(new URL(`../messages/${lang}.json`, import.meta.url), "utf8"));
const flatten = (obj, prefix = "") =>
  Object.entries(obj).flatMap(([k, v]) =>
    v && typeof v === "object" ? flatten(v, `${prefix}${k}.`) : [[`${prefix}${k}`, v]],
  );

const files = { vi: new Map(flatten(load("vi"))), en: new Map(flatten(load("en"))) };
const problems = [];
for (const [a, b] of [["vi", "en"], ["en", "vi"]]) {
  for (const key of files[a].keys()) if (!files[b].has(key)) problems.push(`${b}.json is missing "${key}"`);
}
for (const [lang, map] of Object.entries(files)) {
  for (const [key, value] of map) if (typeof value !== "string" || !value.trim()) problems.push(`${lang}.json has an empty "${key}"`);
}
if (problems.length) {
  console.error(problems.join("\n"));
  process.exit(1);
}
console.log(`i18n ok: ${files.vi.size} keys in vi and en`);
