// Agent questions: ACP form elicitations (e.g. Claude's AskUserQuestion) turned into a shape the phone can draw,
// and the phone's answers turned back into the form content the agent expects.

export type QOption = { value: string; label: string; description?: string };
/** One question: pick one or many ([multi]) options; [customKey] is the companion free-text field, if any. */
export type QField = { key: string; question: string; header?: string; multi: boolean; options: QOption[]; customKey?: string };
export type Question = { requestId: string; message: string; fields: QField[] };

type Prop = { type?: string; title?: string; description?: string; oneOf?: any[]; anyOf?: any[]; enum?: any[]; items?: { anyOf?: any[]; oneOf?: any[]; enum?: any[] } };

const props = (req: any): Record<string, Prop> => (req?.requestedSchema?.properties ?? {}) as Record<string, Prop>;

function choices(list: any[] | undefined): QOption[] {
  return (list ?? []).map((c) => (typeof c === 'object' && c !== null
    ? { value: String(c.const ?? c.title ?? ''), label: String(c.title ?? c.const ?? ''), ...(c.description ? { description: String(c.description) } : {}) }
    : { value: String(c), label: String(c) }));
}

/** Null when the request isn't a form the phone can show (URL mode, nothing to ask). */
export function parseQuestion(requestId: string, req: any): Question | null {
  if (req?.mode !== 'form') return null;
  const p = props(req);
  const keys = Object.keys(p);
  const message = String(req.message ?? '');
  const companions = new Set<string>();
  const fields: QField[] = [];
  for (const key of keys) {
    const f = p[key];
    let options: QOption[] = [];
    let multi = false;
    if (f.type === 'array') { multi = true; options = choices(f.items?.anyOf ?? f.items?.oneOf ?? f.items?.enum); }
    else if (f.type === 'boolean') options = [{ value: 'true', label: 'Yes' }, { value: 'false', label: 'No' }];
    else options = choices(f.oneOf ?? f.anyOf ?? f.enum);
    if (!options.length) continue; // free-text fields are handled below
    const customKey = p[`${key}_custom`]?.type === 'string' ? `${key}_custom` : undefined;
    if (customKey) companions.add(customKey);
    fields.push({ key, question: '', ...(f.title ? { header: f.title } : {}), multi, options, ...(customKey ? { customKey } : {}), _d: f.description } as any);
  }
  for (const key of keys) {
    const f = p[key];
    if (f.type === 'string' && !companions.has(key) && !fields.some((x) => x.key === key)) {
      // A plain text question: no options, the answer is typed into the field itself.
      fields.push({ key, question: '', ...(f.title ? { header: f.title } : {}), multi: false, options: [], customKey: key, _d: f.description } as any);
    }
  }
  if (!fields.length) return null;
  const single = fields.length === 1;
  return {
    requestId, message,
    fields: fields.map((f: any) => {
      const { _d, ...rest } = f;
      return { ...rest, question: (single ? message : '') || _d || f.header || message || f.key };
    }),
  };
}

/** The phone's answers as form content: known fields only, typed like the schema says. */
export function toContent(req: any, values: Record<string, unknown>): Record<string, unknown> {
  const p = props(req);
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(values ?? {})) {
    const f = p[k];
    if (!f) continue;
    const list = (Array.isArray(v) ? v : [v]).filter((x) => x !== undefined && x !== null).map(String);
    if (f.type === 'array') out[k] = list;
    else if (f.type === 'boolean') out[k] = list[0] === 'true';
    else if (f.type === 'number' || f.type === 'integer') { const n = Number(list[0]); if (!Number.isNaN(n)) out[k] = n; }
    else if (list.length) out[k] = list[0];
  }
  return out;
}
