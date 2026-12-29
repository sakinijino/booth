<script lang="ts">
  import { onMount, tick } from 'svelte'
  import { invoke } from '@tauri-apps/api/core'
  import { emitTo, listen } from '@tauri-apps/api/event'
  import { defaults, desktop, download, type Settings, type PanelAction, type PanelState } from './bridge'
  import { Transcript, clock, coversAll, parseReplay, serialize, type Format, type SessionEvent } from './transcript'
  import { connected, elapsed, finished, labels, newRun, primaryLabel, requestEnd, type Intent, type Run } from './session'
  import replay from '../../testdata/replay/harvard_en_zh_s2s.jsonl?raw'
  import Icon from './Icon.svelte'
  import Setup from './Settings.svelte'
  import Transport from './Transport.svelte'
  import RecordView from './RecordView.svelte'

  const appearance = { system: '跟随系统', light: '浅色', dark: '深色' }
  type Theme = keyof typeof appearance
  function preference(key: string, initial: number, min: number, max: number) {
    const value = Number(localStorage.getItem(key) ?? initial)
    return Number.isInteger(value) && value >= min && value <= max ? value : initial
  }
  const system = window.matchMedia('(prefers-color-scheme: dark)')
  let dark = $state(system.matches)
  const savedTheme = localStorage.getItem('theme')
  let theme = $state<Theme>(savedTheme === 'dark' || savedTheme === 'light' ? savedTheme : 'system')
  let volume = $state(preference('volume', 100, 0, 150))
  let size = $state(preference('caption-size', 22, 16, 32))
  let config = $state<Settings>({ ...defaults })
  let run = $state(newRun())
  let pending = $state(true)
  let preview = $state(false)
  let replayDone = $state(false)
  let ready = $derived(!!config.resource_id.trim() &&
    (config.auth_mode === 'api_key' ? config.has_api_key : config.has_access_key && config.has_app_key))
  let supported = $derived(desktop && config.supported)
  let active = $derived(run.phase !== 'idle' && run.phase !== 'error')
  let paused = $derived(run.phase === 'paused')
  let locked = $derived(pending || run.phase === 'stopping')
  let status = $derived(run.phase === 'idle' && !ready ? '待配置' :
    replayDone ? '预览结束' : run.intent === 'pause' ? '正在暂停' :
    run.intent === 'restart' ? '正在切换' : labels[run.phase])
  let primary = $derived(replayDone ? '重新预览' : primaryLabel(run.phase, ready, supported))
  let showSetup = $state(false)
  let settingsOpen = $state(false)
  let options: HTMLDivElement
  let panel = $state(false)
  let panelBusy = $state(false)
  let panelReady = $state(false)
  let toast = $state('')
  let toastTimer: ReturnType<typeof setTimeout>
  let now = $state(0)
  let time = $derived(clock(elapsed(run, now)))
  let history = new Transcript()
  let dirty = false
  // Swap the small wrapper on each edit. Do not proxy or copy a long transcript.
  let feed = $state.raw({ history })
  let confirm = $state<'start' | 'clear' | null>(null)
  let confirmation: HTMLDialogElement
  let records: RecordView

  function notify(text: string) {
    toast = text
    clearTimeout(toastTimer)
    toastTimer = setTimeout(() => toast = '', 3000)
  }

  $effect(() => {
    document.documentElement.dataset.theme = theme === 'system' ? (dark ? 'dark' : 'light') : theme
    localStorage.setItem('theme', theme)
    localStorage.setItem('volume', String(volume))
    localStorage.setItem('caption-size', String(size))
  })

  $effect(() => {
    if (desktop) void invoke('sync_tray', { active, paused, busy: locked || showSetup || !!confirm, panel, preview })
      .catch(error => notify(String(error)))
  })

  $effect(() => {
    if (!panel || !panelReady) return
    const snapshot: PanelState = {
      entries: feed.history.entries.slice(-24), status, elapsed: time, bilingual: config.show_source_text,
      phase: run.phase, primary, busy: locked || showSetup || !!confirm, active, preview, volume, size,
      speech: config.mode === 's2s',
    }
    void emitTo('captions', 'booth://captions', snapshot).catch(error => notify(String(error)))
  })

  async function togglePanel() {
    if (panelBusy || !desktop) return
    panelBusy = true
    const visible = !panel
    try {
      await invoke('show_panel', { visible })
      panel = visible
    } catch (error) { notify(String(error)) }
    finally { panelBusy = false }
  }

  function reveal() {
    if (desktop) void invoke('show_main').catch(error => notify(String(error)))
  }

  function clear() {
    dirty = false
    history = new Transcript()
    feed = { history }
    run.duration = 0
  }

  function done(error = '') {
    now = performance.now()
    if (finished(run, now, error)) void connect(false)
  }

  function receive(e: SessionEvent) {
    if (preview) return
    switch (e.name) {
      case 'SessionStarted': {
        now = performance.now()
        const action = connected(run, now)
        if (action === 'replace') clear()
        if (action === 'append') {
          history.reconnect(elapsed(run, now))
          feed = { history }
        }
        break
      }
      case 'Silence':
        if (run.phase === 'live') run.silent = e.silent
        break
      case 'Reconnecting':
        if (run.phase !== 'stopping') {
          run.phase = 'reconnecting'
          run.silent = false
          run.detail = '连接中断，' + (e.delay_ms / 1000) + ' 秒后重试。'
        }
        break
      case 'Fatal': done(e.message + (e.logid ? ' · 日志 ID ' + e.logid : '')); break
      case 'Finished': done(); break
      case 'SourcePartial': case 'SourceFinal': case 'TranslationPartial': case 'TranslationFinal':
        if (run.fresh || run.intent === 'pause' || run.intent === 'restart') return
        dirty = true
        history.append(e)
        feed = { history }
        break
    }
  }

  // The preview has its own clock and records. Leaving it restores the previous session.
  const examples = parseReplay(replay)
  let demoTimer: ReturnType<typeof setTimeout>
  let cursor = 0
  let previous: { history: Transcript, run: Run } | undefined
  function playExample() {
    if (!preview || run.phase !== 'demo') return
    history.append(examples[cursor++])
    feed = { history }
    if (cursor < examples.length) {
      demoTimer = setTimeout(playExample, Math.min(1200, examples[cursor].t_ms - examples[cursor - 1].t_ms))
    } else {
      replayDone = true
      void end('pause')
    }
  }

  function startPreview() {
    settingsOpen = false
    if (locked || active && !replayDone) return
    if (!preview) previous = { history, run }
    preview = true
    replayDone = false
    history = new Transcript()
    cursor = 0
    now = performance.now()
    run = { ...newRun(), phase: 'demo', started: now }
    playExample()
  }

  function ask(action: 'start' | 'clear') {
    if (action === 'clear' && !dirty) { clear(); return }
    reveal()
    confirm = action
    confirmation.showModal()
  }

  async function connect(fresh: boolean) {
    pending = true
    if (fresh) run.fresh = true
    run.phase = 'connecting'
    run.detail = ''
    try {
      await invoke('save_config', { config })
      await invoke('start_translation', { volume })
    } catch (error) { done(String(error)) }
    finally { pending = false }
  }

  async function end(intent: Intent) {
    if (!active || locked || showSetup) return
    now = performance.now()
    if (preview) {
      clearTimeout(demoTimer)
      if (intent === 'pause') {
        requestEnd(run, intent, now)
        finished(run, now)
      } else if (previous) {
        preview = replayDone = false
        run = previous.run
        history = previous.history
        previous = undefined
        feed = { history }
      }
      return
    }
    if (paused) { done(); return }
    const old = run.phase
    requestEnd(run, intent, now)
    try {
      await invoke(intent === 'stop' ? 'stop_translation' : 'pause_translation')
      // Rust emits Finished once the old tap is fully released. Only then may we restart.
    } catch (error) {
      run.phase = old
      run.intent = null
      run.started = performance.now()
      notify(String(error))
    }
  }

  function toggle(external = false) {
    if (locked || confirm || showSetup) {
      if (external && (confirm || showSetup)) reveal()
      return
    }
    settingsOpen = false
    if (replayDone) { startPreview(); return }
    if (active && !paused) { void end('pause'); return }
    if (preview) {
      run.phase = 'demo'
      run.started = performance.now()
      playExample()
      return
    }
    if (!supported) { startPreview(); return }
    if (!ready) {
      if (external) reveal()
      showSetup = true
      return
    }
    const fresh = !paused && run.phase !== 'error'
    if (fresh && dirty) { ask('start'); return }
    void connect(fresh)
  }

  function configure(changes: Partial<Settings>) {
    if (locked || preview) return
    Object.assign(config, changes)
    if (active && !paused) void end('restart')
  }

  function changeVolume(value: number) {
    if (!Number.isFinite(value)) return
    volume = Math.max(0, Math.min(150, Math.round(value)))
    if (active && !paused && !preview) void invoke('set_volume', { volume }).catch(error => notify(String(error)))
  }

  function bilingual() {
    config.show_source_text = !config.show_source_text
    localStorage.setItem('original', String(config.show_source_text))
  }

  async function exportFile(format: Format | 'copy') {
    const output = format === 'copy' ? 'txt' : format
    const text = serialize(history.entries, output, config.show_source_text)
    if (!text) { notify('还没有可导出的完整字幕'); return }
    const complete = coversAll(history.entries, output, config.show_source_text)
    const snapshot = feed
    try {
      if (format === 'copy') {
        await navigator.clipboard.writeText(text)
        notify('已复制字幕')
      } else notify(await download(text, format))
      if (complete && !active && snapshot === feed) dirty = false
    } catch (error) { notify(String(error)) }
  }

  function panelAction(action: PanelAction) {
    switch (action.type) {
      case 'toggle': toggle(true); break
      case 'stop': void end('stop'); break
      case 'show': reveal(); break
      case 'bilingual': bilingual(); break
      case 'volume': changeVolume(action.value); break
      case 'size': if (Number.isFinite(action.value)) size = Math.max(16, Math.min(32, action.value)); break
    }
  }

  onMount(() => {
    const appearanceChanged = () => dark = system.matches
    system.addEventListener('change', appearanceChanged)
    const timer = setInterval(() => { if (run.started != null) now = performance.now() }, 1000)
    const listeners = desktop ? Promise.all([
      listen<SessionEvent>('booth://session-event', e => receive(e.payload)),
      listen<string>('booth://tray', e => {
        if (e.payload === 'panel') void togglePanel()
        if (e.payload === 'toggle') toggle(true)
        if (e.payload === 'stop') void end('stop')
      }),
      listen<PanelAction>('booth://panel-action', e => panelAction(e.payload)),
      listen('booth://panel-closed', () => panel = false),
      listen('booth://panel-ready', () => { panelReady = false; void tick().then(() => panelReady = true) }),
    ]) : Promise.resolve([])
    async function init() {
      try {
        await listeners
        // The captions webview may have registered before this one.
        panelReady = true
        if (desktop) config = await invoke<Settings>('get_config')
        if (localStorage.getItem('original') != null) config.show_source_text = localStorage.getItem('original') === 'true'
        if (localStorage.getItem('follow') != null) config.auto_scroll = localStorage.getItem('follow') === 'true'
      } catch (error) { done(String(error)) }
      finally { pending = false }
    }
    void init()
    return () => {
      listeners.then(unlisten => unlisten.forEach(fn => fn()))
      system.removeEventListener('change', appearanceChanged)
      clearInterval(timer)
      clearTimeout(demoTimer)
      clearTimeout(toastTimer)
    }
  })

  function shortcut(e: KeyboardEvent) {
    if (e.isComposing || e.defaultPrevented) return
    if (e.key === 'Escape') settingsOpen = false
    if (!e.metaKey || showSetup || confirm || e.repeat) return
    switch (e.key.toLowerCase()) {
      case 'enter': if (e.shiftKey) void end('stop'); else toggle(); break
      case ',': if ((!active || paused) && !preview && !locked && desktop) { settingsOpen = false; showSetup = true }; break
      case 'f': settingsOpen = false; records.search(); break
      case 'p': if (!e.shiftKey || !desktop) return; void togglePanel(); break
      default: return
    }
    e.preventDefault()
  }
