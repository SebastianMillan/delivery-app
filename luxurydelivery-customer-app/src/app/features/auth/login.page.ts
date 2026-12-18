import { HttpErrorResponse } from '@angular/common/http';
import { Component, computed, inject, signal } from '@angular/core';
import { form, FormField, FormRoot, maxLength, required } from '@angular/forms/signals';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { IonContent } from '@ionic/angular/ion-content';
import { firstValueFrom } from 'rxjs';
import { CustomerSession } from '../../core/auth/customer-session';
import {
  checkoutV1Route,
  orderChatRoute,
  orderNoticesRoute,
} from '../checkout-v1/checkout-v1.route';

@Component({
  imports: [FormField, FormRoot, IonContent, RouterLink],
  templateUrl: './login.page.html',
})
export class LoginPage {
  private readonly session = inject(CustomerSession);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly query = toSignal(this.route.queryParamMap, {
    initialValue: this.route.snapshot.queryParamMap,
  });
  private readonly noticesTarget = computed(() => {
    const target = this.query().get('returnUrl');
    return orderNoticesRoute != null && target === `/${orderNoticesRoute.path}`;
  });
  private readonly chatTarget = computed(
    () =>
      orderChatRoute != null &&
      /^\/pedidos\/[1-9]\d*\/chat(?:\?[^#]*)?$/.test(this.query().get('returnUrl') ?? ''),
  );
  private readonly credentials = signal({ username: '', password: '' });
  protected readonly error = signal('');
  protected readonly noticesSessionExpired = computed(
    () => this.noticesTarget() && this.query().get('sessionExpired') === '1',
  );
  protected readonly chatSessionExpired = computed(
    () => this.chatTarget() && this.query().get('sessionExpired') === '1',
  );

  protected readonly loginForm = form(
    this.credentials,
    ({ username, password }) => {
      required(username);
      required(password);
      maxLength(username, 255);
      maxLength(password, 255);
    },
    { submission: { action: () => this.login() } },
  );

  private async login() {
    const { username, password } = this.credentials();
    this.error.set('');
    try {
      await firstValueFrom(this.session.login(username.trim(), password));
    } catch (error) {
      this.error.set(
        error instanceof HttpErrorResponse && error.status === 401
          ? 'El usuario o la contraseña no coinciden con una cuenta de cliente.'
          : 'No pudimos iniciar sesión. Inténtalo de nuevo.',
      );
      return;
    }
    this.credentials.set({ username: '', password: '' });
    const target = this.route.snapshot.queryParamMap.get('returnUrl') ?? '';
    const allowed =
      /^\/(?:perfil|carrito|restaurantes\/[1-9]\d*|pedidos(?:\/[1-9]\d*)?)(?:\?[^#]*)?$/;
    const checkoutTarget = checkoutV1Route && target.split('?')[0] === `/${checkoutV1Route.path}`;
    await this.router.navigateByUrl(
      allowed.test(target) || checkoutTarget || this.noticesTarget() || this.chatTarget()
        ? target
        : '/',
      { replaceUrl: true },
    );
  }
}
