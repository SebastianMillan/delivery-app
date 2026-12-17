import assert from 'node:assert/strict';
import { createHash, createPublicKey, randomBytes, verify } from 'node:crypto';
import { after, before, test } from 'node:test';
import { chromium } from 'playwright';

const origin = 'http://localhost:8180';
const issuer = `${origin}/realms/delivery-sandbox`;
const callbacks = 'http://localhost:8280';
const web = { id: 'delivery-web', redirect: `${callbacks}/api/login/oauth2/code/keycloak` };
const mobile = [
  { id: 'delivery-customer', redirect: `${callbacks}/mobile/customer/oidc` },
  { id: 'delivery-rider', redirect: `${callbacks}/mobile/rider/oidc` },
];
const randomValue = () => randomBytes(32).toString('base64url');
const sha256 = (value) => createHash('sha256').update(value).digest('base64url');

let discovery;
let keys;
let browser;
before(async () => {
  const response = await request(`${issuer}/.well-known/openid-configuration`);
  assert.equal(response.status, 200);
  discovery = await response.json();
  assert.equal(discovery.issuer, issuer);
  assert.equal(discovery.authorization_endpoint, `${issuer}/protocol/openid-connect/auth`);
  assert.equal(discovery.token_endpoint, `${issuer}/protocol/openid-connect/token`);
  assert.equal(discovery.jwks_uri, `${issuer}/protocol/openid-connect/certs`);
  const jwks = await request(discovery.jwks_uri);
  assert.equal(jwks.status, 200);
  ({ keys } = await jwks.json());
});
after(async () => { await browser?.close(); });

function request(url, options = {}) {
  return fetch(url, { redirect: 'manual', signal: AbortSignal.timeout(10_000), ...options });
}

function authorizationUrl(client, params) {
  const url = new URL(discovery.authorization_endpoint);
  url.search = new URLSearchParams({
    client_id: client.id,
    redirect_uri: client.redirect,
    response_type: 'code',
    scope: 'openid',
    ...params,
  });
  return url;
}

async function authorize(client) {
  const verifier = randomValue();
  const state = randomValue();
  const nonce = randomValue();
  const url = authorizationUrl(client, {
    code_challenge_method: 'S256', code_challenge: sha256(verifier), state, nonce,
  });
  const password = process.env.AUTH_SANDBOX_USER_PASSWORD;
  assert.ok(password, 'Set AUTH_SANDBOX_USER_PASSWORD from the local sandbox.');
  browser ??= await chromium.launch();
  const page = await browser.newPage();
  page.setDefaultTimeout(10_000);
  try {
    await page.route('**/*', (route) =>
      new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
    );
    const formUrl = new URL(`${issuer}/login-actions/authenticate`);
    const isLoginForm = (url) => url.origin === origin && url.pathname === formUrl.pathname;
    let login;
    // Capture Keycloak's real redirect before Chromium can follow it to a callback.
    await page.route(isLoginForm, async (route) => {
      login = await route.fetch({ maxRedirects: 0 });
      await route.fulfill({ contentType: 'text/plain', body: 'Sandbox callback captured' });
    });
    await page.goto(url.href);
    await page.getByLabel('Username', { exact: true }).fill('sandbox.user');
    await page.getByLabel('Password', { exact: true }).fill(password);
    const submitted = page.waitForResponse((response) =>
      response.request().method() === 'POST' && isLoginForm(new URL(response.url())),
    );
    await page.getByRole('button', { name: 'Sign In', exact: true }).click();
    await submitted;
    assert.equal(login.status(), 302);
    const callback = new URL(login.headers().location);
    assert.equal(`${callback.origin}${callback.pathname}`, client.redirect);
    assert.equal(callback.searchParams.get('state'), state);
    assert.equal(callback.searchParams.has('error'), false);
    const code = callback.searchParams.get('code');
    assert.ok(code);
    return { code, verifier, nonce };
  } finally {
    await page.close();
  }
}

function token(client, params, basicAuth) {
  const headers = basicAuth ? { Authorization: `Basic ${basicAuth}` } : {};
  const body = new URLSearchParams({ client_id: client.id, ...params });
  return request(discovery.token_endpoint, { method: 'POST', headers, body });
}

function exchange(client, { code, verifier }, basicAuth) {
  return token(client, {
    grant_type: 'authorization_code', redirect_uri: client.redirect, code, code_verifier: verifier,
  }, basicAuth);
}

