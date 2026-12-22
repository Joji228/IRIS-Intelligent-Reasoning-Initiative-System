<script lang="ts">
  // What is left at the default provider (DeepSeek), in the top right corner of Home and of
  // every chat. It refreshes by itself; a click opens what was spent.
  import { Wallet } from '@lucide/svelte';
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
  const noKey = $derived(!app.balance && app.balanceError === NO_KEY);
  const credit = $derived(app.balance ? money(app.balance.total, app.balance.currency) : noKey ? NO_KEY : '—');
  const low = $derived(app.creditLow || noKey);
  const detail = $derived(
    app.balance
      ? `${credit} left at ${app.defaultModel?.provider_name ?? 'your AI provider'} · ${app.balanceError ? "can't check right now, last seen" : 'updated'} ${relativeTime(app.balanceUpdated)}`
      : app.balanceError || 'Checking what is left…',
  );

  function open() {
    void app.refreshBalance(true);
    app.modal = { kind: 'settings', tab: noKey ? 'providers' : 'limits' };
  }
</script>

{#if !app.balanceNone}
  <button
    class="flex h-9 shrink-0 items-center gap-1.5 rounded-full px-2.5 text-[12.5px] whitespace-nowrap tabular-nums transition hover:bg-hover max-sm:px-1.5 {low
      ? 'font-medium text-warn'
      : 'text-muted hover:text-text'}"
    onclick={open}
    use:tip={detail}
    data-tip-side="bottom"
    aria-label={app.balance ? `${credit} left` : credit}
  >
    <Wallet size={14} class="shrink-0 max-sm:hidden" />
    {credit}
  </button>
{/if}
