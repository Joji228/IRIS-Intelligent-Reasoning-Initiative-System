// What an agent's orb shows: its state (what it's up to), the faces it
// cycles through in that state, and what its speech bubble says.

import type { Mood } from './types';

export type OrbState =
  | 'idle'
  | 'sleeping'
  | 'thinking'
  | 'searching'
  | 'reading'
  | 'working'
  | 'team'
  | 'reviewing'
  | 'compacting'
  | 'waiting'
  | 'designing'
  | 'celebrate'
  | 'failed'
  | 'unread'
  | 'spawn'
  | 'spin';

/** One face: each eye's shape and place, the brows, and the eye style. */
export interface Face {
  /** Eye style: open pills, smiling arcs (^ ^), closed lines, stars or little crosses. */
  eyes: 'open' | 'happy' | 'closed' | 'star' | 'cross';
  /** Left and right eye: [scaleX, scaleY, rotate°, dx, dy]. */
  l: [number, number, number, number, number];
  r: [number, number, number, number, number];
  /** Brows: none, or [left rotate°, right rotate°, lift] (lift < 0 raises them). */
  brows?: [number, number, number];
  /** Where the head turns: [x, y, tilt°]. Left out, it follows the eyes (`lookOf`). */
  head?: [number, number, number];
}

const eye = (sx = 1, sy = 1, rot = 0, dx = 0, dy = 0): Face['l'] => [sx, sy, rot, dx, dy];

export const FACES = {
  neutral: { eyes: 'open', l: eye(), r: eye() },
  soft: { eyes: 'open', l: eye(1, 0.86, 0, 0, 0.4), r: eye(1, 0.86, 0, 0, 0.4) },
  glanceLeft: { eyes: 'open', l: eye(1, 1, 0, -2, 0), r: eye(0.94, 1, 0, -2, 0) },
  glanceRight: { eyes: 'open', l: eye(0.94, 1, 0, 2, 0), r: eye(1, 1, 0, 2, 0) },
  curious: { eyes: 'open', l: eye(1.08, 1.1, 0, 0.6, -0.4), r: eye(0.96, 0.78, 0, 0.6, 0.4), brows: [-6, 10, -1.4], head: [1, -0.6, 5] },
  wide: { eyes: 'open', l: eye(1.12, 1.12), r: eye(1.12, 1.12), brows: [-8, 8, -2.2] },
  pondering: { eyes: 'open', l: eye(0.95, 0.9, 0, 1.8, -2.4), r: eye(0.95, 0.9, 0, 1.8, -2.4), brows: [-10, 0, -1.6] },
  ponderLeft: { eyes: 'open', l: eye(0.95, 0.9, 0, -1.8, -2.2), r: eye(0.95, 0.9, 0, -1.8, -2.2), brows: [0, 10, -1.6] },
  focused: { eyes: 'open', l: eye(1, 0.8, 0, 0, 0.4), r: eye(1, 0.8, 0, 0, 0.4), brows: [14, -14, 0.6] },
  determined: { eyes: 'open', l: eye(1.04, 0.66, -6, 0, 0.8), r: eye(1.04, 0.66, 6, 0, 0.8), brows: [20, -20, 1.2] },
  readingL: { eyes: 'open', l: eye(1, 0.72, 0, -1.6, 1.2), r: eye(1, 0.72, 0, -1.6, 1.2), brows: [6, -6, 0.6] },
  readingR: { eyes: 'open', l: eye(1, 0.72, 0, 1.6, 1.2), r: eye(1, 0.72, 0, 1.6, 1.2), brows: [6, -6, 0.6] },
  suspicious: { eyes: 'open', l: eye(1.04, 0.42, 0, 0.8, 0.6), r: eye(1.04, 0.5, 0, 0.8, 0.6), brows: [4, -12, 0.8] },
  lookUp: { eyes: 'open', l: eye(1, 1, 0, 0.6, -2.2), r: eye(1, 1, 0, 0.6, -2.2), brows: [-6, 6, -1.6] },
  worried: { eyes: 'open', l: eye(0.92, 0.9, 0, 0, -0.6), r: eye(0.92, 0.9, 0, 0, -0.6), brows: [-16, 16, -1.2] },
  happy: { eyes: 'happy', l: eye(), r: eye() },
  proud: { eyes: 'happy', l: eye(1.06, 1, -6, 0, -0.6), r: eye(1.06, 1, 6, 0, -0.6), brows: [-8, 8, -1.6] },
  wink: { eyes: 'open', l: eye(1.06, 1.06), r: eye(1, 0.14, 0, 0, 0.8), brows: [-6, 6, -1.2] },
  sad: { eyes: 'open', l: eye(1, 0.6, 14, 0, 1.4), r: eye(1, 0.6, -14, 0, 1.4), brows: [-18, 18, -0.6] },
  starry: { eyes: 'star', l: eye(), r: eye(), brows: [-8, 8, -2] },
  dizzy: { eyes: 'cross', l: eye(), r: eye(), brows: [-14, 14, -0.8] },
  squeezed: { eyes: 'closed', l: eye(1, 1, 12), r: eye(1, 1, -12), brows: [18, -18, 1], head: [0, 0.8, 0] },
  smirk: { eyes: 'open', l: eye(1, 0.62, 0, 0.8, 0.6), r: eye(1.04, 0.95, 0, 0.8, 0), brows: [6, 12, -0.8] },
  drowsy: { eyes: 'open', l: eye(1, 0.36, 0, 0, 1.4), r: eye(1, 0.36, 0, 0, 1.4) },
  asleep: { eyes: 'closed', l: eye(), r: eye(), head: [-0.6, 1.8, 0] },
  bliss: { eyes: 'closed', l: eye(1, 1, -8), r: eye(1, 1, 8), brows: [-8, 8, -1.8] },
  upLeft: { eyes: 'open', l: eye(1, 1, 0, -2, -2), r: eye(0.94, 1, 0, -2, -2), brows: [-6, 6, -1.8] },
  upRight: { eyes: 'open', l: eye(0.94, 1, 0, 2, -2), r: eye(1, 1, 0, 2, -2), brows: [-6, 6, -1.8] },
  lookDown: { eyes: 'open', l: eye(1, 0.9, 0, 0, 2), r: eye(1, 0.9, 0, 0, 2) },
  dazed: { eyes: 'cross', l: eye(0.9, 0.9), r: eye(0.9, 0.9), brows: [-10, 10, -1.6], head: [0, 0.6, -5] },
} satisfies Record<string, Face>;

