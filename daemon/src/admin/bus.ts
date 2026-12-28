import { EventEmitter } from 'node:events';

/** "Something the portal shows has changed." Sources emit it; the live stream turns it into one snapshot per second at most. */
export class AdminBus extends EventEmitter {
  changed(): void { this.emit('changed'); }
}
