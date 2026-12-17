import { HttpErrorResponse } from '@angular/common/http';
import {
  afterNextRender, Component, computed, DestroyRef, ElementRef, inject, Injector, input, OnInit, signal, viewChild,
  viewChildren,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { finalize } from 'rxjs';
import { DAYS, DeliveryPolicy, Opening, PolicyApi, PolicySnapshot } from './policy-api';

interface ClosureDraft {
  startDate: string;
  startTime: string;
  endDate: string;
  endTime: string;
}

type PolicyDraft = Omit<DeliveryPolicy, 'closures'> & { closures: ClosureDraft[] };
type Section = keyof PolicyDraft;
type Choice = 'mine' | 'server';
const SECTIONS: Record<Section, string> = {
  timeZone: 'Zona horaria', paused: 'Pausa', openings: 'Horario semanal', closures: 'Cierres excepcionales',
};
const SECTION_KEYS = Object.keys(SECTIONS) as Section[];

function draftFrom(policy: DeliveryPolicy | null): PolicyDraft {
  return {
    timeZone: policy?.timeZone ?? '',
    paused: policy?.paused ?? false,
    openings: policy?.openings ?? [],
    closures: (policy?.closures ?? []).map(({ startsAt, endsAt }) => {
      // CAT-02 returns closure instants in UTC, including up to six fractional digits.
      const [startDate, startTime] = startsAt.slice(0, -1).split('T');
      const [endDate, endTime] = endsAt.slice(0, -1).split('T');
      return { startDate, startTime, endDate, endTime };
    }),
  };
}

function same(left: unknown, right: unknown): boolean {
  return JSON.stringify(left) === JSON.stringify(right);
}

function utc(date: string, time: string): string {
  return `${date}T${time.length === 5 ? `${time}:00` : time}Z`;
}

@Component({
  selector: 'app-policy-editor',
  imports: [FormsModule],
  templateUrl: './policy-editor.html',
  styleUrl: '../pages/catalog-page.css',
})
export class PolicyEditor implements OnInit {
  private readonly api = inject(PolicyApi);
  private readonly destroyRef = inject(DestroyRef);
  private readonly injector = inject(Injector);
  private readonly conflictHeading = viewChild<ElementRef<HTMLHeadingElement>>('conflictHeading');
  private readonly zoneInput = viewChild<ElementRef<HTMLInputElement>>('zoneInput');
  private readonly openingRows = viewChildren<ElementRef<HTMLFieldSetElement>>('openingRow');
  private readonly closureRows = viewChildren<ElementRef<HTMLFieldSetElement>>('closureRow');
  readonly restaurantId = input.required<string>();
  protected readonly days = DAYS;
  protected readonly closureEdges = [
    { label: 'Inicio', date: 'startDate', time: 'startTime', field: 'startsAt' },
    { label: 'Fin', date: 'endDate', time: 'endTime', field: 'endsAt' },
  ] as const;
  protected readonly maxRows = 100;
  protected readonly timePattern = '(?:[01][0-9]|2[0-3]):[0-5][0-9](?::[0-5][0-9](?:\\.[0-9]{1,6})?)?';

  protected readonly base = signal<PolicySnapshot | null>(null);
  protected readonly draft = signal<PolicyDraft>(draftFrom(null));
  protected readonly reading = signal(false);
  readonly saving = signal(false);
  protected readonly loadError = signal('');
  protected readonly saveError = signal('');
  protected readonly notice = signal('');
  protected readonly fields = signal<Record<string, string[]>>({});

  protected readonly needsReview = signal(false);
  protected readonly latest = signal<PolicySnapshot | null>(null);
  protected readonly choices = signal<Partial<Record<Section, Choice>>>({});
  readonly dirty = computed(() => !same(this.draft(), draftFrom(this.base()?.policy ?? null)));
  protected readonly clashes = computed(() => {
    const latest = this.latest();
    if (!latest) return [];

    const before = draftFrom(this.base()?.policy ?? null);
    const server = draftFrom(latest.policy);
    const mine = this.draft();
    return SECTION_KEYS.filter((section) =>
      !same(before[section], mine[section]) && !same(before[section], server[section])
      && !same(mine[section], server[section]),
    ).map((id) => ({
      id, label: SECTIONS[id], mine: this.describe(id, mine), server: this.describe(id, server),
    }));
  });
  protected readonly reviewReady = computed(() =>
    this.latest() !== null && this.clashes().every(({ id }) => this.choices()[id]));

  ngOnInit(): void {
    this.load();
  }

  protected load(): void {
    if (this.reading()) return;
    this.reading.set(true);
    this.loadError.set('');
    this.api.read(this.restaurantId()).pipe(
      takeUntilDestroyed(this.destroyRef),
      finalize(() => this.reading.set(false)),
    ).subscribe({
      next: (snapshot) => {
        if (this.needsReview()) this.latest.set(snapshot);
        else this.setBase(snapshot);
      },
      error: (error: unknown) => this.loadError.set(this.messageFor(error, 'No se pudo consultar la política.')),
    });
  }

  protected update<K extends Section>(section: K, value: PolicyDraft[K]): void {
    this.draft.update((draft) => ({ ...draft, [section]: value }));
    this.fields.update((fields) => Object.fromEntries(
      Object.entries(fields).filter(([field]) => !field.startsWith(`policy.${section}`)),
    ));
  }

  protected addOpening(): void {
    const rows = this.draft().openings;
    if (rows.length < this.maxRows) {
      this.update('openings', [...rows, { day: 'MONDAY', opensAt: '', closesAt: '' }]);
      afterNextRender(() => this.openingRows().at(-1)?.nativeElement.focus(), { injector: this.injector });
    }
  }

  protected addClosure(): void {
    const rows = this.draft().closures;
    if (rows.length < this.maxRows) {
      this.update('closures', [...rows, { startDate: '', startTime: '', endDate: '', endTime: '' }]);
      afterNextRender(() => this.closureRows().at(-1)?.nativeElement.focus(), { injector: this.injector });
    }
  }

  protected editOpening(index: number, patch: Partial<Opening>): void {
    this.update('openings', this.draft().openings.map((row, i) => i === index ? { ...row, ...patch } : row));
  }

  protected editClosure(index: number, field: keyof ClosureDraft, value: string): void {
    this.update('closures', this.draft().closures.map((row, i) => i === index ? { ...row, [field]: value } : row));
  }

  protected removeRow(section: 'openings' | 'closures', index: number): void {
    if (section === 'openings') {
      this.update(section, this.draft().openings.filter((_, i) => i !== index));
    } else {
      this.update(section, this.draft().closures.filter((_, i) => i !== index));
    }
  }

  protected choose(section: Section, value: string): void {
    this.choices.update((choices) => ({
      ...choices, [section]: value === 'mine' || value === 'server' ? value : undefined,
    }));
  }

  protected applyReview(): void {
    const snapshot = this.latest();
    if (!snapshot || !this.reviewReady()) return;

    const before = draftFrom(this.base()?.policy ?? null);
    const server = draftFrom(snapshot.policy);
    const mine = this.draft();
    const merge = <K extends Section>(section: K): PolicyDraft[K] =>
      this.choices()[section] === 'server' || same(mine[section], before[section])
        ? server[section]
        : mine[section];

    this.setBase(snapshot);
    this.draft.set({
      timeZone: merge('timeZone'), paused: merge('paused'), openings: merge('openings'), closures: merge('closures'),
    });
    this.resetReview();
    this.notice.set(this.dirty()
      ? 'Revisión incorporada. Comprueba el borrador y guárdalo cuando esté listo.'
      : 'Se ha cargado la versión del servidor. No quedan cambios por guardar.');
    this.focusZone();
  }

  protected discardDraft(): void {
    const latest = this.latest();
    if (latest) this.setBase(latest);
    else this.draft.set(draftFrom(this.base()?.policy ?? null));
    this.resetReview();
    this.loadError.set('');
    this.notice.set('Cambios sin guardar descartados.');
    this.focusZone();
  }

  protected save(): void {
    const base = this.base();
    if (!base || this.saving() || !this.dirty() || this.needsReview()) return;
    const { closures, ...draft } = this.draft();
    const timeZone = draft.timeZone.trim();
    this.fields.set({});
    this.notice.set('');
    this.saveError.set('');
    if (!timeZone) {
      this.fields.set({ 'policy.timeZone': ['Indica una zona horaria IANA.'] });
      this.saveError.set('Revisa la zona horaria.');
      return;
    }
    this.saving.set(true);
    this.api.replace(this.restaurantId(), base.revision, {
      ...draft, timeZone,
      closures: closures.map(({ startDate, startTime, endDate, endTime }) => ({
        startsAt: utc(startDate, startTime), endsAt: utc(endDate, endTime),
      })),
    }).pipe(
      takeUntilDestroyed(this.destroyRef),
      finalize(() => this.saving.set(false)),
    ).subscribe({
      next: (snapshot) => {
        this.setBase(snapshot);
        this.notice.set('Política de reparto guardada.');
      },
      error: (error: unknown) => {
        if (error instanceof HttpErrorResponse && error.status === 409) {
          this.needsReview.set(true);
          this.load();
          afterNextRender(() => this.conflictHeading()?.nativeElement.focus(), { injector: this.injector });
          return;
        }
        if (error instanceof HttpErrorResponse && [400, 422].includes(error.status)) {
          this.fields.set(error.error?.fields ?? {});
        }
        this.saveError.set(this.messageFor(error, 'No se pudo guardar la política. Tu borrador se conserva.'));
      },
    });
  }

  private setBase(snapshot: PolicySnapshot): void {
    this.base.set(snapshot);
    this.draft.set(draftFrom(snapshot.policy));
  }

  private focusZone(): void {
    afterNextRender(() => this.zoneInput()?.nativeElement.focus(), { injector: this.injector });
  }

  private resetReview(): void {
    this.needsReview.set(false);
    this.latest.set(null);
    this.choices.set({});
    this.fields.set({});
    this.saveError.set('');
  }

  private describe(section: Section, draft: PolicyDraft): string {
    switch (section) {
      case 'timeZone': return draft.timeZone || 'Sin configurar';
      case 'paused': return draft.paused ? 'Reparto en pausa' : 'Reparto sin pausa';
      case 'openings': return draft.openings.map(({ day, opensAt, closesAt }) =>
        `${DAYS.find(([value]) => value === day)?.[1]} · ${opensAt}–${closesAt}`,
      ).join('\n') || 'Sin tramos';
      case 'closures': return draft.closures.map(({ startDate, startTime, endDate, endTime }) =>
        `${startDate} ${startTime} → ${endDate} ${endTime} (UTC)`,
      ).join('\n') || 'Sin cierres';
    }
  }

  private messageFor(error: unknown, fallback: string): string {
    if (!(error instanceof HttpErrorResponse)) return fallback;
    switch (error.status) {
      case 0: return 'No se pudo conectar con el servidor. Inténtalo de nuevo.';
      case 401: return 'La sesión ya no es válida. Vuelve a iniciar sesión.';
      case 403: return 'Tu cuenta ya no puede gestionar la política de esta sede.';
      case 404: return error.error?.code === 'restaurant.not-found'
        ? 'La sede ya no está disponible para esta cuenta.'
        : 'La política de reparto no está disponible en este servidor. Requiere el perfil PostgreSQL.';
      case 400:
      case 422: return typeof error.error?.detail === 'string' && !Object.keys(this.fields()).length
        ? error.error.detail
        : 'Revisa los campos indicados. Tu borrador se conserva.';
      default: return fallback;
    }
  }
}
