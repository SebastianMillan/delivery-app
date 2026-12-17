import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, ElementRef, afterNextRender, inject, signal, viewChild } from '@angular/core';
import { ActivatedRoute, RouterLink, RouterLinkActive } from '@angular/router';
import { KitchenCommand, OperationsMock, OperationsOrder } from '../../services/operations-mock';

@Component({
  selector: 'app-operations-board',
  imports: [DatePipe, RouterLink, RouterLinkActive],
  templateUrl: './operations-board.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class OperationsBoard {
  private readonly mock = inject(OperationsMock);
  private readonly heading = viewChild.required<ElementRef<HTMLElement>>('heading');
  private readonly reloadButton = viewChild.required<ElementRef<HTMLButtonElement>>('reloadButton');

  protected readonly view = inject(ActivatedRoute).snapshot.data['view'] as OperationsOrder['view'];
  protected readonly board = signal(this.mock.readBoard(this.view));
  protected readonly message = signal('');
  protected readonly needsReload = signal(false);

  protected readonly phases: Record<OperationsOrder['state'], string> = {
    PENDING: 'Pendiente de aceptar',
    IN_KITCHEN: 'En cocina',
    READY: 'Listo para recoger',
    ON_DELIVERY: 'En reparto',
    DELIVERED: 'Entregado',
    CANCELLED: 'Cancelado',
    NOT_DELIVERED: 'No entregado',
  };

  constructor() {
    afterNextRender(() => this.heading().nativeElement.focus());
  }

  protected reload(): void {
    this.board.set(this.mock.readBoard(this.view));
    this.needsReload.set(false);
    this.message.set('Cola actualizada. Revisa la fase y las acciones disponibles.');
  }

  protected simulateConflict(): void {
    this.mock.simulateConcurrentUpdate();
    this.message.set('Cambio concurrente simulado. Prueba una acción con la versión que estás viendo.');
  }

  protected act(order: OperationsOrder, action: KitchenCommand['action'], focus: HTMLElement): void {
    const result = this.mock.actInKitchen(order.orderId, {
      requestId: crypto.randomUUID(),
      expectedVersion: order.version,
      action,
    });
    const confirmation = action === 'ACCEPT' ? 'Pedido aceptado en la demo.' : 'Pedido listo en la demo.';
    this.showResult(result, confirmation, focus);
  }

  protected offer(order: OperationsOrder, riderId: string, focus: HTMLElement): void {
    const result = this.mock.createOffer(order.orderId, {
      requestId: crypto.randomUUID(),
      expectedVersion: order.version,
      riderId,
    });
    this.showResult(result, `Oferta simulada creada para el repartidor #${riderId}.`, focus);
  }

  private showResult(
    result: ReturnType<OperationsMock['actInKitchen']> | ReturnType<OperationsMock['createOffer']>,
    confirmation: string,
    focus: HTMLElement,
  ): void {
    if ('code' in result) {
      if (result.status === 409) {
        this.needsReload.set(true);
        this.message.set('El pedido cambió. La acción no se aplicó. Recarga la cola antes de volver a intentarlo.');
        this.reloadButton().nativeElement.focus();
      } else {
        this.message.set(result.title);
      }
      return;
    }

    this.board.set(this.mock.readBoard(this.view));
    this.message.set(confirmation);
    focus.focus();
  }
}
