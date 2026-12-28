import { createRequire } from 'node:module';

// qrcode-terminal is already a dependency but only prints terminal text. Its encoder is a deep import, so it sits behind this one function
// and a test fails loudly if a version change breaks it.
const require = createRequire(import.meta.url);
const QRCode = require('qrcode-terminal/vendor/QRCode');
const QRErrorCorrectLevel = require('qrcode-terminal/vendor/QRCode/QRErrorCorrectLevel');

/** Turns every character above 127 into \uXXXX. The encoder reads one byte per character, so a name like "José" would break; JSON decodes the escapes back to the same text. */
export function asciiJson(json: string): string {
  return json.replace(/[\u0080-\uffff]/g, (c) => '\\u' + c.charCodeAt(0).toString(16).padStart(4, '0'));
}

/** Rows of dark (true) and light (false) modules. */
export function qrMatrix(text: string): boolean[][] {
  const qr = new QRCode(-1, QRErrorCorrectLevel.L);
  qr.addData(text);
  qr.make();
  const n: number = qr.getModuleCount();
  const rows: boolean[][] = [];
  for (let r = 0; r < n; r++) {
    const row: boolean[] = [];
    for (let c = 0; c < n; c++) row.push(!!qr.isDark(r, c));
    rows.push(row);
  }
  return rows;
}
