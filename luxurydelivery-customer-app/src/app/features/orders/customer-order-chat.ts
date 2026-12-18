import { HttpClient } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import type { components } from '../../../../../contracts/generated/api-v1';
import { API_BASE_URL } from '../../core/config/api-base-url';

export type AssignmentMessage = components['schemas']['AssignmentMessage'];
export type SendMessage = components['schemas']['SendAssignmentMessage'];
export type MessagePage = components['schemas']['AssignmentMessagePage'];

@Injectable({ providedIn: 'root' })
export class CustomerOrderChat {
  private readonly http = inject(HttpClient);
  private readonly base = `${inject(API_BASE_URL)}/v1`;
  private readonly privateRequest = { cache: 'no-store', timeout: 10000 } as const;

  current(orderId: string) {
    return this.http.get<components['schemas']['ChatAssignment']>(
      `${this.base}/orders/${encodeURIComponent(orderId)}/chat-assignment`,
      this.privateRequest,
    );
  }

  list(assignmentId: string, after: number) {
    return this.http.get<MessagePage>(
      `${this.base}/assignments/${encodeURIComponent(assignmentId)}/messages`,
      { ...this.privateRequest, params: { after, limit: 20 } },
    );
  }

  send(assignmentId: string, message: SendMessage) {
    return this.http.post<AssignmentMessage>(
      `${this.base}/assignments/${encodeURIComponent(assignmentId)}/messages`,
      message,
      this.privateRequest,
    );
  }
}
