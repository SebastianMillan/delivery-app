import { beforeEach, describe, expect, it, vi } from 'vitest';
import exchanges from '../../../../../contracts/fixtures/http.json';
import {
  offerRemainingMs,
  RiderAssignmentFlow,
  type RiderAssignmentPort,
} from './rider-assignment';
import { RiderAssignmentMock } from './rider-assignment.mock';

const pinFixture = exchanges.find((exchange) => exchange.name === 'client-pin')?.response.body;
if (!pinFixture || typeof pinFixture !== 'object' || !pinFixture.pin || !pinFixture.expiresAt) {
  throw new Error('Missing fixture PIN');
}
const { pin, expiresAt: pinExpiresAt } = pinFixture;

describe('Flujo de encargo rider · BASE-03', () => {
  let now: number;
  let mock: RiderAssignmentMock;
  let port: RiderAssignmentPort;
  let flow: RiderAssignmentFlow;

  beforeEach(async () => {
    now = Date.parse('2030-01-15T12:06:00Z');
    mock = new RiderAssignmentMock(() => now);
    port = mock.forRider('105');
    flow = new RiderAssignmentFlow(port);
    await port.setAvailability({ available: true });
  });

  async function ownOffer() {
    const [offer] = await port.listMyOffers();
    if (!offer) throw new Error('Expected fixture offer');
    return offer;
  }

  async function recover() {
    const assignment = await flow.recoverAssignment();
    if (!assignment) throw new Error('Expected active fixture assignment');
    return assignment;
  }

  async function pickUp() {
    await flow.respondToOffer(await ownOffer(), 'ACCEPT');
    mock.markReady();
    await flow.pickUp(await recover());
    return recover();
  }

  it('muestra solo ofertas propias vigentes, sin destino, y vence en el instante límite', async () => {
    const offer = await ownOffer();
    expect(offer).toMatchObject({ riderId: '105', status: 'PENDING' });
    expect(offer).not.toHaveProperty('deliveryAddress');
    expect(offerRemainingMs(offer, now)).toBe(60_000);

    await port.setAvailability({ available: false });
    expect(await port.listMyOffers()).toEqual([]);
    await port.setAvailability({ available: true });
    now = Date.parse(offer.expiresAt);
    expect(offerRemainingMs(offer, now)).toBe(0);
    expect(await port.listMyOffers()).toEqual([]);
    expect(await flow.respondToOffer(offer, 'ACCEPT')).toMatchObject({
      status: 'rejected',
      problem: { status: 409, code: 'dispatch.offer-closed' },
    });
    expect(await flow.recoverAssignment()).toBeNull();
  });

  it('confirma un solo ganador y permite recuperar el encargo desde otra instancia del cliente', async () => {
    const secondPort = mock.forRider('106');
    const competitor = new RiderAssignmentFlow(secondPort);
    await secondPort.setAvailability({ available: true });
    const [secondOffer] = await secondPort.listMyOffers();
    if (!secondOffer) throw new Error('Expected competing fixture offer');

    const offer = await ownOffer();
    const [winner, loser] = await Promise.all([
      flow.respondToOffer(offer, 'ACCEPT'),
      competitor.respondToOffer(secondOffer, 'ACCEPT'),
    ]);

    expect(winner).toMatchObject({
      status: 'confirmed',
      value: { status: 'ACCEPTED', version: 1 },
    });
    expect(loser).toMatchObject({
      status: 'rejected',
      problem: { status: 409, code: 'dispatch.offer-closed' },
    });
    expect(await competitor.recoverAssignment()).toBeNull();
    const restarted = new RiderAssignmentFlow(mock.forRider('105'));
    const assignment = await restarted.recoverAssignment();
    if (!assignment) throw new Error('Expected recovered assignment');
    expect(assignment).toMatchObject({
      riderId: '105',
      status: 'ACTIVE',
      orderState: 'IN_KITCHEN',
    });
    expect(assignment).not.toHaveProperty('deliveryAddress');
    expect(await secondPort.getAssignment(assignment.assignmentId)).toMatchObject({
      ok: false,
      problem: { status: 404 },
    });
  });

  it('rechaza la recogida prematura y solo muestra el destino tras recoger en READY', async () => {
    await flow.respondToOffer(await ownOffer(), 'ACCEPT');
    const preparing = await recover();
    expect(preparing.availableActions).toEqual([]);
    expect(await flow.pickUp(preparing)).toMatchObject({
      status: 'rejected',
      problem: { status: 422 },
    });
    expect(await recover()).toEqual(preparing);

    mock.markReady();
    const ready = await recover();
    expect(ready.availableActions).toEqual(['PICK_UP']);
    expect(await flow.pickUp(ready)).toMatchObject({
      status: 'confirmed',
      value: { orderState: 'ON_DELIVERY', deliveryAddress: { locality: 'Sevilla' }, version: 1 },
    });
  });

  it('rechaza un PIN incorrecto y conserva el cero inicial del PIN válido', async () => {
    const assignment = await pickUp();
    expect(await flow.deliver(assignment, '000002')).toMatchObject({
      status: 'rejected',
      problem: { status: 422, code: 'delivery.pin-invalid' },
    });
    expect(await recover()).toEqual(assignment);
    const completed = await flow.deliver(assignment, pin);
    expect(completed).toMatchObject({
      status: 'confirmed',
      value: { status: 'COMPLETED', orderState: 'DELIVERED', version: 2, availableActions: [] },
    });
    expect(await flow.recoverAssignment()).toBeNull();
    const history = await port.getAssignment(assignment.assignmentId);
    expect(history).toMatchObject({
      ok: true,
      value: { orderState: 'DELIVERED', assignmentId: assignment.assignmentId },
    });
    expect(history).not.toHaveProperty('value.deliveryAddress');
    expect(await flow.deliver(assignment, pin)).toMatchObject({
      status: 'rejected',
      problem: { status: 409 },
    });
  });

  it('rechaza el PIN caducado al llegar al límite sin completar el encargo', async () => {
    const assignment = await pickUp();
    now = Date.parse(pinExpiresAt);
    expect(await flow.deliver(assignment, pin)).toMatchObject({
      status: 'rejected',
      problem: { status: 422, code: 'delivery.pin-expired' },
    });
    expect(await recover()).toEqual(assignment);
  });

  it('no cuenta dos veces un PIN inválido cuya respuesta se perdió y bloquea tras tres fallos', async () => {
    const assignment = await pickUp();
    mock.timeoutNextCommand = 'after';
    expect(await flow.deliver(assignment, '000002')).toEqual({ status: 'pending' });
    expect(await flow.retry()).toMatchObject({
      status: 'rejected',
      problem: { code: 'delivery.pin-invalid' },
    });
    for (const attempt of ['000003', '000004']) {
      expect(await flow.deliver(assignment, attempt)).toMatchObject({
        status: 'rejected',
        problem: { code: 'delivery.pin-invalid' },
      });
    }
    expect(await flow.deliver(assignment, pin)).toMatchObject({
      status: 'rejected',
      problem: { status: 429 },
    });
    expect(await recover()).toEqual(assignment);
  });

  it('mantiene pendiente un envío sin respuesta y reintenta el mismo cuerpo solo tras releer', async () => {
    const assignment = await pickUp();
    const write = vi.spyOn(port, 'actOnAssignment');
    const read = vi.spyOn(port, 'getAssignment');
    mock.timeoutNextCommand = 'before';

    expect(await flow.deliver(assignment, pin)).toEqual({ status: 'pending' });
    expect(await recover()).toEqual(assignment);
    expect(await flow.deliver(assignment, '000002')).toEqual({ status: 'busy' });
    mock.online = false;
    expect(await flow.retry()).toEqual({ status: 'pending' });
    expect(write).toHaveBeenCalledTimes(1);

    mock.online = true;
    expect(await flow.retry()).toMatchObject({
      status: 'confirmed',
      value: { orderState: 'DELIVERED' },
    });
    expect(write).toHaveBeenCalledTimes(2);
    expect(write.mock.calls[1]).toEqual(write.mock.calls[0]);
    expect(read).toHaveBeenCalledWith(assignment.assignmentId);
    expect(read.mock.invocationCallOrder[1]).toBeLessThan(write.mock.invocationCallOrder[1]);
    expect(await flow.retry()).toBeNull();
  });

  it('reconcilia una entrega confirmada por lectura sin repetir la escritura', async () => {
    const assignment = await pickUp();
    const write = vi.spyOn(port, 'actOnAssignment');
    mock.timeoutNextCommand = 'after';
    expect(await flow.deliver(assignment, pin)).toEqual({ status: 'pending' });
    expect(await flow.recoverAssignment()).toBeNull();
    expect(await flow.retry()).toMatchObject({
      status: 'reconciled',
      value: { status: 'COMPLETED', orderState: 'DELIVERED' },
    });
    expect(write).toHaveBeenCalledTimes(1);
  });

  it('reconcilia la aceptación tras perder la respuesta consultando el encargo activo', async () => {
    const write = vi.spyOn(port, 'actOnOffer');
    mock.timeoutNextCommand = 'after';
    expect(await flow.respondToOffer(await ownOffer(), 'ACCEPT')).toEqual({ status: 'pending' });
    expect(await flow.retry()).toMatchObject({
      status: 'reconciled',
      value: { riderId: '105', status: 'ACTIVE' },
    });
    expect(write).toHaveBeenCalledTimes(1);
  });

  it('confirma el rechazo con el recibo original: desaparecer de la lista no basta', async () => {
    const write = vi.spyOn(port, 'actOnOffer');
    mock.timeoutNextCommand = 'after';
    expect(await flow.respondToOffer(await ownOffer(), 'DECLINE')).toEqual({ status: 'pending' });
    expect(await port.listMyOffers()).toEqual([]);
    expect(await flow.retry()).toMatchObject({
      status: 'confirmed',
      value: { status: 'DECLINED' },
    });
    expect(write.mock.calls[1]).toEqual(write.mock.calls[0]);
    expect(await flow.recoverAssignment()).toBeNull();
  });
});
