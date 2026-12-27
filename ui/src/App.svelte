<script lang="ts">
  import { onMount, tick } from 'svelte'
  import { invoke } from '@tauri-apps/api/core'
  import { emitTo, listen } from '@tauri-apps/api/event'
  import { defaults, desktop, download, languages, validPair, type Settings, type PanelState } from './bridge'
  import { Transcript, clock, parseReplay, serialize, type Entry, type Format, type SessionEvent } from './transcript'
  import replay from '../../testdata/replay/harvard_en_zh_s2s.jsonl?raw'
  import Icon from './Icon.svelte'
  import Setup from './Settings.svelte'

  const labels = { idle: '就绪', connecting: '正在连接', live: '翻译中', reconnecting: '正在重连',
    stopping: '正在收尾', demo: '离线演示', error: '连接异常' }
  let status = $state<keyof typeof labels>('idle')
  let config = $state<Settings>({ ...defaults })
  let ready = $derived(!!config.resource_id.trim() &&
    (config.auth_mode === 'api_key' ? config.has_api_key : config.has_access_key && config.has_app_key))
  let active = $derived(status !== 'idle' && status !== 'error')
  let demo = $derived(status === 'demo')
  let canTranslate = $derived(desktop && config.supported)
  let statusText = $derived(status === 'idle' && !canTranslate ? '离线预览' :
    status === 'idle' && !ready ? '待配置' : labels[status])
  let busy = $state(true)
  let volume = $state(100)
  let showSettings = $state(false)
  let panel = $state(false)
  let silent = $state(false)
  let message = $state('')
  let toast = $state('')
  let elapsed = $state('00:00')
  let started = 0
  let demoTimer: ReturnType<typeof setTimeout>
  let toastTimer: ReturnType<typeof setTimeout>
  let history = new Transcript()
  let visible = $state.raw<Entry[]>([])
  let count = $state(0)
  let showingDemo = $state(false)
  let following = $state(true)
  let list: HTMLDivElement
  let menu: HTMLDetailsElement
  let newRun = false
  let dirty = false
  let confirmation: HTMLDialogElement
  let pendingAction = $state<'start' | 'clear'>('clear')
  const batch = 100
  let limit = batch

  function notify(text: string) {
    toast = text
    clearTimeout(toastTimer)
    toastTimer = setTimeout(() => toast = '', 3800)
  }

  function updatePanel() {
    if (!panel) return
    const snapshot: PanelState = {
      entries: history.entries.slice(-24), status: statusText, elapsed, bilingual: config.show_source_text,
    }
    void emitTo('captions', 'booth://captions', snapshot)
  }

  async function togglePanel() {
    try {
      await invoke('show_panel', { visible: !panel })
      panel = !panel
      updatePanel()
    } catch (error) { notify(String(error)) }
  }

  function bottom() {
    following = true
    list.scrollTop = list.scrollHeight
  }

  function refresh() {
    count = history.entries.length
    // Limit DOM work during long sessions. Keep the current viewport intact
    // while the user is reading earlier captions.
    if ((!following || !config.auto_scroll) && visible.length) {
      limit = Math.max(limit, count - visible[0].id)
      if (!config.auto_scroll && list.scrollHeight > list.clientHeight) following = false
    }
    visible = history.entries.slice(-limit)
    if (following && config.auto_scroll) void tick().then(bottom)
    updatePanel()
  }

  async function earlier() {
    const height = list.scrollHeight
    following = false
    limit += batch
    visible = history.entries.slice(-limit)
    await tick()
    list.scrollTop += list.scrollHeight - height
  }

  function reset(isDemo: boolean) {
    history = new Transcript()
    dirty = false
    showingDemo = isDemo
    elapsed = '00:00'
    started = Date.now()
    limit = batch
    following = true
    silent = false
    refresh()
  }

  function fail(error: unknown) {
    status = 'error'
    message = String(error)
    silent = false
    updatePanel()
  }

  function event(e: SessionEvent) {
    switch (e.name) {
      case 'SessionStarted':
        if (status !== 'stopping') status = 'live'
        message = ''
        silent = false
        if (newRun) { reset(false); newRun = false }
        else history.reconnect()
        break
      case 'Silence':
        silent = e.silent
        break
      case 'Reconnecting':
        if (status !== 'stopping') {
          status = 'reconnecting'
          message = '连接中断，' + (e.delay_ms / 1000) + ' 秒后进行第 ' + e.attempt + ' 次重试。'
          silent = false
        }
        break
      case 'Fatal':
        fail(e.message + (e.logid ? ' · 日志 ID ' + e.logid : ''))
        return
      case 'Finished':
        status = 'idle'
        silent = false
        message = ''
        break
      case 'SourcePartial': case 'SourceFinal': case 'TranslationPartial': case 'TranslationFinal':
        if (!demo) dirty = true
        history.append(e)
        refresh()
        return
      default: return
    }
    updatePanel()
  }

  function startDemo() {
    if (active || busy) return
    newRun = false
    status = 'demo'
    message = ''
    reset(true)
    const events = parseReplay(replay)
    let index = 0
    function play() {
      const e = events[index++]
      event(e)
      if (index === events.length) { event({ name: 'Finished' }); return }
      demoTimer = setTimeout(play, Math.min(1200, events[index].t_ms - e.t_ms))
    }
    play()
  }

  function confirmLoss(action: 'start' | 'clear') {
    pendingAction = action
    confirmation.showModal()
  }

  async function toggle(confirmed = false) {
    if (confirmation.open || busy || status === 'stopping' || showSettings) return
    if (demo) {
      clearTimeout(demoTimer)
      event({ name: 'Finished' })
      return
    }
    if (!canTranslate) { startDemo(); return }
    if (!active && !ready) { showSettings = true; return }
    if (!active && dirty && !confirmed) { confirmLoss('start'); return }
    busy = true
    message = ''
    try {
      if (active) {
        status = 'stopping'
        await invoke('stop_translation')
      } else {
        status = 'connecting'
        newRun = true
        config = await invoke<Settings>('save_config', { config })
        await invoke('start_translation', { volume })
      }
    } catch (error) { fail(error) }
    finally { busy = false }
  }

  async function exportFile(format: Format | 'copy') {
    menu.open = false
    const text = serialize(history.entries, format === 'copy' ? 'txt' : format, config.show_source_text)
    if (!text) { notify('还没有可导出的完整字幕'); return }
    const length = count
    try {
      if (format === 'copy') {
        await navigator.clipboard.writeText(text)
        notify('已复制字幕')
      } else notify(await download(text, format))
      if (!active && length === count) dirty = false
    } catch (error) { notify(String(error)) }
  }

  function swap() {
    const source = config.source_language
    config.source_language = config.target_language
    config.target_language = source
  }

  function changeVolume(value: number) {
    volume = value
    if (active && !demo) void invoke('set_volume', { volume }).catch(e => notify(String(e)))
  }

  function tray(action: string) {
    if (action === 'panel') { void togglePanel(); return }

    void toggle()
  }

  onMount(() => {
    const timer = setInterval(() => {
      if (active && started && !newRun) {
        elapsed = clock(Date.now() - started)
        updatePanel()
      }
    }, 1000)
    const listeners = desktop ? Promise.all([
      listen<SessionEvent>('booth://session-event', e => event(e.payload)),
      listen<string>('booth://tray', e => tray(e.payload)),
      listen('booth://panel-closed', () => panel = false),
      listen('booth://panel-ready', updatePanel),
    ]) : Promise.resolve([])
    async function init() {
      try {
        await listeners
        if (desktop) config = await invoke<Settings>('get_config')
      } catch (error) { fail(error) }
      finally { busy = false }
    }
    void init()
    return () => {
      listeners.then(fns => fns.forEach(fn => fn()))
      clearInterval(timer)
      clearTimeout(demoTimer)
      clearTimeout(toastTimer)
    }
  })
