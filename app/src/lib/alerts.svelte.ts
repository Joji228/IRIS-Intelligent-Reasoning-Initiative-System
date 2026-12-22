// Notifications from the browser while the user is doing something else (the web app; the phone
// has its own app for this). They come from the open page: nothing is sent through a push service.
import type { AlertText } from './alert-text';
import { inDesktopApp } from './connection';

const KEY = 'iris.alerts';
const phone = typeof navigator !== 'undefined' && /Android|iPhone|iPad|iPod/i.test(navigator.userAgent);

class Alerts {
  /** This browser can show them (phones only can through a push service). */
  readonly supported = typeof Notification !== 'undefined' && !inDesktopApp && !phone;
  /** "on", "off", or "" while the user hasn't chosen. */
  private choice = $state('');
  permission = $state<NotificationPermission>('default');
  private open = new Map<string, Notification>();

  constructor() {
    if (!this.supported) return;
    this.permission = Notification.permission;
    try {
      this.choice = localStorage.getItem(KEY) ?? '';
    } catch {
      /* not remembered in this browser */
    }
    // Back at the app: what they said is on the screen now.
    const back = () => {
      this.permission = Notification.permission;
      if (this.looking) this.clear();
    };
    window.addEventListener('focus', back);
    document.addEventListener('visibilitychange', back);
  }

  get on() {
    return this.supported && this.choice === 'on' && this.permission === 'granted';
  }
  /** Worth offering on the main screen: never answered, and the browser would still ask. */
  get offer() {
    return this.supported && !this.choice && this.permission !== 'denied';
  }
  /** The app is in front of the user. */
  get looking() {
    return document.visibilityState === 'visible' && document.hasFocus();
  }

  private choose(v: 'on' | 'off') {
    this.choice = v;
    try {
      localStorage.setItem(KEY, v);
    } catch {
      /* not remembered in this browser */
    }
  }

  /** Must come from a click: the browser asks the user. Whether they are on now. */
  async turnOn(): Promise<boolean> {
    if (!this.supported) return false;
    this.permission = await Notification.requestPermission();
    // (The question closed without an answer: nothing was chosen.)
    if (this.permission !== 'default') this.choose(this.permission === 'granted' ? 'on' : 'off');
    return this.on;
  }

  turnOff() {
    this.choose('off');
    this.clear();
  }

  /** One per `tag`: a newer one takes the place of the one before. */
  show(tag: string, text: AlertText, onopen: () => void) {
    if (!this.on || this.looking) return;
    try {
      const n = new Notification(text.title, { body: text.body, tag: `iris-${tag}`, icon: '/iris.png', renotify: true } as NotificationOptions);
      n.onclick = () => {
        window.focus();
        onopen();
        n.close();
      };
      n.onclose = () => {
        if (this.open.get(tag) === n) this.open.delete(tag);
      };
      this.open.set(tag, n);
    } catch {
      /* the browser won't show one from a page */
    }
  }

  clear(tag?: string) {
    for (const [t, n] of this.open) if (!tag || t === tag) n.close();
  }
}

export const alerts = new Alerts();
