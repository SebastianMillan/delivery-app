import { NgTemplateOutlet } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { Auth } from '../../../../core/services/auth';
import { CatalogAccess } from '../../../../core/services/catalog-access';
import { AdminEntitiesService } from '../../services/admin-entities.service';
import { EntityIcon } from '../entity-icon/entity-icon';
import { Logout } from '../../../auth/logout/logout';

@Component({
  selector: 'app-admin-shell',
  standalone: true,
  imports: [NgTemplateOutlet, RouterOutlet, RouterLink, RouterLinkActive, EntityIcon, Logout],
  templateUrl: './admin-shell.html'
})
export class AdminShell {
  private readonly auth = inject(Auth);
  private readonly adminEntitiesService = inject(AdminEntitiesService);

  readonly entities = this.adminEntitiesService.entities;
  readonly legacyAdmin = computed(() => this.auth.profile()?.roles.includes('ADMIN') ?? false);
  readonly catalogSites = toSignal(inject(CatalogAccess).restaurantIds(), { initialValue: [] });
  readonly sidebarOpen = signal(true);

  closeDrawerOnDesktop(drawer: HTMLDialogElement): void {
    if (drawer.open && window.matchMedia('(min-width: 64rem)').matches) {
      drawer.close();
    }
  }
}
