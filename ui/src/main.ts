import { mount } from 'svelte'
import { getCurrentWindow } from '@tauri-apps/api/window'
import { desktop } from './bridge'
import './app.css'
import App from './App.svelte'
import Panel from './Panel.svelte'

mount(desktop && getCurrentWindow().label === 'captions' ? Panel : App, {
  target: document.getElementById('app')!,
})
