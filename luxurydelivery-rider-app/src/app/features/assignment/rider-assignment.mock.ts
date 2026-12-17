import exchanges from '../../../../../contracts/fixtures/http.json';
import type { components } from '../../../../../contracts/generated/api-v1';
import {
  offerRemainingMs,
  RiderConnectionLost,
  type RiderAssignmentPort,
  type RiderReply,
} from './rider-assignment';

type Schemas = components['schemas'];
type Offer = Schemas['Offer'];
type Assignment = Schemas['Assignment'];
type OfferRequest = Parameters<RiderAssignmentPort['actOnOffer']>[1];
type AssignmentRequest = Parameters<RiderAssignmentPort['actOnAssignment']>[1];

function fixture<T>(name: string): T {
  const body = exchanges.find((exchange) => exchange.name === name)?.response.body;
  if (!body) throw new Error(`Missing BASE-03 fixture: ${name}`);
  return body as T;
}

const ready = fixture<Assignment>('rider-active-assignment');
const inTransit = fixture<Assignment>('rider-pickup');
const delivered = fixture<Assignment>('rider-deliver');
const demoPin = fixture<Schemas['DeliveryPin']>('client-pin');
const offerClosed = fixture<Schemas['Problem']>('rider-offer-lost');
const invalidPin = fixture<Schemas['Problem']>('rider-wrong-pin');

function rejected(status: number, code: string, title: string): RiderReply<never> {
  return {
    ok: false,
    problem: { status, code, title, type: `urn:luxury:mock:${code}`, traceId: '0'.repeat(32) },
  };
}

export class RiderAssignmentMock {
  // shortcut: the mock has one order and lives in memory; DSP-02 provides durable state.
  private readonly offers = structuredClone(fixture<Schemas['OfferPage']>('dispatch-offers').items);
  private readonly availableRiders = new Set<string>();
  private readonly replies = new Map<
    string,
    { fingerprint: string; reply: RiderReply<Offer | Assignment> }
  >();
  private assignment: Assignment | null = null;
  private kitchenReady = false;
  private wrongPinAttempts = 0;
  online = true;
  timeoutNextCommand: 'before' | 'after' | null = null;

  constructor(private readonly now: () => number) {}

  forRider(riderId: string): RiderAssignmentPort {
    if (!this.offers.some((offer) => offer.riderId === riderId)) {
      throw new Error('Unknown fixture rider');
    }

    return {
      setAvailability: async ({ available }) => {
        this.checkOnline();
        if (available) this.availableRiders.add(riderId);
        else this.availableRiders.delete(riderId);
        return { available };
      },
      listMyOffers: async () => {
        this.checkOnline();
        this.expireOffers();
        if (!this.availableRiders.has(riderId)) return [];
        return this.offers
          .filter((offer) => offer.riderId === riderId && offer.status === 'PENDING')
          .map((offer) => ({ ...offer }));
      },
      getMyActiveAssignment: async () => {
        this.checkOnline();
        const assignment = this.assignment;
        return assignment?.riderId === riderId && assignment.status === 'ACTIVE'
          ? structuredClone(assignment)
          : null;
      },
      getAssignment: async (id) => {
        this.checkOnline();
        const assignment = this.ownAssignment(riderId, id);
        return assignment
          ? { ok: true, value: structuredClone(assignment) }
          : rejected(404, 'resource.not-found', 'Encargo no encontrado');
      },
      actOnOffer: (id, request) =>
        this.write(riderId, id, request, () => this.respondToOffer(riderId, id, request)),
      actOnAssignment: (id, request) =>
        this.write(riderId, id, request, () => this.changeAssignment(riderId, id, request)),
    };
  }

  markReady(): void {
    this.kitchenReady = true;
    if (this.assignment?.orderState === 'IN_KITCHEN') {
      this.assignment = { ...ready, riderId: this.assignment.riderId };
    }
  }

  private checkOnline(): void {
    if (!this.online) throw new RiderConnectionLost();
  }

  private expireOffers(): void {
    const now = this.now();
    for (const offer of this.offers) {
      if (offer.status === 'PENDING' && offerRemainingMs(offer, now) === 0) {
        offer.status = 'EXPIRED';
        offer.version++;
      }
    }
  }

