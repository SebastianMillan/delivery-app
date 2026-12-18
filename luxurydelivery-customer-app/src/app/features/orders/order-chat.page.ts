import { DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  ChangeDetectorRef,
  Component,
  computed,
  DOCUMENT,
  effect,
  ElementRef,
  inject,
  linkedSignal,
  signal,
  untracked,
  viewChild,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { IonContent } from '@ionic/angular/ion-content';
import { catchError, EMPTY, finalize, Observable, Subscription, switchMap, tap } from 'rxjs';
import { CustomerSession } from '../../core/auth/customer-session';
import { AssignmentMessage, CustomerOrderChat, SendMessage } from './customer-order-chat';

interface Thread {
  id: string;
  messages: AssignmentMessage[];
  after: number;
  hasNext: boolean;
  draft: string;
  pending?: SendMessage;
  notice: string;
  invalid?: boolean;
  full?: boolean;
}

type ViewStatus = 'idle' | 'ready' | 'unavailable' | 'forbidden' | 'expired' | 'error';

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  imports: [DatePipe, IonContent, RouterLink],
  templateUrl: './order-chat.page.html',
  host: {
    '(document:visibilitychange)': 'onVisibilityChange()',
    '(window:pagehide)': 'suspend()',
    '(window:pageshow)': 'onVisibilityChange()',
  },
})
export class OrderChatPage {
  private readonly route = inject(ActivatedRoute);
  private readonly api = inject(CustomerOrderChat);
  private readonly session = inject(CustomerSession);
  private readonly changeDetector = inject(ChangeDetectorRef);
  private readonly document = inject(DOCUMENT);
  private readonly heading = viewChild.required<ElementRef<HTMLHeadingElement>>('heading');
  private readonly active = signal(false);
  private readonly foreground = signal(!this.document.hidden);
  private readonly params = toSignal(this.route.paramMap, {
    initialValue: this.route.snapshot.paramMap,
  });
  protected readonly orderId = computed(() => this.params().get('id') ?? '');
  protected readonly validOrder = computed(() => /^[1-9]\d*$/.test(this.orderId()));
  private readonly revision = computed(() =>
    this.session.profile()?.roles.includes('CLIENT') ? this.session.access.revision : null,
  );
  protected readonly signedIn = computed(() => this.revision() !== null);
  private readonly scope = computed(() => {
    const revision = this.revision();
    return this.active() && this.foreground() && this.validOrder() && revision !== null
      ? { orderId: this.orderId(), revision }
      : undefined;
  });
  protected readonly thread = linkedSignal({
    source: this.scope,
    computation: (): Thread | null => null,
  });
  protected readonly status = linkedSignal({
    source: this.scope,
    computation: (): ViewStatus => 'idle',
  });
  protected readonly busy = signal<'reading' | 'sending' | null>(null);
  protected readonly maxLength = 1000;
  protected readonly length = computed(() => [...(this.thread()?.draft ?? '')].length);
  private request?: Subscription;

  constructor() {
    effect((onCleanup) => {
      if (!this.scope()) return;
      untracked(() => this.refresh());
      onCleanup(() => this.request?.unsubscribe());
    });
  }

  ionViewWillEnter() {
    this.active.set(true);
  }

  ionViewDidEnter() {
    this.heading().nativeElement.focus({ preventScroll: true });
  }

  ionViewWillLeave() {
    this.active.set(false);
    this.clearView();
  }

  protected onVisibilityChange() {
    if (this.document.hidden) this.suspend();
    else this.foreground.set(true);
  }

  protected suspend() {
    this.foreground.set(false);
    if (this.active()) this.clearView();
  }

  protected refresh() {
    this.run();
  }

  protected edit(value: string) {
    const thread = this.thread();
    if (!thread || thread.pending || this.busy()) return;
    this.thread.set({ ...thread, draft: value, invalid: false, notice: '' });
  }

  protected submit(event: Event, field: HTMLTextAreaElement) {
    event.preventDefault();
    const thread = this.thread();
    if (!thread || thread.full || this.busy() || this.status() !== 'ready') return;
    if (thread.pending) {
      this.run(thread.pending);
      return;
    }

    const text = thread.draft;
    if (
      this.length() > this.maxLength ||
      /^[\p{White_Space}\uFEFF]*$/u.test(text) ||
      /[\x00-\x08\x0B\x0C\x0E-\x1F\x7F-\x9F\p{Cs}]/u.test(text)
    ) {
      this.thread.set({
        ...thread,
        invalid: true,
        notice: `Escribe entre 1 y ${this.maxLength} caracteres de texto válido.`,
      });
      field.focus();
      return;
    }
    this.run({ clientMessageId: crypto.randomUUID(), text });
  }

  private clearView() {
    this.request?.unsubscribe();
    this.thread.set(null);
    this.status.set('idle');
    // Ionic detaches the leaving page before it fires ionViewWillLeave.
    this.changeDetector.detectChanges();
  }

