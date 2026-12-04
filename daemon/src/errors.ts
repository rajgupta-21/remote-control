// All error types. The server maps `name` (or RcError.code) to protocol error codes.

export class BadRequest extends Error {
  override name = 'BadRequest';
}
export class NotFound extends Error {
  override name = 'NotFound';
}
export class ConflictError extends Error {
  override name = 'ConflictError';
}
export class Unsupported extends Error {
  override name = 'Unsupported';
}
/** An error with an explicit protocol code and extra fields (e.g. `paths`). */
export class RcError extends Error {
  readonly code: string;
  readonly extra: object;
  constructor(code: string, message: string, extra: object = {}) {
    super(message);
    this.code = code;
    this.extra = extra;
  }
}
