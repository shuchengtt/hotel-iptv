<script setup lang="ts">
defineProps<{ title: string }>()
</script>

<template>
  <section class="placeholder-view">
    <h1>{{ title }}</h1>
    <el-empty description="功能将在后续任务中接入" :image-size="72" />
  </section>
</template>