  private run(message?: SendMessage) {
    const scope = this.scope();
    if (!scope || this.busy() || this.status() === 'expired') return;
    const original = this.thread()?.id;
    this.busy.set(message ? 'sending' : 'reading');
    this.request = this.api
      .current(scope.orderId)
      .pipe(
        switchMap(({ assignmentId }) => {
          if (this.scope() !== scope) return EMPTY;
          const thread = this.selectThread(assignmentId, original);
          const action =
            message && assignmentId === original ? this.post(thread, message) : this.read(thread);
          return action.pipe(
            catchError((error: unknown) => {
              if (this.scope() !== scope || this.httpError(error) !== 404) throw error;
              this.thread.set(null);
              this.status.set('idle');
              this.busy.set('reading');
              // A revoked thread cannot receive this draft, even if a replacement is already active.
              return this.api.current(scope.orderId).pipe(
                switchMap(({ assignmentId: replacement }) => {
                  if (this.scope() !== scope) return EMPTY;
                  if (replacement !== assignmentId)
                    return this.read(this.selectThread(replacement, assignmentId));
                  this.status.set('unavailable');
                  return EMPTY;
                }),
              );
            }),
          );
        }),
        finalize(() => this.busy.set(null)),
      )
      .subscribe({
        error: (error: unknown) => {
          if (this.scope() !== scope) return;
          switch (this.httpError(error)) {
            case 401:
              this.thread.set(null);
              this.status.set('expired');
              break;
            case 403:
              this.thread.set(null);
              this.status.set('forbidden');
              break;
            case 404:
              this.thread.set(null);
              this.status.set('unavailable');
              break;
            default:
              this.status.set('error');
          }
        },
      });
  }

  private selectThread(id: string, previousId?: string): Thread {
    const existing = this.thread();
    if (existing?.id === id) return existing;
    const thread: Thread = {
      id,
      messages: [],
      after: 0,
      hasNext: false,
      draft: '',
      notice: previousId ? 'Cambió la asignación. Estás en una conversación nueva.' : '',
    };
    this.status.set('idle');
    this.thread.set(thread);
    return thread;
  }

  private read(thread: Thread): Observable<unknown> {
    const scope = this.scope();
    return this.api.list(thread.id, thread.after).pipe(
      tap(({ items, nextAfter, hasNext }) => {
        if (this.scope() !== scope) return;
        const pending = thread.pending;
        const confirmed =
          pending &&
          items.some(
            (item) =>
              item.sender === 'CLIENT' &&
              item.clientMessageId === pending.clientMessageId &&
              item.text === pending.text,
          );
        let notice = thread.notice;
        if (confirmed) notice = 'Mensaje enviado.';
        else if (thread.after > 0 && !thread.pending && !thread.invalid && !thread.full) {
          notice = items.length ? 'Hay mensajes nuevos.' : 'No hay mensajes nuevos.';
        }
        this.thread.set({
          ...thread,
          messages: this.merge(thread.messages, items),
          after: nextAfter,
          hasNext,
          notice,
          ...(confirmed ? { draft: '', pending: undefined } : {}),
        });
        this.status.set('ready');
      }),
    );
  }

  private post(thread: Thread, message: SendMessage): Observable<unknown> {
    const scope = this.scope();
    return this.api.send(thread.id, message).pipe(
      tap((sent) => {
        if (this.scope() !== scope) return;
        this.thread.set({
          ...thread,
          messages: this.merge(thread.messages, [sent]),
          draft: '',
          pending: undefined,
          invalid: false,
          notice: 'Mensaje enviado.',
        });
      }),
      catchError((error: unknown) => {
        const status = this.httpError(error);
        if (this.scope() !== scope || status === 401 || status === 403 || status === 404)
          throw error;
        const uncertain = status < 400 || status === 408 || status === 429 || status >= 500;
        const full =
          error instanceof HttpErrorResponse && error.error?.code === 'messaging.thread-full';
        let notice = 'No se pudo enviar el mensaje. Revisa el texto antes de volver a enviarlo.';
        if (uncertain)
          notice = 'No pudimos confirmar el envío. Puedes reintentar el mismo mensaje.';
        if (full) notice = 'Este chat alcanzó su límite de mensajes.';
        this.thread.set({
          ...thread,
          pending: uncertain ? message : undefined,
          full,
          notice,
        });
        return EMPTY;
      }),
    );
  }

  private merge(existing: AssignmentMessage[], incoming: AssignmentMessage[]) {
    // The POST confirmation does not advance the read cursor.
    const bySequence = new Map([...existing, ...incoming].map((item) => [item.sequence, item]));
    return [...bySequence.values()].sort((first, second) => first.sequence - second.sequence);
  }

  private httpError(error: unknown) {
    return error instanceof HttpErrorResponse ? error.status : 0;
  }
}
