<script lang="ts">
  import { onMount, tick, untrack } from 'svelte'
  import { clock, type Transcript, type Entry, type Format } from './transcript'
  import Icon from './Icon.svelte'

  let { feed, preview, active, paused, locked, ready, bilingual, autoScroll,
    onBilingual, onExport, onPreview, onClear, notify }: {
    feed: { history: Transcript }, preview: boolean, active: boolean, paused: boolean,
    locked: boolean, ready: boolean, bilingual: boolean, autoScroll: boolean,
    onBilingual: () => void, onExport: (format: Format | 'copy') => void,
    onPreview: () => void, onClear: () => void, notify: (text: string) => void,
  } = $props()

  let list: HTMLDivElement
  let width = 0, height = 0
  let menu: HTMLDivElement
  let open = $state(false)
  let searching = $state(false)
  let query = $state('')
  let field = $state<HTMLInputElement>()
  let following = $state(true)
  const batch = 100
  let limit = $state(batch)
  let count = $derived(feed.history.entries.length)
  let filter = $derived(query.trim().toLowerCase())
  let records = $derived.by(() => {
    const entries = feed.history.entries
    if (!filter) return { rows: entries }
    return { rows: entries.filter(e => (bilingual && e.source.toLowerCase().includes(filter))
      || e.translation.toLowerCase().includes(filter)) }
  })
  let rows = $derived(records.rows.slice(-limit))
  let hasMore = $derived(records.rows.length > rows.length)
  let last: Transcript | undefined

  export function bottom() {
    following = true
    limit = batch
    list.scrollTop = list.scrollHeight
  }

  export function search() {
    if (!count) return
    open = false
    searching = true
    void tick().then(() => { field?.focus(); field?.select() })
  }

  function closeSearch() {
    searching = false
    query = ''
  }

  // Keep the same first row mounted while the reader is scrolled up.
  $effect.pre(() => {
    const current = feed.history
    const length = count
    untrack(() => {
      if (last !== current) {
        following = true
        closeSearch()
        limit = batch
        last = current
      } else if (list && !filter && (!following || !autoScroll) && length > limit) {
        const first = Number(list.querySelector('article')?.dataset.id ?? 0)
        limit = Math.max(limit, length - first)
      }
    })
  })

  function adjustScroll() {
    if (!rows.length || filter) return
    if (following && autoScroll) bottom()
    else if (!autoScroll && list.scrollHeight > list.clientHeight) following = false
  }

  $effect(() => {
    // Toggling originals changes row height even without a new caption.
    void bilingual
    adjustScroll()
  })

  onMount(() => {
    const resize = new ResizeObserver(() => {
      width = list.clientWidth
      height = list.clientHeight
      adjustScroll()
    })
    resize.observe(list)
    return () => resize.disconnect()
  })

  async function earlier() {
    const height = list.scrollHeight
    following = false
    limit += batch
    await tick()
    list.scrollTop += list.scrollHeight - height
  }

  function exportAs(format: Format | 'copy') {
    open = false
    onExport(format)
  }

  async function copy(entry: Entry) {
    const text = [bilingual && entry.source, entry.translation].filter(Boolean).join('\n')
    try { await navigator.clipboard.writeText(text); notify('已复制这句字幕') }
    catch { notify('无法复制，请选中文字后按 ⌘ C') }
  }
</script>

<svelte:window onpointerdown={e => { if (!menu?.contains(e.target as Node)) open = false }}
  onfocusin={e => { if (!menu?.contains(e.target as Node)) open = false }}
  onblur={() => open = false}
  onkeydown={e => {
    if (e.key !== 'Escape' || e.isComposing || e.defaultPrevented ||
        document.querySelector('dialog[open], .prefs, .mixer')) return
    if (open) open = false
    else if (searching) closeSearch()
  }}/>

