<script lang="ts">
  const paths = {
    play: 'M6 4.8a1 1 0 0 1 1.5-.9l12 7.2a1 1 0 0 1 0 1.8l-12 7.2a1 1 0 0 1-1.5-.9z',
    stop: 'M6 5h12a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1z',
    settings: 'M3 6h3m4 0h11M3 12h11m4 0h3M3 18h5m4 0h9M10 6a2 2 0 1 1-4 0 2 2 0 1 1 4 0M18 12a2 2 0 1 1-4 0 2 2 0 1 1 4 0M12 18a2 2 0 1 1-4 0 2 2 0 1 1 4 0',
    swap: 'M3 8h17l-4-4m5 12H4l4 4',
    panel: 'M9 19H4a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h15a2 2 0 0 1 2 2v3m-9 3h10v8H12z',
    download: 'M12 3v12m-5-5 5 5 5-5M4 16v3a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-3',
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
<svg width={size} height={size} viewBox="0 0 24 24" fill={name === 'play' || name === 'stop' ? 'currentColor' : 'none'} stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
  <path d={paths[name]} />
</svg>
