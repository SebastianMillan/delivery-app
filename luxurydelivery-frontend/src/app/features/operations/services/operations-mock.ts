import { Injectable } from '@angular/core';
import exchanges from '../../../../../../contracts/fixtures/http.json';
import type { components } from '../../../../../../contracts/generated/api-v1';

type Schemas = components['schemas'];
type KitchenOrder = Schemas['KitchenOrder'];
type DispatchOrder = Schemas['DispatchOrder'];
type Offer = Schemas['Offer'];
type Problem = Schemas['Problem'];
export type OperationsOrder = KitchenOrder | DispatchOrder;
export type KitchenCommand = Extract<Schemas['OrderActionRequest'], { action: 'ACCEPT' | 'MARK_READY' }>;

function fixtureBody<T>(name: string): T {
  const body = exchanges.find((exchange) => exchange.name === name)?.response.body;
  if (!body) {
    throw new Error(`Falta la respuesta de la fixture ${name}`);
  }
  // BASE-03 comprueba los cuerpos JSON contra OpenAPI.
  return body as T;
}

const incomingOrder = fixtureBody<{ items: KitchenOrder[] }>('kitchen-queue').items[0];
const kitchenTransitions: Record<KitchenCommand['action'], KitchenOrder> = {
  ACCEPT: fixtureBody('kitchen-accept'),
  MARK_READY: fixtureBody('kitchen-ready'),
};
const dispatchFixture = fixtureBody<DispatchOrder>('dispatch-order');
const offerFixtures = fixtureBody<Schemas['OfferPage']>('dispatch-offers').items;
const staleVersion = fixtureBody<Problem>('kitchen-stale-version');
const notFound = fixtureBody<Problem>('kitchen-out-of-scope');
const unavailable: Problem = {
  type: 'urn:luxury:problem:demo:action-unavailable',
  title: 'La acción no está disponible en este escenario.',
  status: 422,
  code: 'demo.action-unavailable',
  traceId: '00000000000000000000000000000000',
};

@Injectable({ providedIn: 'root' })
export class OperationsMock {
  // shortcut: una sede y un pedido en memoria hasta integrar la API de operaciones.
  private order = incomingOrder;
  private offers: Offer[] = [];

  readBoard(view: OperationsOrder['view']) {
    const dispatch = view === 'DISPATCH';
    return {
      order: dispatch ? this.dispatchOrder() : this.order,
      offers: dispatch ? this.offers : [],
      availableRiders: dispatch ? this.availableOffers().map((offer) => offer.riderId) : [],
    };
  }

  actInKitchen(orderId: string, command: KitchenCommand): KitchenOrder | Problem {
    const problem = this.checkOrder(orderId, command);
    if (problem) {
      return problem;
    }
    if (!this.order.availableActions.includes(command.action)) {
      return unavailable;
    }

    this.order = { ...kitchenTransitions[command.action], version: this.order.version + 1 };
    return this.order;
  }

  createOffer(orderId: string, command: Schemas['CreateOfferRequest']): Offer | Problem {
    const problem = this.checkOrder(orderId, command);
    if (problem) {
      return problem;
    }
    const offer = this.availableOffers().find((candidate) => candidate.riderId === command.riderId);
    if (!offer || !this.dispatchOrder()?.availableActions.includes('CREATE_OFFER')) {
      return unavailable;
    }

    this.offers = [...this.offers, offer];
    return offer;
  }

  simulateConcurrentUpdate(): void {
    this.order = { ...this.order, version: this.order.version + 1 };
  }

  private checkOrder(orderId: string, command: Schemas['Command']): Problem | null {
    if (orderId !== this.order.orderId) {
      return notFound;
    }
    return command.expectedVersion === this.order.version ? null : staleVersion;
  }

  private dispatchOrder(): DispatchOrder | null {
    if (this.order.state === 'PENDING') {
      return null;
    }
    return {
      ...dispatchFixture,
      state: this.order.state,
      version: this.order.version,
      dispatchStatus: this.offers.length ? 'OFFERED' : 'UNASSIGNED',
    };
  }

  private availableOffers() {
    return offerFixtures.filter((offer) => !this.offers.includes(offer));
  }
}