  private ownAssignment(riderId: string, id: string): Assignment | null {
    return this.assignment?.riderId === riderId && this.assignment.assignmentId === id
      ? this.assignment
      : null;
  }

  private async write<T extends Offer | Assignment>(
    riderId: string,
    id: string,
    request: OfferRequest | AssignmentRequest,
    apply: () => RiderReply<T>,
  ): Promise<RiderReply<T>> {
    this.checkOnline();
    const timeout = this.timeoutNextCommand;
    this.timeoutNextCommand = null;
    if (timeout === 'before') throw new RiderConnectionLost();

    const key = `${riderId}:${request.requestId}`;
    const fingerprint = JSON.stringify([
      id,
      request.action,
      request.expectedVersion,
      'pin' in request ? request.pin : null,
    ]);
    const previous = this.replies.get(key);
    if (previous && previous.fingerprint !== fingerprint) {
      return rejected(409, 'dispatch.request-reused', 'Solicitud ya utilizada con otros datos');
    }

    // The fingerprint covers the action, which uniquely determines the response schema.
    const reply = (previous?.reply as RiderReply<T> | undefined) ?? apply();
    this.replies.set(key, { fingerprint, reply: structuredClone(reply) });
    if (timeout === 'after') throw new RiderConnectionLost();
    return structuredClone(reply);
  }

  private respondToOffer(riderId: string, id: string, request: OfferRequest): RiderReply<Offer> {
    this.expireOffers();
    const offer = this.offers.find((item) => item.offerId === id && item.riderId === riderId);
    if (!offer) return rejected(404, 'resource.not-found', 'Oferta no encontrada');
    if (offer.status !== 'PENDING') return { ok: false, problem: offerClosed };
    if (offer.version !== request.expectedVersion) {
      return rejected(409, 'dispatch.version-conflict', 'Oferta actualizada');
    }

    if (request.action === 'DECLINE') {
      offer.status = 'DECLINED';
    } else {
      if (!this.availableRiders.has(riderId)) {
        return rejected(422, 'dispatch.rider-unavailable', 'Activa la disponibilidad primero');
      }
      this.assignment = this.kitchenReady
        ? { ...ready, riderId }
        : { ...ready, riderId, orderState: 'IN_KITCHEN', availableActions: [] };
      offer.status = 'ACCEPTED';
      offer.assignmentId = this.assignment.assignmentId;
      for (const competing of this.offers) {
        if (competing.orderId === offer.orderId && competing.status === 'PENDING') {
          competing.status = 'INVALIDATED';
          competing.version++;
        }
      }
    }
    offer.version++;
    return { ok: true, value: offer };
  }

  private changeAssignment(
    riderId: string,
    id: string,
    request: AssignmentRequest,
  ): RiderReply<Assignment> {
    const assignment = this.ownAssignment(riderId, id);
    if (!assignment) return rejected(404, 'resource.not-found', 'Encargo no encontrado');
    if (assignment.version !== request.expectedVersion) {
      return rejected(409, 'dispatch.version-conflict', 'Encargo actualizado');
    }
    if (!assignment.availableActions.includes(request.action)) {
      return rejected(
        422,
        'dispatch.action-unavailable',
        request.action === 'PICK_UP'
          ? 'El pedido debe estar listo para recoger'
          : 'Entrega no disponible',
      );
    }

    if (request.action === 'PICK_UP') {
      this.assignment = { ...inTransit, riderId };
    } else {
      if (request.pin.length !== 6 || /\D/u.test(request.pin)) {
        return { ok: false, problem: invalidPin };
      }
      if (this.now() >= Date.parse(demoPin.expiresAt)) {
        return rejected(422, 'delivery.pin-expired', 'El PIN ha caducado');
      }
      if (this.wrongPinAttempts >= 3) {
        return rejected(429, 'delivery.pin-attempts-exhausted', 'Se agotaron los intentos de PIN');
      }
      if (request.pin !== demoPin.pin) {
        this.wrongPinAttempts++;
        return { ok: false, problem: invalidPin };
      }
      this.assignment = { ...delivered, riderId };
    }
    return { ok: true, value: this.assignment };
  }
}
