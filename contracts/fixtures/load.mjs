import { readFileSync } from 'node:fs';
import { parse } from 'yaml';
import http from './http.json' with { type: 'json' };
import identities from './identities.json' with { type: 'json' };

export const openapi = parse(readFileSync(new URL('../openapi.yaml', import.meta.url), 'utf8'));

export const operations = new Map(
  Object.entries(openapi.paths).flatMap(([path, item]) =>
    Object.entries(item)
      .filter(([, operation]) => operation.operationId)
      .map(([method, operation]) => [
        operation.operationId,
        { method, path, operation, parameters: [...(item.parameters ?? []), ...(operation.parameters ?? [])] },
      ]),
  ),
);

export const exchanges = [
  ...Object.entries(identities).map(([actor, body]) => ({
    name: `me-${actor}`,
    actor,
    operationId: 'getMe',
    response: { status: 200, body },
  })),
  ...http,
];

export function getExchange(name) {
  const exchange = exchanges.find(item => item.name === name);
  if (!exchange) throw new Error(`Fixture HTTP desconocida: ${name}`);

  const { operationId, actor, parameters = {}, body, response } = structuredClone(exchange);
  const { method, path } = operations.get(operationId);
  const pathname = path.replace(/\{([^}]+)\}/g, (_, key) => {
    if (!Object.hasOwn(parameters.path ?? {}, key)) throw new Error(`Falta ${key} en ${name}`);
    return encodeURIComponent(parameters.path[key]);
  });
  const query = new URLSearchParams(parameters.query).toString();
  const contentType = response.status >= 400 ? 'application/problem+json' : 'application/json';

  return {
    actor,
    request: {
      method: method.toUpperCase(),
      url: query ? `${pathname}?${query}` : pathname,
      headers: { ...(body === undefined ? {} : { 'Content-Type': 'application/json' }), ...parameters.header },
      body,
    },
    response: {
      status: response.status,
      headers: { ...(response.body === undefined ? {} : { 'Content-Type': contentType }), ...response.headers },
      body: response.body,
    },
  };
}
