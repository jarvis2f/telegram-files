# UI 实测记录：群聊选择与文件列表

日期：2026-12-26

## 修复

- 提交：`eaea5d2 fix: restore chat selection`
- 修复聊天 ID 的字符串归一化
- 选择项回调直接使用选项自身的 chat ID
- 修复当前选中状态的 ID 比较

## 验证

- `npm run typecheck` 通过
- `npx vitest run src/components/chat-select.test.tsx` 通过，2 tests passed
- `SKIP_ENV_VALIDATION=1 npm run build` 通过
- NAS 镜像：`telegram-files:ui-redesign-chatfix2`
- NAS 容器状态：`Up`
- Ego Lite 页面可加载群聊下拉，显示 `Chris`、`Saved Messages`、`Telegram`
- 文件列表组件可加载，显示表格、布局切换、列选择和 `Loaded` 状态

## 限制

Ego Lite 的原生点击测试未返回 Chris 的真实 chat ID。直接使用猜测的 ID 会得到 Telegram `Chat not found`，因此本次不把 Chris 私聊的文件数据展示记为通过。手机端选择正常，后续应使用真实 chat ID 再做一次端到端确认。

## 后续部署修复

- 首次 `ui-redesign-chatfix2` 使用了增量复制的静态目录，刷新后 Chrome 和 Ego Lite 出现页面加载错误。
- 已回滚验证旧镜像可用。
- 随后重新生成完整 `web/out`，移走旧 `.docker-artifacts/web` 后再复制，避免旧 chunk 混入。
- 最终镜像：`telegram-files:ui-redesign-clean`
- NAS 部署时间：2026-12-26 16:55 +08:00
- 部署后容器状态：`Up`
- HTTP 检查：`http://192.168.50.105:6543/` 返回 `200 OK`
- `npm run check` 通过，60 个单测通过。
