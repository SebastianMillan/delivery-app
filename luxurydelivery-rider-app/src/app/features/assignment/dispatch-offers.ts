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
  OnInit,
  PendingTasks,
  signal,
  viewChild,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { form, FormField, FormRoot, pattern, required } from '@angular/forms/signals';
import { Router } from '@angular/router';
import { firstValueFrom, Observable } from 'rxjs';
import type { components } from '../../../../../contracts/generated/api-v1';
import { DemoRiderSession } from '../../core/auth/demo-rider-session';
import { DispatchApi } from './dispatch-api';
import { offerRemainingMs } from './rider-assignment';

type Offer = components['schemas']['Offer'];
type OfferPage = components['schemas']['OfferPage'];
type OfferActionRequest = components['schemas']['OfferActionRequest'];
type OfferCommand = {
  readonly offerId: string;
  readonly orderId: string;
  readonly request: Readonly<OfferActionRequest>;
};

@Component({
  imports: [DatePipe, FormField, FormRoot],
  selector: 'rider-dispatch-offers',
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './dispatch-offers.html',
  styleUrl: './dispatch-offers.css',
})
export class DispatchOffers implements OnInit {
  private readonly api = inject(DispatchApi);
  private readonly session = inject(DemoRiderSession);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);
  private readonly angularTasks = inject(PendingTasks);
  private readonly heading = viewChild.required<ElementRef<HTMLHeadingElement>>('heading');
  private readonly clock = signal(Date.now());
  private readonly availability = signal({ restaurantId: '' });
  protected readonly pendingResponse = signal<OfferCommand | null>(null);
  protected readonly confirmation = signal<{ orderId: string; assignmentId: string } | null>(null);
  protected readonly page = signal<OfferPage | null>(null);
  protected readonly riderId = this.session.dispatch()!.riderId;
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

  constructor() {
    afterNextRender(() => {
      this.heading().nativeElement.focus();
      const timer = setInterval(() => this.clock.set(Date.now()), 1_000);
      this.destroyRef.onDestroy(() => clearInterval(timer));
    });
  }

  ngOnInit(): void {
    void this.refresh();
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
      if (this.pendingResponse()) return;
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
      if (command) await this.sendOfferCommand(command);
    });
  }

  private async sendOfferCommand(command: OfferCommand): Promise<void> {
    try {
      const reply = await this.request(this.api.respond(command.offerId, command.request));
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
    } else if (status === 0 || status === 408 || status >= 500 || (status >= 200 && status < 300)) {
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

  protected async logout(accessError = ''): Promise<void> {
    this.session.close();
    this.page.set(null);
    await this.router.navigateByUrl('/invitacion', { replaceUrl: true, state: { accessError } });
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
    if (this.busy() || !this.session.dispatch()) return;
    const done = this.angularTasks.add();
    this.busy.set(true);
    this.feedback.set('');
    this.error.set('');
    try {
      await operation();
    } catch (error) {
      if (this.destroyRef.destroyed || !this.session.dispatch()) return;
      const status = error instanceof HttpErrorResponse ? error.status : null;
      if (status === 401 || status === 403) {
        await this.logout(
          status === 401
            ? 'Tu sesión de prueba ha caducado.'
            : 'Tu cuenta ya no tiene permiso de reparto.',
        );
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
