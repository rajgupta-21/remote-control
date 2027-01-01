import { createCipheriv, createDecipheriv, createECDH, createHash, createPublicKey, hkdfSync, randomBytes, verify } from 'node:crypto';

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
const LAST = 0, MORE = 1, PING = 2, PONG = 3, BLOB = 4;

const derive = (token: string, salt: Uint8Array, info: string, len: number) => Buffer.from(hkdfSync('sha256', Buffer.from(token, 'hex'), salt, `rc relay v1 ${info}`, len));

/** The room's name. It comes from the token, so a new token also means a new room. */
export const relayRoom = (token: string): string => derive(token, Buffer.alloc(0), 'room', 16).toString('hex');

const nonce = (n: number) => { const b = Buffer.alloc(12); b.writeBigUInt64BE(BigInt(n), 4); return b; };

export type Opened = { kind: 'text'; text: string } | { kind: 'ping' } | { kind: 'pong' } | { kind: 'part' } | { kind: 'blob'; meta: any; data: Buffer } | { kind: 'other' };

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

  /** Version 2: the same seal with keys made by `answerPhone` / `greetComputer`. */
  static withKeys(sendKey: Buffer, openKey: Buffer, maxMessage = 64 * 1024 * 1024): RelaySeal { return new RelaySeal(sendKey, openKey, maxMessage); }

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
  /** Bytes (a picture) with a few facts about them, in one record: as text they would be a third bigger. Older phones skip it. */
  blob(meta: object, data: Uint8Array): Buffer {
    const m = Buffer.from(JSON.stringify(meta), 'utf8'), head = Buffer.alloc(2);
    if (m.length + data.length > RECORD_MAX) throw new Error('blob too big');
    head.writeUInt16BE(m.length);
    return this.record(BLOB, Buffer.concat([head, m, data]));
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
    if (kind === BLOB) {
      const n = body.readUInt16BE(0);
      return { kind: 'blob', meta: JSON.parse(body.subarray(2, 2 + n).toString('utf8')), data: body.subarray(2 + n) };
    }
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

/*
 * Version 2: every phone and the computer also have a key of their own (docs/protocol.md, "Keys of each device").
 *   phone    -> [2][16 random][65 temporary key]
 *   computer -> [2][16 random][65 temporary key][65 own key][signature over both greetings]
 * The record keys come from the pairing token AND the two temporary keys, which are thrown away: someone who records the
 * traffic and learns the token later still can't read it. The phone compares the computer's own key with the one in its
 * pairing code. The phone proves its own key inside `hello`, by signing [Handshake.transcript].
 */
const V2 = 2, POINT_LEN = 65, CURVE = 'prime256v1';
const HEAD = 1 + RANDOM_LEN + POINT_LEN;
export type Handshake = { seal: RelaySeal; /** the computer's answer */ greeting: Buffer; /** what the phone signs in `hello` */ transcript: Buffer };
export type Identity = { publicPoint: Buffer; sign(data: Buffer): Buffer };

/** How a pairing code names the computer's key: 128 bits of its SHA-256. */
export const fingerprintOf = (point: Uint8Array): string => createHash('sha256').update(point).digest().subarray(0, 16).toString('base64url');
export const isV2 = (greeting: Uint8Array): boolean => greeting[0] === V2;

const signedByComputer = (phone: Buffer, mine: Buffer) => Buffer.concat([Buffer.from('rc computer v2'), phone, mine]);
const signedByPhone = (phone: Buffer, computer: Buffer) => Buffer.concat([Buffer.from('rc phone v2'), phone, computer]);
function keys(token: string, shared: Buffer, phone: Buffer, computer: Buffer): { fromPhone: Buffer; fromComputer: Buffer } {
  const ikm = Buffer.concat([Buffer.from(token, 'hex'), shared]), salt = createHash('sha256').update(phone).update(computer).digest();
  const key = (info: string) => Buffer.from(hkdfSync('sha256', ikm, salt, `rc relay v2 ${info}`, 32));
  return { fromPhone: key('from phone'), fromComputer: key('from computer') };
}

/** The computer's side. Null when the greeting is not a version 2 greeting we can use. */
export function answerPhone(token: string, phoneGreeting: Uint8Array, me: Identity, maxMessage?: number): Handshake | null {
  const phone = Buffer.from(phoneGreeting);
  if (phone.length !== HEAD || phone[0] !== V2) return null;
  const dh = createECDH(CURVE);
  const head = Buffer.concat([Buffer.from([V2]), randomBytes(RANDOM_LEN), dh.generateKeys(), me.publicPoint]);
  let shared: Buffer;
  try { shared = dh.computeSecret(phone.subarray(1 + RANDOM_LEN)); } catch { return null; } // not a point on the curve
  const greeting = Buffer.concat([head, me.sign(signedByComputer(phone, head))]);
  const k = keys(token, shared, phone, greeting);
  return { seal: RelaySeal.withKeys(k.fromComputer, k.fromPhone, maxMessage), greeting, transcript: signedByPhone(phone, greeting) };
}

/** The phone's side (net/Handshake.kt is the real one; this is for tests). [finish] is null when it is not the computer with that key. */
export function greetComputer() {
  const dh = createECDH(CURVE);
  const phone = Buffer.concat([Buffer.from([V2]), randomBytes(RANDOM_LEN), dh.generateKeys()]);
  return {
    greeting: phone,
    finish(token: string, answer: Buffer, fingerprint: string): Handshake | null {
      if (answer.length <= HEAD + POINT_LEN || answer[0] !== V2) return null;
      const head = answer.subarray(0, HEAD + POINT_LEN), own = head.subarray(HEAD);
      if (fingerprintOf(own) !== fingerprint) return null;
      try {
        const key = createPublicKey({ format: 'jwk', key: { kty: 'EC', crv: 'P-256', x: own.subarray(1, 33).toString('base64url'), y: own.subarray(33).toString('base64url') } });
        if (!verify('sha256', signedByComputer(phone, head), key, answer.subarray(head.length))) return null;
        const k = keys(token, dh.computeSecret(head.subarray(1 + RANDOM_LEN, HEAD)), phone, answer);
        return { seal: RelaySeal.withKeys(k.fromPhone, k.fromComputer), greeting: answer, transcript: signedByPhone(phone, answer) };
      } catch { return null; }
    },
  };
}
