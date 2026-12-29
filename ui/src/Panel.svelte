<script lang="ts">
  import { onMount, tick } from 'svelte'
  import { listen, emitTo, type UnlistenFn } from '@tauri-apps/api/event'
  import { getCurrentWindow } from '@tauri-apps/api/window'
  import type { PanelAction, PanelState } from './bridge'
  import Icon from './Icon.svelte'

  let view = $state.raw<PanelState>({
    entries: [], status: '等待翻译', elapsed: '', bilingual: true,
    phase: 'idle', primary: '开始翻译', busy: true, volume: 100,
    speech: false, size: 22, active: false, preview: false,
  })
  let list: HTMLDivElement
  let width = 0, height = 0
  let follow = $state(true)
  let pinned = $state(true)
  let notice = $state('')
  let timer: ReturnType<typeof setTimeout>
  let locked = $derived(view.busy || view.phase === 'stopping')
  let playing = $derived(view.phase === 'live' || view.phase === 'demo')
  let captions = $derived.by(() => {
    if (!view.bilingual) return view.entries.filter(e => e.translation.trim())
    // Recognition can run ahead. Keep the last matching pair until the next translation arrives.
    const last = view.entries.findLastIndex(e => e.translation.trim())
    return last >= 0 && view.active && view.phase !== 'paused' ? view.entries.slice(0, last + 1) : view.entries
  })

  function bottom() {
    list.scrollTop = list.scrollHeight
    follow = true
  }

  async function update(payload: PanelState) {
    if (!payload.entries.length || (payload.entries.at(-1)?.id ?? 0) < (view.entries.at(-1)?.id ?? 0)) {
      follow = true
    }
    // The main window sends a sliding history. Compensate for rows dropped above the reader.
    const first = payload.entries[0]?.id
    const removed = !follow && first !== view.entries[0]?.id
      ? list.querySelector<HTMLElement>(`article[data-id="${first}"]`)?.offsetTop ?? 0 : 0
    view = payload
    await tick()
    if (!list || view !== payload) return
    if (follow) bottom()
    else if (removed) list.scrollTop -= removed
  }

  function warn(text: string) {
    notice = text
    clearTimeout(timer)
    timer = setTimeout(() => notice = '', 3000)
  }

  function send(action: PanelAction) {
    void emitTo('main', 'booth://panel-action', action).catch(() => warn('操作失败'))
  }

  async function pin() {
    const next = !pinned
    try {
      await getCurrentWindow().setAlwaysOnTop(next)
      pinned = next
    } catch { warn('置顶失败') }
  }

  function shortcut(event: KeyboardEvent) {
    if (event.metaKey && event.key === 'Enter') {
      event.preventDefault()
      if (!locked && !event.repeat) send({ type: event.shiftKey ? 'stop' : 'toggle' })
    } else if (!(event.target instanceof HTMLInputElement)) {
      if (event.key === 'End') bottom()
      else if (event.key === 'PageUp' || event.key === 'PageDown') {
        list.scrollTop += list.clientHeight * (event.key === 'PageUp' ? -0.85 : 0.85)
      } else return
      event.preventDefault()
    }
  }

  onMount(() => {
    const resize = new ResizeObserver(() => {
      width = list.clientWidth
      height = list.clientHeight
      if (follow) bottom()
    })
    resize.observe(list)
    let mounted = true
    let unlisten: UnlistenFn | undefined
    listen<PanelState>('booth://captions', event => update(event.payload)).then(release => {
      if (!mounted) { release(); return }
      unlisten = release
      return emitTo('main', 'booth://panel-ready')
    }).catch(() => warn('无法连接主窗口'))
    return () => {
      mounted = false
      unlisten?.()
      resize.disconnect()
      clearTimeout(timer)
    }
  })
</script>

<svelte:window onkeydown={shortcut} />

