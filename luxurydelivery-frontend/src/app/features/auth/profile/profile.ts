import { DatePipe } from '@angular/common';
import { Component, inject } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { UserRole } from '../../../core/models/user';
import { Auth } from '../../../core/services/auth';
import { Logout } from '../logout/logout';

@Component({
  selector: 'app-profile-page',
  imports: [DatePipe, Logout],
  templateUrl: './profile.html'
})
export class ProfilePage {
  readonly auth = inject(Auth);
  readonly adminLayout = inject(ActivatedRoute).snapshot.data['adminLayout'] === true;
  readonly roleLabels: Record<UserRole, string> = {
    ADMIN: 'Administración',
    CLIENT: 'Cliente',
    EMPLOYEE: 'Personal',
    RIDER: 'Reparto'
  };
}
