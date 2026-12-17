import { CurrencyPipe, DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { Component, computed, ElementRef, inject, signal, viewChild } from '@angular/core';
import { form, FormField, FormRoot, maxLength, pattern, required } from '@angular/forms/signals';
import { Router, RouterLink } from '@angular/router';
import { IonContent } from '@ionic/angular/ion-content';
import { firstValueFrom, Observable } from 'rxjs';
import { CustomerSession } from '../../core/auth/customer-session';
import { checkoutV1Route } from '../checkout-v1/checkout-v1.route';
import { POSTAL_CODE } from '../discover/customer-catalog';
import { CustomerOrders, OrderCart, OrderQuote, orderError } from '../orders/customer-orders';
import { CartQuantity } from './cart-quantity';
import { Cart, CartItem, CustomerCart, EMPTY_CART } from './customer-cart';

const EMPTY_ADDRESS = { street: '', city: '', postalCode: '', instructions: '' };

@Component({
  imports: [CartQuantity, CurrencyPipe, DatePipe, FormField, FormRoot, IonContent, RouterLink],
  templateUrl: './cart.page.html',
})
export class CartPage {
  private readonly carts = inject(CustomerCart);
  private readonly orders = inject(CustomerOrders);
  private readonly router = inject(Router);
  private readonly session = inject(CustomerSession);
  private readonly heading = viewChild.required<ElementRef<HTMLHeadingElement>>('heading');
  private readonly address = signal(EMPTY_ADDRESS);
  private accountRevision = this.session.access.revision;

  protected readonly cart = signal<Cart | null>(null);
  protected readonly checkoutV1Path = checkoutV1Route?.path;
  protected readonly busy = signal(false);
  protected readonly error = signal('');
  protected readonly confirmClear = signal(false);
  protected readonly uncertain = signal(false);
  protected readonly review = signal<{
    requestId: string;
    cart: OrderCart;
    quote: OrderQuote;
  } | null>(null);
  protected readonly hasUnavailable = computed(() =>
    this.cart()?.items.some((item) => !item.available),
  );

  protected readonly addressForm = form(
    this.address,
    ({ street, city, postalCode, instructions }) => {
      required(street);
      pattern(street, /\S/);
      maxLength(street, 160);
      required(city);
      pattern(city, /\S/);
      maxLength(city, 80);
      required(postalCode);
      pattern(postalCode, POSTAL_CODE);
      maxLength(instructions, 300);
    },
    { submission: { action: () => this.quote() } },
  );

  ionViewWillEnter() {
    const revision = this.session.access.revision;
    if (revision !== this.accountRevision) {
      this.accountRevision = revision;
      this.addressForm().reset(EMPTY_ADDRESS);
      this.uncertain.set(false);
      this.busy.set(false);
    }
    if (!this.uncertain() && !this.busy()) {
      this.review.set(null);
      this.confirmClear.set(false);
      this.cart.set(null);
      void this.load();
    }
  }

  ionViewDidEnter() {
    this.heading().nativeElement.focus({ preventScroll: true });
  }

  protected async load() {
    await this.run(
      async () => this.setCart(await this.forCurrentAccount(this.carts.get())),
      'No se pudo cargar el carrito.',
    );
  }

  protected async change(cart: Cart, item: CartItem, quantity: number) {
    if (!cart.revision) return;
    const revision = cart.revision;
    await this.run(async () => {
      try {
        this.setCart(
          await this.forCurrentAccount(this.carts.change(revision, item.productId, quantity)),
        );
      } catch (error) {
        await this.reloadOnCartChange(error);
        throw error;
      }
    }, 'No se pudo actualizar la cantidad.');
  }

  protected async clear(cart: Cart) {
    if (!cart.revision) return;
    const revision = cart.revision;
    this.confirmClear.set(false);
    await this.run(async () => {
      try {
        await this.forCurrentAccount(this.carts.clear(revision));
        this.setCart(EMPTY_CART);
      } catch (error) {
        await this.reloadOnCartChange(error);
        throw error;
      }
    }, 'No se pudo vaciar el carrito.');
  }

  protected edit() {
    this.review.set(null);
    this.error.set('');
  }

  protected async confirm() {
    const review = this.review();
    if (!review) return;
    await this.run(async (revision) => {
      let order;
      try {
        order = await this.forCurrentAccount(
          this.orders.checkout({
            requestId: review.requestId,
            quoteKey: review.quote.quoteKey,
            cart: review.cart,
          }),
        );
      } catch (error) {
        if (revision !== this.session.access.revision) return;
        if (error instanceof HttpErrorResponse && [400, 404, 409, 422].includes(error.status)) {
          this.uncertain.set(false);
          this.review.set(null);
          await this.reloadOnCartChange(error);
        } else {
          this.uncertain.set(true);
        }
        throw error;
      }
      this.uncertain.set(false);
      this.review.set(null);
      this.setCart(EMPTY_CART);
      this.addressForm().reset(EMPTY_ADDRESS);
      if (this.router.url.split('?')[0] === '/carrito') {
        await this.router.navigate(['/pedidos', order.id], { replaceUrl: true });
      }
    }, 'No pudimos comprobar si se recibió el pedido. Reintenta la misma confirmación o consulta Mis pedidos.');
  }

  private async quote() {
    const cart = this.cart();
    if (!cart?.revision || !cart.restaurantId || this.hasUnavailable()) return;
    const requestId = cart.revision;
    const { street, city, postalCode, instructions } = this.address();
    const payload: OrderCart = {
      restaurantId: cart.restaurantId,
      items: cart.items.map(({ productId, quantity }) => ({ productId, quantity })),
      deliveryAddress: {
        street: street.trim(),
        city: city.trim(),
        postalCode,
        instructions: instructions.trim(),
      },
    };
    await this.run(async () => {
      try {
        const quote = await this.forCurrentAccount(this.orders.quote(payload));
        this.review.set({ requestId, quote, cart: payload });
        this.heading().nativeElement.focus({ preventScroll: true });
      } catch (error) {
        await this.reloadOnCartChange(error);
        throw error;
      }
    }, 'No se pudo calcular el total. Inténtalo de nuevo.');
  }

  private setCart(cart: Cart) {
    const postalCode = cart.postalCode;
    if (postalCode && postalCode !== this.cart()?.postalCode) {
      this.address.update((address) => ({ ...address, postalCode }));
    }
    this.cart.set(cart);
  }

  private async reloadOnCartChange(error: unknown) {
    if (error instanceof HttpErrorResponse && error.status === 409) {
      try {
        this.setCart(await this.forCurrentAccount(this.carts.get()));
      } catch {
        // Keep the original error and let the customer retry the refresh.
      }
    }
  }

  private async forCurrentAccount<T>(request: Observable<T>): Promise<T> {
    const revision = this.session.access.revision;
    try {
      return await firstValueFrom(request);
    } finally {
      if (revision !== this.session.access.revision) {
        throw new Error('La sesión ha cambiado.');
      }
    }
  }

  private async run(action: (revision: number) => Promise<void>, fallback: string) {
    if (this.busy()) return;
    const revision = this.session.access.revision;
    this.busy.set(true);
    this.error.set('');
    try {
      await action(revision);
    } catch (error) {
      if (revision === this.session.access.revision) {
        this.error.set(orderError(error, fallback));
      }
    } finally {
      if (revision === this.session.access.revision) {
        this.busy.set(false);
      }
    }
  }
}
