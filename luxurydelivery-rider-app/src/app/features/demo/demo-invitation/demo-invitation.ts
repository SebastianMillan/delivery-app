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
import { DemoRiderSession } from '../../../core/auth/demo-rider-session';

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
  protected readonly denied = signal(false);

  protected readonly invitationForm = form(
    this.invitation,
    ({ code }) => {
      required(code, { message: 'Introduce un código de invitación demo.' });
      maxLength(code, 64, { message: 'El código debe tener como máximo 64 caracteres.' });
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

    return this.denied() ? 'La invitación demo no es válida o está deshabilitada.' : '';
  });

  constructor() {
    afterNextRender(() => this.heading().nativeElement.focus());
  }

  private async activate(): Promise<void> {
    if (!this.session.activate(this.invitation().code)) {
      this.denied.set(true);
      this.invitationForm.code().focusBoundControl();
      return;
    }

    this.invitation.set({ code: '' });
    await this.router.navigateByUrl('/turno', { replaceUrl: true });
  }
}
