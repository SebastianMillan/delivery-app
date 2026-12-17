import { spawnSync } from 'node:child_process';
import { existsSync } from 'node:fs';

const apiUrlError =
  'Define CUSTOMER_API_BASE_URL con una URL HTTPS absoluta accesible desde el dispositivo, sin credenciales, consulta ni fragmento.';
const localHostname =
  /^(?:(?:.+\.)?localhost|127(?:\.\d+){3}|0\.0\.0\.0|\[::(?:1|ffff:7f[\da-f]{2}:[\da-f]+)?\])$/;

export function nativeApiBaseUrl(value = '') {
  const url = URL.parse(value);
  if (!url || !/^https:\/\/[^/@]+(?:\/|$)/i.test(value) || /[\s\\?#]/.test(value)) {
    throw new Error(apiUrlError);
  }

  const hostname = url.hostname.replace(/\.$/, '');
  if (localHostname.test(hostname)) {
    throw new Error(apiUrlError);
  }

  return url.href.replace(/\/+$/, '');
}

function run(bin, args) {
  const result = spawnSync(process.execPath, [`node_modules/${bin}`, ...args], {
    stdio: 'inherit',
  });
  if (result.error) {
    throw result.error;
  }
  if (result.status !== 0) {
    process.exit(result.status ?? 1);
  }
}

function main() {
  const [platform, ...extraArgs] = process.argv.slice(2);
  if (!['android', 'ios'].includes(platform) || extraArgs.length) {
    throw new Error('Uso: npm run native:sync -- <android|ios>');
  }

  const apiBaseUrl = nativeApiBaseUrl(process.env.CUSTOMER_API_BASE_URL);
  run('@angular/cli/bin/ng.js', [
    'build',
    '--configuration=production',
    '--output-path=dist/native',
    '--define',
    `CUSTOMER_API_BASE_URL=${JSON.stringify(apiBaseUrl)}`,
  ]);
  // Capacitor runs sync as part of the first add.
  const args = existsSync(platform) ? ['sync', platform] : ['add', platform];
  run('@capacitor/cli/bin/capacitor', args);
}

if (import.meta.main) {
  try {
    main();
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
