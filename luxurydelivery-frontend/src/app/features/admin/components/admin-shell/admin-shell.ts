import { NgTemplateOutlet } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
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
  private readonly adminEntitiesService = inject(AdminEntitiesService);

  readonly entities = this.adminEntitiesService.entities;
  readonly sidebarOpen = signal(true);

  closeDrawerOnDesktop(drawer: HTMLDialogElement): void {
    if (drawer.open && window.matchMedia('(min-width: 64rem)').matches) {
      drawer.close();
    }
  }
}
