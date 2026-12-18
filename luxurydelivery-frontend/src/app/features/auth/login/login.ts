import { HttpErrorResponse } from '@angular/common/http';
import { Component, DestroyRef, inject, isDevMode, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { finalize } from 'rxjs';
import { appConfigValues } from '../../../core/config/app-config';
import { Auth } from '../../../core/services/auth';
import { API_BASE_URL } from '../../../core/tokens/api-base-url.token';
import { operationsKitchenRoutes } from '../../operations/operations-kitchen.routes';

@Component({
  selector: 'app-login',
  standalone: true,
  imports: [ReactiveFormsModule],
  templateUrl: './login.html'
})
export class Login {
  private readonly auth = inject(Auth);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly destroyRef = inject(DestroyRef);
  private readonly apiBaseUrl = inject(API_BASE_URL);

  readonly keycloakLoginUrl = appConfigValues.keycloakLogin && this.apiBaseUrl === '/api'
    ? `${this.apiBaseUrl}/auth/session/oauth2/authorization/keycloak` : null;
  readonly keycloakError = this.keycloakLoginUrl !== null
    && ['complete', 'failed'].includes(this.route.snapshot.queryParamMap.get('oidc') ?? '');
  readonly form = inject(NonNullableFormBuilder).group({
    username: ['', [Validators.required, Validators.maxLength(255)]],
    password: ['', [Validators.required, Validators.maxLength(255)]]
  });
  readonly showPassword = signal(false);
  readonly pending = signal(false);
  readonly error = signal('');

  submit(): void {
    if (this.pending()) return;

    const { username, password } = this.form.getRawValue();
    if (this.form.invalid || !username.trim()) {
      this.error.set('Introduce tu usuario y contraseña.');
      return;
    }

    this.error.set('');
    this.pending.set(true);
    this.auth.login(username.trim(), password).pipe(
      takeUntilDestroyed(this.destroyRef),
      finalize(() => this.pending.set(false))
    ).subscribe({
      next: (profile) => {
        const returnUrl = this.route.snapshot.queryParamMap.get('returnUrl');
        const canReturn = returnUrl && /^\/(?:carta|dashboard|profile|products|management\/[a-z]+)$/.test(returnUrl);
        const operationsReturn = returnUrl && isDevMode()
          && operationsKitchenRoutes.some(({ path }) => returnUrl === `/${path}`);
        const destination = operationsReturn ? returnUrl : profile.roles.includes('ADMIN')
          ? canReturn ? returnUrl : '/dashboard'
          : returnUrl === '/profile' ? '/profile' : '/carta';
        this.form.controls.password.reset();
        void this.router.navigateByUrl(destination, { replaceUrl: true });
      },
      error: (error: unknown) => this.error.set(
        error instanceof HttpErrorResponse && error.status === 401
          ? 'El usuario o la contraseña no son correctos.'
          : 'No se pudo iniciar sesión. Inténtalo de nuevo.'
      )
    });
  }
}
