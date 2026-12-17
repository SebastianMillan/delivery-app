import {
  afterNextRender,
  ChangeDetectionStrategy,
  Component,
  computed,
  DestroyRef,
  ElementRef,
  inject,
  Injectable,
  PendingTasks,
  signal,
  viewChild,
} from '@angular/core';
import {
  form,
  FormField,
  FormRoot,
  maxLength,
  pattern,
  readonly as readOnly,
  required,
} from '@angular/forms/signals';
import { RouterLink } from '@angular/router';
import type { components } from '../../../../../contracts/generated/api-v1';
import { DemoRiderSession } from '../../core/auth/demo-rider-session';
import { offerRemainingMs, RiderAssignmentFlow, type RiderCommandResult } from './rider-assignment';
import { RiderAssignmentMock } from './rider-assignment.mock';

type Assignment = components['schemas']['Assignment'];
type Offer = components['schemas']['Offer'];

@Injectable({ providedIn: 'root' })
class DemoAssignmentScenario {
  private readonly startedAt = performance.now();
  readonly now = () => Date.parse('2030-01-15T12:06:00Z') + performance.now() - this.startedAt;
  readonly mock = new RiderAssignmentMock(this.now);
}

@Component({
  imports: [FormField, FormRoot, RouterLink],
  selector: 'rider-demo-assignment',
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './demo-assignment.html',
  styleUrl: './demo-assignment.css',
})
export class DemoAssignment {
  private readonly scenario = inject(DemoAssignmentScenario);
  private readonly destroyRef = inject(DestroyRef);
  private readonly angularTasks = inject(PendingTasks);
  private readonly heading = viewChild.required<ElementRef<HTMLHeadingElement>>('heading');
  private readonly pin = signal({ pin: '' });
  protected readonly shift = inject(DemoRiderSession).shift()!;
  private readonly port = this.scenario.mock.forRider(this.shift.riderId);
  private readonly flow = new RiderAssignmentFlow(this.port);
  private readonly now = signal(this.scenario.now());

  protected readonly assignment = signal<Assignment | null>(null);
  protected readonly offer = signal<Offer | null>(null);
  protected readonly sending = signal(false);
  protected readonly pending = signal(false);
  protected readonly loading = signal(true);
  protected readonly message = signal('');
  protected readonly loseNextReply = signal(false);
  protected readonly pinRejected = signal(false);
  protected readonly remainingSeconds = computed(() => {
    const offer = this.offer();
    return offer ? Math.ceil(offerRemainingMs(offer, this.now()) / 1000) : 0;
  });

  protected readonly pinForm = form(
    this.pin,
    ({ pin }) => {
      required(pin, { message: 'Introduce el PIN del cliente.' });
      maxLength(pin, 6, { message: 'Introduce exactamente seis cifras.' });
      pattern(pin, /^[0-9]{6}$/, { message: 'Introduce exactamente seis cifras.' });
      readOnly(pin, { when: () => this.sending() || this.pending() });
    },
    {
      submission: {
        action: () => this.deliver(),
        onInvalid: (field) => field.pin().focusBoundControl(),
      },
    },
  );
  protected readonly pinError = computed(() => {
    const field = this.pinForm.pin();
    if (this.pinRejected()) return 'El PIN no coincide. Comprueba las cifras con el cliente.';
    return field.touched() && field.invalid() ? field.errors()[0]?.message : '';
  });

  constructor() {
    this.angularTasks.run(() => this.load());
    afterNextRender(() => {
      this.heading().nativeElement.focus();
      const timer = setInterval(() => this.now.set(this.scenario.now()), 250);
      this.destroyRef.onDestroy(() => clearInterval(timer));
    });
  }

  protected respond(offer: Offer, action: 'ACCEPT' | 'DECLINE'): Promise<void> {
    return this.run(() => this.flow.respondToOffer(offer, action));
  }

  protected pickUp(assignment: Assignment): Promise<void> {
    return this.run(() => this.flow.pickUp(assignment));
  }

  protected retry(): Promise<void> {
    return this.run(() => this.flow.retry());
  }

  protected makeReady(): void {
    this.angularTasks.run(async () => {
      this.scenario.mock.markReady();
      await this.refresh();
      this.message.set('El restaurante ha marcado el pedido como listo.');
    });
  }

  protected compete(): void {
    this.angularTasks.run(async () => {
      const rival = this.scenario.mock.forRider(this.shift.riderId === '105' ? '106' : '105');
      await rival.setAvailability({ available: true });
      const [offer] = await rival.listMyOffers();
      if (offer) await new RiderAssignmentFlow(rival).respondToOffer(offer, 'ACCEPT');
      this.message.set(
        'La oferta de tu pantalla aún no se ha actualizado. Puedes intentar aceptarla.',
      );
    });
  }

  private async deliver(): Promise<void> {
    const assignment = this.assignment();
    if (!assignment || this.sending() || this.pending()) return;

    const { pin } = this.pin();
    this.pinForm().reset({ pin: '' });
    this.pinRejected.set(false);
    await this.run(() => this.flow.deliver(assignment, pin));
  }

  private async load(): Promise<void> {
    try {
      await this.port.setAvailability({ available: this.shift.available });
      await this.refresh();
    } finally {
      this.loading.set(false);
    }
  }

  private async refresh(): Promise<void> {
    this.assignment.set(await this.flow.recoverAssignment());
    this.offer.set((await this.port.listMyOffers())[0] ?? null);
  }

  private async run(action: () => Promise<RiderCommandResult | null>): Promise<void> {
    if (this.sending()) return;
    const done = this.angularTasks.add();
    this.sending.set(true);
    this.message.set('');
    if (this.loseNextReply()) {
      this.scenario.mock.timeoutNextCommand = 'after';
      this.loseNextReply.set(false);
    }
    try {
      const result = await action();
      if (!result || result.status === 'busy') return;
      this.pending.set(result.status === 'pending');
      if (result.status === 'pending') {
        this.message.set(
          'Acción pendiente. No llegó la confirmación. Consulta el estado para continuar.',
        );
        return;
      }
      if (result.status === 'rejected') {
        if (result.problem.code === 'delivery.pin-invalid') {
          this.pinRejected.set(true);
        } else if (result.problem.code === 'dispatch.offer-closed') {
          this.message.set(
            'La oferta ya no está disponible. Ha caducado o la ha aceptado otro rider.',
          );
        } else {
          this.message.set(result.problem.title);
        }
        if (result.problem.status === 409 || result.problem.status === 404) await this.refresh();
        return;
      }

      if ('orderState' in result.value) {
        this.assignment.set(result.value);
        this.offer.set(null);
      } else {
        await this.refresh();
      }
      this.message.set(
        result.status === 'reconciled' ? 'Estado del encargo verificado.' : 'Acción confirmada.',
      );
    } finally {
      this.sending.set(false);
      done();
    }
  }
}
