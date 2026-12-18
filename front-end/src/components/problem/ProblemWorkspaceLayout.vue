<script setup lang="ts">
import { ref } from 'vue';

const layout = ref<HTMLElement | null>(null);
const splitRatio = ref(50);
const resizing = ref(false);
const splitStorageKey = 'codingstaroj.problem-split';
try {
  const saved = Number(window.localStorage.getItem(splitStorageKey));
  if (Number.isFinite(saved) && saved >= 25 && saved <= 75) splitRatio.value = saved;
} catch { /* Use equal columns when storage is unavailable. */ }

const setSplit = (value: number) => {
  splitRatio.value = Math.min(75, Math.max(25, value));
};

const saveSplit = () => {
  try { window.localStorage.setItem(splitStorageKey, String(splitRatio.value)); }
  catch { /* Resizing still works without persistent storage. */ }
};

const moveSplit = (event: PointerEvent) => {
  if (!resizing.value || !layout.value) return;
  const bounds = layout.value.getBoundingClientRect();
  setSplit((event.clientX - bounds.left - 6) / (bounds.width - 12) * 100);
};

const startSplit = (event: PointerEvent) => {
  if (event.button !== 0) return;
  (event.currentTarget as HTMLElement).setPointerCapture(event.pointerId);
  resizing.value = true;
  event.preventDefault();
};

const stopSplit = () => {
  if (!resizing.value) return;
  resizing.value = false;
  saveSplit();
};

const resetSplit = () => {
  setSplit(50);
  saveSplit();
};

const resizeWithKeyboard = (event: KeyboardEvent) => {
  const values: Record<string, number> = {
    ArrowLeft: splitRatio.value - 2, ArrowRight: splitRatio.value + 2,
    Home: 25, End: 75, Enter: 50
  };
  if (!(event.key in values)) return;
  event.preventDefault();
  setSplit(values[event.key]);
  saveSplit();
};
</script>

<template>
  <div ref="layout" :class="['problem-layout', { 'is-resizing': resizing }]" :style="{ '--split': splitRatio }">
    <slot name="statement" />
    <div
      class="workspace-divider" role="separator" tabindex="0"
      aria-label="调整题面和代码编辑器宽度" aria-orientation="vertical"
      aria-controls="problem-statement problem-workspace"
      :aria-valuenow="Math.round(splitRatio)" :aria-valuemin="25" :aria-valuemax="75"
      :aria-valuetext="`题面 ${Math.round(splitRatio)}%，编辑器 ${100 - Math.round(splitRatio)}%`"
      title="拖动调整宽度，双击恢复均分；方向键微调"
      @pointerdown="startSplit" @pointermove="moveSplit" @pointerup="stopSplit"
      @pointercancel="stopSplit" @lostpointercapture="stopSplit"
      @dblclick="resetSplit" @keydown="resizeWithKeyboard"
    ><span aria-hidden="true" /></div>
    <slot name="workspace" />
  </div>
</template>
