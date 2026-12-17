import {
  afterNextRender,
  ChangeDetectionStrategy,
  Component,
  computed,
  ElementRef,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { form, FormField, FormRoot, maxLength, required } from '@angular/forms/signals';
import { Router } from '@angular/router';
import { DemoRiderSession, DISPATCH_TEST_ACCESS } from '../../../core/auth/demo-rider-session';

@Component({
  imports: [FormField, FormRoot],
  selector: 'rider-demo-invitation',
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './demo-invitation.html',
})
export class DemoInvitation {
  private readonly router = inject(Router);
  private readonly session = inject(DemoRiderSession);
  private readonly heading = viewChild.required<ElementRef<HTMLHeadingElement>>('heading');
  private readonly invitation = signal({ code: '' });
  protected readonly dispatchAccess = inject(DISPATCH_TEST_ACCESS, { optional: true });
  protected readonly denied = signal(
    this.router.currentNavigation()?.extras.state?.['accessError'] ?? '',
  );

  protected readonly invitationForm = form(
    this.invitation,
    ({ code }) => {
      required(code, {
        message: this.dispatchAccess
          ? 'Introduce el Bearer de prueba.'
          : 'Introduce un código de invitación demo.',
      });
      maxLength(code, this.dispatchAccess ? 4096 : 64, { message: 'El valor es demasiado largo.' });
    },
    {
      submission: {
        action: () => this.activate(),
        onInvalid: (field) => field.code().focusBoundControl(),
      },
    },
  );

  protected readonly error = computed(() => {
    const code = this.invitationForm.code();
    if (code.touched() && code.invalid()) {
      return code.errors()[0]?.message;
    }

    return this.denied();
  });

  constructor() {
    afterNextRender(() => this.heading().nativeElement.focus());
  }

  private async activate(): Promise<void> {
    const code = this.invitation().code.trim();
    const failure = this.dispatchAccess
      ? await this.dispatchAccess(code)
      : this.session.activate(code)
        ? null
        : 'La invitación demo no es válida o está deshabilitada.';
    if (failure) {
      this.denied.set(failure);
      this.invitationForm.code().focusBoundControl();
      return;
    }

    this.invitation.set({ code: '' });
    await this.router.navigateByUrl('/turno', { replaceUrl: true });
  }
}
