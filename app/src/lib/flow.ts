// How a reply's text flows onto the screen while it is being written.

/** Splits waiting text into what to show now and what waits: about a third of it, up to the
 *  end of a word. Little waiting: a few letters at a time. A burst: quickly, but not at once. */
export function nextWords(waiting: string, all = false): [now: string, later: string] {
  let n = Math.max(12, Math.ceil(waiting.length / 3));
  if (all || n >= waiting.length) return [waiting, ''];
  const space = waiting.slice(n, n + 24).search(/\s/);
  if (space >= 0) n += space + 1;
  // Never half of an emoji.
  else if (/[\uD800-\uDBFF]/.test(waiting[n - 1])) n++;
  return [waiting.slice(0, n), waiting.slice(n)];
}

/** The last piece of a reply still being written, made whole: bold, code and links that haven't
 *  been closed yet would show their raw marks for a moment. */
export function mend(block: string): string {
  if (/^\s{0,3}(`{3,}|~{3,})/.test(block) || /^( {4}|\t)/.test(block)) return block;
  // The first lines of a table, before it can be told it is one.
  if (/^\s*\|[^\n]*(\n[\s|:-]*)?$/.test(block)) return '';
  let s = block
    // [text](http://hal…  and [tex…
    .replace(/!?\[([^\]\n]*)\]\([^)\s]*$/, '$1')
    .replace(/!?\[([^\]\n]{0,120})$/, (whole, text) => (/^[ xX]?$/.test(text) ? '' : text));
  const line = s.slice(s.lastIndexOf('\n') + 1);
  if ((line.match(/`/g)?.length ?? 0) % 2) return /`$/.test(s) ? s.slice(0, -1) : s + '`';
  // A mark with nothing after it yet.
  s = s.replace(/(^|[\s(])(\*{1,3}|~~|_{1,2})$/, '$1');
  const words = s.replace(/`[^`\n]*`/g, '');
  if ((words.match(/\*\*/g)?.length ?? 0) % 2) s = s.endsWith('*') && !s.endsWith('**') ? s + '*' : s.trimEnd() + '**';
  return s;
}
