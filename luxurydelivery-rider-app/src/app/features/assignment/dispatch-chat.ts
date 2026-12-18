import { DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  computed,
  DestroyRef,
  inject,
  input,
  output,
  PendingTasks,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { form, FormField, FormRoot, readonly, required, validate } from '@angular/forms/signals';
import { firstValueFrom } from 'rxjs';
import type { components } from '../../../../../contracts/generated/api-v1';
import { DemoRiderSession } from '../../core/auth/demo-rider-session';
import { DispatchApi, responseUncertain } from './dispatch-api';

type Message = components['schemas']['AssignmentMessage'];
type SendMessage = Readonly<components['schemas']['SendAssignmentMessage']>;

@Component({
  imports: [DatePipe, FormField, FormRoot],
  selector: 'rider-dispatch-chat',
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './dispatch-chat.html',
  styleUrl: './dispatch-chat.css',
})
export class DispatchChat {
  private readonly api = inject(DispatchApi);
  private readonly session = inject(DemoRiderSession);
  private readonly sessionAtEntry = this.session.dispatch();
  private readonly destroyRef = inject(DestroyRef);
  private readonly angularTasks = inject(PendingTasks);
  private readonly draft = signal({ text: '' });
  private readonly nextAfter = signal<number | null>(null);

  readonly assignmentId = input.required<string>();
  readonly paused = input(false);
  readonly accessLost = output<number>();

  protected readonly opened = signal(false);
  protected readonly unavailable = signal(false);
  protected readonly running = signal<'read' | 'send' | null>(null);
  protected readonly blocked = computed(() => this.paused() || !!this.running());
  protected readonly loaded = computed(() => this.nextAfter() !== null);
  protected readonly hasNext = signal(false);
  protected readonly messages = signal<Message[]>([]);
  protected readonly pending = signal<SendMessage | null>(null);
  protected readonly feedback = signal('');
  protected readonly error = signal('');

  protected readonly messageForm = form(
    this.draft,
    ({ text }) => {
      required(text, { message: 'Escribe un mensaje.' });
      validate(text, ({ value }) => {
        const message = value();
        if (message && !message.trim()) return { kind: 'blank', message: 'Escribe un mensaje.' };
        if ([...message].length > 1000) {
          return { kind: 'length', message: 'El mensaje no puede superar los 1.000 caracteres.' };
        }
        return null;
      });
      readonly(text, { when: () => this.blocked() || !!this.pending() });
    },
    {
      submission: {
        action: () => this.send(),
        onInvalid: (field) => field.text().focusBoundControl(),
      },
    },
  );
  protected readonly textError = computed(() => {
    const field = this.messageForm.text();
    return field.touched() && field.invalid() ? field.errors()[0]?.message : '';
  });

  protected async loadMessages(): Promise<void> {
    await this.run(
      'read',
      async () => {
        this.opened.set(true);
        const page = await firstValueFrom(
          this.api
            .messages(this.assignmentId(), { after: this.nextAfter() ?? 0 })
            .pipe(takeUntilDestroyed(this.destroyRef)),
        );
        if (!this.isCurrent()) return;

        this.merge(page.items);
        this.nextAfter.set(page.nextAfter);
        this.hasNext.set(page.hasNext);
        const pending = this.pending();
        if (pending && page.items.some((message) => this.matchesSend(message, pending))) {
          this.confirmSend();
        }
      },
      'No se pudieron consultar los mensajes. Vuelve a intentarlo.',
    );
  }

  protected async send(): Promise<void> {
    if (!this.loaded()) return;
    await this.run(
      'send',
      async () => {
        const request = this.pending() ?? {
          clientMessageId: crypto.randomUUID(),
          text: this.draft().text,
        };
        this.pending.set(request);
        const receipt = await firstValueFrom(
          this.api
            .sendMessage(this.assignmentId(), request)
            .pipe(takeUntilDestroyed(this.destroyRef)),
        );
        if (!this.isCurrent() || !this.matchesSend(receipt, request)) return;

        // Only a history page can advance the cursor: there may be intervening messages.
        this.merge([receipt]);
        this.confirmSend();
      },
      'No se pudo enviar el mensaje. Revisa el texto y vuelve a enviarlo.',
    );
  }

  private matchesSend(receipt: Message, request: SendMessage): boolean {
    return (
      !!receipt?.messageId &&
      Number.isSafeInteger(receipt.sequence) &&
      receipt.sequence > 0 &&
      receipt.sender === 'RIDER' &&
      receipt.clientMessageId === request.clientMessageId &&
      receipt.text === request.text
    );
  }

  private confirmSend(): void {
    this.pending.set(null);
    this.messageForm().reset({ text: '' });
    this.feedback.set('Envío confirmado.');
  }

  private merge(messages: Message[]): void {
    this.messages.update((current) => {
      const byId = new Map(current.map((message) => [message.messageId, message]));
      for (const message of messages) byId.set(message.messageId, message);
      return [...byId.values()].sort((first, second) => first.sequence - second.sequence);
    });
  }

  private isCurrent(): boolean {
    return (
      !this.destroyRef.destroyed &&
      !!this.sessionAtEntry &&
      this.session.dispatch() === this.sessionAtEntry
    );
  }

  private async run(
    kind: 'read' | 'send',
    operation: () => Promise<void>,
    fallback: string,
  ): Promise<void> {
    if (this.blocked() || this.unavailable() || !this.isCurrent()) return;
    const done = this.angularTasks.add();
    this.running.set(kind);
    this.error.set('');
    this.feedback.set('');
    try {
      await operation();
    } catch (error) {
      if (!this.isCurrent()) return;
      const status = error instanceof HttpErrorResponse ? error.status : null;
      if (status === 404 || status === 401 || status === 403) {
        this.messages.set([]);
        this.nextAfter.set(null);
        this.hasNext.set(false);
        this.pending.set(null);
        this.messageForm().reset({ text: '' });
        this.unavailable.set(true);
        if (status === 401 || status === 403) this.accessLost.emit(status);
      } else if (kind === 'send' && status !== null && responseUncertain(status)) {
        // Keep the exact command until an explicit retry receives a definitive response.
        return;
      } else {
        if (kind === 'send') this.pending.set(null);
        this.error.set(
          kind === 'send' &&
            error instanceof HttpErrorResponse &&
            error.error?.code === 'messaging.thread-full'
            ? 'El chat alcanzó su límite de mensajes.'
            : fallback,
        );
      }
    } finally {
      this.running.set(null);
      done();
    }
  }
}