/** Where the head points for a face: the way the eyes look, a bit less far. */
export function lookOf(f: Face): readonly [number, number, number] {
  return f.head ?? [((f.l[3] + f.r[3]) / 2) * 1.1, ((f.l[4] + f.r[4]) / 2) * 0.7, 0];
}

export type FaceName = keyof typeof FACES;

/** Faces each state cycles through (the first is shown first). */
export const POOLS: Record<OrbState, FaceName[]> = {
  idle: ['neutral', 'soft', 'glanceLeft', 'neutral', 'glanceRight', 'curious'],
  sleeping: ['asleep'],
  thinking: ['pondering', 'ponderLeft', 'soft', 'pondering'],
  searching: ['curious', 'glanceLeft', 'wide', 'glanceRight', 'focused'],
  reading: ['readingL', 'readingR'],
  working: ['focused', 'determined', 'focused', 'readingR', 'readingL'],
  team: ['neutral', 'happy', 'glanceLeft'],
  reviewing: ['suspicious', 'focused', 'suspicious', 'readingR'],
  waiting: ['lookUp', 'worried', 'lookUp', 'soft'],
  designing: ['curious', 'wide', 'happy', 'pondering'],
  compacting: ['squeezed', 'determined', 'squeezed', 'focused'],
  celebrate: ['happy', 'starry', 'proud', 'wink'],
  failed: ['dizzy', 'sad', 'worried', 'sad'],
  unread: ['wide', 'happy', 'curious'],
  spawn: ['starry', 'happy'],
  spin: ['happy'],
};

/** How long each face holds in a state (ms, before a little random jitter). */
export const HOLD: Partial<Record<OrbState, number>> = {
  idle: 9000,
  reading: 900,
  searching: 1300,
  working: 1900,
  thinking: 2400,
  celebrate: 900,
  waiting: 2600,
  compacting: 1100,
};

/** A small thing an orb with nothing to do does now and then: a movement (`act-…` in
 *  AgentAvatar; some are faces only), how long it takes, and the faces it makes on the way.
 *  Between them it rests. */
export interface Act {
  name: string;
  ms: number;
  /** [when in ms, which face], in order. Left out, it keeps the face it has. */
  faces?: [number, FaceName][];
  /** How often it comes up, against the others. */
  weight: number;
}

