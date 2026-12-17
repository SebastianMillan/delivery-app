import { DatePipe } from '@angular/common';
import { Component, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { UserRole } from '../../../core/models/user';
import { Auth } from '../../../core/services/auth';
import { CatalogAccess } from '../../../core/services/catalog-access';
import { Logout } from '../logout/logout';

@Component({
  selector: 'app-profile-page',
  imports: [DatePipe, Logout, RouterLink],
  templateUrl: './profile.html'
})
export class ProfilePage {
  readonly auth = inject(Auth);
  readonly adminLayout = inject(ActivatedRoute).snapshot.data['adminLayout'] === true;
  readonly catalogSites = this.adminLayout
    ? undefined
    : toSignal(inject(CatalogAccess).restaurantIds(), { initialValue: [] });
  readonly roleLabels: Record<UserRole, string> = {
    ADMIN: 'Administración',
    CLIENT: 'Cliente',
    EMPLOYEE: 'Personal',
    RIDER: 'Reparto'
  };
}
