<script lang="ts">
  // Settings → Notifications: this browser's own switch, and the quiet hours, which count for
  // every phone and browser (they are the server's).
  import { app } from '../app.svelte';
  import { alerts } from '../alerts.svelte';
  import type { Quiet } from '../types';
  import SettingRow from './SettingRow.svelte';
  import Switch from './Switch.svelte';

  const quiet = $derived(app.quiet);
  // The server's clock, when it isn't this device's.
  const serverClock = $derived.by(() => {
    if (!quiet || quiet.offset === -new Date().getTimezoneOffset()) return '';
    return new Date(Date.now() + (quiet.offset + new Date().getTimezoneOffset()) * 60_000).toTimeString().slice(0, 5);
  });

  async function save(change: Partial<Quiet>) {
    if (!app.api || !quiet) return;
    const { on, from, to, approvals } = { ...quiet, ...change };
    try {
      app.setQuiet(await app.api.putQuiet({ on, from, to, approvals }));
    } catch (e) {
      app.error(e);
      app.setQuiet({ ...quiet });
    }
  }
</script>

<h3 class="mb-3 text-[15px] font-semibold">Notifications</h3>
{#if alerts.supported}
  <div class="rows">
    <SettingRow
      title="In this browser"
      hint={alerts.permission === 'denied'
        ? 'Your browser blocks them. Click the icon left of the web address, allow notifications, then switch this on.'
        : 'When an agent is done or needs your OK while you do something else. I.R.I.S. has to be open in a tab.'}
    >
      <Switch on={alerts.on} label="Notifications" onclick={() => (alerts.on ? alerts.turnOff() : void alerts.turnOn())} />
    </SettingRow>
  </div>
{:else}
  <p class="text-[12.5px] leading-relaxed text-faint">They come from the web app on a computer and from the Android app; each has its own switch there.</p>
{/if}

{#if quiet}
  <h3 class="mt-7 mb-3 text-[15px] font-semibold">Quiet hours</h3>
  <div class="rows">
    <SettingRow title="Hold notifications back" hint="On all your phones and browsers. What came in meanwhile is shown together when they end; agents keep working.">
      <Switch on={quiet.on} label="Quiet hours" onclick={() => void save({ on: !quiet.on })} />
    </SettingRow>
    {#if quiet.on}
      <SettingRow title="From, until" hint={serverClock ? `By the server's clock, where it is ${serverClock} now.` : quiet.active ? 'It is quiet now.' : ''}>
        <div class="flex items-center gap-2">
          <input type="time" class="input w-auto!" aria-label="From" value={quiet.from} onchange={(e) => e.currentTarget.value && void save({ from: e.currentTarget.value })} />
          <span class="text-faint">–</span>
          <input type="time" class="input w-auto!" aria-label="Until" value={quiet.to} onchange={(e) => e.currentTarget.value && void save({ to: e.currentTarget.value })} />
        </div>
      </SettingRow>
      <SettingRow title="Let approvals through" hint="An agent stands still until you answer one. Off: they wait for the end too.">
        <Switch on={quiet.approvals} label="Let approvals through" onclick={() => void save({ approvals: !quiet.approvals })} />
      </SettingRow>
    {/if}
  </div>
  {#if quiet.on}
    <p class="mt-3 text-[12px] leading-relaxed text-faint">Finished work, questions and problems wait. Your morning brief always comes at the time you picked.</p>
  {/if}
{/if}