</script>

<svelte:window onkeydown={shortcut}
  onpointerdown={e => { if (!options?.contains(e.target as Node)) settingsOpen = false }}
  onfocusin={e => { if (!options?.contains(e.target as Node)) settingsOpen = false }}
  onblur={() => settingsOpen = false} />

<main class:native={desktop}>
  <header class="titlebar row" data-tauri-drag-region>
    <img src="/favicon.svg" alt="" width="30" height="30" draggable="false" />
    <h1 class="app-name">Booth</h1>
    {#if active || run.phase === 'error'}
      <div class="status" role="status" class:live={run.phase === 'live' || run.phase === 'demo'}
        class:alert={run.phase === 'error' || run.phase === 'reconnecting'}>
        <i></i>{status}
        {#if active}<time>{time}</time>{/if}
      </div>
    {/if}
    <div class="spacer" data-tauri-drag-region></div>
    {#if desktop}
      <button class="tool" aria-pressed={panel} aria-label="浮动字幕" title="浮动字幕  ⇧⌘P" disabled={panelBusy} onclick={togglePanel}>
        <Icon name="panel" size={18}/>浮动字幕
      </button>
    {/if}
    <div class="options" bind:this={options}>
      <button class="icon" title="设置" aria-label="设置" aria-expanded={settingsOpen}
        onclick={() => settingsOpen = !settingsOpen}><Icon name="gear" size={21}/></button>
      {#if settingsOpen}
        <div class="popup prefs">
          <div class="pref-line">
            <label for="appearance">外观</label>
            <select id="appearance" bind:value={theme}>
              {#each Object.entries(appearance) as [key, name]}<option value={key}>{name}</option>{/each}
            </select>
          </div>
          <button aria-pressed={config.auto_scroll} onclick={() => {
            config.auto_scroll = !config.auto_scroll
            localStorage.setItem('follow', String(config.auto_scroll))
            if (config.auto_scroll) records.bottom()
          }}>
            <Icon name="arrow" size={16}/>自动跟随字幕
            <span class="spacer"></span>
            {#if config.auto_scroll}<Icon name="check" size={16}/>{/if}
          </button>
          <hr/>
          <button onclick={startPreview} disabled={active || locked}><Icon name="cc" size={16}/>字幕预览</button>
          {#if desktop}
            <button disabled={locked || preview || active && !paused}
              title={active && !paused ? '请先暂停翻译' : '配置翻译服务'}
              onclick={() => { settingsOpen = false; showSetup = true }}>
              <Icon name="settings" size={16}/>翻译服务设置
              <kbd>{active && !paused ? '先暂停' : '⌘ ,'}</kbd>
            </button>
          {/if}
        </div>
      {/if}
    </div>
  </header>

  {#if run.phase === 'error' || run.silent || run.phase === 'reconnecting'}
    <aside class:error={run.phase === 'error'} role="status">
      <span>{run.silent ? '暂未检测到声音，请播放音频或检查 Mac 的系统录音权限。' : run.detail}</span>
      {#if run.phase === 'error' && desktop}
        <button onclick={() => showSetup = true}>检查设置</button>
      {/if}
    </aside>
  {/if}

  <RecordView bind:this={records} {feed} {preview} {active} {paused} {locked}
    ready={supported && ready} bilingual={config.show_source_text} autoScroll={config.auto_scroll}
    onBilingual={bilingual} onExport={exportFile} onPreview={startPreview}
    onClear={() => ask('clear')} {notify}/>

  <Transport {config} {preview} {active} {paused} {locked} {volume} {primary} {supported}
    onVolume={changeVolume} onChange={configure} onToggle={() => toggle()} onStop={() => end('stop')}/>
</main>

<dialog bind:this={confirmation} class="confirm" aria-labelledby="confirm-title" onclose={() => confirm = null}>
  <h2 id="confirm-title">{confirm === 'start' ? '开始新的翻译？' : '清空当前字幕？'}</h2>
  <p>还有字幕未导出。继续将清空当前记录。</p>
  <div class="row">
    <button onclick={() => confirmation.close()}>取消</button>
    <button class="primary" onclick={() => {
      confirmation.close()
      if (confirm === 'start') void connect(true)
      else clear()
    }}>{confirm === 'start' ? '开始新翻译' : '确认清空'}</button>
  </div>
</dialog>
{#if toast}<div class="toast" role="status">{toast}</div>{/if}
{#if showSetup}
  <Setup {config} close={() => showSetup = false} saved={next => {
    config = next
    showSetup = false
    if (!paused) run.phase = 'idle'
    run.detail = ''
    notify('翻译服务已保存')
  }}/>
{/if}