</script>

<svelte:window onclick={e => { if (menu && !menu.contains(e.target as Node)) menu.open = false }}
  onkeydown={e => {
    if (e.key === 'Escape' && menu) menu.open = false
    if (!e.metaKey || !desktop || showSettings || busy || e.repeat) return
    if (e.key === ',' && !active) { e.preventDefault(); showSettings = true }
    if (e.key === 'Enter') { e.preventDefault(); void toggle() }
  }} />

<main>
  <header class="row">
    <img src="/favicon.svg" alt="" width="32" height="32" />
    <h1 class="app-name">Booth</h1>
    <span class="status" class:on={status === 'live' || demo} class:alert={status === 'error' || status === 'reconnecting'} role="status">
      <i></i>{statusText}
    </span>
    <div class="spacer"></div>
    {#if desktop}
      <button class="tool" aria-pressed={panel} onclick={togglePanel}><Icon name="panel"/>浮动字幕</button>
      <button class="tool" title="设置 ⌘ ," disabled={active || busy} onclick={() => showSettings = true}><Icon name="settings"/>设置</button>
    {/if}
  </header>

  <section class="controls row" aria-label="翻译控制">
    <div class="pair row">
      {#each ['source_language', 'target_language'] as side, i}
        {@const key = side as 'source_language' | 'target_language'}
        {@const other = config[i ? 'source_language' : 'target_language']}
        {#if i === 1}
          <button class="icon swap" disabled={active || !canTranslate} aria-label="交换语言" title="交换语言" onclick={swap}><Icon name="swap" size={17}/></button>
        {/if}
        <div class="lang">
          <select aria-label={i ? '译文语言' : '原文语言'} disabled={active || !canTranslate}
            value={demo || !canTranslate ? (i ? 'zh' : 'en') : config[key]}
            onchange={e => config[key] = e.currentTarget.value}>
            {#if !languages[config[key]]}<option value={config[key]} disabled={!validPair(config[key], other)}>{config[key]}</option>{/if}
            {#each Object.entries(languages) as [code, language]}
              <option value={code} disabled={!validPair(code, other)}>{language}</option>
            {/each}
          </select>
          <Icon name="down" size={14}/>
        </div>
      {/each}
    </div>
    <div class="modes row">
      <button aria-pressed={config.mode === 's2s' && !demo && canTranslate} disabled={active || !canTranslate}
        onclick={() => config.mode = 's2s'}><Icon name="audio" size={17}/>语音同传</button>
      <button aria-pressed={config.mode === 's2t' || demo || !canTranslate} disabled={active || !canTranslate}
        onclick={() => config.mode = 's2t'}><Icon name="cc" size={17}/>仅字幕</button>
    </div>
    <div class="spacer"></div>
    <button class="primary launch" title="⌘ Enter" class:stop={active} disabled={busy || status === 'stopping'} onclick={() => toggle()}>
      <Icon name={active ? 'stop' : canTranslate && !ready ? 'settings' : 'play'} size={15}/>
      {active ? (demo ? '停止演示' : status === 'stopping' ? '正在停止' : '停止翻译') : !canTranslate ? '播放演示' : !ready ? '配置服务' : '开始翻译'}
    </button>
  </section>

  {#if message || silent}
    <aside class:error={status === 'error'} role="alert">
      {message || '暂未检测到声音。请播放音频，并在「系统设置 → 隐私与安全性 → 屏幕与系统录音」中检查 Booth 的权限。'}
    </aside>
  {/if}

  <section class="canvas">
    <div class="bar row">
      <h2>{showingDemo && count ? '示例字幕' : '实时字幕'}</h2>
      {#if count}<span class="counter">{count} 句</span>{/if}
      <div class="spacer"></div>
      <label><input type="checkbox" bind:checked={config.show_source_text} onchange={() => tick().then(refresh)} />显示原文</label>
      <label><input type="checkbox" bind:checked={config.auto_scroll} onchange={e => { if (e.currentTarget.checked) bottom() }} />自动滚动</label>
      <details bind:this={menu}>
        <summary aria-label="导出字幕" aria-disabled={!count} class:inactive={!count} onclick={e => { if (!count) e.preventDefault() }}><Icon name="download" size={16}/>导出<Icon name="down" size={13}/></summary>
        <div class="popup">
          <button onclick={() => exportFile('copy')}><Icon name="copy" size={15}/>复制全文</button>
          <button onclick={() => exportFile('txt')}>纯文本 <span>TXT</span></button>
          <button onclick={() => exportFile('srt')}>视频字幕 <span>SRT</span></button>
          <button onclick={() => exportFile('json')}>结构化数据 <span>JSON</span></button>
        </div>
      </details>
    </div>
    <div class="list" bind:this={list} onscroll={() => following = list.scrollHeight - list.clientHeight - list.scrollTop < 32}>
      {#if !count}
        <div class="empty">
          <div class="wave" aria-hidden="true" class:listening={active}>
            {#each [4,6,11,7,16,24,11,18,38,55,34,20,43,70,44,23,15,31,49,35,17,24,12,8,14,6,4] as h, j}
              <i style:height={h + 'px'} style:opacity={1 - Math.abs(j - 13) / 16} style:animation-delay={-j * 0.31 + 's'}></i>
            {/each}
          </div>
          <h3>{active ? '正在等待声音' : !canTranslate ? '试试实时双语字幕' : ready ? '准备好开始同传了' : '听懂正在播放的内容'}</h3>
          <p>{active ? '播放一段视频或音频，字幕会显示在这里。' : !canTranslate ? '在桌面版 Booth 中可以翻译 Mac 上播放的声音。' :
            ready ? '播放视频或会议音频，点击「开始翻译」即可。' : '配置火山引擎 AST 服务，即可实时翻译 Mac 上的声音。'}</p>
          {#if !active}
            <button class="outline demo" disabled={busy} onclick={startDemo}><Icon name="play" size={13}/>体验离线字幕</button>
            <small>无需密钥 · 不采集声音</small>
          {/if}
        </div>
      {:else}
        {#if count > visible.length}<button class="earlier" onclick={earlier}>加载更早的字幕</button>{/if}
        {#each visible as entry (entry.id)}
          {#if entry.translation || config.show_source_text}
            <article>
              <time>{entry.start_ms == null ? '···' : clock(entry.start_ms)}</time>
              <div>
                {#if config.show_source_text}<p class="source" class:partial={!entry.sourceFinal}>{entry.source}</p>{/if}
                {#if entry.translation}<p class="target" class:partial={!entry.translationFinal}>{entry.translation}</p>{/if}
              </div>
            </article>
          {:else if !entry.translationFinal}
            <article><time>···</time><p class="source">正在翻译…</p></article>
          {/if}
        {/each}
      {/if}
    </div>
    {#if count && !following}
      <button class="latest outline" onclick={bottom}><Icon name="arrow" size={14}/>回到最新</button>
    {/if}
  </section>

  <footer class="row">
    {#if canTranslate && config.mode === 's2s' && !demo}
      <label class="volume">
        <Icon name="sound"/>译音
        <input type="range" min="0" max="150" value={volume} aria-label="译音音量" oninput={e => changeVolume(+e.currentTarget.value)}/>
        <span>{volume}%</span>
      </label>
      <label><input type="checkbox" disabled={active} bind:checked={config.keep_original} />保留原声</label>
    {:else}
      <span class="row"><Icon name="cc" size={17}/>{demo || !desktop ? '示例回放 · 不采集声音' : '仅显示字幕，保留系统原声'}</span>
    {/if}
    <div class="spacer"></div>
    {#if count && !active}
      <button class="clear" onclick={() => dirty ? confirmLoss("clear") : reset(false)}>清空记录</button>
    {/if}
    <time>{elapsed}</time>
  </footer>
</main>
<dialog bind:this={confirmation} class="confirm" aria-labelledby="confirm-title">
  <h2 id="confirm-title">{pendingAction === 'start' ? '开始新的翻译？' : '清空当前字幕？'}</h2>
  <p>本次记录尚未导出，继续将清空这些字幕。</p>
  <div class="row">
    <button onclick={() => confirmation.close()}>取消</button>
    <button class="primary" onclick={() => {
      confirmation.close()
      if (pendingAction === 'start') void toggle(true)
      else reset(false)
    }}>{pendingAction === 'start' ? '继续翻译' : '确认清空'}</button>
  </div>
</dialog>
{#if toast}<div class="toast" role="status">{toast}</div>{/if}
{#if showSettings}
  <Setup {config} close={() => showSettings = false} saved={next => {
    config = next
    showSettings = false
    status = 'idle'
    message = ''
    notify('设置已保存，点击「开始翻译」即可使用')
  }}/>
{/if}
