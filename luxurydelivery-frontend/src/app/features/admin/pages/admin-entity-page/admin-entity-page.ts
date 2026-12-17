import { Component, computed, DestroyRef, ElementRef, inject, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { catchError, finalize, map, merge, Observable, of, Subject, switchMap } from 'rxjs';
import { CurrencyFormatPipe } from '../../../../shared/pipes/currency-format-pipe';
import { AdminCatalogEdit, AdminCatalogRow, EntityKey } from '../../models/admin-entity';
import { AdminEntitiesService } from '../../services/admin-entities.service';

interface RowDialog {
  kind: 'edit' | 'delete';
  key: EntityKey;
  row: AdminCatalogRow;
}

@Component({
  selector: 'app-admin-entity-page',
  standalone: true,
  imports: [FormsModule, RouterLink],
  providers: [CurrencyFormatPipe],
  templateUrl: './admin-entity-page.html'
})
export class AdminEntityPage {
  private readonly route = inject(ActivatedRoute);
  private readonly adminEntitiesService = inject(AdminEntitiesService);
  private readonly currencyFormat = inject(CurrencyFormatPipe);
  private readonly destroyRef = inject(DestroyRef);
  private readonly reload = new Subject<void>();
  private readonly dialog = viewChild.required<ElementRef<HTMLDialogElement>>('dialogElement');
  private readonly actionFocus = viewChild.required<ElementRef<HTMLElement>>('actionFocus');
  private readonly pageSize = 10;

  readonly columnLabels: Record<string, string> = {
    name: 'Nombre',
    description: 'Descripción',
    price: 'Precio',
    category: 'Categoría',
    rating: 'Valoración',
    type: 'Tipo',
    calories: 'Energía',
    drinkSize: 'Tamaño'
  };
  readonly loading = signal(false);
  readonly loadFailed = signal(false);
  readonly records = signal<AdminCatalogRow[]>([]);
  readonly page = signal(1);
  readonly pageCount = computed(() => Math.max(1, Math.ceil(this.records().length / this.pageSize)));
  readonly pageRecords = computed(() => {
    const start = (this.page() - 1) * this.pageSize;
    return this.records().slice(start, start + this.pageSize);
  });
  readonly columns = computed(() => {
    const firstRecord = this.records()[0];
    return firstRecord ? Object.keys(firstRecord).filter((key) => Object.hasOwn(this.columnLabels, key)) : [];
  });
  readonly entityKey = signal<EntityKey>('product');
  readonly entity = computed(() => this.adminEntitiesService.getEntityDefinition(this.entityKey()));
  readonly rowDialog = signal<RowDialog | null>(null);
  readonly draft = signal<AdminCatalogEdit | null>(null);
  readonly pending = signal(false);
  readonly actionError = signal('');
  readonly actionStatus = signal('');

  constructor() {
    merge(
      this.route.paramMap.pipe(map((params) => {
        this.page.set(1);
        this.records.set([]);
        this.actionError.set('');
        this.actionStatus.set('');
        return (params.get('entityKey') ?? 'product') as EntityKey;
      })),
      this.reload.pipe(map(() => this.entityKey()))
    )
      .pipe(
        switchMap((key) => {
          this.entityKey.set(key);
          this.loading.set(true);
          this.loadFailed.set(false);
          return this.adminEntitiesService.getEntityCollection(key).pipe(
            catchError(() => {
              this.loadFailed.set(true);
              return of([]);
            }),
            finalize(() => this.loading.set(false))
          );
        }),
        takeUntilDestroyed()
      )
      .subscribe((records) => {
        this.records.set(records);
        this.page.set(Math.min(this.page(), this.pageCount()));
      });
  }

  changePage(offset: number): void {
    this.page.update((page) => Math.min(this.pageCount(), Math.max(1, page + offset)));
  }

  openDialog(kind: RowDialog['kind'], row: AdminCatalogRow): void {
    const key = this.entityKey();
    this.actionError.set('');
    this.draft.set(null);
    this.rowDialog.set({ kind, row, key });
    this.dialog().nativeElement.showModal();
    if (kind === 'edit') {
      this.pending.set(true);
      this.adminEntitiesService.getEditable(key, row.id)
        .pipe(takeUntilDestroyed(this.destroyRef), finalize(() => this.pending.set(false)))
        .subscribe({
          next: (fields) => this.draft.set(fields),
          error: (error: Error) => this.actionError.set(error.message)
        });
    }
  }

  closeDialog(): void {
    this.dialog().nativeElement.close();
  }

  clearDialog(): void {
    this.rowDialog.set(null);
    this.draft.set(null);
    this.actionError.set('');
  }

  confirmDialog(): void {
    const action = this.rowDialog();
    if (!action || this.pending()) return;

    if (action.kind === 'delete') {
      this.runAction(this.adminEntitiesService.delete(action.key, action.row.id), action.key, 'Registro eliminado.');
      return;
    }

    const fields = this.draft();
    if (fields?.name.trim()) {
      this.runAction(this.adminEntitiesService.edit(action.key, action.row.id, fields), action.key, 'Cambios guardados.');
    }
  }

  deactivate(row: AdminCatalogRow): void {
    const key = this.entityKey();
    this.runAction(this.adminEntitiesService.deactivate(key, row.id), key, 'Registro desactivado.');
  }

  cellValue(record: AdminCatalogRow, key: string): string {
    const value = Object.getOwnPropertyDescriptor(record, key)?.value;
    if (value === null || value === undefined || value === '') {
      return '—';
    }
    if (key === 'price' && typeof value === 'number') {
      return this.currencyFormat.transform(value);
    }
    if (key === 'calories' && typeof value === 'number') {
      return `${value} kcal`;
    }
    return typeof value === 'object' ? JSON.stringify(value) : String(value);
  }

  private runAction(request: Observable<void>, key: EntityKey, status: string): void {
    this.pending.set(true);
    this.actionError.set('');
    this.actionStatus.set('');
    request
      .pipe(takeUntilDestroyed(this.destroyRef), finalize(() => this.pending.set(false)))
      .subscribe({
        next: () => {
          if (this.rowDialog()) {
            this.closeDialog();
          }
          if (this.entityKey() === key) {
            this.actionFocus().nativeElement.focus();
            this.actionStatus.set(status);
            this.reload.next();
          }
        },
        error: (error: Error) => {
          if (this.entityKey() === key) this.actionError.set(error.message);
        }
      });
  }
}
