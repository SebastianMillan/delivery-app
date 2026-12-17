import assert from 'node:assert/strict';
import test from 'node:test';
import { SandboxCheckout } from './checkout.mjs';

const attempt = {
  id: 'checkout_mock',
  sessionId: 'cs_test_mock',
  intentId: 'pi_mock',
  amount: 1090,
  currency: 'eur',
  serviceDeadline: 600,
};

function fixture() {
  const session = {
    id: attempt.sessionId,
    metadata: { checkout_id: attempt.id },
    livemode: false,
    mode: 'payment',
    amount_total: attempt.amount,
    currency: attempt.currency,
    status: 'open',
    payment_status: 'unpaid',
    payment_intent: {
      id: attempt.intentId,
      status: 'requires_action',
      amount_received: 0,
      currency: attempt.currency,
      latest_charge: null,
    },
  };
  const refunds = new Map();
  const checkout = new SandboxCheckout(attempt, {
    readSession: () => session,
    createRefund({ key, charge, amount }) {
      if (!refunds.has(key)) {
        refunds.set(key, {
          id: `re_mock_${refunds.size + 1}`,
          charge,
          amount,
          currency: session.currency,
          status: 'pending',
        });
      }
      return refunds.get(key);
    },
    readRefund: (id) => [...refunds.values()].find((refund) => refund.id === id),
  });

  return {
    checkout,
    session,
    refunds,
    capture() {
      session.status = 'complete';
      session.payment_status = 'paid';
      session.payment_intent.status = 'succeeded';
      session.payment_intent.amount_received = session.amount_total;
      session.payment_intent.latest_charge = 'ch_mock';
    },
  };
}

function event(id, type, objectId = attempt.sessionId) {
  return { id, type, livemode: false, data: { object: { id: objectId } } };
}

test('SCA simulada: el retorno solo lee; la sesión pagada verificada crea un pedido', () => {
  const { checkout, capture } = fixture();
  checkout.notify(event('evt_unpaid', 'checkout.session.completed'), 100);
  assert.equal(checkout.read().paymentStatus, 'PENDING');

  capture();
  // El navegador vuelve antes del webhook; la app consulta y sigue esperando.
  assert.deepEqual(checkout.read(), {
    status: 'PENDING_PAYMENT', paymentStatus: 'PENDING', refundStatus: null, orderId: null,
  });

  const completed = event('evt_paid', 'checkout.session.completed');
  checkout.notify(completed, 120);
  const paid = {
    status: 'COMPLETED', paymentStatus: 'CAPTURED', refundStatus: null, orderId: 'order:checkout_mock',
  };
  assert.deepEqual(checkout.read(), paid);
  checkout.notify(completed, 700);
  checkout.notify(event('evt_paid_again', 'checkout.session.completed'), 700);
  checkout.notify(event('evt_old_expiry', 'checkout.session.expired'), 701);
  assert.deepEqual(checkout.read(), paid);
});

test('sin retorno ni webhook: la conciliación recupera una captura en plazo', () => {
  const { checkout, capture } = fixture();
  capture();
  checkout.reconcilePayment(200);
  assert.equal(checkout.read().orderId, 'order:checkout_mock');
});

test('entorno, cuenta, referencia, intento, moneda o importe no coincidentes no confirman', () => {
  const { checkout, capture, session } = fixture();
  capture();
  checkout.notify({ ...event('evt_live', 'checkout.session.completed'), livemode: true }, 200);
  checkout.notify({ ...event('evt_connect', 'checkout.session.completed'), account: 'acct_other' }, 201);
  checkout.notify(event('evt_other', 'checkout.session.completed', 'cs_other'), 202);
  assert.equal(checkout.read().orderId, null);

  const mismatches = {
    metadata: { checkout_id: 'other' },
    currency: 'usd',
    amount_total: 1,
    payment_intent: { ...session.payment_intent, id: 'pi_other' },
  };
  for (const [field, value] of Object.entries(mismatches)) {
    const original = session[field];
    session[field] = value;
    checkout.notify(event(`evt_${field}`, 'checkout.session.completed'), 203);
    assert.equal(checkout.read().paymentStatus, 'PENDING', field);
    session[field] = original;
  }
  checkout.reconcilePayment(204);
  assert.equal(checkout.read().paymentStatus, 'CAPTURED');
});

test('Checkout abandonado y expirado sin captura: no hay pedido ni devolución', () => {
  const { checkout, session, refunds } = fixture();
  session.status = 'expired';
  checkout.notify(event('evt_expired', 'checkout.session.expired'), 1800);
  checkout.submitRefund();
  assert.deepEqual(checkout.read(), {
    status: 'EXPIRED', paymentStatus: 'EXPIRED', refundStatus: null, orderId: null,
  });
  assert.equal(refunds.size, 0);
});

test('cargo al vencer o después de expirar: devolución completa sin pedido y sin duplicados', () => {
  for (const expireFirst of [false, true]) {
    const { checkout, capture, refunds } = fixture();
    if (expireFirst) {
      checkout.reconcilePayment(attempt.serviceDeadline);
      assert.equal(checkout.read().status, 'EXPIRED');
    }

    capture();
    const paid = event('evt_paid_late', 'checkout.session.completed');
    checkout.notify(paid, attempt.serviceDeadline);
    checkout.notify(paid, attempt.serviceDeadline);
    checkout.notify(event('evt_paid_late_again', 'checkout.session.completed'), 650);
    const pending = {
      status: 'CLOSED_UNFULFILLED', paymentStatus: 'CAPTURED', refundStatus: 'PENDING', orderId: null,
    };
    assert.deepEqual(checkout.read(), pending);

    checkout.submitRefund();
    checkout.submitRefund();
    const refund = refunds.get('late-refund:checkout_mock');
    assert.equal(refunds.size, 1);
    assert.equal(refund.charge, 'ch_mock');
    assert.equal(refund.amount, 1090);
    assert.deepEqual(checkout.read(), pending);

    refund.status = 'succeeded';
    const updated = event('evt_refund_updated', 'refund.updated', refund.id);
    checkout.notify(updated, 700);
    checkout.notify(updated, 701);
    checkout.notify(event('evt_refund_created', 'refund.created', refund.id), 702);
    checkout.submitRefund();
    assert.deepEqual(checkout.read(), { ...pending, refundStatus: 'REFUNDED' });
    assert.equal(refunds.size, 1);
  }
});

test('reembolso fallido queda visible sin pedido, disponible para soporte', () => {
  const { checkout, capture, refunds } = fixture();
  capture();
  checkout.reconcilePayment(700);
  checkout.submitRefund();
  const refund = refunds.get('late-refund:checkout_mock');
  refund.status = 'failed';
  checkout.notify(event('evt_other_refund', 'refund.failed', 're_other'), 701);
  assert.equal(checkout.read().refundStatus, 'PENDING');

  // Un barrido también recupera el estado si falta la notificación de reembolso.
  checkout.reconcileRefund();
  checkout.submitRefund();
  assert.deepEqual(checkout.read(), {
    status: 'CLOSED_UNFULFILLED', paymentStatus: 'CAPTURED', refundStatus: 'FAILED', orderId: null,
  });
  assert.equal(refunds.size, 1);
});
