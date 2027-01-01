// The browser tools for rc's sessions, served on the same MCP server as the note tools (see notesmcp.ts).
import type { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { z } from 'zod';
import type { BrowserManager, Reply } from './manager.ts';

const GUIDE = 'rc\'s browser runs on the user\'s computer, and the user can watch it live on their phone and take over. Use it whenever the user asks you to open, use, test or book something on a website, or asks for a "live browser session". ';
const ref = z.string().describe('The element\'s ref from the latest snapshot, like e12');
/** What rc lets through without asking per call: the browser's own gate asks for the steps that matter. */
export const BROWSER_TOOL = /^mcp__rc-notes__browser_[a-z_]+$/;

export function registerBrowserTools(s: McpServer, sessionKey: string, b: BrowserManager): void {
  const out = (r: Reply) => ({ content: [{ type: 'text' as const, text: r.text }, ...(r.image ? [{ type: 'image' as const, data: r.image, mimeType: 'image/jpeg' }] : [])] });
  const add = (name: string, description: string, inputSchema: Record<string, z.ZodType>) =>
    s.registerTool(name, { description, inputSchema }, async (a: any) => out(await b.tool(sessionKey, name, a)));

  add('browser_open', `${GUIDE}Opens a web address, starting the browser if needed, and returns the page as a text outline with refs. Logins are remembered between sessions. Some sites refuse automated browsers; then tell the user, and don't try to get around it.`, { url: z.string() });
  add('browser_snapshot', 'Returns the current page as a text outline with a ref for every element. Every other browser tool returns this too.', {});
  add('browser_click', 'Clicks an element. Buttons that send, book, confirm or delete something are shown to the user for approval first. Buttons that pay are only for the user.', { ref });
  add('browser_type', 'Replaces the text of a field. Never for passwords, one-time codes or card details: use browser_ask_person for those.', { ref, text: z.string(), submit: z.boolean().optional().describe('Press Enter afterwards') });
  add('browser_select', 'Chooses options in a dropdown.', { ref, values: z.array(z.string()) });
  add('browser_press', 'Presses a key, like Enter, Escape, Tab or ArrowDown.', { key: z.string() });
  add('browser_scroll', 'Scrolls the page by most of a screen.', { direction: z.enum(['up', 'down']) });
  add('browser_back', 'Goes back to the previous page.', {});
  add('browser_wait', 'Waits for a text to appear, or for some seconds (30 at most).', { text: z.string().optional(), seconds: z.number().optional() });
  add('browser_tabs', 'Lists the open tabs, and can select or close one by its number.', { select: z.number().int().optional(), close: z.number().int().optional() });
  add('browser_size', 'Switches between the phone page (the default, easiest for the user to watch) and the desktop page, for sites that need the width.', { wide: z.boolean() });
  add('browser_screenshot', 'Returns a picture of the page. Costs much more than the outline: only when the look matters or the outline is not enough.', {});
  s.registerTool('browser_ask_person', {
    description: 'Asks the user to do something in the browser themselves: log in, type a one-time code, solve a CAPTCHA, enter card details, or press the final Pay button. They get a notification, do it on their phone and hand the browser back. End your turn right after this call.',
    inputSchema: { reason: z.string().describe('What they should do, in one short sentence, like "Log in to your account"') },
  }, async (a) => out(b.askPerson(sessionKey, a.reason)));
}
