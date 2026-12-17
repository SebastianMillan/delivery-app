import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { DemoRiderSession } from './demo-rider-session';

export const invitationWithoutShift: CanActivateFn = () =>
  !inject(DemoRiderSession).shift() || inject(Router).createUrlTree(['/turno']);

export const activeDemoShift: CanActivateFn = () =>
  !!inject(DemoRiderSession).shift() || inject(Router).createUrlTree(['/invitacion']);
