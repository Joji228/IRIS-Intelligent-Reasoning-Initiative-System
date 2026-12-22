// How much room there is. Phones show one thing at a time: the chat list on
// Home, or a chat. Wider windows have the sidebar next to it.
import { app, RAIL_LIST } from './app.svelte';

const phone = typeof window === 'undefined' ? null : matchMedia('(max-width: 767px)');

class Layout {
  narrow = $state(phone?.matches ?? false);
  /** The sidebar shows names (otherwise only the orbs, or no sidebar at all). */
  list = $derived(!this.narrow && app.railWidth >= RAIL_LIST);

  constructor() {
    phone?.addEventListener('change', () => (this.narrow = phone.matches));
  }
}

export const layout = new Layout();