export const ACTS: Act[] = [
  { name: 'blink', ms: 260, weight: 9 },
  { name: 'blink2', ms: 520, weight: 3 },
  { name: 'look', ms: 2400, faces: [[0, 'glanceLeft'], [900, 'glanceRight'], [1900, 'neutral']], weight: 4 },
  { name: 'wonder', ms: 2600, faces: [[0, 'upRight'], [1100, 'upLeft'], [2100, 'soft']], weight: 2 },
  { name: 'drift', ms: 4200, weight: 2 },
  { name: 'tilt', ms: 1800, faces: [[0, 'curious']], weight: 3 },
  { name: 'twinkle', ms: 1100, weight: 2 },
  { name: 'orbit', ms: 1900, faces: [[0, 'glanceRight'], [300, 'lookDown'], [750, 'glanceLeft'], [1200, 'lookUp'], [1650, 'neutral']], weight: 2.5 },
  { name: 'hop', ms: 900, faces: [[0, 'happy']], weight: 1.5 },
  { name: 'hula', ms: 2400, faces: [[0, 'happy'], [1900, 'proud']], weight: 1.5 },
  { name: 'peek', ms: 2100, faces: [[0, 'neutral'], [500, 'glanceLeft'], [980, 'glanceRight'], [1450, 'wide']], weight: 1.5 },
  { name: 'spin', ms: 1300, faces: [[0, 'neutral'], [440, 'happy']], weight: 1.5 },
  { name: 'comet', ms: 1500, faces: [[0, 'upLeft'], [550, 'lookUp'], [850, 'upRight'], [1300, 'starry']], weight: 1.5 },
  { name: 'hum', ms: 2600, faces: [[0, 'bliss'], [2100, 'happy']], weight: 1.2 },
  { name: 'yawn', ms: 2500, faces: [[0, 'drowsy'], [650, 'squeezed'], [1750, 'drowsy'], [2200, 'soft']], weight: 1 },
  { name: 'doze', ms: 2900, faces: [[0, 'drowsy'], [900, 'asleep'], [1920, 'wide'], [2550, 'neutral']], weight: 0.8 },
  { name: 'sneeze', ms: 1300, faces: [[0, 'worried'], [380, 'squeezed'], [780, 'dazed'], [1100, 'neutral']], weight: 0.5 },
];

const acts = (...names: string[]) => ACTS.filter((a) => names.includes(a.name));

/** With a reply to read: it tries to catch your eye. */
export const NUDGES: Act[] = [
  { name: 'nudge', ms: 1100, faces: [[0, 'wide'], [600, 'happy']], weight: 5 },
  ...acts('hop', 'blink'),
];

/** When it is pressed. */
export const POKES: Act[] = [
  { name: 'squish', ms: 750, faces: [[0, 'squeezed'], [220, 'happy']], weight: 5 },
  ...acts('hop', 'spin', 'hula', 'sneeze'),
];

/** Picks an act; `x` is a random number from 0 to 1. */
export function pickAct(from: Act[], x: number): Act {
  let left = x * from.reduce((n, a) => n + a.weight, 0);
  for (const a of from) if ((left -= a.weight) <= 0) return a;
  return from[0];
}

const SEARCH = ['web_search', 'web_fetch', 'search_chats', 'search_files', 'code_search', 'search_apps', 'browser_open', 'browser_click', 'browser_type', 'browser_scroll', 'browser_back', 'browser_login'];
const READ = ['read_file', 'list_files', 'code_read', 'code_diff', 'browser_read', 'view_image', 'use_skill', 'get_settings', 'list_routines', 'list_accounts', 'list_models', 'get_time', 'system_status', 'code_status'];
const TEAM = ['list_agents', 'create_agent', 'delegate_task', 'check_task', 'dismiss_agent', 'keep_agent', 'request_tools'];

/** What the orb is up to, from the agent's run, mood and unread replies. */
export function orbState(opts: {
  activity?: string;
  mood?: Mood;
  working?: boolean;
  waiting?: boolean;
  unread?: boolean;
  sleepy?: boolean;
}): OrbState {
  const { activity, mood, working, waiting, unread, sleepy } = opts;
  if (mood === 'spawn') return 'spawn';
  if (mood === 'spin') return 'spin';
  if (mood === 'happy') return 'celebrate';
  if (mood === 'sad') return 'failed';
  if (waiting || activity === 'waiting') return 'waiting';
  if (activity || working) {
    const a = activity ?? 'thinking';
    if (a === 'thinking' || a === 'writing') return 'thinking';
    if (a === 'compacting') return 'compacting';
    if (a === 'reviewing') return 'reviewing';
    if (a === 'designing') return 'designing';
    if (TEAM.includes(a)) return 'team';
    if (SEARCH.includes(a) || a.startsWith('browser_')) return 'searching';
    if (READ.includes(a)) return 'reading';
    return 'working';
  }
  if (unread) return 'unread';
  if (sleepy) return 'sleeping';
  return 'idle';
}

