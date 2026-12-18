import { computed, effect, inject, NgZone, signal, untracked } from '@angular/core';
import { Auth } from '../../../core/services/auth';
import { API_BASE_URL } from '../../../core/tokens/api-base-url.token';

const RECHECK_INTERVAL_MS = 30_000;

export function watchOrderUpdates(
  restaurantId: () => string | undefined,
  blocked: () => boolean,
  recheck: () => void,
): () => boolean {
  const auth = inject(Auth);
  const zone = inject(NgZone);
  const proxied = inject(API_BASE_URL).replace(/\/+$/, '') === '/api';
  const revision = auth.sessionRevision;
  const activeSite = computed(() => auth.profile() && auth.sessionRevision === revision ? restaurantId() : undefined);
  const pending = signal(false);

  effect((onCleanup) => {
    const site = activeSite();
    pending.set(false);
    if (!site || !/^[1-9][0-9]{0,18}$/.test(site) || typeof window === 'undefined') return;

    const invalidate = () => {
      if (activeSite() === site) pending.set(true);
    };
    const source = proxied && typeof window.EventSource === 'function'
      ? new window.EventSource(`${window.location.origin}/api/auth/session/order-updates/${site}`)
      : undefined;
    source?.addEventListener('orders-invalidated', invalidate);
    // A heartbeat says nothing about Kafka or changes without an event.
    const timer = zone.runOutsideAngular(() => window.setInterval(invalidate, RECHECK_INTERVAL_MS));

    onCleanup(() => {
      source?.removeEventListener('orders-invalidated', invalidate);
      source?.close();
      window.clearInterval(timer);
    });
  });

  effect(() => {
    if (!activeSite() || !pending() || blocked()) return;
    pending.set(false);
    untracked(recheck);
  });

  return () => {
    const invalidated = pending();
    pending.set(false);
    return invalidated;
  };
}