{#snippet highlight(text: string)}
  {@const i = filter ? text.toLowerCase().indexOf(filter) : -1}
  {#if i < 0}{text}{:else}{text.slice(0, i)}<mark>{text.slice(i, i + filter.length)}</mark>{text.slice(i + filter.length)}{/if}
{/snippet}

<section class="canvas" aria-label="字幕记录">
  <div class="bar row">
    <h2>{preview ? '示例字幕' : '字幕记录'}</h2>
    {#if count}<span class="counter">{count} 句</span>{/if}
    <div class="spacer"></div>
    {#if searching}
      <div class="find row">
        <Icon name="search" size={15}/>
        <input bind:this={field} aria-label="搜索字幕" placeholder="搜索字幕" spellcheck="false" bind:value={query}
          oninput={() => { limit = batch; list.scrollTop = 0 }} />
        {#if filter}<span>{records.rows.length} 句</span>{/if}
        <button class="icon" title="关闭搜索" aria-label="关闭搜索" onclick={closeSearch}><Icon name="close" size={14}/></button>
      </div>
    {:else}
      <button class="icon" aria-label="搜索字幕" title="搜索字幕  ⌘ F" disabled={!count} onclick={search}>
        <Icon name="search" size={17}/>
      </button>
    {/if}
    <button class="small" aria-pressed={bilingual} aria-label="显示原文"
      title={bilingual ? '隐藏原文' : '显示原文'} onclick={onBilingual}>
      <Icon name="cc" size={17}/>原文
    </button>
    <div class="menu" bind:this={menu}>
      <button class="small" aria-label="导出字幕" aria-expanded={open} disabled={!count} onclick={() => open = !open}>
        <Icon name="download" size={16}/>导出<Icon name="down" size={12}/>
      </button>
      {#if open}
        <div class="popup">
          <button onclick={() => exportAs('copy')}>复制全文<Icon name="copy" size={15}/></button>
          <button onclick={() => exportAs('txt')}>纯文本 <kbd>TXT</kbd></button>
          <button onclick={() => exportAs('srt')}>视频字幕 <kbd>SRT</kbd></button>
          <button onclick={() => exportAs('json')}>结构化数据 <kbd>JSON</kbd></button>
          {#if !active}
            <hr/>
            <button class="clear" onclick={() => { open = false; onClear() }}>清空记录</button>
          {/if}
        </div>
      {/if}
    </div>
  </div>

  <div class="list" bind:this={list} onscroll={() => {
    // A queued scroll can fire after layout but before ResizeObserver.
    if (following && autoScroll && (list.clientWidth !== width || list.clientHeight !== height)) return
    if (!filter) following = list.scrollHeight - list.clientHeight - list.scrollTop < 28
  }}>
    {#if !count || !records.rows.length}
      <div class="empty">
        {#if filter}
          <Icon name="search" size={30}/>
          <h3>没有找到相关字幕</h3>
          <button onclick={closeSearch}>查看全部</button>
        {:else}
          <div class="wave" class:moving={active && !paused} aria-hidden="true">
            {#each [3,6,12,8,17,26,13,32,48,29,64,38,22,44,29,15,21,11,6,9,3] as h, i}
              <i style:height={h + 'px'} style:opacity={1 - Math.abs(i - 10) / 13} style:animation-delay={-i * .21 + 's'}></i>
            {/each}
          </div>
          <h3>{paused ? '已暂停' : active ? '正在等待声音' : ready ? '还没有字幕' : '实时双语字幕'}</h3>
          {#if !active}
            <button class="sample" disabled={locked} title="回放内置示例，不采集声音" onclick={onPreview}>
              <Icon name="play" size={12}/>字幕预览
            </button>
          {/if}
        {/if}
      </div>
    {:else}
      {#if hasMore}<button class="earlier" onclick={earlier}>加载更早的字幕</button>{/if}
      {#each rows as entry (entry.id)}
        {@const pending = active && !paused && !entry.translationFinal && !entry.interrupted}
        <article data-id={entry.id} class:fresh={pending}>
          <time>{entry.start_ms == null ? '···' : clock(entry.start_ms)}</time>
          <div>
            {#if bilingual && entry.source}
              <p class="source" dir="auto">{@render highlight(entry.source)}</p>
            {/if}
            {#if entry.translation}
              <p class="target" dir="auto">{@render highlight(entry.translation)}</p>
            {:else if !bilingual && !entry.translationFinal}
              <p class="source">{pending ? '正在翻译…' : '暂无译文'}</p>
            {/if}
          </div>
          {#if entry.translation || (bilingual && entry.source)}
            <button class="copy icon" title="复制这句" aria-label="复制这句" onclick={() => copy(entry)}>
              <Icon name="copy" size={16}/>
            </button>
          {/if}
        </article>
      {/each}
    {/if}
  </div>
  {#if count && !following && !filter}
    <button class="latest outline" onclick={bottom}><Icon name="arrow" size={14}/>回到最新</button>
  {/if}
</section>

<style>
  .canvas {
    flex: 1; display: flex; flex-direction: column; min-height: 0; position: relative;
    border: 1px solid var(--line); box-shadow: var(--shadow); border-radius: 17px; background: var(--surface);
  }
  .bar { padding: 10px 13px 10px 21px; border-bottom: 1px solid var(--line); gap: 7px }
  .counter { color: var(--muted); margin-left: 3px; font-size: 12px }
  .small { padding: 0 9px; font-size: 13px; height: 30px; gap: 5px }
  .small[aria-pressed=true], .small[aria-expanded=true] { color: var(--teal); background: var(--soft) }
  .menu { position: relative }
  .menu .popup button { justify-content: space-between }
  .clear { color: var(--danger) }
  .find { padding: 0 5px 0 9px; gap: 6px; border-radius: 9px; background: var(--base); color: var(--secondary); height: 32px }
  .find:focus-within { box-shadow: 0 0 0 2px var(--teal) }
  .find input { width: clamp(78px, 15vw, 200px); padding: 0; color: var(--ink); border: none; outline: none; background: transparent; font-size: 13px }
  .find span { color: var(--muted); font-size: 12px }
  .find button { width: 22px; height: 22px }
  .list { flex: 1; overflow-y: auto; overflow-anchor: none; border-radius: 0 0 17px 17px }
  .empty { min-height: 100%; display: flex; flex-direction: column; align-items: center; justify-content: center;
    padding: 20px; color: var(--muted); gap: 10px }
  .wave { display: flex; align-items: center; gap: 5px; height: 68px; margin-bottom: 5px; color: var(--teal) }
  .wave i { width: 4px; border-radius: 4px; background: currentColor }
  .wave i:nth-child(11) { background: #e68b56 }
  h3 { font-size: 18px; letter-spacing: -.35px; color: var(--ink); font-weight: 600 }
  .sample { font-size: 13px; color: var(--teal); border: 1px solid var(--line); height: 32px; border-radius: 16px; margin-top: 2px }
  article { margin: 0 21px; padding: 16px 0; display: grid; grid-template-columns: 63px minmax(0,1fr) 30px; gap: 14px; overflow-wrap: anywhere }
  article + article { border-top: 1px solid var(--line) }
  article time { padding-top: 5px }
  .source { font-size: 15px; line-height: 1.5; color: var(--secondary) }
  .target { font-size: 19px; font-weight: 540; line-height: 1.55 }
  .source + .target { margin-top: 4px }
  .fresh .target { color: var(--teal) }
  .copy { opacity: 0 }
  article:hover .copy, .copy:focus-visible { opacity: 1 }
  mark { background: #ffdd84; color: #302200; border-radius: 3px }
  .earlier { margin: 8px auto; font-size: 13px }
  .latest { position: absolute; bottom: 12px; left: 50%; margin-left: -52px; font-size: 12px; height: 31px; border-radius: 16px }
  @media (prefers-reduced-motion: no-preference) {
    .moving i { animation: wave 1.5s ease-in-out infinite alternate }
    @keyframes wave { from { transform: scaleY(.4) } to { transform: scaleY(1) } }
  }
  @media (max-width: 720px) {
    .bar { padding-inline: 15px 9px; gap: 6px }
    article { margin: 0 15px; grid-template-columns: 60px minmax(0,1fr) 26px; gap: 9px }
  }
</style>
