import { writeFile } from 'node:fs/promises';
import { isDeepStrictEqual } from 'node:util';

const endpoint = process.argv[2] ?? 'http://127.0.0.1:8080/api-docs';
const output = process.argv[3] ?? new URL('../legacy/springdoc.json', import.meta.url);
const response = await fetch(endpoint, { signal: AbortSignal.timeout(15_000) });
if (!response.ok) throw new Error(`${endpoint}: HTTP ${response.status}`);

const spec = await response.json();
if (!spec.openapi?.startsWith('3.') || !spec.paths?.['/auth/login']) {
  throw new Error(`${endpoint}: se esperaba OpenAPI de la API actual`);
}

if (isDeepStrictEqual(spec.servers, [
  { url: new URL(endpoint).origin, description: 'Generated server url' },
])) {
  spec.servers[0].url = '/';
}

function sortKeys(value) {
  if (Array.isArray(value)) return value.map(sortKeys);
  if (value === null || typeof value !== 'object') return value;
  return Object.fromEntries(Object.keys(value).sort().map(key => [key, sortKeys(value[key])]));
}

await writeFile(output, `${JSON.stringify(sortKeys(spec), null, 2)}\n`);
