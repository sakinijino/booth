<script lang="ts">
  const paths = {
    pause: 'M6 5h4v14H6zM14 5h4v14h-4z',
    minus: 'M5 12h14',
    plus: 'M5 12h14M12 5v14',
    window: 'M3 5h18v14H3zM3 9h18M6 7h.1M9 7h.1',
    search: 'M18 10.5a7.5 7.5 0 1 1-15 0a7.5 7.5 0 1 1 15 0ZM16 16l5 5',
    check: 'm4 12 5 5L20 6',
    gear: 'M19.43,12.98 Q19.5,12.5 19.5,12 Q19.5,11.5 19.43,11.02 L21.54,9.37 Q21.86,9.12 21.67,8.73 L19.67,5.27 Q19.46,4.91 19.06,5.05 L16.57,6.06 Q15.78,5.45 14.88,5.07 L14.5,2.42 Q14.44,2 14,2 H10 Q9.56,2 9.5,2.42 L9.12,5.07 Q8.22,5.45 7.43,6.06 L4.94,5.05 Q4.54,4.91 4.33,5.27 L2.33,8.73 Q2.14,9.12 2.46,9.37 L4.57,11.02 Q4.5,11.5 4.5,12 Q4.5,12.5 4.57,12.98 L2.46,14.63 Q2.14,14.88 2.33,15.27 L4.33,18.73 Q4.54,19.09 4.94,18.95 L7.43,17.94 Q8.22,18.55 9.12,18.93 L9.5,21.58 Q9.56,22 10,22 H14 Q14.44,22 14.5,21.58 L14.88,18.93 Q15.78,18.55 16.57,17.94 L19.06,18.95 Q19.46,19.09 19.67,18.73 L21.67,15.27 Q21.86,14.88 21.54,14.63 Z M12,8.5 a3.5,3.5 0,1 0,0 7 a3.5,3.5 0,1 0,0 -7',
    play: 'M6 4.8a1 1 0 0 1 1.5-.9l12 7.2a1 1 0 0 1 0 1.8l-12 7.2a1 1 0 0 1-1.5-.9z',
    stop: 'M6 5h12a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1z',
    settings: 'M3 6h3m4 0h11M3 12h11m4 0h3M3 18h5m4 0h9M10 6a2 2 0 1 1-4 0 2 2 0 1 1 4 0M18 12a2 2 0 1 1-4 0 2 2 0 1 1 4 0M12 18a2 2 0 1 1-4 0 2 2 0 1 1 4 0',
    swap: 'M3 8h17l-4-4m5 12H4l4 4',
    panel: 'M9 19H4a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h15a2 2 0 0 1 2 2v3m-9 3h10v8H12z',
    download: 'M12 3v12m-5-5 5 5 5-5M4 16v3a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-3',
    mute: 'M3 9h4l5-4v14l-5-4H3zM16 10l5 5m0-5-5 5',
    sound: 'M3 9h4l5-4v14l-5-4H3zM16 9q3 3 0 6m3-9q6 6 0 12',
    cc: 'M4 4h16q2 0 2 2v12q0 2-2 2H4q-2 0-2-2V6q0-2 2-2zM10 10a3 3 0 1 0 0 4m8-4a3 3 0 1 0 0 4',
    audio: 'M3 10v4m4-8v12m5-15v18m5-14v10m4-7v4',
    down: 'm6 9 6 6 6-6',
    close: 'm6 6 12 12M18 6 6 18',
    arrow: 'M12 3v17m-6-6 6 6 6-6',
    pin: 'M8 3h8l-1 8 3 3H6l3-3zM12 14v7',
    copy: 'M9 9h11v12H9zM5 16H3V3h12v2',
  }
  let { name, size = 18 }: { name: keyof typeof paths, size?: number } = $props()
</script>
<svg width={size} height={size} viewBox="0 0 24 24" fill-rule="evenodd" fill={name === 'gear' || name === 'play' || name === 'stop' || name === 'pause' ? 'currentColor' : 'none'} stroke="currentColor" stroke-width={name === 'gear' ? 0 : 1.75} stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
  <path d={paths[name]} />
</svg>
