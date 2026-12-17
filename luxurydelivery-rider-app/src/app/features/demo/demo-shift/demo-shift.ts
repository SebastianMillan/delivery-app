import {
  afterNextRender,
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  inject,
  viewChild,
} from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { DemoRiderSession } from '../../../core/auth/demo-rider-session';

@Component({
  imports: [RouterLink],
  selector: 'rider-demo-shift',
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './demo-shift.html',
})
export class DemoShift {
  private readonly router = inject(Router);
  private readonly heading = viewChild.required<ElementRef<HTMLHeadingElement>>('heading');
  protected readonly session = inject(DemoRiderSession);

  constructor() {
    afterNextRender(() => this.heading().nativeElement.focus());
  }

  protected async logout(): Promise<void> {
    this.session.close();
    await this.router.navigateByUrl('/invitacion', { replaceUrl: true });
  }
}
