import { CurrencyPipe, DecimalPipe } from '@angular/common';
import { Component, computed, ElementRef, inject, signal, viewChild } from '@angular/core';
import { rxResource, toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { IonBackButton } from '@ionic/angular/ion-back-button';
import { IonContent } from '@ionic/angular/ion-content';
import { IonFooter } from '@ionic/angular/ion-footer';
import { IonIcon } from '@ionic/angular/ion-icon';
import { star, timeOutline } from 'ionicons/icons';
import { firstValueFrom } from 'rxjs';
import { CustomerSession } from '../../../core/auth/customer-session';
import { CartQuantity } from '../../cart/cart-quantity';
import { CustomerCart } from '../../cart/customer-cart';
import { orderError } from '../../orders/customer-orders';
import { CustomerCatalog, POSTAL_CODE } from '../customer-catalog';
import { MenuItem } from '../customer-restaurant';

@Component({
  imports: [
    CartQuantity,
    CurrencyPipe,
    DecimalPipe,
    IonBackButton,
    IonContent,
    IonFooter,
    IonIcon,
    RouterLink,
  ],
  selector: 'app-restaurant',
  styleUrl: './restaurant.page.css',
  templateUrl: './restaurant.page.html',
})
export class RestaurantPage {
  private readonly route = inject(ActivatedRoute);
  private readonly catalog = inject(CustomerCatalog);
  private readonly carts = inject(CustomerCart);
  private readonly session = inject(CustomerSession);
  private readonly router = inject(Router);
  private readonly heading = viewChild.required<ElementRef<HTMLHeadingElement>>('heading');
  private readonly visible = signal(true);
  private readonly params = toSignal(this.route.paramMap, {
    initialValue: this.route.snapshot.paramMap,
  });
  private readonly query = toSignal(this.route.queryParamMap, {
    initialValue: this.route.snapshot.queryParamMap,
  });

  protected readonly icons = { star, timeOutline };
  protected readonly profile = this.session.profile;
  protected readonly changing = signal(false);
  protected readonly cartError = signal('');
  protected readonly basket = rxResource({
    params: () => (this.visible() && this.profile() ? this.session.access.revision : undefined),
    stream: () => this.carts.get(),
  });
  protected readonly activeCart = computed(() =>
    this.basket.hasValue() ? this.basket.value() : null,
  );
  protected readonly cartItems = computed(
    () => new Map(this.activeCart()?.items.map((item) => [item.productId, item])),
  );
  protected readonly cartQuantity = computed(
    () => this.activeCart()?.items.reduce((sum, item) => sum + item.quantity, 0) ?? 0,
  );
  protected readonly restaurant = rxResource({
    params: () => {
      const id = this.params().get('id');
      const postalCode = this.query().get('cp');
      if (id && /^[1-9][0-9]*$/.test(id) && postalCode && POSTAL_CODE.test(postalCode)) {
        return { id, postalCode };
      }
      return undefined;
    },
    stream: ({ params }) => this.catalog.restaurant(params.postalCode, params.id),
  });

  protected readonly menuSections = computed(() => {
    const categories = new Map<string, MenuItem[]>();
    for (const item of this.restaurant.hasValue() ? (this.restaurant.value()?.menu ?? []) : []) {
      const items = categories.get(item.category);
      if (items) {
        items.push(item);
      } else {
        categories.set(item.category, [item]);
      }
    }
    return Array.from(categories, ([name, items]) => ({ name, items }));
  });

  ionViewDidEnter() {
    this.heading().nativeElement.focus({ preventScroll: true });
  }

  ionViewWillEnter() {
    this.visible.set(true);
    this.basket.reload();
  }

  ionViewWillLeave() {
    this.visible.set(false);
    this.cartError.set('');
  }

  protected async changeQuantity(restaurantId: number, productId: number, step: 1 | -1) {
    if (this.changing()) return;
    const revision = this.session.access.revision;
    this.changing.set(true);
    this.cartError.set('');
    try {
      const profile = await firstValueFrom(this.session.restore());
      if (!this.visible()) return;
      if (!profile) {
        await this.router.navigate(['/login'], { queryParams: { returnUrl: this.router.url } });
        return;
      }
      if (revision !== this.session.access.revision) return;

      let request;
      if (step === 1) {
        request = this.carts.add(restaurantId, productId);
      } else {
        const cart = this.activeCart();
        const item = this.cartItems().get(productId);
        if (!cart?.revision || cart.restaurantId !== restaurantId || !item) return;
        request = this.carts.change(cart.revision, productId, item.quantity - 1);
      }
      const updated = await firstValueFrom(request);
      if (this.visible() && revision === this.session.access.revision) {
        this.basket.set(updated);
      }
    } catch (error) {
      if (this.visible() && revision === this.session.access.revision) {
        this.cartError.set(orderError(error, 'No pudimos confirmar el cambio. Revisa tu carrito.'));
        this.basket.reload();
      }
    } finally {
      this.changing.set(false);
    }
  }
}
