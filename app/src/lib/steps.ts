// How an agent's steps and the engine's own messages read in the chat.
import type { Message, Round, ToolStep } from './types';

/** Matches the engine's team::UPDATE_PREFIX: a delegated task is done. */
export const UPDATE_PREFIX = '[I.R.I.S. update]';

/** A "user" message the engine or another agent wrote, not the user. */
export const fromEngine = (content: string) => /^\[(I\.R\.I\.S\. |Routine:|Task from )/.test(content);

export type PlanStep = { step: string; status: 'todo' | 'doing' | 'done' | 'skipped' };

/** The agent's to-do list as it last wrote it (`update_plan`), if this reply has one. */
export function planOf(rounds: Round[]): PlanStep[] | null {
  const last = rounds.flatMap((r) => r.tools).filter((t) => t.name === 'update_plan' && t.status === 'done').at(-1);
  if (!last) return null;
  const same: Record<string, PlanStep['status']> = { doing: 'doing', in_progress: 'doing', done: 'done', completed: 'done', skipped: 'skipped', cancelled: 'skipped' };
  try {
    const steps = (JSON.parse(last.arguments) as { steps?: { step?: unknown; status?: unknown }[] }).steps;
    const plan = (steps ?? []).map((s) => ({ step: String(s.step ?? '').trim(), status: same[String(s.status)] ?? ('todo' as const) }));
    return plan.length ? plan : null;
  } catch {
    return null;
  }
}

/** What an agent saved to its memory, or took out, for the card under its reply. */
export function learned(step: ToolStep): { verb: 'learned' | 'forgot'; text: string } {
  let args: { action?: unknown; content?: unknown } = {};
  try {
    args = JSON.parse(step.arguments) as typeof args;
  } catch {
    /* the summary says it too */
  }
  const said = /“(.*)”/s.exec(step.summary ?? '')?.[1] ?? '';
  return args.action === 'remove' ? { verb: 'forgot', text: said } : { verb: 'learned', text: String(args.content ?? said).trim() };
}
/** The steps of a reply that changed a memory. */
export const memories = (rounds: Round[]) => rounds.flatMap((r) => r.tools).filter((t) => t.name === 'memory' && t.status === 'done' && !!t.change_id);

/** Rounds before the last that are an answer, not a remark between steps: no tools, only text. */
export const saidEarlier = (rounds: Round[]) => rounds.filter((r) => r.content.trim() && !r.tools.length);

/** One sentence of the model's thoughts: the last whole one, without markdown. While they
 *  are still coming in (`live`), nothing until there is a whole one. */
export function thought(text: string, live = false): string {
  const parts = text
    .replace(/```[\s\S]*?(```|$)/g, ' ')
    .split(/(?<=[.!?;:\u037e])\s+|\n+/)
    .map((s) => s.replace(/^\s*(?:[-*#>]+|\d+[.)])\s+/, '').replace(/[*_`]/g, '').trim())
    .filter((s) => /\p{L}{2}/u.test(s) && !/characters in the middle not shown/.test(s));
  const whole = parts.filter((s) => /[.!?]$/.test(s) && s.length > 15);
  return whole.at(-1) ?? (live ? '' : (parts.at(-1) ?? ''));
}

/** What the agent says a command does, in a few words ("Checking free disk space"); the engine
 *  works it out when the agent doesn't. */
export function purposeOf(args: string): string {
  try {
    const p = (JSON.parse(args || '{}') as Record<string, unknown>).purpose;
    return typeof p === 'string' ? p.trim().replace(/\.$/, '').slice(0, 90) : '';
  } catch {
    return '';
  }
}

/** What goes dimmed next to a command's title: what it was for, if the title doesn't say so.
 *  Never the command itself: that is one click away. */
export function noteOf(step: Pick<ToolStep, 'name' | 'status' | 'summary' | 'arguments'>): string {
  const purpose = step.name === 'run_command' ? purposeOf(step.arguments) : '';
  return purpose === stepTitle(step) ? '' : purpose;
}

/** What an approval would let through, in full: the command, or the tool's input. */
export function askedFor(args: string): string {
  try {
    const v = JSON.parse(args || '{}') as Record<string, unknown>;
    if (typeof v.command === 'string') return v.command;
    return Object.entries(v)
      .map(([k, x]) => `${k.replace(/_/g, ' ')}: ${typeof x === 'string' ? x : JSON.stringify(x)}`)
      .join('\n');
  } catch {
    return args;
  }
}

/** A step in plain words. A command goes by what it is for; its text is only shown when opened. */
export function stepTitle(step: Pick<ToolStep, 'name' | 'status' | 'summary' | 'arguments'>): string {
  if (step.name === 'run_command') {
    const purpose = purposeOf(step.arguments);
    if (purpose && (step.status === 'running' || step.status === 'done')) return purpose;
    if (step.status === 'running') return 'Running a command';
    if (step.status === 'awaiting_approval') return 'Wants to run a command';
    if (step.status === 'error') return 'A command failed';
    if (step.status === 'denied') return 'Command not allowed';
    if (step.status === 'cancelled') return 'Command stopped';
    return 'Ran a command';
  }
  return (step.summary || 'Working…').replace(/ · auto-approved$/, '');
}

/** "X finished its task" says nothing new when the reply under it opens with that same step. */
export const repeatedBelow = (message: Message, next: Message | undefined) =>
  message.role === 'user' &&
  message.content.startsWith(UPDATE_PREFIX) &&
  next?.role === 'assistant' &&
  !!next.rounds?.some((r) => r.tools.some((t) => t.name === 'check_task' || t.name === 'check_command'));

/** Replies in a row from one agent, minutes apart, read as one: only the first shows who and when. */
export const continues = (message: Message, before: Message | undefined) =>
  message.role === 'assistant' && before?.role === 'assistant' && message.created_at - before.created_at < 5 * 60_000;
