import type { components } from '../../../../../contracts/generated/api-v1';

type Schemas = components['schemas'];
type Offer = Schemas['Offer'];
type Assignment = Schemas['Assignment'];
type OfferActionRequest = Schemas['OfferActionRequest'];
type AssignmentActionRequest = Extract<
  Schemas['AssignmentActionRequest'],
  { action: 'PICK_UP' | 'DELIVER' }
>;

export type RiderReply<T> = { ok: true; value: T } | { ok: false; problem: Schemas['Problem'] };

// The transport uses this when it cannot tell whether the command reached the server.
export class RiderConnectionLost extends Error {}

export interface RiderAssignmentPort {
  setAvailability(
    availability: Schemas['RiderAvailability'],
  ): Promise<Schemas['RiderAvailability']>;
  listMyOffers(): Promise<Offer[]>;
  getMyActiveAssignment(): Promise<Assignment | null>;
  getAssignment(assignmentId: string): Promise<RiderReply<Assignment>>;
  actOnOffer(offerId: string, request: OfferActionRequest): Promise<RiderReply<Offer>>;
  actOnAssignment(
    assignmentId: string,
    request: AssignmentActionRequest,
  ): Promise<RiderReply<Assignment>>;
}

type Command =
  | { target: 'offer'; id: string; request: OfferActionRequest }
  | { target: 'assignment'; id: string; request: AssignmentActionRequest };

export type RiderCommandResult =
  | { status: 'confirmed'; value: Offer | Assignment }
  | { status: 'reconciled'; value: Offer | Assignment }
  | { status: 'rejected'; problem: Schemas['Problem'] }
  | { status: 'pending' }
  | { status: 'busy' };

export function offerRemainingMs(offer: Pick<Offer, 'expiresAt'>, now: number): number {
  return Math.max(0, Date.parse(offer.expiresAt) - now);
}

export class RiderAssignmentFlow {
  #pending: Command | null = null;
  #sending = false;

  constructor(
    private readonly port: RiderAssignmentPort,
    private readonly requestId: () => string = () => crypto.randomUUID(),
  ) {}

  recoverAssignment(): Promise<Assignment | null> {
    return this.port.getMyActiveAssignment();
  }

  respondToOffer(offer: Offer, action: OfferActionRequest['action']): Promise<RiderCommandResult> {
    return this.submit({
      target: 'offer',
      id: offer.offerId,
      request: { action, requestId: this.requestId(), expectedVersion: offer.version },
    });
  }

  pickUp(assignment: Assignment): Promise<RiderCommandResult> {
    return this.submit({
      target: 'assignment',
      id: assignment.assignmentId,
      request: {
        action: 'PICK_UP',
        requestId: this.requestId(),
        expectedVersion: assignment.version,
      },
    });
  }

  deliver(assignment: Assignment, pin: string): Promise<RiderCommandResult> {
    return this.submit({
      target: 'assignment',
      id: assignment.assignmentId,
      request: {
        action: 'DELIVER',
        pin,
        requestId: this.requestId(),
        expectedVersion: assignment.version,
      },
    });
  }

  async retry(): Promise<RiderCommandResult | null> {
    if (this.#sending) return { status: 'busy' };
    if (!this.#pending) return null;
    return this.run(this.#pending, true);
  }

  private async submit(command: Command): Promise<RiderCommandResult> {
    if (this.#pending) return { status: 'busy' };
    return this.run(command, false);
  }

  private async run(command: Command, recheck: boolean): Promise<RiderCommandResult> {
    this.#pending = command;
    this.#sending = true;
    try {
      const result = await this.execute(command, recheck);
      this.#pending = null;
      return result;
    } catch (error) {
      if (error instanceof RiderConnectionLost) return { status: 'pending' };
      this.#pending = null;
      throw error;
    } finally {
      this.#sending = false;
    }
  }

  private async execute(command: Command, recheck: boolean): Promise<RiderCommandResult> {
    if (recheck && command.target === 'assignment') {
      const current = await this.port.getAssignment(command.id);
      if (!current.ok) return { status: 'rejected', problem: current.problem };

      const assignment = current.value;
      if (
        assignment.version !== command.request.expectedVersion ||
        !assignment.availableActions.includes(command.request.action)
      ) {
        return { status: 'reconciled', value: assignment };
      }
    }

    if (recheck && command.target === 'offer') {
      if (command.request.action === 'ACCEPT') {
        const assignment = await this.recoverAssignment();
        if (assignment) return { status: 'reconciled', value: assignment };
      }
      const current = (await this.port.listMyOffers()).find(
        (offer) => offer.offerId === command.id,
      );
      if (current && current.version !== command.request.expectedVersion) {
        return { status: 'reconciled', value: current };
      }
      // The list omits closed offers. Replay the original request for its receipt or conflict.
    }

    const reply =
      command.target === 'offer'
        ? await this.port.actOnOffer(command.id, command.request)
        : await this.port.actOnAssignment(command.id, command.request);
    return reply.ok
      ? { status: 'confirmed', value: reply.value }
      : { status: 'rejected', problem: reply.problem };
  }
}
