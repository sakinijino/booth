<script lang="ts">
  import { onMount } from 'svelte'
  import { invoke } from '@tauri-apps/api/core'
  import type { Settings } from './bridge'
  import Icon from './Icon.svelte'

  let { config, close, saved }: { config: Settings, close: () => void, saved: (config: Settings) => void } = $props()
  let dialog: HTMLDialogElement
  let authMode = $state<Settings['auth_mode']>('api_key')
  let envAuth = $derived(config.env_api_key || config.env_app_key || config.env_access_key)
  let apiKey = $state('')
  let appKey = $state('')
  let accessKey = $state('')
  let resource = $state('')
  let terms = $state('')
  let termCount = $derived(terms.split('\n').filter(line => line.trim()).length)
  let pending = $state(false)
  let message = $state('')
  let ok = $state(false)

  onMount(() => {
    authMode = config.auth_mode
    resource = config.resource_id
    terms = config.en_zh_terms ?? ''
    dialog.showModal()
  })

  async function submit(test: boolean) {
    if (pending) return
    pending = true
    ok = false
    message = ''
    const keys = authMode === 'api_key' ? { api_key: apiKey } : { app_key: appKey, access_key: accessKey }
    const draft = { ...config, ...keys, auth_mode: authMode, resource_id: resource, en_zh_terms: terms }
    try {
      if (test) {
        await invoke('test_connection', { config: draft })
        ok = true
        message = '连接成功，点击保存即可使用。'
      } else {
        saved(await invoke<Settings>('save_config', { config: draft }))
      }
    } catch (error) {
      message = String(error)
    } finally {
      pending = false
    }
  }
</script>

<dialog bind:this={dialog} onclose={close} aria-labelledby="setup-title">
  <form onsubmit={e => { e.preventDefault(); submit(false) }} oninput={() => message = ''}>
    <div class="row">
      <h2 id="setup-title">翻译服务设置</h2>
      <button class="icon" type="button" aria-label="关闭设置" onclick={close}><Icon name="close"/></button>
    </div>
    <p>填入火山引擎同声传译凭据。测试连接不会采集声音。</p>
    <fieldset disabled={pending}>
      <label>认证方式 {envAuth ? '（由环境变量指定）' : ''}
        <select bind:value={authMode} disabled={envAuth}>
          <option value="api_key">API Key</option>
          <option value="legacy">App Key + Access Key</option>
        </select>
      </label>
      {#if authMode === 'api_key'}
        <label>API Key
          <input type="password" autocomplete="off" bind:value={apiKey} disabled={config.env_api_key}
            placeholder={config.env_api_key ? '由环境变量提供' : config.has_api_key ? '已保存，留空保持不变' : '输入 API Key'} />
        </label>
      {:else}
        <label>App Key
          <input type="password" autocomplete="off" bind:value={appKey} disabled={config.env_app_key}
            placeholder={config.env_app_key ? '由环境变量提供' : config.has_app_key ? '已保存，留空保持不变' : '输入 App Key'} />
        </label>
        <label>Access Key
          <input type="password" autocomplete="off" bind:value={accessKey} disabled={config.env_access_key}
            placeholder={config.env_access_key ? '由环境变量提供' : config.has_access_key ? '已保存，留空保持不变' : '输入 Access Key'} />
        </label>
      {/if}
      <details>
        <summary>资源 ID<span class="spacer"></span>
          <span>{config.env_resource_id ? '环境变量' : resource === 'volc.service_type.10053' ? '默认' : '自定义'}</span>
          <Icon name="down" size={15}/>
        </summary>
        <input type="text" aria-label="资源 ID" spellcheck="false" autocomplete="off" bind:value={resource} disabled={config.env_resource_id}/>
      </details>
      <details>
        <summary>
          英译中术语
          <span class="spacer"></span>
          <span class:error={termCount > 1000}>{termCount ? termCount + ' / 1000' : '选填'}</span>
          <Icon name="down" size={15}/>
        </summary>
        <textarea aria-label="英译中术语" aria-describedby="terms-hint" rows="4"
          spellcheck="false" autocomplete="off" autocapitalize="off"
          placeholder={'Booth\nlive feed = 直播流'} bind:value={terms}></textarea>
        <p id="terms-hint">每行填写一个热词或「原文 = 译文」，最多 1000 条。仅在英译中时发送至火山引擎，包括测试连接。术语不保证每次生效。</p>
      </details>
    </fieldset>
    <div class="notice">密钥以明文保存在 <code>~/.booth/config.json</code>。翻译时，Mac 上播放的声音会发送至火山引擎。</div>
    {#if message}<p role="status" class:ok class:error={!ok}>{message}</p>{/if}
    <div class="row actions">
      <button type="button" class="outline" disabled={pending} onclick={() => submit(true)}>{pending ? '请稍候…' : '测试连接'}</button>
      <button class="primary" disabled={pending}>保存设置</button>
    </div>
  </form>
</dialog>

<style>
  dialog { width: min(452px, 92vw); max-height: 94vh; background: var(--surface); color: var(--ink);
    border: 1px solid var(--line); padding: 23px 26px; border-radius: 20px; box-shadow: 0 20px 70px #001b2433 }
  dialog::backdrop { background: #0e26294a; backdrop-filter: blur(4px) }
  .row { justify-content: space-between }
  h2 { font-size: 19px; margin: 0 }
  p { line-height: 1.65; margin: 10px 0 16px; color: var(--secondary); overflow-wrap: anywhere }
  .ok { color: var(--teal) }
  fieldset { display: grid; gap: 11px; border: 0; padding: 0; margin: 0; min-width: 0 }
  label { font-weight: 550; font-size: 13px }
  select { appearance: auto; text-align: left }
  input, select, textarea { display: block; width: 100%; margin-top: 6px; font-weight: 400; color: var(--ink);
    border: 1px solid var(--line); padding: 10px 12px; background: var(--base); border-radius: 8px }
  summary { padding: 0; font-size: 13px; font-weight: 550; color: var(--ink) }
  summary span { font-size: 12px; font-weight: 400; color: var(--secondary) }
  summary .error { color: var(--danger) }
  details[open] summary :global(svg) { transform: rotate(180deg) }
  textarea { font-family: inherit; font-size: 13px; line-height: 1.5; resize: vertical }
  #terms-hint { font-size: 12px; margin: 6px 0 0 }
  .notice { font-size: 12px; color: var(--secondary); margin-top: 14px; line-height: 1.65 }
  .actions { margin-top: 20px }
</style>
