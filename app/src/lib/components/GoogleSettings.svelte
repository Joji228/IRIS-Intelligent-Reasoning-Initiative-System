<script lang="ts">
  // Settings → Web & services: Gmail and Google Calendar with a sign-in button (engine: google.rs).
  import { openUrl } from '@tauri-apps/plugin-opener';
  import { Mail } from '@lucide/svelte';
  import { app } from '../app.svelte';
  import { inDesktopApp } from '../connection';
  import { busy } from '../press';
  import type { GoogleStatus } from '../types';
  import SettingRow from './SettingRow.svelte';
  import Switch from './Switch.svelte';

  /** Google's own page for an app that only its maker uses: no review, no warning, a sign-in that lasts. */
  const SETUP = 'https://console.cloud.google.com/auth/overview/personal?apis=ws&clientType=desktop&isAgent=true';
  const PERMISSIONS = 'https://myaccount.google.com/permissions';

  let google = $state<GoogleStatus | null>(null);
  let form = $state<{ id: string; secret: string } | null>(null);
  let wants = $state({ mail: true, calendar: true, send: false, change: false });
  /** Choosing what to allow, or waiting for Google's page. */
  let step = $state<'' | 'choose' | 'wait'>('');
  let address = $state('');
  let leaving = $state(false);

  function show(g: GoogleStatus) {
    if (step === 'wait' && g.connected && g.since !== google?.since) {
      step = '';
      address = '';
      app.toast(g.email ? `Connected to ${g.email}` : 'Google is connected');
    }
    google = g;
  }

  $effect(() => {
    void app.googleVersion;
    // (An older server doesn't know it: no card.)
    app.api?.google().then(show, () => {});
  });

  async function saveApp() {
    if (!app.api || !form) return;
    try {
      google = await app.api.putGoogleApp(form.id.trim(), form.secret.trim());
      form = null;
      step = 'choose';
    } catch (e) {
      app.error(e);
    }
  }

  function choose() {
    if (google?.connected) wants = { mail: google.mail, calendar: google.calendar, send: google.send, change: google.change };
    step = 'choose';
  }

  async function signIn() {
    if (!app.api) return;
    // The tab opens with the click itself: a browser blocks one that opens later.
    const tab = inDesktopApp ? null : window.open('', '_blank');
    try {
      const { url } = await app.api.startGoogle(wants);
      if (inDesktopApp) await openUrl(url);
      else if (tab) {
        tab.opener = null;
        tab.location.href = url;
      } else {
        app.toast('Your browser blocked the page: allow pop-ups here, then try again.', 'error');
        return;
      }
      address = '';
      step = 'wait';
    } catch (e) {
      tab?.close();
      app.error(e);
    }
  }

  async function finish() {
    if (!app.api) return;
    try {
      show(await app.api.finishGoogle(address));
    } catch (e) {
      app.error(e);
    }
  }

  async function disconnect() {
    if (!app.api) return;
    leaving = false;
    try {
      const { revoked } = await app.api.disconnectGoogle();
      google = await app.api.google();
      if (revoked) app.toast('Disconnected: Google took the permission back');
      else app.toast(`Disconnected here, but Google couldn't be reached. Remove I.R.I.S. yourself at ${PERMISSIONS}`, 'error');
    } catch (e) {
      app.error(e);
    }
  }

  const allowed = $derived(
    google ? [google.mail && (google.send ? 'reads and sends mail' : 'reads mail'), google.calendar && (google.change ? 'reads and changes the calendar' : 'reads the calendar')].filter(Boolean).join(', ') : '',
  );
</script>

