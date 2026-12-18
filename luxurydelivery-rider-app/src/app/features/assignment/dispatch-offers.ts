import { DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import {
  afterNextRender,
  ChangeDetectionStrategy,
  Component,
  computed,
  DestroyRef,
  ElementRef,
  inject,
  linkedSignal,
  OnInit,
  PendingTasks,
  signal,
  viewChild,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { disabled, form, FormField, FormRoot, pattern, required } from '@angular/forms/signals';
import { Router } from '@angular/router';
import { firstValueFrom, Observable } from 'rxjs';
import type { components } from '../../../../../contracts/generated/api-v1';
import { DemoRiderSession } from '../../core/auth/demo-rider-session';
import { DispatchApi, responseUncertain } from './dispatch-api';
import { DispatchChat } from './dispatch-chat';
import {
  assignmentActionConfirmed,
  offerRemainingMs,
  RiderAssignmentFlow,
  RiderConnectionLost,
  type RiderCommandResult,
  type RiderReply,
} from './rider-assignment';

type Assignment = components['schemas']['Assignment'];
type Offer = components['schemas']['Offer'];
type OfferPage = components['schemas']['OfferPage'];
type OfferActionRequest = components['schemas']['OfferActionRequest'];
type OfferCommand = {
  readonly offerId: string;
  readonly orderId: string;
  readonly request: Readonly<OfferActionRequest>;
};

@Component({
  imports: [DatePipe, DispatchChat, FormField, FormRoot],
  selector: 'rider-dispatch-offers',
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './dispatch-offers.html',
  styleUrl: './dispatch-offers.css',
})
export class DispatchOffers implements OnInit {
  private readonly api = inject(DispatchApi);
  private readonly session = inject(DemoRiderSession);
  private readonly sessionAtEntry = this.session.dispatch();
  private readonly sessionIsCurrent = computed(
    () => this.session.dispatch() === this.sessionAtEntry,
  );
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);
  private readonly angularTasks = inject(PendingTasks);
  private readonly heading = viewChild.required<ElementRef<HTMLHeadingElement>>('heading');
  private readonly clock = signal(Date.now());
  private readonly availability = signal({ restaurantId: '' });
  private readonly delivery = signal({ pin: '' });
  private assignmentId?: string;
  private readonly flow = new RiderAssignmentFlow({
    getMyActiveAssignment: async () => {
      const current = await this.request(this.api.activeAssignment());
      return current === null ? null : this.ownAssignment(current);
    },
    getAssignment: (id) => this.assignmentReply(this.api.assignment(id), id),
    actOnAssignment: (id, command) =>
      this.assignmentReply(this.api.advanceAssignment(id, command), id, command.action),
  });
  protected readonly pendingResponse = signal<OfferCommand | null>(null);
  protected readonly confirmation = signal<{ orderId: string; assignmentId: string } | null>(null);
  protected readonly assignment = signal<Assignment | null | undefined>(undefined);
  protected readonly pendingAssignment = signal(false);
  protected readonly assignmentMessage = signal('');
  protected readonly assignmentError = signal('');
  protected readonly pinRejected = signal(false);
  protected readonly page = signal<OfferPage | null>(null);
  protected readonly riderId = this.sessionAtEntry!.riderId;
  protected readonly currentChatId = computed(() => {
    if (!this.sessionIsCurrent()) return null;
    const current = this.assignment();
    if (current === undefined) return undefined;
    if (
      current?.status === 'ACTIVE' &&
      !['DELIVERED', 'CANCELLED', 'NOT_DELIVERED'].includes(current.orderState)
    ) {
      return current.assignmentId;
    }
    return null;
  });
  protected readonly chatIds = linkedSignal({
    source: this.currentChatId,
    // Hide the chat during an assignment lookup without discarding it if the same ID comes back.
    computation: (id, previous): string[] =>
      id === undefined ? (previous?.value ?? []) : id ? [id] : [],
  });
  protected readonly busy = signal(false);
  protected readonly feedback = signal('');
  protected readonly error = signal('');
  protected readonly confirmedAvailability = signal('');
  protected readonly offers = computed(() => {
    const now = this.clock();
    return this.page()?.items.filter((offer) => this.offerIsCurrent(offer, now)) ?? [];
  });

  protected readonly availabilityForm = form(
    this.availability,
    ({ restaurantId }) => {
      required(restaurantId, { message: 'Introduce el identificador de la sede.' });
      pattern(restaurantId, /^[1-9][0-9]{0,18}$/, {
        message: 'Introduce un identificador de sede válido.',
      });
    },
    {
      submission: {
        action: () => this.updateAvailability(true),
        onInvalid: (field) => field.restaurantId().focusBoundControl(),
      },
    },
  );

  protected readonly siteError = computed(() => {
    const field = this.availabilityForm.restaurantId();
    return field.touched() && field.invalid() ? field.errors()[0]?.message : '';
  });

  protected readonly pinForm = form(
    this.delivery,
    ({ pin }) => {
      required(pin, { message: 'Introduce el PIN del cliente.' });
      pattern(pin, /^[0-9]{6}$/, { message: 'Introduce exactamente seis cifras.' });
      disabled(pin, { when: () => this.busy() });
    },
    {
      submission: {
        action: () => this.actOnAssignment('DELIVER'),
        onInvalid: (field) => field.pin().focusBoundControl(),
      },
    },
  );

  protected readonly pinError = computed(() => {
    if (this.pinRejected()) return 'El PIN no coincide. Comprueba las cifras con el cliente.';
    const field = this.pinForm.pin();
    return field.touched() && field.invalid() ? field.errors()[0]?.message : '';
  });

  constructor() {
    this.destroyRef.onDestroy(() => this.flow.clearPending());
    afterNextRender(() => {
      this.heading().nativeElement.focus();
      const timer = setInterval(() => this.clock.set(Date.now()), 1_000);
      this.destroyRef.onDestroy(() => clearInterval(timer));
    });
  }

  ngOnInit(): void {
    void this.run(async () => {
      await this.loadAssignment();
      await this.load(0);
    });
  }

  protected refresh(page = 0): Promise<void> {
    return this.run(() => this.load(page));
  }

  protected updateAvailability(available: boolean): Promise<void> {
    return this.run(async () => {
      const restaurantId = available ? this.availability().restaurantId : undefined;
      let saved: components['schemas']['RiderAvailability'];
      try {
        saved = await this.request(this.api.availability(available, restaurantId));
      } catch (error) {
        if (error instanceof HttpErrorResponse && [400, 404, 422].includes(error.status)) {
          this.error.set('Comprueba que el identificador corresponde a una sede activa.');
          return;
        }
        throw error;
      }
      this.confirmedAvailability.set(
        saved.available ? `Disponible en la sede ${restaurantId}.` : 'Sin disponibilidad.',
      );
      await this.load(0);
    });
  }

  protected respond(offer: Offer, action: OfferActionRequest['action']): Promise<void> {
    return this.run(async () => {
      if (this.pendingResponse() || (action === 'ACCEPT' && this.pendingAssignment())) return;
      if (!this.offers().includes(offer) || !this.offerIsCurrent(offer, Date.now())) {
        this.feedback.set('La oferta ya no está vigente.');
        await this.load(0);
        return;
      }

      await this.sendOfferCommand({
        offerId: offer.offerId,
        orderId: offer.orderId,
        request: { action, expectedVersion: offer.version, requestId: crypto.randomUUID() },
      });
    });
  }

  protected retryOfferResponse(): Promise<void> {
    return this.run(async () => {
      const command = this.pendingResponse();
      // The server can replay the receipt even after the offer leaves the pending list.
      if (command && (command.request.action !== 'ACCEPT' || !this.pendingAssignment())) {
        await this.sendOfferCommand(command);
      }
    });
  }

  private async sendOfferCommand(command: OfferCommand): Promise<void> {
    try {
      const reply = await this.request(this.api.respond(command.offerId, command.request));
      if (!this.sessionIsCurrent()) return;
      const matches =
        reply?.offerId === command.offerId &&
        reply.orderId === command.orderId &&
        reply.riderId === this.riderId;
      if (
        matches &&
        command.request.action === 'ACCEPT' &&
        reply.status === 'ACCEPTED' &&
        reply.assignmentId
      ) {
        this.pendingResponse.set(null);
        this.confirmation.set({ orderId: reply.orderId, assignmentId: reply.assignmentId });
        this.assignmentId = reply.assignmentId;
        await this.loadAssignment();
      } else if (matches && command.request.action === 'DECLINE' && reply.status === 'DECLINED') {
        this.pendingResponse.set(null);
        this.feedback.set('Rechazo confirmado.');
      } else {
        this.pendingResponse.set(command);
      }
    } catch (error) {
      this.handleOfferError(command, error);
    }
    await this.load(0);
  }

  private handleOfferError(command: OfferCommand, error: unknown): void {
    if (!(error instanceof HttpErrorResponse)) throw error;
    const { status } = error;
    const code = error.error?.code;
    if (status === 503 && code === 'dispatch.assignment-unavailable') {
      this.pendingResponse.set(null);
      this.feedback.set(
        'La asignación aún no está disponible. Podrás volver a intentarlo si la oferta sigue vigente.',
      );
    } else if (responseUncertain(status)) {
      this.pendingResponse.set(command);
    } else if (status === 409 || status === 404) {
      this.pendingResponse.set(null);
      this.error.set(
        status === 409 && code === 'dispatch.offer-closed'
          ? 'La oferta ya no está disponible. Puede haber caducado o haberse asignado a otro rider.'
          : 'La oferta ha cambiado o ya no está disponible.',
      );
    } else if (status === 422) {
      this.pendingResponse.set(null);
      this.error.set(
        'No se puede aceptar la oferta. Comprueba tu disponibilidad y si ya tienes un encargo.',
      );
    } else {
      throw error;
    }
  }

  protected refreshAssignment(): Promise<void> {
    return this.run(async () => {
      if (this.assignment()?.status === 'COMPLETED') this.assignmentId = undefined;
      this.assignmentMessage.set('');
      this.pinRejected.set(false);
      await this.loadAssignment();
    });
  }

  protected actOnAssignment(action: 'PICK_UP' | 'DELIVER'): Promise<void> {
    return this.run(async () => {
      const current = this.assignment();
      if (
        current?.status !== 'ACTIVE' ||
        !current.availableActions.includes(action) ||
        this.pendingAssignment()
      )
        return;

      const { pin } = this.delivery();
      this.pinForm().reset({ pin: '' });
      await this.sendAssignmentCommand(() =>
        action === 'PICK_UP' ? this.flow.pickUp(current) : this.flow.deliver(current, pin),
      );
    });
  }

  protected retryAssignment(): Promise<void> {
    return this.run(() => this.sendAssignmentCommand(() => this.flow.retry('replay')));
  }

  private async sendAssignmentCommand(
    send: () => Promise<RiderCommandResult | null>,
  ): Promise<void> {
    this.assignmentMessage.set('');
    this.assignmentError.set('');
    this.pinRejected.set(false);
    const result = await send();
    if (!result || !this.sessionIsCurrent()) return;

    this.pendingAssignment.set(this.flow.hasPendingAssignment);
    if (result.status === 'confirmed' && 'orderState' in result.value) {
      this.assignment.set(result.value);
    } else if (result.status === 'pending') {
      this.assignment.set(undefined);
    } else if (result.status === 'rejected') {
      const { code, status } = result.problem;
      if (status === 404) {
        this.assignmentId = undefined;
        this.assignment.set(null);
        this.assignmentMessage.set('Este encargo ya no está disponible.');
        return;
      }

      this.pinRejected.set(code === 'delivery.pin-invalid');
      switch (code) {
        case 'delivery.pin-invalid':
          break;
        case 'delivery.pin-expired':
          this.assignmentMessage.set('El PIN ha caducado. Contacta con despacho.');
          break;
        case 'delivery.pin-attempts-exhausted':
          this.assignmentMessage.set('Se agotaron los intentos de entrega. Contacta con despacho.');
          break;
        default:
          this.assignmentMessage.set(
            status === 409
              ? 'El encargo ha cambiado. Consulta las acciones disponibles.'
              : 'No se pudo confirmar la acción del encargo.',
          );
      }
      await this.loadAssignment();
      const current = this.assignment();
      if (
        this.pinRejected() &&
        current?.status === 'ACTIVE' &&
        !current.availableActions.includes('DELIVER')
      ) {
        this.assignmentMessage.set(
          'El PIN no coincide y ya no se puede intentar la entrega. Contacta con despacho.',
        );
      }
    }
  }

  private async loadAssignment(): Promise<void> {
    this.assignmentError.set('');
    this.assignment.set(undefined);
    this.pinForm().reset({ pin: '' });
    const id = this.assignmentId;
    try {
      if (id) {
        const reply = await this.flow.readAssignment(id);
        if (!this.sessionIsCurrent()) return;
        this.pendingAssignment.set(this.flow.hasPendingAssignment);
        if (reply.ok) {
          this.assignment.set(reply.value);
        } else {
          this.assignmentId = undefined;
          this.assignment.set(null);
          this.assignmentMessage.set('Este encargo ya no está disponible.');
        }
      } else {
        const current = await this.flow.recoverAssignment();
        if (!this.sessionIsCurrent()) return;
        this.assignmentId = current?.assignmentId;
        this.assignment.set(current);
      }
    } catch (error) {
      if (!this.sessionIsCurrent() || this.destroyRef.destroyed) return;
      const status = error instanceof HttpErrorResponse ? error.status : null;
      if (status === 401 || status === 403) throw error;
      this.assignmentError.set(
        status === 404
          ? 'La consulta de encargos requiere el perfil delivery-proof.'
          : 'No se pudo consultar el encargo. Vuelve a intentarlo.',
      );
    }
  }

  private ownAssignment(reply: Assignment | null, id?: string): Assignment {
    if (
      reply?.riderId !== this.riderId ||
      !reply.assignmentId ||
      (id && reply.assignmentId !== id) ||
      !Array.isArray(reply.availableActions)
    ) {
      throw new RiderConnectionLost();
    }
    return reply;
  }

  private async assignmentReply(
    response: Observable<Assignment>,
    id: string,
    action?: 'PICK_UP' | 'DELIVER',
  ): Promise<RiderReply<Assignment>> {
    try {
      const value = this.ownAssignment(await this.request(response), id);
      if (action && !assignmentActionConfirmed(value, action)) throw new RiderConnectionLost();
      return { ok: true, value };
    } catch (error) {
      if (!(error instanceof HttpErrorResponse)) throw error;
      const { status } = error;
      if (responseUncertain(status)) throw new RiderConnectionLost();
      if (status === 404 || (action && [400, 409, 422, 429].includes(status))) {
        const { code = '', type = '', traceId = '' } = error.error ?? {};
        return { ok: false, problem: { status, code, type, traceId, title: error.statusText } };
      }
      throw error;
    }
  }

  protected async logout(accessError = ''): Promise<void> {
    this.session.close();
    this.flow.clearPending();
    this.pinForm().reset({ pin: '' });
    this.assignmentId = undefined;
    this.assignment.set(undefined);
    this.pendingAssignment.set(false);
    this.pendingResponse.set(null);
    this.confirmation.set(null);
    this.page.set(null);
    await this.router.navigateByUrl('/invitacion', { replaceUrl: true, state: { accessError } });
  }

  protected accessLost(status: number): Promise<void> {
    return this.logout(
      status === 401
        ? 'Tu sesión de prueba ha caducado.'
        : 'Tu cuenta ya no tiene permiso de reparto.',
    );
  }

  private request<T>(request: Observable<T>): Promise<T> {
    return firstValueFrom(request.pipe(takeUntilDestroyed(this.destroyRef)));
  }

  private async load(page: number): Promise<void> {
    this.page.set(null);
    this.page.set(await this.request(this.api.offers(page)));
    this.clock.set(Date.now());
  }

  private offerIsCurrent(offer: Offer, now: number): boolean {
    return (
      offer.riderId === this.riderId &&
      offer.status === 'PENDING' &&
      offerRemainingMs(offer, now) > 0
    );
  }

  private async run(operation: () => Promise<void>): Promise<void> {
    if (this.busy() || !this.sessionIsCurrent()) return;
    const done = this.angularTasks.add();
    this.busy.set(true);
    this.feedback.set('');
    this.error.set('');
    try {
      await operation();
    } catch (error) {
      if (this.destroyRef.destroyed || !this.sessionIsCurrent()) return;
      const status = error instanceof HttpErrorResponse ? error.status : null;
      if (status === 401 || status === 403) {
        await this.accessLost(status);
      } else {
        this.error.set(
          status === 404
            ? 'La API de ofertas no está disponible. Comprueba el perfil postgres,dispatch.'
            : 'No se pudo completar la operación. Comprueba la conexión e inténtalo de nuevo.',
        );
      }
    } finally {
      this.busy.set(false);
      done();
    }
  }
}
