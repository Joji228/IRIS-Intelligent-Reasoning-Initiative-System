// What a notification says, and which replies deserve one. The same rules as the phone app's
// (android Push.kt): work Iris handed to another agent stays quiet, she reports it herself.
import { plain } from './text.ts';
import type { Message, PendingApproval } from './types';

export interface AlertText {
  title: string;
  body: string;
}

/** The note before a morning brief (the engine's brief::NAME). */
export const isBrief = (trigger: string) => trigger.startsWith('[Routine: Morning brief]');

/** A scheduled check that found nothing (the engine's routines::HEARTBEAT_OK). */
export const allClear = (content: string) => /^[\s`*.]*HEARTBEAT_OK[\s`*.]*$/i.test(content);

/** The question a reply ends on, if it does (ask_user). */
export function questionOf(m: Pick<Message, 'rounds'>): string | null {
  const step = m.rounds?.at(-1)?.tools.filter((t) => t.name === 'ask_user').at(-1);
  if (!step) return null;
  try {
    const q = (JSON.parse(step.arguments || '{}') as { question?: unknown }).question;
    return typeof q === 'string' && q.trim() ? q.trim() : null;
  } catch {
    return null;
  }
}

/** `trigger`: the message the reply answers, if known. */
export function replyAlert(name: string, m: Pick<Message, 'role' | 'status' | 'content' | 'error' | 'rounds'>, trigger = ''): AlertText | null {
  if (m.role !== 'assistant' || trigger.startsWith('[Task from ')) return null;
  if (m.status === 'error') return { title: `${name} couldn't finish`, body: plain(m.error ?? '', 160) };
  if (m.status !== 'complete' || allClear(m.content)) return null;
  const question = questionOf(m);
  if (question) return { title: `${name} has a question`, body: plain(question, 180) };
  // The answer, not its remarks between steps (like the engine's previews).
  const answer = m.rounds?.find((r) => r.content.trim() && !r.tools.length)?.content ?? m.content;
  return { title: isBrief(trigger) ? 'Your morning brief' : `${name} is done`, body: plain(answer, 180) || 'Open the chat to see it.' };
}

export function approvalAlert(name: string, a: Pick<PendingApproval, 'summary' | 'arguments'>): AlertText {
  let purpose = '';
  try {
    const p = (JSON.parse(a.arguments || '{}') as { purpose?: unknown }).purpose;
    if (typeof p === 'string') purpose = p;
  } catch {
    /* not JSON: the summary says it */
  }
  return { title: `${name} needs your OK`, body: plain(purpose || a.summary, 180) };
}

/** What was held back in the quiet hours, as one notification. */
export function heldAlert(held: AlertText[]): AlertText | null {
  if (held.length < 2) return held[0] ?? null;
  const lines = held.slice(-4).map((h) => `${h.title}: ${plain(h.body, 60)}`);
  if (held.length > 4) lines.push(`and ${held.length - 4} more`);
  return { title: `${held.length} things came in while it was quiet`, body: lines.join('\n') };
}
