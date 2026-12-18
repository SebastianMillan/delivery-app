import { DatePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  ChangeDetectorRef,
  Component,
  computed,
  ElementRef,
  inject,
  linkedSignal,
  signal,
  viewChild,
} from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { Router, RouterLink } from '@angular/router';
import { IonContent } from '@ionic/angular/ion-content';
import { CustomerSession } from '../../core/auth/customer-session';
import { CustomerOrders, ORDER_STATE_LABEL } from './customer-orders';

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  imports: [DatePipe, IonContent, RouterLink],
  templateUrl: './order-notices.page.html',
})
export class OrderNoticesPage {
  private readonly api = inject(CustomerOrders);
  private readonly session = inject(CustomerSession);
  private readonly router = inject(Router);
  private readonly changeDetector = inject(ChangeDetectorRef);
  private readonly heading = viewChild.required<ElementRef<HTMLHeadingElement>>('heading');
  private readonly active = signal(false);
  private readonly accountRevision = computed(() =>
    this.active() && this.session.profile() ? this.session.access.revision : null,
  );

  protected readonly stateLabel = ORDER_STATE_LABEL;
  protected readonly page = linkedSignal({ source: this.accountRevision, computation: () => 0 });
  protected readonly notices = rxResource({
    params: () => {
      const revision = this.accountRevision();
      return revision === null ? undefined : { revision, page: this.page() };
    },
    stream: ({ params }) => this.api.notices(params.page),
  });
  protected readonly errorStatus = computed(() => {
    const error = this.notices.error();
    return error instanceof HttpErrorResponse ? error.status : null;
  });
  protected readonly sessionExpired = computed(
    () => (this.active() && !this.session.profile()) || this.errorStatus() === 401,
  );
  protected readonly signInQuery = computed(() => ({
    returnUrl: this.router.url,
    sessionExpired: '1',
  }));

  ionViewWillEnter() {
    this.active.set(true);
  }

  ionViewWillLeave() {
    this.active.set(false);
    // Ionic retains detached pages; remove the private list before it can be shown again.
    this.changeDetector.detectChanges();
  }

  ionViewDidEnter() {
    this.heading().nativeElement.focus();
  }

  protected reload() {
    if (this.notices.isLoading() || this.sessionExpired()) return;
    if (this.page() === 0) {
      this.notices.reload();
    } else {
      this.page.set(0);
    }
  }

  protected changePage(offset: -1 | 1) {
    if (this.notices.isLoading()) return;
    if (
      offset === -1 ? this.page() === 0 : !this.notices.hasValue() || !this.notices.value().hasNext
    ) {
      return;
    }
    this.page.update((page) => page + offset);
    this.heading().nativeElement.focus();
  }
}
