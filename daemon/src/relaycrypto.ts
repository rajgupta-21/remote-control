import { createCipheriv, createDecipheriv, hkdfSync, randomBytes } from 'node:crypto';

/*
 * The seal between the phone and this computer when they talk through the relay (docs/protocol.md, "Relay").
 * The Android app has the same code in net/RelayCrypto.kt; both are checked against the same test vectors.
 *
 * Both sides send 16 random bytes, then make two keys (one per direction) from the pairing token and those bytes. Every
 * record is AES-256-GCM with a counter as nonce, so a record that is changed, repeated, dropped or reordered does not open.
 */
const VERSION = 1;
const RANDOM_LEN = 16, TAG_LEN = 16;
/** Longer messages are cut into pieces this big. */
export const RECORD_MAX = 256 * 1024;
const LAST = 0, MORE = 1, PING = 2, PONG = 3;

const derive = (token: string, salt: Uint8Array, info: string, len: number) => Buffer.from(hkdfSync('sha256', Buffer.from(token, 'hex'), salt, `rc relay v1 ${info}`, len));

/** The room's name. It comes from the token, so a new token also means a new room. */
export const relayRoom = (token: string): string => derive(token, Buffer.alloc(0), 'room', 16).toString('hex');

const nonce = (n: number) => { const b = Buffer.alloc(12); b.writeBigUInt64BE(BigInt(n), 4); return b; };

export type Opened = { kind: 'text'; text: string } | { kind: 'ping' } | { kind: 'pong' } | { kind: 'part' } | { kind: 'other' };

export class RelaySeal {
  private readonly sendKey: Buffer;
  private readonly openKey: Buffer;
  private sent = 0;
  private opened = 0;
  private parts: Buffer[] = [];
  private size = 0;
  private readonly maxMessage: number;

  private constructor(sendKey: Buffer, openKey: Buffer, maxMessage: number) { this.sendKey = sendKey; this.openKey = openKey; this.maxMessage = maxMessage; }

  static greeting(random: Buffer = randomBytes(RANDOM_LEN)): Buffer { return Buffer.concat([Buffer.from([VERSION]), random]); }

  /** Null when the other side's greeting is not one we know. */
  static make(role: 'computer' | 'phone', token: string, phoneGreeting: Uint8Array, computerGreeting: Uint8Array, maxMessage = 64 * 1024 * 1024): RelaySeal | null {
    for (const g of [phoneGreeting, computerGreeting]) if (g.length !== 1 + RANDOM_LEN || g[0] !== VERSION) return null;
    const salt = Buffer.concat([phoneGreeting.subarray(1), computerGreeting.subarray(1)]);
    const fromPhone = derive(token, salt, 'from phone', 32), fromComputer = derive(token, salt, 'from computer', 32);
    return role === 'computer' ? new RelaySeal(fromComputer, fromPhone, maxMessage) : new RelaySeal(fromPhone, fromComputer, maxMessage);
  }

  private record(kind: number, body: Uint8Array): Buffer {
    const c = createCipheriv('aes-256-gcm', this.sendKey, nonce(this.sent++));
    return Buffer.concat([c.update(Buffer.from([kind])), c.update(body), c.final(), c.getAuthTag()]);
  }
  text(s: string): Buffer[] {
    const b = Buffer.from(s, 'utf8');
    const out: Buffer[] = [];
    let at = 0;
    for (; b.length - at > RECORD_MAX; at += RECORD_MAX) out.push(this.record(MORE, b.subarray(at, at + RECORD_MAX)));
    out.push(this.record(LAST, b.subarray(at)));
    return out;
  }
  ping(): Buffer { return this.record(PING, Buffer.alloc(0)); }
  pong(): Buffer { return this.record(PONG, Buffer.alloc(0)); }

  /** A record of a newer version is genuine but means nothing to us: 'other', so new kinds don't break older phones or computers. Throws when the record was not made with our key, or is not the next one. */
  open(b: Uint8Array): Opened {
    if (b.length < 1 + TAG_LEN) throw new Error('short record');
    const d = createDecipheriv('aes-256-gcm', this.openKey, nonce(this.opened));
    d.setAuthTag(b.subarray(b.length - TAG_LEN));
    const plain = Buffer.concat([d.update(b.subarray(0, b.length - TAG_LEN)), d.final()]);
    this.opened++;
    const kind = plain[0], body = plain.subarray(1);
    if (kind === PING) return { kind: 'ping' };
    if (kind === PONG) return { kind: 'pong' };
    if (kind !== LAST && kind !== MORE) return { kind: 'other' };
    this.size += body.length;
    if (this.size > this.maxMessage) throw new Error('message too big');
    this.parts.push(body);
    if (kind === MORE) return { kind: 'part' };
    const text = Buffer.concat(this.parts).toString('utf8');
    this.parts = []; this.size = 0;
    return { kind: 'text', text };
  }
}
