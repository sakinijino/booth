import { invoke, isTauri } from '@tauri-apps/api/core'
import type { Entry, Format } from './transcript'
import type { Phase } from './session'

export const desktop = isTauri()

export const languages: Record<string, string> = {
  en: '英语', zh: '中文', ja: '日语', de: '德语', fr: '法语', es: '西班牙语', pt: '葡萄牙语', id: '印尼语',
}

export function validPair(a: string, b: string) {
  const first = a.toLowerCase()
  const second = b.toLowerCase()
  return first !== second && [first, second].some(code => code === 'en' || code === 'zh')
}

export interface Settings {
  auth_mode: 'api_key' | 'legacy'
  has_api_key: boolean
  env_api_key: boolean
  has_app_key: boolean
  has_access_key: boolean
  env_app_key: boolean
  env_access_key: boolean
  env_resource_id: boolean
  resource_id: string
  source_language: string
  target_language: string
  en_zh_terms: string
  mode: 's2s' | 's2t'
  show_source_text: boolean
  auto_scroll: boolean
  keep_original: boolean
  supported: boolean
}

export const defaults: Settings = {
  auth_mode: 'api_key', has_api_key: false, env_api_key: false,
  has_app_key: false, has_access_key: false, resource_id: 'volc.service_type.10053',
  env_app_key: false, env_access_key: false, env_resource_id: false,
  source_language: 'en', target_language: 'zh', en_zh_terms: '', mode: 's2s',
  show_source_text: true, auto_scroll: true, keep_original: false, supported: false,
}

export type PanelAction =
  | { type: 'toggle' | 'stop' | 'show' | 'bilingual' }
  | { type: 'volume' | 'size', value: number }

export type PanelState = {
  phase: Phase
  primary: string
  busy: boolean
  volume: number
  speech: boolean
  size: number
  active: boolean
  preview: boolean
  entries: Entry[]
  status: string
  bilingual: boolean
  elapsed: string
}

export async function download(text: string, format: Format) {
  if (desktop) {
    const file = await invoke<string>('export_history', { text, format })
    return '已保存到下载文件夹 / ' + file
  }
  const url = URL.createObjectURL(new Blob([text], { type: 'text/plain;charset=utf-8' }))
  const link = document.createElement('a')
  link.download = 'Booth-' + Date.now() + '.' + format
  link.href = url
  link.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
  return '已导出 ' + format.toUpperCase()
}