/** Plain words for the speech bubble, a few to rotate through on long steps. */
export function phrases(state: OrbState, activity?: string): string[] {
  const a = activity ?? '';
  const by: Record<string, string[]> = {
    web_search: ['Searching the web…', 'Looking it up…', 'Going through results…'],
    web_fetch: ['Reading a page…', 'Skimming the page…'],
    search_chats: ['Searching past chats…', 'Jogging my memory…'],
    read_file: ['Reading files…', 'Looking it over…'],
    list_files: ['Looking at files…'],
    write_file: ['Writing it down…', 'Saving a file…'],
    edit_file: ['Making a change…', 'Editing a file…'],
    search_files: ['Searching the files…'],
    check_command: ['Checking on a command…'],
    update_plan: ['Making a plan…'],
    retrying: ['No answer yet, trying again…'],
    run_command: ['Running a command…', 'Checking the output…'],
    view_image: ['Looking at the picture…'],
    memory: ['Making a note…'],
    get_time: ['Checking the time…'],
    system_status: ['Checking the server…', 'Taking its pulse…'],
    app_updates: ['Checking for updates…'],
    search_apps: ['Looking for the app…'],
    update_apps: ['Updating apps…'],
    install_app: ['Installing an app…'],
    uninstall_app: ['Removing an app…'],
    windows_updates: ['Checking Windows Update…'],
    power: ['Getting ready to restart…'],
    list_agents: ['Checking the team…'],
    create_agent: ['Bringing in a new agent…'],
    delegate_task: ['Handing out a task…', 'Passing it along…'],
    check_task: ['Checking on the team…'],
    dismiss_agent: ['Wrapping up with an agent…'],
    keep_agent: ['Keeping an agent on…'],
    request_tools: ['Asking Iris for tools…'],
    create_routine: ['Scheduling a routine…'],
    list_routines: ['Checking the routines…'],
    delete_routine: ['Removing a routine…'],
    get_settings: ['Checking the settings…'],
    change_setting: ['Changing a setting…'],
    list_models: ['Checking the models…'],
    switch_model: ['Switching models…'],
    use_skill: ['Reading a how-to…'],
    save_skill: ['Saving a how-to…'],
    list_accounts: ['Checking saved accounts…'],
    mail_search: ['Looking through the mail…'],
    mail_read: ['Reading a mail…'],
    mail_send: ['Sending a mail…'],
    calendar_events: ['Looking at the calendar…'],
    calendar_change: ['Changing the calendar…'],
    browser_open: ['Opening a page…', 'Browsing…'],
    browser_read: ['Reading the page…'],
    browser_click: ['Clicking through…'],
    browser_type: ['Typing…'],
    browser_scroll: ['Scrolling…'],
    browser_login: ['Signing in…'],
    code_status: ['Checking the code…'],
    code_search: ['Searching the code…'],
    code_read: ['Reading the code…'],
    code_edit: ['Editing the code…', 'Making changes…'],
    code_write: ['Writing code…'],
    code_diff: ['Looking at the changes…'],
    code_apply: ['Testing the change…'],
    code_install: ['Building the new version…'],
    code_verify: ['Checking the new version…'],
    compacting: ['Tidying up the chat…'],
    designing: ['Getting to know my job…', 'Setting myself up…'],
    reviewing: ['Double-checking that command…'],
    ask_user: ['Asking you something…'],
  };
  switch (state) {
    case 'waiting':
      return ['Waiting for you…', 'Need your OK…'];
    case 'celebrate':
      return ['Done!', 'All done!'];
    case 'failed':
      return ['Hit a snag…'];
    case 'unread':
      return ['New reply!'];
    case 'spawn':
      return ['Hi!'];
    case 'sleeping':
      return ['Zzz…'];
    case 'idle':
      return [];
    case 'compacting':
      return by.compacting;
    case 'thinking':
      if (a === 'writing') return ['Writing…'];
      return ['Thinking…', 'Mulling it over…', 'Piecing it together…', 'Working it out…'];
  }
  if (by[a]) return by[a];
  if (a.startsWith('mcp__')) return [`Using ${a.slice(5).split('__')[0]}…`];
  return ['Working on it…', 'Chipping away…'];
}
