// An agent's reply may have a line that is exactly "[details]". Everything before it is what
// matters (and what gets said aloud); everything after it is folded away in the chat (numbers,
// tables, sources, code). Matches the engine's REPORT_RULE and voice instructions in chat.rs.

const DETAILS_LINE = /^[ \t]*\[details\][ \t]*$/m;
/** Agents sometimes close it, like an HTML tag. */
const CLOSING_LINE = /^[ \t]*\[\/details\][ \t]*$\n?/gm;

/** Splits a reply at its `[details]` line. `details` is null when there is none. */
export function splitDetails(text: string): { spoken: string; details: string | null } {
  const m = DETAILS_LINE.exec(text);
  if (!m) return { spoken: text, details: null };
  return { spoken: text.slice(0, m.index).trimEnd(), details: text.slice(m.index + m[0].length).replace(CLOSING_LINE, '').trim() };
}