<section class:immersive={playing && follow && captions.length > 0 && !notice}
  style:--caption-size={view.size + 'px'} aria-label="浮动字幕">
  <div data-tauri-drag-region class="grip" aria-hidden="true"></div>
  <div class="captions" bind:this={list}
    onscroll={() => {
      if (follow && (list.clientWidth !== width || list.clientHeight !== height)) return
      follow = list.scrollHeight - list.clientHeight - list.scrollTop < 12
    }}>
    {#each captions as entry (entry.id)}
      <article data-id={entry.id}>
        {#if view.bilingual && entry.source}<small dir="auto">{entry.source}</small>{/if}
        {#if entry.translation}<p dir="auto">{entry.translation}</p>{/if}
      </article>
    {:else}
      <div class="waiting">
        {view.phase === 'error' ? '打开主窗口查看详情' :
          view.phase === 'live' ? '正在等待声音' : view.active ? view.status : '字幕会显示在这里'}
      </div>
    {/each}
  </div>

  <div class="tools">
    <button class="transport" title={view.primary + '  ⌘ Enter'} aria-label={view.primary}
      disabled={locked} onclick={() => send({ type: 'toggle' })}>
      <Icon name={view.active && view.phase !== 'paused' ? 'pause' : 'play'} size={15}/>
    </button>
    {#if view.active}
      <button class="finish" title={view.preview ? '结束预览' : '结束翻译'} aria-label={view.preview ? '结束预览' : '结束翻译'}
        disabled={locked} onclick={() => send({ type: 'stop' })}><Icon name="stop" size={15}/></button>
    {/if}
    {#if !follow && !notice}
      <button class="jump" title="回到最新" aria-label="回到最新" onclick={bottom}>
        <Icon name="arrow" size={14}/><span>回到最新</span>
      </button>
    {:else}
      <span class="phase" class:issue={!!notice || view.phase === 'error' || view.phase === 'reconnecting'}
        role="status" title={notice || view.status}>{notice || view.status}</span>
      {#if view.active}<time>{view.elapsed}</time>{/if}
    {/if}
    <div class="space"></div>
    {#if view.speech && !view.preview}
      <label class="sound" title={'译音音量 ' + view.volume + '%'}>
        <Icon name="sound" size={16}/>
        <input type="range" min="0" max="150" value={view.volume} aria-label="译音音量" aria-valuetext={view.volume + '%'}
          oninput={e => send({ type: 'volume', value: +e.currentTarget.value })}/>
        <span>{view.volume}%</span>
      </label>
    {/if}
    <div class="size">
      <button aria-label="缩小字幕" title="缩小字幕" disabled={view.size <= 16}
        onclick={() => send({ type: 'size', value: Math.max(16, view.size - 2) })}><Icon name="minus" size={14}/></button>
      <span title="字幕字号">{view.size}</span>
      <button aria-label="放大字幕" title="放大字幕" disabled={view.size >= 32}
        onclick={() => send({ type: 'size', value: Math.min(32, view.size + 2) })}><Icon name="plus" size={14}/></button>
    </div>
    <button title={view.bilingual ? '隐藏原文' : '显示原文'} aria-label="显示原文" aria-pressed={view.bilingual}
      onclick={() => send({ type: 'bilingual' })}><Icon name="cc" size={17}/></button>
    <button title={pinned ? '取消置顶' : '窗口置顶'} aria-label="窗口置顶" aria-pressed={pinned}
      onclick={pin}><Icon name="pin" size={16}/></button>
    <button title="打开主窗口" aria-label="打开主窗口" onclick={() => send({ type: 'show' })}>
      <Icon name="window" size={17}/>
    </button>
  </div>
</section>

<style>
  section {
    --mint: #9ce3d1;
    height: 100vh;
    display: flex;
    flex-direction: column;
    color-scheme: dark;
    color: #f6fbfa;
    background: linear-gradient(160deg, #112622, #0d1c1b);
  }
  /* Reserve the native traffic lights without a second, bright title bar. */
  .grip { flex: none; height: 30px; display: grid; place-items: center; user-select: none }
  .grip::after { content: ''; width: 42px; height: 4px; border-radius: 4px; background: #d3ede840; pointer-events: none }
  .immersive:not(:hover) .grip::after { opacity: 0 }
  .captions {
    flex: 1;
    min-height: 0;
    position: relative;
    overflow-y: auto;
    overflow-anchor: none;
    overscroll-behavior: contain;
    text-align: center;
    overflow-wrap: anywhere;
  }
  article, .waiting {
    margin: 0 auto;
    max-width: 45em;
    padding: 7px clamp(14px, 4vw, 32px);
    font-size: var(--caption-size);
    line-height: 1.35;
    font-weight: 580;
    text-wrap: balance;
  }
  article:not(:last-child) { opacity: .66 }
  article:last-child, .waiting {
    display: flex;
    flex-direction: column;
    justify-content: center;
    min-height: min(100%, 178px);
  }
  article:only-child, .waiting { min-height: 100% }
  small, .waiting { font-size: max(13px, calc(var(--caption-size) * .69)); font-weight: 400; color: #bbd1cb }
  small + p { margin-top: 3px }

  .tools {
    display: flex;
    align-items: center;
    gap: 4px;
    flex: none;
    height: 40px;
    padding: 0 11px;
    background: #f1fffb08;
    box-shadow: inset 0 1px #d8fff114;
    color: #c1d3cf;
    font-size: 12px;
    font-variant-numeric: tabular-nums;
    user-select: none;
  }
  /* Keep controls reachable by Tab even when the pointer has left the window. */
  .immersive:not(:hover):not(:has(:focus-visible)) .tools {
    height: 0;
    opacity: 0;
    pointer-events: none;
    overflow: hidden;
  }
  .immersive:not(:hover):not(:has(:focus-visible)) article:last-child {
    padding-bottom: min(36px, 17vh);
  }
  .tools button {
    flex: none;
    width: 28px;
    height: 28px;
    padding: 0;
    color: #c1d3cf;
    border-radius: 7px;
  }
  .tools button[aria-pressed="true"], .tools .jump { background: #7fd9c21a; color: var(--mint) }
  .tools button:hover:not(:disabled) { background: #ffffff21; color: white }
  .tools button:disabled { opacity: .42 }
  .tools button:focus-visible, .sound input:focus-visible { outline-color: var(--mint) }
  .tools .transport { border-radius: 50%; background: var(--mint); color: #12302a }
  .tools .transport:hover:not(:disabled) { background: #c5f8ea; color: #12302a }
  .tools .finish { color: #ffa89a }
  .tools .finish:hover:not(:disabled) { color: #ffb9b0; background: #ff857626 }
  .phase { min-width: 0; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; color: var(--mint) }
  .phase.issue { color: #ffcd95 }
  time { color: #9cb6af; margin-left: 3px }
  .tools .jump { width: auto; padding: 0 8px; gap: 3px }
  .sound, .size { display: flex; align-items: center; flex: none }
  .size { background: #ffffff0a; border-radius: 7px }
  .size span { min-width: 17px; text-align: center }
  .sound { gap: 7px; margin-right: 7px }
  .sound input { width: clamp(50px, 13vw, 100px); accent-color: var(--mint); height: 20px }
  .sound span { width: 34px; text-align: right }
  .space { flex: 1 }

  @media (max-width: 540px) {
    .tools { padding: 0 7px; gap: 2px }
    .sound { margin-right: 4px; gap: 3px }
    .sound span, time { display: none }
  }
  @media (max-width: 430px) {
    .tools { gap: 1px }
    .tools button { width: 26px; height: 26px }
    .tools .jump { padding: 0 6px }
    .jump span { display: none }
  }
  @media (max-height: 145px) {
    .tools { height: 34px }
    article { padding-block: 4px }
  }
</style>
