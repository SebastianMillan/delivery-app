export class EventSourceDouble extends EventTarget {
  readonly close = jasmine.createSpy('close');

  constructor(readonly url: string) {
    super();
  }

  invalidate(): void {
    this.dispatchEvent(new MessageEvent('orders-invalidated', { data: '{}' }));
  }

  static install(): EventSourceDouble[] {
    const sources: EventSourceDouble[] = [];
    spyOn(window, 'EventSource').and.callFake(function (url) {
      const source = new EventSourceDouble(String(url));
      sources.push(source);
      return source as unknown as EventSource;
    });
    return sources;
  }
}