{#snippet out(href: string, text: string)}
  <a {href} target="_blank" rel="noopener" class="text-accent-hi hover:underline" onclick={(e) => { if (inDesktopApp) { e.preventDefault(); void openUrl(href); } }}>{text}</a>
{/snippet}

{#if google}
  <div class="mb-6 rounded-2xl border border-line bg-surface">
    <div class="flex items-start gap-3 px-4 py-3.5">
      <span class="grid size-[30px] shrink-0 place-items-center rounded-lg bg-accent-soft text-accent-hi"><Mail size={16} /></span>
      <div class="min-w-0 flex-1">
        <div class="flex items-center gap-2 text-[14px] leading-snug font-medium">
          Gmail & Google Calendar
          {#if google.connected}<span class="h-2 w-2 rounded-full {google.problem ? 'bg-danger' : 'bg-success'}"></span>{/if}
        </div>
        <div class="mt-0.5 text-[12px] leading-snug text-faint">
          {#if google.connected}
            <span class="break-all">{google.email || 'Connected'}</span> · {allowed}
          {:else}
            Agents can look things up in your mail and calendar, and your morning brief knows your day. They only read, unless you allow more.
          {/if}
        </div>
      </div>
      {#if step === '' && !form}
        {#if google.connected}
          <button class="btn-ghost shrink-0" onclick={choose}>Change</button>
        {:else}
          <button class="btn-primary shrink-0" onclick={() => (google!.ready ? choose() : (form = { id: '', secret: '' }))}>{google.ready ? 'Sign in' : 'Set up'}</button>
        {/if}
      {/if}
    </div>

    {#if google.problem && step === ''}
      <div class="flex items-center gap-3 border-t border-line px-4 py-3">
        <p class="min-w-0 flex-1 text-[12.5px] leading-snug text-danger">{google.problem}</p>
        <button class="btn-outline shrink-0" use:busy={async () => { if (app.api) google = await app.api.checkGoogle(); }}>Check again</button>
      </div>
    {/if}

    {#if form}
      <div class="space-y-3 border-t border-line px-4 py-3.5">
        <p class="text-[12.5px] leading-relaxed text-muted">
          Google lets software read a mailbox only through an app registered with it. You make your own, for you alone. It is free, takes about
          five minutes and is needed once.
        </p>
        <ol class="list-decimal space-y-1.5 pl-5 text-[12.5px] leading-relaxed text-muted">
          <li>Open {@render out(SETUP, "Google's setup page")} and sign in with the account whose mail you want.</li>
          <li>If it asks for the kind of app, choose <b class="font-medium text-ink">Desktop</b>. Give it any name, for example I.R.I.S.</li>
          <li>Read Google's terms, and accept them if you agree. At the end it shows a client ID and a client secret.</li>
          <li>Paste both here.</li>
        </ol>
        <div class="grid grid-cols-2 gap-3 max-sm:grid-cols-1">
          <div>
            <label class="label" for="g-id">Client ID</label>
            <input id="g-id" class="input font-mono text-[12px]" bind:value={form.id} placeholder="….apps.googleusercontent.com" autocomplete="off" spellcheck="false" />
          </div>
          <div>
            <label class="label" for="g-secret">Client secret</label>
            <input id="g-secret" class="input font-mono text-[12px]" type="password" bind:value={form.secret} autocomplete="new-password" />
          </div>
        </div>
        <div class="flex justify-end gap-2">
          <button class="btn-ghost" onclick={() => (form = null)}>Cancel</button>
          <button class="btn-primary" use:busy={saveApp} disabled={!form.id.trim() || !form.secret.trim()}>Next</button>
        </div>
      </div>
    {:else if step === 'choose'}
      <div class="divide-y divide-line border-t border-line">
        <SettingRow title="Read mail" hint="Find and read mails. Deleting is never possible.">
          <Switch on={wants.mail} label="Read mail" onclick={() => (wants.mail = !wants.mail)} />
        </SettingRow>
        {#if wants.mail}
          <SettingRow title="Send mail" hint="Every mail is shown to you first and waits for your OK, also in Full auto.">
            <Switch on={wants.send} label="Send mail" onclick={() => (wants.send = !wants.send)} />
          </SettingRow>
        {/if}
        <SettingRow title="Read the calendar" hint="All calendars you have ticked in Google Calendar.">
          <Switch on={wants.calendar} label="Read the calendar" onclick={() => (wants.calendar = !wants.calendar)} />
        </SettingRow>
        {#if wants.calendar}
          <SettingRow title="Change events" hint="Every new, changed or deleted event waits for your OK, also in Full auto.">
            <Switch on={wants.change} label="Change events" onclick={() => (wants.change = !wants.change)} />
          </SettingRow>
        {/if}
      </div>
      <div class="flex flex-wrap items-center gap-2 border-t border-line px-4 py-3">
        {#if google.connected}
          {#if leaving}
            <button class="btn-danger" use:busy={disconnect}>Yes, disconnect</button>
          {:else}
            <button class="btn-ghost hover:text-danger!" onclick={() => (leaving = true)}>Disconnect</button>
          {/if}
        {:else}
          <button class="btn-ghost" onclick={() => ((form = { id: '', secret: '' }), (step = ''))}>Use another client ID</button>
        {/if}
        <span class="flex-1"></span>
        <button class="btn-ghost" onclick={() => ((step = ''), (leaving = false))}>Cancel</button>
        <button class="btn-primary" use:busy={signIn} disabled={!wants.mail && !wants.calendar}>{google.connected ? 'Sign in again' : 'Sign in with Google'}</button>
      </div>
      <p class="px-4 pb-3.5 text-[11.5px] leading-snug text-faint">
        The sign-in stays on your server, encrypted, and is never in a backup. What agents read goes to your AI provider, like everything in a chat.
      </p>
    {:else if step === 'wait'}
      <div class="space-y-2.5 border-t border-line px-4 py-3.5">
        <p class="text-[12.5px] leading-relaxed text-muted">
          Allow it on Google's page. At the end your browser may say that a page at <span class="font-mono text-[11.5px]">127.0.0.1</span> can't be opened:
          that is how it should be. Copy the whole address of that page and paste it here.
        </p>
        <input
          class="input font-mono text-[12px]"
          aria-label="Address of the last page"
          bind:value={address}
          placeholder="http://127.0.0.1:…/?state=…&code=…"
          autocomplete="off"
          spellcheck="false"
        />
        <div class="flex justify-end gap-2">
          <button class="btn-ghost" onclick={() => (step = 'choose')}>Back</button>
          <button class="btn-primary" use:busy={finish} disabled={!address.trim()}>Finish</button>
        </div>
      </div>
    {/if}
  </div>
{/if}
