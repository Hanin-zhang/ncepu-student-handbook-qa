<template>
  <div class="forbidden">
    <div class="card">
      <h2>无权限访问</h2>
      <p class="muted">该页面仅管理员可见。</p>
      <RouterLink to="/chat">返回问答页</RouterLink>
    </div>
  </div>
</template>

<style scoped>
.forbidden { height: 100%; display: grid; place-items: center; background: var(--bg-soft); }
.card { width: 360px; text-align: center; }
</style>
