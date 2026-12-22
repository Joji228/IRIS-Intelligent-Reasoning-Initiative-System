// What the user has typed but not sent yet, kept per agent: switching to another
// agent or going Home and back finds it where it was left. In memory only.

export class Draft {
  text = $state('');
  /** Files waiting to be sent with the message. */
  files = $state<File[]>([]);
  /** Deep research for this message. */
  research = $state(false);
  /** The text came from the microphone: its reply is read aloud. */
  dictated = $state(false);
}

const drafts = new Map<string, Draft>();

export function draftFor(agentId: string): Draft {
  let d = drafts.get(agentId);
  if (!d) drafts.set(agentId, (d = new Draft()));
  return d;
}

/** Sending failed: puts the message back, before anything typed since. */
export function putBack(d: Draft, text: string, files: File[], research: boolean) {
  d.text = d.text.trim() && text ? `${text}\n${d.text}` : text || d.text;
  d.files = [...files, ...d.files];
  d.research ||= research;
}
