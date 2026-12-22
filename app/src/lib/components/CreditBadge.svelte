<script lang="ts">
  // The default provider's API credit, top right (chat header and Home).
  import { RefreshCw, Wallet } from '@lucide/svelte';
  import { app } from '../app.svelte';
  import { relativeTime } from '../time';
  import { tip } from '../tooltip';

  const NO_KEY = 'Add an API key';
  const symbols: Record<string, string> = { USD: '$', CNY: '¥', EUR: '€' };
  const money = (amount: string, currency: string) => {
    const n = Number(amount);
    const value = Number.isFinite(n) ? n.toFixed(2) : amount;
    return symbols[currency] ? `${symbols[currency]}${value}` : `${value} ${currency}`;
  };
  const credit = $derived(app.balance ? money(app.balance.total, app.balance.currency) : app.balanceError === NO_KEY ? NO_KEY : '—');
  const low = $derived(app.creditLow || app.balanceError === NO_KEY);
  const detail = $derived(
    app.balance
      ? `${app.defaultModel?.provider_name ?? 'API'} credit: ${credit} (topped up ${money(app.balance.topped_up, app.balance.currency)}, granted ${money(app.balance.granted, app.balance.currency)}) · updated ${relativeTime(app.balanceUpdated)}${app.balancePaused ? ' · auto-refresh paused while idle' : ''}`
      : app.balanceError || 'API credit',
  );
</script>

<!-- Click for the account; the figure refreshes by itself, and on a click of the arrow. -->
{#if !app.balanceNone}
<div class="group flex shrink-0 items-center rounded-full pl-2.5 transition hover:bg-hover/60">
  <button
    class="flex items-center gap-1.5 py-1.5 text-[12.5px] tabular-nums transition {low ? 'font-medium text-warn' : 'text-faint hover:text-text'}"
    onclick={() => (app.modal = { kind: 'settings', tab: 'providers' })}
    use:tip={detail}
    data-tip-side="bottom"
  >
    <Wallet size={13} class="shrink-0" />
    {credit}
  </button>
  <button
    class="rounded-full p-1.5 text-faint opacity-0 transition group-hover:opacity-100 hover:text-text focus-visible:opacity-100 {app.balanceLoading ? 'opacity-100' : ''}"
    onclick={() => app.refreshBalance(true)}
    use:tip={'Refresh credit'}
    data-tip-side="bottom"
    aria-label="Refresh credit"
  >
    <RefreshCw size={12} class={app.balanceLoading ? 'animate-spin' : ''} />
  </button>
</div>
{/if}
