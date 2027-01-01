// The phones that may use this computer, and the computer's own key (docs/protocol.md, "Keys of each device").
// `rc pair` runs in its own process, so codes and phones live in small files that both it and the daemon read.
import { createHash, createPrivateKey, createPublicKey, generateKeyPairSync, randomBytes, randomUUID, sign, verify, type KeyObject } from 'node:crypto';
import { chmodSync, existsSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

import { PAIR_CODE_TTL_MS, PHONE_NAME_MAX } from './constants/index.ts';
import { fingerprintOf, type Identity } from './relaycrypto.ts';

const KEY_FILE = 'computer-key.pem', PHONES_FILE = 'phones.json', CODES_FILE = 'pair-codes.json';
/** More open codes than this: the oldest stop working (the portal makes one each time it shows the code). */
const CODES_MAX = 5;

export type Phone = { id: string; name: string; /** public key, SPKI in base64 */ key: string; addedAt: number; lastSeenAt: number };
type Saved = { /** true once a phone had a key: from then on the token alone is never enough */ required: boolean; phones: Phone[] };
type Code = { hash: string; until: number };

const sha = (s: string) => createHash('sha256').update(s).digest('hex');

export class Phones implements Identity {
  private readonly home: string;
  private readonly now: () => number;
  private privateKey: KeyObject | null = null;
  private point: Buffer | null = null;

  constructor(home: string, now: () => number = Date.now) { this.home = home; this.now = now; }

  // ---- this computer's key ----
  private load(): { key: KeyObject; point: Buffer } {
    if (!this.privateKey || !this.point) {
      const file = join(this.home, KEY_FILE);
      if (!existsSync(file)) this.write(KEY_FILE, String(generateKeyPairSync('ec', { namedCurve: 'prime256v1' }).privateKey.export({ type: 'pkcs8', format: 'pem' })));
      this.privateKey = createPrivateKey(readFileSync(file));
      const j = createPublicKey(this.privateKey).export({ format: 'jwk' });
      this.point = Buffer.concat([Buffer.from([4]), Buffer.from(j.x!, 'base64url'), Buffer.from(j.y!, 'base64url')]);
    }
    return { key: this.privateKey, point: this.point };
  }
  get publicPoint(): Buffer { return this.load().point; }
  get fingerprint(): string { return fingerprintOf(this.publicPoint); }
  sign(data: Buffer): Buffer { return sign('sha256', data, this.load().key); }

  // ---- one-time codes ----
  /** What a new pairing code carries: this computer's key, and a code that adds one phone. */
  pairing(): { key: string; code: string } {
    const code = randomBytes(9).toString('base64url');
    this.write(CODES_FILE, JSON.stringify([...this.codes(), { hash: sha(code), until: this.now() + PAIR_CODE_TTL_MS }].slice(-CODES_MAX)));
    return { key: this.fingerprint, code };
  }
  useCode(code: unknown): boolean {
    if (typeof code !== 'string' || !code) return false;
    const open = this.codes(), hit = open.find((c) => c.hash === sha(code));
    if (!hit) return false;
    this.write(CODES_FILE, JSON.stringify(open.filter((c) => c !== hit)));
    return true;
  }
  private codes(): Code[] {
    const all = this.read<Code[]>(CODES_FILE);
    return Array.isArray(all) ? all.filter((c) => c?.until > this.now()) : [];
  }

  // ---- phones ----
  private saved(): Saved {
    const s = this.read<Saved>(PHONES_FILE);
    // A file that is there but can't be read must not open the door for token-only phones again.
    if (!s) return { required: existsSync(join(this.home, PHONES_FILE)), phones: [] };
    return { required: s.required !== false, phones: Array.isArray(s.phones) ? s.phones : [] };
  }
  list(): Phone[] { return this.saved().phones; }
  get required(): boolean { return this.saved().required; }
  has(id: string): boolean { return this.list().some((p) => p.id === id); }

  /** True when [sig] over [transcript] was made with [key]. */
  static proves(key: unknown, sig: unknown, transcript: Buffer): boolean {
    if (typeof key !== 'string' || typeof sig !== 'string' || key.length > 400 || sig.length > 400) return false;
    try {
      const k = createPublicKey({ key: Buffer.from(key, 'base64'), format: 'der', type: 'spki' });
      return k.asymmetricKeyDetails?.namedCurve === 'prime256v1' && verify('sha256', transcript, k, Buffer.from(sig, 'base64'));
    } catch { return false; }
  }

  /** The phone behind [m] (`hello.phone`), adding it when it brings a good one-time code. Null: not one of ours. */
  admit(m: { key?: unknown; name?: unknown; sig?: unknown; code?: unknown } | undefined, transcript: Buffer): Phone | null {
    if (!m || !Phones.proves(m.key, m.sig, transcript)) return null;
    const s = this.saved(), at = this.now();
    let p = s.phones.find((x) => x.key === m.key);
    if (!p) {
      if (!this.useCode(m.code)) return null;
      p = { id: randomUUID(), name: 'Phone', key: m.key as string, addedAt: at, lastSeenAt: at };
      s.phones.push(p);
    }
    const name = typeof m.name === 'string' ? m.name.replace(/[\p{Cc}\p{Cf}]/gu, '').trim().slice(0, PHONE_NAME_MAX) : '';
    if (name) p.name = name;
    p.lastSeenAt = at;
    this.write(PHONES_FILE, JSON.stringify({ required: true, phones: s.phones }, null, 2));
    return p;
  }
  remove(id: string): boolean {
    const s = this.saved(), phones = s.phones.filter((p) => p.id !== id);
    if (phones.length === s.phones.length) return false;
    this.write(PHONES_FILE, JSON.stringify({ required: true, phones }, null, 2));
    return true;
  }
  /** A new token: every phone has to scan again. */
  clear(): void { if (this.required) this.write(PHONES_FILE, JSON.stringify({ required: true, phones: [] }, null, 2)); }

  // ---- files ----
  private read<T>(file: string): T | null { try { return JSON.parse(readFileSync(join(this.home, file), 'utf8')) as T; } catch { return null; } }
  private write(file: string, text: string): void {
    const full = join(this.home, file), tmp = `${full}.${process.pid}.tmp`;
    writeFileSync(tmp, text, { mode: 0o600 });
    chmodSync(tmp, 0o600);
    renameSync(tmp, full);
  }
}