function claims(jwt) {
  const [headerPart, claimsPart, signature] = jwt.split('.');
  const header = JSON.parse(Buffer.from(headerPart, 'base64url'));
  assert.equal(header.alg, 'RS256');
  const jwk = keys.find(({ kid }) => kid === header.kid);
  assert.ok(jwk);
  assert.ok(verify('RSA-SHA256', Buffer.from(`${headerPart}.${claimsPart}`),
    createPublicKey({ format: 'jwk', key: jwk }), Buffer.from(signature, 'base64url')));
  const payload = JSON.parse(Buffer.from(claimsPart, 'base64url'));
  assert.equal(payload.iss, issuer);
  assert.ok(payload.exp > Date.now() / 1000);
  assert.ok(payload.sub);
  return payload;
}

async function assertTokenError(response, status, error) {
  assert.equal(response.status, status);
  assert.equal((await response.json()).error, error);
}

test('discovery anuncia código de autorización, S256 y una clave de firma', () => {
  assert.ok(discovery.response_types_supported.includes('code'));
  assert.ok(discovery.code_challenge_methods_supported.includes('S256'));
  assert.ok(discovery.token_endpoint_auth_methods_supported.includes('client_secret_basic'));
  assert.ok(keys.some(({ use, alg }) => use === 'sig' && alg === 'RS256'));
});

test('el proveedor rechaza redirects ajenos y un callback de otra app', async () => {
  const pkce = { code_challenge_method: 'S256', code_challenge: sha256(randomValue()) };
  for (const [index, client] of [web, ...mobile].entries()) {
    const anotherApp = mobile[index === 1 ? 1 : 0];
    for (const redirect of [`${client.redirect}/extra`, client.redirect.replace(':8280', ':8281'), anotherApp.redirect]) {
      const response = await request(authorizationUrl({ ...client, redirect }, pkce));
      assert.equal(response.status, 400);
      assert.equal(response.headers.has('location'), false);
    }
  }
});

test('web necesita autenticación de cliente y devuelve un ID token firmado', async () => {
  const secret = process.env.AUTH_SANDBOX_WEB_SECRET;
  assert.ok(secret, 'Set AUTH_SANDBOX_WEB_SECRET from the local sandbox.');
  const flow = await authorize(web);
  const basic = (value) => Buffer.from(`${web.id}:${value}`).toString('base64');
  await assertTokenError(await exchange(web, flow), 401, 'unauthorized_client');
  await assertTokenError(await exchange(web, flow, basic(randomValue())), 401, 'unauthorized_client');
  const response = await exchange(web, flow, basic(secret));
  assert.equal(response.status, 200);
  const tokens = await response.json();
  const id = claims(tokens.id_token);
  assert.equal(id.aud, web.id);
  assert.equal(id.nonce, flow.nonce);
});

for (const client of mobile) {
  test(`${client.id} exige S256 y rechaza el verificador incorrecto`, async () => {
    for (const params of [{}, { code_challenge_method: 'plain', code_challenge: randomValue() }]) {
      const response = await request(authorizationUrl(client, params));
      assert.equal(response.status, 302);
      const target = new URL(response.headers.get('location'));
      assert.equal(`${target.origin}${target.pathname}`, client.redirect);
      assert.equal(target.searchParams.get('error'), 'invalid_request');
      assert.equal(target.searchParams.has('code'), false);
    }
    const flow = await authorize(client);
    await assertTokenError(await exchange(client, { ...flow, verifier: randomValue() }), 400, 'invalid_grant');
  });

  test(`${client.id} canjea sin secreto, recibe audiencia de API y rota el refresh token`, async () => {
    const flow = await authorize(client);
    const response = await exchange(client, flow);
    assert.equal(response.status, 200);
    const tokens = await response.json();
    const id = claims(tokens.id_token);
    const access = claims(tokens.access_token);
    assert.equal(id.aud, client.id);
    assert.equal(id.nonce, flow.nonce);
    assert.equal(access.sub, id.sub);
    assert.equal(access.aud, 'delivery-api-sandbox');
    assert.equal(access.realm_access, undefined);
    assert.equal(access.resource_access, undefined);

    assert.ok(tokens.refresh_token);
    const refresh = { grant_type: 'refresh_token', refresh_token: tokens.refresh_token };
    const renewed = await token(client, refresh);
    assert.equal(renewed.status, 200);
    const rotated = await renewed.json();
    assert.ok(rotated.refresh_token && rotated.refresh_token !== tokens.refresh_token);
    assert.equal(claims(rotated.access_token).sub, id.sub);
    await assertTokenError(await token(client, refresh), 400, 'invalid_grant');
  });
}
