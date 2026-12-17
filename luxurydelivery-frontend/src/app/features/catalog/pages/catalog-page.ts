import { HttpErrorResponse } from '@angular/common/http';
import { Component, computed, DestroyRef, ElementRef, inject, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { catchError, finalize, forkJoin, map, of, Subject, switchMap } from 'rxjs';
import { CatalogAccess } from '../../../core/services/catalog-access';
import { Auth } from '../../../core/services/auth';
import {
  CatalogApi, CatalogOption, CatalogPageResult, CatalogProduct, CatalogSite, CreateDish, PublicationStatus,
} from '../catalog-api';
import { PolicyEditor } from '../policy/policy-editor';

@Component({
  selector: 'app-catalog-page',
  imports: [ReactiveFormsModule, PolicyEditor],
  templateUrl: './catalog-page.html',
  styleUrl: './catalog-page.css',
})
export class CatalogPage {
  private readonly api = inject(CatalogApi);
  private readonly auth = inject(Auth);
  private readonly destroyRef = inject(DestroyRef);
  private readonly queries = new Subject<{ restaurantId: string; search: string; page: number }>();
  private readonly productsHeading = viewChild.required<ElementRef<HTMLHeadingElement>>('productsHeading');
  private readonly draftHeading = viewChild<ElementRef<HTMLHeadingElement>>('draftHeading');
  protected readonly policyEditor = viewChild(PolicyEditor);
  protected readonly policyOpened = signal(false);
  protected readonly query = signal({ search: '', page: 0 });

  protected readonly siteIds = signal<string[]>([]);
  protected readonly sites = signal(new Map<string, CatalogSite>());
  protected readonly siteId = signal('');
  protected readonly site = computed(() => this.sites().get(this.siteId()));
  protected readonly sitesLoading = signal(true);
  protected readonly allergens = signal<CatalogOption[] | null>(null);
  protected readonly allergensLoading = signal(false);
  protected readonly searchText = signal('');
  protected readonly page = signal<CatalogPageResult | null>(null);
  protected readonly loading = signal(true);
  protected readonly listError = signal('');
  protected readonly actionError = signal('');
  protected readonly draftError = signal('');
  protected readonly notice = signal('');
  protected readonly pending = signal<'draft' | 'publication' | null>(null);
  protected readonly fieldErrors = signal<Partial<Record<keyof CreateDish, string>>>({});

  protected readonly statusLabels: Record<PublicationStatus, string> = {
    DRAFT: 'Borrador', PUBLISHED: 'Publicado', PAUSED: 'En pausa', SOLD_OUT: 'Agotado',
  };
  protected readonly actions = [
    { status: 'PUBLISHED', label: 'Publicar' },
    { status: 'PAUSED', label: 'Pausar' },
    { status: 'SOLD_OUT', label: 'Marcar agotado' },
  ] as const;
  protected readonly form = inject(NonNullableFormBuilder).group({
    name: ['', [Validators.required, Validators.maxLength(255)]],
    description: ['', Validators.maxLength(255)],
    price: ['', [Validators.required, Validators.pattern(/^[0-9]{1,10}([.,][0-9]{1,2})?$/)]],
    categoryId: ['', Validators.required],
    portion: ['FULL' as CreateDish['portion'], Validators.required],
    allergenIds: [[] as string[], Validators.maxLength(100)],
  });

  constructor() {
    this.queries.pipe(
      switchMap(({ restaurantId, search, page }) => this.api.products(restaurantId, search, page).pipe(
        map((result) => ({ result, error: '' })),
        catchError((error: unknown) => of({
          result: null, error: this.errorMessage(error, 'No se pudo cargar la carta.'),
        })),
      )),
      takeUntilDestroyed(this.destroyRef),
    ).subscribe(({ result, error }) => {
      this.page.set(result);
      this.listError.set(error);
      this.loading.set(false);
    });

    inject(CatalogAccess).restaurantIds().pipe(takeUntilDestroyed(this.destroyRef)).subscribe((ids) => {
      this.siteIds.set(ids);
      this.selectSite(ids[0] ?? '');
      this.loadSiteDetails();
      this.loadAllergens();
    });
  }

  protected loadSiteDetails(): void {
    this.sitesLoading.set(true);
    forkJoin(this.siteIds().map((id) => this.api.site(id).pipe(
      map((site) => [id, site] as const),
      catchError(() => of(null)),
    ))).pipe(
      takeUntilDestroyed(this.destroyRef),
      finalize(() => this.sitesLoading.set(false)),
    ).subscribe((sites) => {
      this.sites.set(new Map(sites.filter((site) => site !== null)));
    });
  }

  protected loadAllergens(): void {
    this.allergensLoading.set(true);
    this.api.allergens().pipe(
      catchError(() => of(null)),
      takeUntilDestroyed(this.destroyRef),
      finalize(() => this.allergensLoading.set(false)),
    ).subscribe((items) => this.allergens.set(items));
  }

  protected selectSite(id: string): void {
    if (this.pending() || !this.siteIds().includes(id) || id === this.siteId()) return;

    this.siteId.set(id);
    this.form.reset();
    this.searchText.set('');
    this.page.set(null);
    this.clearFeedback();
    this.loadProducts(0, '');
  }

  protected changeSite(select: HTMLSelectElement): void {
    if (select.value !== this.siteId() && this.canLeavePolicy()) this.selectSite(select.value);
    select.value = this.siteId();
  }

  canLeavePolicy(): boolean {
    const editor = this.policyEditor();
    if (!editor || !this.auth.profile()) return true;
    return !editor.saving() && (!editor.dirty() || window.confirm('¿Descartar los cambios sin guardar de la política de reparto?'));
  }

  protected search(): void {
    if (this.pending()) return;
    this.loadProducts(0, this.searchText().trim());
  }

  protected focusDraft(event: MouseEvent): void {
    event.preventDefault();
    this.draftHeading()?.nativeElement.focus();
  }

  protected changePage(page: number): void {
    if (!this.pending() && !this.loading()) this.loadProducts(page);
  }

  protected loadProducts(page = this.query().page, search = this.query().search): void {
    const restaurantId = this.siteId();
    if (!restaurantId) return;

    if (page !== this.query().page || search !== this.query().search) this.notice.set('');
    this.query.set({ page, search });
    this.loading.set(true);
    this.listError.set('');
    this.queries.next({ restaurantId, page, search });
  }

  protected categoryName(id: string): string {
    return this.site()?.categories.find((category) => category.id === id)?.name ?? `Categoría #${id}`;
  }

  protected toggleAllergen(id: string, checked: boolean): void {
    const control = this.form.controls.allergenIds;
    control.setValue(checked ? [...control.value, id] : control.value.filter((value) => value !== id));
    this.clearFieldError('allergenIds');
  }

  protected clearFieldError(field: keyof CreateDish): void {
    if (this.fieldErrors()[field]) this.fieldErrors.update((errors) => ({ ...errors, [field]: undefined }));
  }

  protected createDish(): void {
    const { name, description, price, categoryId, allergenIds, portion } = this.form.getRawValue();
    if (this.pending() || !this.site()?.active || !this.allergens()) return;
    this.clearFeedback();
    if (!name.trim()) this.fieldErrors.set({ name: 'Introduce el nombre del plato.' });
    if (allergenIds.length > 100) this.fieldErrors.set({ allergenIds: 'Selecciona hasta 100 alérgenos.' });
    if (this.form.invalid || !name.trim()) return;

    const [euros, cents = ''] = price.split(/[,.]/);
    this.pending.set('draft');
    this.api.createDish(this.siteId(), {
      name: name.trim(), description: description.trim() || null,
      priceMinorUnits: Number(euros) * 100 + Number(cents.padEnd(2, '0')),
      categoryId, allergenIds, portion,
    }).pipe(
      takeUntilDestroyed(this.destroyRef),
      finalize(() => this.pending.set(null)),
    ).subscribe({
      next: (dish) => {
        this.form.reset();
        const search = (dish.name ?? '').slice(0, 100).replace(/[\uD800-\uDBFF]$/u, '');
        this.searchText.set(search);
        this.loadProducts(0, search);
        this.notice.set(`Borrador guardado: ${dish.name}. Aún no aparece en la carta pública.`);
        this.productsHeading().nativeElement.focus();
      },
      error: (error: unknown) => {
        if (error instanceof HttpErrorResponse) {
          this.fieldErrors.set({
            name: this.invalidField(error, 'name', 'Revisa el nombre del plato.'),
            description: this.invalidField(error, 'description', 'Revisa la descripción.'),
            priceMinorUnits: this.invalidField(error, 'priceMinorUnits', 'Revisa el precio.'),
            categoryId: this.invalidField(error, 'categoryId', 'Selecciona una categoría de la sede.'),
            portion: this.invalidField(error, 'portion', 'Selecciona el tamaño de la ración.'),
            allergenIds: this.invalidField(error, 'allergenIds', 'Revisa los alérgenos seleccionados.'),
          });
        }
        this.draftError.set(this.errorMessage(error, 'No se pudo guardar el borrador.'));
      },
    });
  }

  protected publish(product: CatalogProduct, status: PublicationStatus): void {
    if (this.pending() || this.loading() || !this.site()?.active || !product.active || product.status === status) return;
    this.clearFeedback();
    this.pending.set('publication');
    this.api.publish(this.siteId(), product.productId, status).pipe(
      takeUntilDestroyed(this.destroyRef),
      finalize(() => this.pending.set(null)),
    ).subscribe({
      next: (updated) => {
        this.page.update((page) => page && ({
          ...page, items: page.items.map((item) => item.productId === updated.productId ? updated : item),
        }));
        this.notice.set(`${updated.name ?? `Producto #${updated.productId}`}: ${this.statusLabels[updated.status]}.`);
      },
      error: (error: unknown) => {
        this.actionError.set(this.errorMessage(error, 'No se pudo cambiar la publicación.'));
        if (error instanceof HttpErrorResponse && [403, 404, 409].includes(error.status)) this.loadProducts();
      },
    });
  }

  private clearFeedback(): void {
    this.fieldErrors.set({});
    this.actionError.set('');
    this.draftError.set('');
    this.notice.set('');
  }

  private invalidField(error: HttpErrorResponse, field: keyof CreateDish, message: string): string | undefined {
    const fields = Object.keys(error.error?.fields ?? {});
    return fields.some((key) => key === field || key.startsWith(`${field}[`)) ? message : undefined;
  }

  private errorMessage(error: unknown, fallback: string): string {
    if (!(error instanceof HttpErrorResponse)) return fallback;
    switch (error.status) {
      case 0: return 'No se pudo conectar. Comprueba tu conexión e inténtalo de nuevo.';
      case 401: return 'La sesión ya no es válida. Vuelve a iniciar sesión.';
      case 403: return 'No tienes permiso para gestionar esta carta.';
      case 404: return 'La sede, el producto o la categoría ya no están disponibles.';
      case 409: return 'El producto no se puede publicar en su estado actual. Revisa la carta actualizada.';
      case 422: return 'No se pudo guardar el plato. Revisa que los alérgenos seleccionados estén activos.';
      default: return fallback;
    }
  }
}
