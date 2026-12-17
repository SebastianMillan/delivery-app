import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { test } from 'node:test';
import { nativeApiBaseUrl } from './native-sync.mjs';

test('normalizes HTTPS and preserves the API prefix and port', () => {
  assert.equal(nativeApiBaseUrl('https://API.staging.example:443/'), 'https://api.staging.example');
  assert.equal(
    nativeApiBaseUrl('https://api.staging.example:8443/api/v1///'),
    'https://api.staging.example:8443/api/v1',
  );
});

test('rejects invalid URLs for native packaging', () => {
  for (const value of [
    undefined,
    '/api',
    '//api.staging.example',
    'http://api.staging.example',
    'https:///api.staging.example',
    'https://localhost./api',
    'https://127.1',
    'https://[::1]',
    'https://[::ffff:127.0.0.1]',
    'https://user:password@api.staging.example',
    'https://api.staging.example/api?',
    'https://api.staging.example/api#fragment',
  ]) {
    assert.throws(() => nativeApiBaseUrl(value), /CUSTOMER_API_BASE_URL/, String(value));
  }
});

test('native sync fails at the entry point when the API URL is missing', () => {
  const result = spawnSync(process.execPath, ['scripts/native-sync.mjs', 'android'], {
    encoding: 'utf8',
    env: { ...process.env, CUSTOMER_API_BASE_URL: '' },
  });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /^Define CUSTOMER_API_BASE_URL/);
  assert.equal(result.stdout, '');
});
