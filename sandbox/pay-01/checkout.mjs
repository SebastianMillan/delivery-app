const refundStatuses = new Map([
  ['pending', 'PENDING'],
  ['succeeded', 'REFUNDED'],
  ['failed', 'FAILED'],
]);

// shortcut: un intento en memoria; PAY-02/03 deben persistir y aplicar los efectos en transacciones.
export class SandboxCheckout {
  #events = new Set();
  #chargeId;
  #refundId;
  #state = {
    status: 'PENDING_PAYMENT',
    paymentStatus: 'PENDING',
    refundStatus: null,
    orderId: null,
  };

  constructor(attempt, provider) {
    this.attempt = attempt;
    this.provider = provider;
  }

  read() {
    return { ...this.#state };
  }

  // Recibe solo notificaciones sintéticas; la verificación de firma pertenece a PAY-02.
  notify(event, now) {
    if (event.livemode !== false || event.account != null || this.#events.has(event.id)) return;

    switch (event.type) {
      case 'checkout.session.completed':
      case 'checkout.session.expired':
        if (event.data.object.id !== this.attempt.sessionId) return;
        this.reconcilePayment(now);
        break;
      case 'refund.created':
      case 'refund.updated':
      case 'refund.failed':
        if (event.data.object.id !== this.#refundId) return;
        this.reconcileRefund();
        break;
      default:
        return;
    }

    this.#events.add(event.id);
  }

  reconcilePayment(now) {
    if (this.#chargeId) return;

    const attempt = this.attempt;
    const session = this.provider.readSession(attempt.sessionId);
    if (
      !session ||
      session.id !== attempt.sessionId ||
      session.livemode !== false ||
      session.metadata.checkout_id !== attempt.id ||
      session.mode !== 'payment' ||
      session.amount_total !== attempt.amount ||
      session.currency !== attempt.currency
    ) return;

    if (session.status === 'complete' && session.payment_status === 'paid') {
      const intent = session.payment_intent;
      if (
        intent?.id !== attempt.intentId ||
        intent.status !== 'succeeded' ||
        intent.amount_received !== attempt.amount ||
        intent.currency !== attempt.currency ||
        !intent.latest_charge
      ) return;

      this.#chargeId = intent.latest_charge;
      this.#state.paymentStatus = 'CAPTURED';
      if (this.#state.status === 'EXPIRED' || now >= attempt.serviceDeadline) {
        this.#state.status = 'CLOSED_UNFULFILLED';
        this.#state.refundStatus = 'PENDING';
      } else {
        this.#state.status = 'COMPLETED';
        this.#state.orderId = `order:${attempt.id}`;
      }
    } else if (session.status === 'expired' || now >= attempt.serviceDeadline) {
      this.#state.status = 'EXPIRED';
      this.#state.paymentStatus = 'EXPIRED';
    }
  }

  submitRefund() {
    if (this.#state.refundStatus !== 'PENDING' || this.#refundId) return;

    const refund = this.provider.createRefund({
      key: `late-refund:${this.attempt.id}`,
      charge: this.#chargeId,
      amount: this.attempt.amount,
    });
    this.#refundId = refund.id;
  }

  reconcileRefund() {
    if (!this.#refundId) return;

    const refund = this.provider.readRefund(this.#refundId);
    if (
      !refund ||
      refund.id !== this.#refundId ||
      refund.charge !== this.#chargeId ||
      refund.amount !== this.attempt.amount ||
      refund.currency !== this.attempt.currency
    ) return;

    const status = refundStatuses.get(refund.status);
    if (status) this.#state.refundStatus = status;
  }
}
