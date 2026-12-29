<script lang="ts">
  import { languages, validPair, type Settings } from './bridge'
  import Icon from './Icon.svelte'

  let { config, preview, active, paused, locked, volume, primary, supported,
    onVolume, onChange, onToggle, onStop }: {
    config: Settings, preview: boolean, active: boolean, paused: boolean, locked: boolean,
    volume: number, primary: string, supported: boolean, onVolume: (value: number) => void,
    onChange: (changes: Partial<Settings>) => void, onToggle: () => void, onStop: () => void,
  } = $props()

  let audio = $state<HTMLDivElement>()
  let soundOpen = $state(false)
  let sample = $derived(preview || !supported)
  let voice = $derived(!sample && config.mode === 's2s')
  let configure = $derived(primary === '配置翻译服务')

  function swap() {
    onChange({ source_language: config.target_language, target_language: config.source_language })
  }
</script>

<svelte:window onkeydown={e => { if (e.key === 'Escape' && !e.isComposing) soundOpen = false }}
  onpointerdown={e => { if (!audio?.contains(e.target as Node)) soundOpen = false }}
  onfocusin={e => { if (!audio?.contains(e.target as Node)) soundOpen = false }}
  onblur={() => soundOpen = false}/>

{#snippet slider()}
  <input type="range" min="0" max="150" value={volume} aria-label="译音音量"
    aria-valuetext={volume + '%'} title={'译音 ' + volume + '%'} oninput={e => onVolume(+e.currentTarget.value)} />
{/snippet}

<footer class="row" aria-label="翻译控制">
  {#if sample}
    <span class="row demo"><Icon name="cc" size={18}/>字幕预览<span>仅回放示例，不采集声音</span></span>
  {:else}
    <div class="pair row">
      {#each ['source_language', 'target_language'] as side, i}
        {@const key = side as 'source_language' | 'target_language'}
        {@const other = config[i ? 'source_language' : 'target_language']}
        {#if i === 1}
          <button class="icon swap" disabled={locked} title="交换语言" aria-label="交换语言" onclick={swap}>
            <Icon name="swap" size={17}/>
          </button>
        {/if}
        <div class="lang">
          <select aria-label={i ? '译文语言' : '原文语言'} disabled={locked} value={config[key]}
            onchange={e => onChange({ [key]: e.currentTarget.value })}>
            {#if !languages[config[key]]}<option value={config[key]}>{config[key]}</option>{/if}
            {#each Object.entries(languages) as [code, language]}
              <option value={code} disabled={!validPair(code, other)}>{language}</option>
            {/each}
          </select>
          <Icon name="down" size={13}/>
        </div>
      {/each}
    </div>
    <div class="row modes" aria-label="翻译模式">
      <button aria-pressed={voice} disabled={locked}
        onclick={() => { if (!voice) onChange({ mode: 's2s' }) }}>
        <Icon name="audio" size={16}/>语音同传
      </button>
      <button aria-pressed={!voice} disabled={locked}
        onclick={() => { soundOpen = false; if (voice) onChange({ mode: 's2t' }) }}>
        <Icon name="cc" size={16}/>仅字幕
      </button>
    </div>
    {#if voice}
      <div class="row sound" bind:this={audio}>
        <button class="speaker" aria-label="声音设置" aria-expanded={soundOpen}
          title={'译音 ' + volume + '% · ' + (config.keep_original ? '翻译时保留原声' : '翻译时静音原声')}
          onclick={() => soundOpen = !soundOpen}>
          <Icon name={volume ? 'sound' : 'mute'} size={18}/><Icon name="down" size={11}/>
        </button>
        <div class="inline row">{@render slider()}<span>{volume}%</span></div>
        {#if soundOpen}
          <div class="popup mixer">
            <div class="row"><b>译音音量</b><span>{volume}%</span></div>
            {@render slider()}
            <hr/>
            <label class="row">保留原声
              <input type="checkbox" checked={config.keep_original} disabled={locked}
                onchange={e => onChange({keep_original: e.currentTarget.checked})} />
            </label>
          </div>
        {/if}
      </div>
    {/if}
  {/if}
  <div class="spacer"></div>
  <div class="row actions">
    <button class="primary" class:running={active && !paused}
      title={primary + '  ⌘ Enter'} disabled={locked} onclick={onToggle}>
      <Icon name={configure ? 'settings' : active && !paused ? 'pause' : 'play'} size={15}/>{primary}
    </button>
    {#if active}
      <button class="stop" title={(preview ? '结束预览' : '结束翻译') + '  ⇧⌘ Enter'}
        aria-label={preview ? '结束预览' : '结束翻译'} disabled={locked} onclick={onStop}>
        <Icon name="stop" size={14}/>结束
      </button>
    {/if}
  </div>
</footer>

<style>
  footer { gap: 17px; height: 82px; flex-shrink: 0 }
  footer > *:not(.spacer) { flex: none }
  .pair { gap: 2px; margin-left: -6px }
  .lang { position: relative; display: flex; align-items: center }
  .lang :global(svg) { position: absolute; right: 7px; color: var(--secondary); pointer-events: none }
  .lang select {
    min-width: 78px; appearance: none; text-align: center; text-align-last: center;
    padding: 10px 24px 10px 7px; border: none; border-radius: 8px;
    color: var(--ink); background: none; font-size: 14px; font-weight: 570;
  }
  .lang select:hover { background: var(--hover) }
  .swap { color: var(--teal); border-radius: 50% }
  .modes { padding: 3px; gap: 0; border-radius: 11px; background: var(--segment) }
  .modes button { height: 32px; padding: 0 12px; gap: 5px; font-size: 13px; font-weight: 550 }
  .modes button[aria-pressed=true] { background: var(--raised); color: var(--teal); box-shadow: 0 1px 4px #102d2720, 0 0 0 1px #102d2706 }
  .sound { position: relative; gap: 4px; font-size: 12px; font-variant-numeric: tabular-nums }
  .speaker { gap: 2px; padding: 0 5px }
  .speaker[aria-expanded=true] { color: var(--teal); background: var(--soft) }
  .sound span { color: var(--secondary); min-width: 34px }
  .inline input { width: clamp(70px, 9vw, 126px) }
  .mixer { top: auto; left: -75px; bottom: 44px; width: 208px; padding: 15px 16px; font-size: 13px }
  .mixer .row { justify-content: space-between }
  .mixer input[type=range] { width: 100%; margin: 12px 0 6px }
  .mixer label { padding-top: 8px }
  .actions button { height: 40px; min-width: 121px; padding: 0 14px }
  .actions .running, .actions button:not(:only-child) { min-width: 88px }
  .actions .stop { min-width: 76px; border-radius: 11px; background: var(--red-bg); color: var(--danger); font-size: 13px }
  .actions .stop:hover { background: var(--danger); color: var(--surface) }
  .demo { font-weight: 550; color: var(--teal) }
  .demo span { color: var(--secondary); font-size: 13px; font-weight: 400; margin-left: 5px }
  @media (max-width: 836px) {
    .inline { display: none }
    footer { gap: 10px }
  }
  @media (max-width: 750px) {
    footer { gap: 5px; height: 70px }
    .pair { gap: 0 }
    .lang select { min-width: 70px; font-size: 13px }
    .modes button { padding: 0 9px }
    .actions { gap: 6px }
    .actions button:not(:only-child) { min-width: 72px; padding: 0 11px }
  }
  @media (max-width: 640px) {
    footer { flex-wrap: wrap; height: auto; padding-block: 10px }
  }
</style>
