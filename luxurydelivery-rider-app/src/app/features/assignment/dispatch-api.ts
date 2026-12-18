import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import type { components, operations } from '../../../../../contracts/generated/api-v1';
import { DemoRiderSession } from '../../core/auth/demo-rider-session';
import { API_BASE_URL } from '../../core/config/api-base-url';
import type { AssignmentActionRequest } from './rider-assignment';

type Schemas = components['schemas'];
type OfferActionRequest = Schemas['OfferActionRequest'];
type ListMessages = operations['listAssignmentMessages'];
type SendMessage = operations['sendAssignmentMessage'];

export function responseUncertain(status: number): boolean {
  return status === 0 || status === 408 || status >= 500 || (status >= 200 && status < 300);
}

@Injectable()
export class DispatchApi {
  private readonly http = inject(HttpClient);
  private readonly session = inject(DemoRiderSession);
  private readonly url = `${inject(API_BASE_URL).replace(/\/+$/, '')}/v1`;

  async connect(input: string): Promise<string | null> {
    const token = input.replace(/^Bearer\s+/i, '');
    if (!/^[\w-]+\.[\w-]+\.[\w-]+$/.test(token)) {
      return 'Introduce un token de acceso válido del entorno local.';
    }

    try {
      const me = await firstValueFrom(
        this.http.get<Schemas['Me']>(`${this.url}/me`, this.options(token)),
      );
      if (!me.permissions.includes('rider:operate')) {
        return 'Esta cuenta no tiene permiso de reparto.';
      }
      this.session.openDispatch(me.userId, token);
      return null;
    } catch (error) {
      if (error instanceof HttpErrorResponse && error.status === 401) {
        return 'La sesión de prueba no es válida o ha caducado.';
      }
      if (error instanceof HttpErrorResponse && error.status === 403) {
        return 'Esta cuenta no tiene permiso de reparto.';
      }
      return 'No se pudo comprobar el acceso. Comprueba que la API local está en marcha.';
    }
  }

  availability(available: boolean, restaurantId?: string) {
    return this.http.put<Schemas['RiderAvailability']>(
      `${this.url}/rider/availability`,
      { available },
      { ...this.options(), params: restaurantId ? { restaurantId } : {} },
    );
  }

  offers(page: number) {
    return this.http.get<Schemas['OfferPage']>(`${this.url}/rider/offers`, {
      ...this.options(),
      params: { page },
    });
  }

  respond(offerId: string, request: OfferActionRequest) {
    return this.http.post<Schemas['Offer']>(
      `${this.url}/rider/offers/${encodeURIComponent(offerId)}/actions`,
      request,
      this.options(),
    );
  }

  activeAssignment() {
    return this.http.get<Schemas['Assignment'] | null>(
      `${this.url}/rider/assignment`,
      this.options(),
    );
  }

  assignment(assignmentId: string) {
    return this.http.get<Schemas['Assignment']>(this.assignmentUrl(assignmentId), this.options());
  }

  advanceAssignment(assignmentId: string, request: AssignmentActionRequest) {
    return this.http.post<Schemas['Assignment']>(
      `${this.assignmentUrl(assignmentId)}/actions`,
      request,
      this.options(),
    );
  }

  messages(
    assignmentId: ListMessages['parameters']['path']['assignmentId'],
    params: NonNullable<ListMessages['parameters']['query']>,
  ) {
    return this.http.get<ListMessages['responses'][200]['content']['application/json']>(
      `${this.assignmentUrl(assignmentId)}/messages`,
      { ...this.options(), params, cache: 'no-store' },
    );
  }

  sendMessage(
    assignmentId: SendMessage['parameters']['path']['assignmentId'],
    request: SendMessage['requestBody']['content']['application/json'],
  ) {
    return this.http.post<SendMessage['responses'][200]['content']['application/json']>(
      `${this.assignmentUrl(assignmentId)}/messages`,
      request,
      this.options(),
    );
  }

  private assignmentUrl(assignmentId: string): string {
    return `${this.url}/assignments/${encodeURIComponent(assignmentId)}`;
  }

  private options(token = this.session.dispatch()?.token) {
    if (!token) throw new Error('No hay sesión de reparto activa.');
    return {
      headers: { Authorization: `Bearer ${token}` },
      redirect: 'error' as const,
      timeout: 10_000,
    };
  }
}
