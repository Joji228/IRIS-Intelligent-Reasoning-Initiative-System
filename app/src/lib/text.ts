// A message as one plain line, for the chat list, the main screen and notifications.

/** What the user reads first: no code, cards or folded details, no Markdown marks. */
export function plain(text: string, max = 0): string {
  const line = text
    .replace(/^\[(Deep research|Voice call)\]\s*/, '')
    .replace(/```[\s\S]*?(```|$)/g, ' ')
    .replace(/(^|\n)[ \t]*\[details\][ \t]*(\n[\s\S]*)?$/, ' ')
    .replace(/!?\[([^\]\n]+)\]\([^)\s]*\)/g, '$1')
    .replace(/^\s*(?:[-*+]|\d+[.)])\s+/gm, '')
    .replace(/(^|\s)_+(?=\S)|(?<=\S)_+(?=\s|$)/g, '$1')
    .replace(/[#*`>|]+/g, '')
    .replace(/\s+/g, ' ')
    .trim();
  return max && line.length > max ? line.slice(0, max - 1).trimEnd() + '…' : line;
}
