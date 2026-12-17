import { CurrencyPipe, DecimalPipe } from '@angular/common';
import {
  afterNextRender,
  ChangeDetectionStrategy,
  Component,
  computed,
  ElementRef,
  inject,
  Injector,
  OnInit,
  signal,
  viewChild,
} from '@angular/core';
import { form, FormField, FormRoot, pattern, required } from '@angular/forms/signals';
import { RouterLink } from '@angular/router';
import { IonContent } from '@ionic/angular/ion-content';
import { IonIcon } from '@ionic/angular/ion-icon';
import { IonSpinner } from '@ionic/angular/ion-spinner';
import {
  arrowForward,
  chevronDown,
  chevronForward,
  gridOutline,
  locationOutline,
  optionsOutline,
  restaurantOutline,
  star,
  timeOutline,
} from 'ionicons/icons';
import { firstValueFrom } from 'rxjs';
import { CustomerSession } from '../../../core/auth/customer-session';
import { CurrentOrder } from '../../orders/current-order';
import { CustomerCatalog, POSTAL_CODE } from '../customer-catalog';
import { CustomerRestaurant } from '../customer-restaurant';

type CatalogResult =
  | { kind: 'idle' }
  | { kind: 'loading'; postalCode: string }
  | { kind: 'error'; postalCode: string }
  | { kind: 'ready'; postalCode: string; restaurants: CustomerRestaurant[] };

const SAVED_POSTAL_CODE = 'luxury-delivery.postal-code';
const EMPTY_FILTERS = { onlyOpen: false, maxPrice: '', maxDelivery: '', minRating: '' };

@Component({
  selector: 'app-discover',
  imports: [
    CurrencyPipe,
    CurrentOrder,
    DecimalPipe,
    FormField,
    FormRoot,
    IonContent,
    IonIcon,
    IonSpinner,
    RouterLink,
  ],
  styleUrl: './discover.page.css',
  templateUrl: './discover.page.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DiscoverPage implements OnInit {
  private readonly catalog = inject(CustomerCatalog);
  private readonly injector = inject(Injector);
  private readonly restaurantsTitle =
    viewChild.required<ElementRef<HTMLHeadingElement>>('restaurantsTitle');
  private readonly filterButton = viewChild<ElementRef<HTMLButtonElement>>('filterButton');
  private readonly zone = signal({ postalCode: '' });
  private readonly filters = signal(EMPTY_FILTERS);
  private readonly filterDraft = signal(EMPTY_FILTERS);
  protected readonly profile = inject(CustomerSession).profile;
  protected readonly visible = signal(true);

  protected readonly icons = {
    arrowForward,
    chevronDown,
    chevronForward,
    gridOutline,
    locationOutline,
    optionsOutline,
    restaurantOutline,
    star,
    timeOutline,
  };
  protected readonly result = signal<CatalogResult>({ kind: 'idle' });
  protected readonly cuisine = signal<string | null>(null);
  protected readonly filtersOpen = signal(false);
  protected readonly activeFilters = computed(
    () => Object.values(this.filters()).filter(Boolean).length,
  );
  private readonly restaurants = computed(() => {
    const result = this.result();
    return result.kind === 'ready' ? result.restaurants : [];
  });
  protected readonly categories = computed(() => {
    const categories = new Map<string, string | null>();
    for (const { cuisine, image } of this.restaurants()) {
      if (cuisine && !categories.get(cuisine)) {
        categories.set(cuisine, image);
      }
    }
    return Array.from(categories, ([name, image]) => ({ name, image }));
  });
  protected readonly visibleRestaurants = computed(() => {
    const cuisine = this.cuisine();
    const { onlyOpen, maxPrice, maxDelivery, minRating } = this.filters();
    return this.restaurants().filter((restaurant) => {
      if ((cuisine && cuisine !== restaurant.cuisine) || (onlyOpen && !restaurant.open)) {
        return false;
      }
      if (
        maxDelivery &&
        (restaurant.leadMinutes === null || restaurant.leadMinutes > Number(maxDelivery))
      ) {
        return false;
      }
      if (minRating && restaurant.rating < Number(minRating)) {
        return false;
      }
      if (!maxPrice) {
        return true;
      }
      const { menu } = restaurant;
      const totalCents = menu.reduce((sum, item) => sum + Math.round(item.price * 100), 0);
      return menu.length > 0 && totalCents <= Number(maxPrice) * 100 * menu.length;
    });
  });
  protected readonly filterForm = form(this.filterDraft, {
    submission: {
      action: async () => {
        this.filters.set(this.filterDraft());
        this.closeFilters();
      },
    },
  });
  protected readonly zoneForm = form(
    this.zone,
    (fields) => {
      const message = 'Introduce un código postal de 5 cifras.';
      required(fields.postalCode, { message });
      pattern(fields.postalCode, POSTAL_CODE, { message });
    },
    {
      submission: { action: () => this.explore(this.zone().postalCode, true) },
    },
  );

  ngOnInit() {
    let postalCode: string | null;
    try {
      postalCode = localStorage.getItem(SAVED_POSTAL_CODE);
    } catch {
      return;
    }
    if (postalCode && POSTAL_CODE.test(postalCode)) {
      this.zone.set({ postalCode });
      void this.explore(postalCode, false);
    }
  }

  protected toggleFilters() {
    if (this.filtersOpen()) {
      this.closeFilters();
    } else {
      this.filterDraft.set(this.filters());
      this.filtersOpen.set(true);
    }
  }

  ionViewWillEnter() {
    this.visible.set(true);
  }

  ionViewWillLeave() {
    this.visible.set(false);
  }

  protected closeFilters() {
    this.filtersOpen.set(false);
    this.filterButton()?.nativeElement.focus();
  }

  protected resetFilterDraft() {
    this.filterDraft.set(EMPTY_FILTERS);
  }

  protected clearResultFilters() {
    this.cuisine.set(null);
    this.filters.set(EMPTY_FILTERS);
    this.closeFilters();
  }

  private async explore(postalCode: string, focusResults: boolean) {
    this.result.set({ kind: 'loading', postalCode });
    this.cuisine.set(null);
    this.filters.set(EMPTY_FILTERS);
    this.filtersOpen.set(false);

    let restaurants: CustomerRestaurant[];
    try {
      restaurants = await firstValueFrom(this.catalog.nearby(postalCode));
    } catch {
      this.result.set({ kind: 'error', postalCode });
      return;
    }

    this.result.set({ kind: 'ready', postalCode, restaurants });
    try {
      localStorage.setItem(SAVED_POSTAL_CODE, postalCode);
    } catch {
      // Private browsing may disable storage.
    }
    if (focusResults) {
      afterNextRender(
        {
          write: () => this.restaurantsTitle().nativeElement.focus({ preventScroll: true }),
        },
        { injector: this.injector },
      );
    }
  }
}
