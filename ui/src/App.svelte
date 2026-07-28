<script lang="ts">
  import { invoke } from "@tauri-apps/api/core";
  import { listen } from "@tauri-apps/api/event";
  import { onMount } from "svelte";

  type SessionEvent = {
    name: string;
    text?: string;
    logid?: string;
    session_id?: string;
    message?: string;
    attempt?: number;
    delay_ms?: number;
    start_ms?: number;
    end_ms?: number;
  };

  type Entry = {
    id: number;
    source: string;
    translation: string;
    sourceFinal: boolean;
    translationFinal: boolean;
  };

  let entries = $state<Entry[]>([]);
  let status = $state<"idle" | "connecting" | "live" | "reconnecting" | "error">("idle");
  let statusDetail = $state("");
  let running = $state(false);
  let busy = $state(false);
  let nextId = 1;
  let listEl: HTMLDivElement | undefined;

  // 当前正在累积的条目：SourcePartial/TranslationPartial 打字机式更新，
  // SourceFinal/TranslationFinal 双双固化后开新条目。
  function current(): Entry {
    const last = entries[entries.length - 1];
    if (last && !(last.sourceFinal && last.translationFinal)) return last;
    const entry: Entry = {
      id: nextId++,
      source: "",
      translation: "",
      sourceFinal: false,
      translationFinal: false,
    };
    entries.push(entry);
    return entry;
  }

  function onEvent(ev: SessionEvent) {
    switch (ev.name) {
      case "Connecting":
        status = "connecting";
        statusDetail = "连接中…";
        break;
      case "Connected":
        statusDetail = `已连接 logid=${ev.logid ?? "-"}`;
        break;
      case "SessionStarted":
        status = "live";
        statusDetail = `会话 ${ev.session_id ?? ""}`;
        break;
      case "SourcePartial":
        current().source = ev.text ?? "";
        break;
      case "SourceFinal": {
        const e = current();
        e.source = ev.text ?? "";
        e.sourceFinal = true;
        break;
      }
      case "TranslationPartial":
        current().translation = ev.text ?? "";
        break;
      case "TranslationFinal": {
        const e = current();
        e.translation = ev.text ?? "";
        e.translationFinal = true;
        break;
      }
      case "Reconnecting":
        status = "reconnecting";
        statusDetail = `连接中断，第 ${ev.attempt} 次重连…`;
        break;
      case "Fatal":
        status = "error";
        statusDetail = ev.message ?? "未知错误";
        running = false;
        break;
      case "Finished":
        status = "idle";
        statusDetail = "会话结束";
        running = false;
        break;
    }
    queueMicrotask(() => listEl?.scrollTo({ top: listEl.scrollHeight }));
  }

  async function toggle() {
    busy = true;
    try {
      if (running) {
        await invoke("stop_translation");
        statusDetail = "停止中，冲刷尾句…";
      } else {
        entries = [];
        await invoke("start_translation");
        running = true;
      }
    } catch (e) {
      status = "error";
      statusDetail = String(e);
      running = false;
    } finally {
      busy = false;
    }
  }

  onMount(() => {
    const unlisten = listen<SessionEvent>("booth://session-event", (e) => onEvent(e.payload));
    return () => {
      unlisten.then((f) => f());
    };
  });
</script>

<main>
  <header>
    <div class="status status-{status}">
      <span class="dot"></span>
      {status === "idle"
        ? "空闲"
        : status === "connecting"
          ? "连接中"
          : status === "live"
            ? "翻译中"
            : status === "reconnecting"
              ? "重连中"
              : "错误"}
    </div>
    <div class="detail" title={statusDetail}>{statusDetail}</div>
    <button onclick={toggle} disabled={busy} class:running>
      {running ? "停止" : "开始翻译"}
    </button>
  </header>

  <div class="subtitles" bind:this={listEl}>
    {#if entries.length === 0}
      <p class="empty">点击「开始翻译」，播放任意应用的声音即可实时同传。</p>
    {/if}
    {#each entries as entry (entry.id)}
      <div class="entry">
        <p class="source" class:partial={!entry.sourceFinal}>{entry.source}</p>
        <p class="translation" class:partial={!entry.translationFinal}>
          {entry.translation}
        </p>
      </div>
    {/each}
  </div>
</main>

<style>
  :global(body) {
    margin: 0;
    font-family: -apple-system, "PingFang SC", "Helvetica Neue", sans-serif;
    background: #1c1c1e;
    color: #f2f2f7;
  }
  main {
    display: flex;
    flex-direction: column;
    height: 100vh;
  }
  header {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 10px 16px;
    border-bottom: 1px solid #3a3a3c;
    flex-shrink: 0;
  }
  .status {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 13px;
    white-space: nowrap;
  }
  .dot {
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: #8e8e93;
  }
  .status-live .dot {
    background: #30d158;
  }
  .status-connecting .dot,
  .status-reconnecting .dot {
    background: #ffd60a;
  }
  .status-error .dot {
    background: #ff453a;
  }
  .detail {
    flex: 1;
    font-size: 12px;
    color: #8e8e93;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  button {
    border: none;
    border-radius: 6px;
    padding: 6px 16px;
    font-size: 13px;
    background: #0a84ff;
    color: white;
    cursor: pointer;
  }
  button.running {
    background: #ff453a;
  }
  button:disabled {
    opacity: 0.5;
  }
  .subtitles {
    flex: 1;
    overflow-y: auto;
    padding: 16px;
  }
  .empty {
    color: #8e8e93;
    text-align: center;
    margin-top: 40vh;
    transform: translateY(-50%);
  }
  .entry {
    margin-bottom: 14px;
  }
  .source {
    margin: 0 0 2px;
    font-size: 13px;
    color: #98989d;
  }
  .translation {
    margin: 0;
    font-size: 17px;
    line-height: 1.45;
  }
  .partial {
    opacity: 0.55;
  }
</style>
