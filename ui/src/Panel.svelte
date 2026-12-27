<script lang="ts">
  import { onMount, tick } from 'svelte'
  import { listen, emitTo } from '@tauri-apps/api/event'
  import { getCurrentWindow } from '@tauri-apps/api/window'
  import type { PanelState } from './bridge'
  import Icon from './Icon.svelte'

  let view = $state.raw<PanelState>({ entries: [], status: '等待翻译', elapsed: '', bilingual: true })
  let pinned = $state(true)
  let list: HTMLElement
  let follow = $state(true)

  function bottom() {
    list.scrollTop = list.scrollHeight
    follow = true
  }
  async function pin() {
    await getCurrentWindow().setAlwaysOnTop(!pinned)
    pinned = !pinned
  }
  onMount(() => {
    const release = listen<PanelState>('booth://captions', async ({ payload }) => {
      view = payload
      if (follow) { await tick(); bottom() }
    })
    release.then(() => emitTo('main', 'booth://panel-ready'))
    return () => { release.then(fn => fn()) }
  })
</script>

<section>
  <header class="row">
    <Icon name="audio" size={15}/> {view.status} · {view.elapsed}
    {#if !follow}<button onclick={bottom}>回到最新</button>{/if}
    <button class="icon" title="窗口置顶" aria-label="窗口置顶" aria-pressed={pinned} onclick={pin}><Icon name="pin" size={16}/></button>
  </header>
  <div bind:this={list} onscroll={() => follow = list.scrollHeight - list.clientHeight - list.scrollTop < 18}>
    {#each view.entries as entry (entry.id)}
      <article>
        {#if view.bilingual}<small>{entry.source}</small>{/if}
        {entry.translation}
      </article>
    {:else}
      <small>字幕会随播放内容出现在这里</small>
    {/each}
  </div>
</section>

<style>
  section { display: flex; flex-direction: column; height: 100vh; padding: 4px 18px 10px;
    background: #122521; color: white }
  header { color: #8bd7bf; font-size: 12px; gap: 6px }
  button { margin-left: auto; color: white; font-size: 12px; height: 28px }
  button:hover, button[aria-pressed="true"] { background: #ffffff20; color: #8bd7bf }
  div { min-height: 0; overflow-y: auto; margin: auto 0; text-align: center; overflow-wrap: anywhere }
  article { font-size: 23px; line-height: 1.45; font-weight: 550; padding: 6px 0 }
  article:not(:last-child) { opacity: .60 }
  small { display: block; font-size: 15px; color: #b5c9c4; font-weight: 400 }
</style>
