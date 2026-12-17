# 「智能分析」历史会话升级与常用查询收藏 · 前后端开发技术方案

- **文档状态**：定稿（可直接交付研发实施）
- **交互视觉设计稿**：[20261215-session-history-and-saved-queries-ui.html](./20261215-session-history-and-saved-queries-ui.html)
- **适用模块**：`agentscope-dataagent-standalone`（后端 Java / Spring WebFlux + JPA，前端 React + TypeScript）

---

## 1. 需求背景与范围边界

### 1.1 核心领域拆分（设计基石）
当前系统支持**同一会话（Session）内切换不同分析主题进行多轮问答**（参见 `ConversationScopeRegistry.java`，每轮用户消息独立持久化 `knowledgeScope` 快照）。因此本方案严格区分两层实体：

| 层级 | 实体 | 职责与操作 | 展示位置 |
| :--- | :--- | :--- | :--- |
| **会话级** | `Session`（容器） | 置顶/取消置顶、重命名、后端标题搜索、单个删除、批量管理删除、置顶豁免 90 天清理 | 左侧边栏、顶部 `ChatHeader`、批量管理全高抽屉 |
| **问答级** | `SavedQuery`（单轮常用查询） | 回答底部 `☆ -> ★` 一键静默收藏、新建对话页展示、一键填入（自动选主题+填问题）、卡片改别名、取消收藏 | 回答底部工具栏、新建对话页「★ 我的收藏」Tab |

### 1.2 本期交付范围（In Scope）
1. **会话重命名**：侧边栏 `···` 菜单行内编辑、双击标题行内编辑、顶部 `ChatHeader` 点击标题编辑；前后端单一数据源实时同步，后台索引线程永不覆写用户自定义标题。
2. **会话置顶与过期豁免**：侧边栏顶部置顶区（单用户上限 10 条），与普通时间流分页游标隔离；置顶会话永久豁免 `SessionRetentionJob` 90 天自动清理。
3. **左侧边栏视觉与检索升级**：
   - 去掉「历史会话」文字标题与顶部独立批量管理图标，直接用 **`[ 🔍 搜索会话… ]`** 输入框作为主导航与历史会话的分割。
   - 升级为**后端标题全量检索**（300ms 防抖 + `AbortController`），支持 `Ctrl/Cmd + K` 快捷聚焦。
   - 桌面端侧边栏宽度从 `224px` 调整为 `252px`，去掉每行右侧常驻日期，改为右侧渐变淡出 + 悬停 Tooltip；时间分组细化为「置顶 / 今天 / 昨天 / 近 7 天 / 更早」。
   - 行内 Hover `···` 悬浮菜单仅包含：**置顶/取消置顶、重命名、批量管理、删除**（用自定义 Modal 替代全部原生 `window.confirm` / `alert`）。
4. **双栏全高批量管理抽屉**：点击任一会话 `···` 中的「批量管理」，主侧栏自动收敛为现有 `60px` 图标导航栏，紧贴右侧滑出 `312px` 全高纯标题列表抽屉（内置搜索、全选未置顶会话、滑动加载）；删除走**后端单次批量删除接口**（彻底替换前端 `Promise.all` 并发删除）。
5. **单轮问答收藏与新建对话双 Tab**：
   - 回答底部工具栏（复制 / 赞 / 踩旁）增加 `☆ / ★` 一键静默收藏按钮（默认用原问题作标题，支持撤销/取消，跨页面与刷新准确回显）。
   - 新建对话页输入框下方升级为 **`★ 我的收藏 | 推荐问题`** 双 Tab 切换（有收藏默认「我的收藏」，无收藏默认「推荐问题」；超出 3 张可展开/收起；卡片支持编辑名称与取消收藏；原分析主题失效时优雅降级提示）。

### 1.3 明确不做（Non-Goals，严禁提前引入未实现入口）
- ❌ 不添加「会话导出」按钮或接口。
- ❌ 不在收藏卡片上添加「转为例行任务」按钮。
- ❌ 不做多层自定义文件夹 / 标签树。
- ❌ 不做 `session_message.user_text` 大文本 `LIKE` 全文搜索（本期只搜会话标题，保护数据库连接池）。
- ❌ 本期不调用 LLM 自动生成标题（仅预留 `title_source` 字段，方便后续平滑扩展）。

---

## 2. 架构红线与性能约束（必读）

实施过程中必须严格遵守以下 6 条约束：

1. **ArchUnit 架构规则**（见 `src/test/java/io/agentscope/dataagent/architecture/ArchitectureDependencyTest.java`）：
   - 所有新增类必须位于 `io.agentscope.dataagent.web.{persistence.jpa,session,api}` 包下。
   - `jpaEntitiesAndRepositoriesRemainPersistenceLeaves`：**`web.persistence.jpa` 包内的所有 `*Entity` 和 `*Repository` 类只能依赖同包类与 JDK/Jakarta/Spring Data，严禁引用 `web.session`、`web.api` 或 `runtime` 中的任何类型（包括枚举与 DTO）！**
2. **MySQL + H2 双库 `ddl-auto: update` 兼容**：
   - 本项目同时运行于 MySQL（默认）与 H2（测试/开发 profile），使用 Hibernate `ddl-auto: update`。
   - 对既有表 `session_history` 新增的所有列必须允许 `NULL`（例如使用包装类型 `Boolean pinned`，而非 `boolean pinned` 加 `nullable = false`），避免 MySQL 严格模式给存量表加非空列失败；所有 JPQL 条件必须显式兼容 `NULL`（如 `(h is null or h.pinned is null or h.pinned = false)`）。
3. **HikariCP 连接池（默认 `maximum-pool-size: 10`）与 `boundedElastic` 保护**：
   - **严禁**将 `session_message` 大表与 `saved_query` 做数据库 `JOIN`。
   - **严禁**在每条回答组件挂载时发 HTTP 请求查收藏状态（严禁 N+1）。
   - **严禁**前端批量删除使用 `Promise.all` 并发打多个 `DELETE` 请求，必须改为单次 `POST .../batch-delete`。
   - `GET /api/saved-queries` 必须是有界查询（单用户硬上限 200 条），前端在 `AppShell` 全局缓存一次并构建 `Map<sourceAnswerId, SavedQuery>`，打开/切换/刷新会话时实现 **0 次额外 SQL** 回显星星状态。
4. **稳定的问答定位键（防实时流与历史刷新不匹配）**：
   - 在 `ChatPanel.tsx` 中，用户发送消息时的 `userMsg.id` 是前端临时 `nextId()`（`m1`、`m2`），刷新后会变成后端 UUID；**而助手消息的 `m.answerId` 在流式结束事件 `done`（`evt.answerId`）与历史加载 `turnsToMessages`（`t.id`）中是同一个持久化后端 ID**。
   - 因此 `saved_query` 必须关联 **`source_answer_id`（即 `m.answerId`）**，严禁使用前端临时 `userMsg.id`。
5. **并发防覆写保护（`refreshLocked` vs `rename/pin`）**：
   - `SessionHistoryService.refreshLocked()` 后台每秒同步转录文件并保存 `SessionHistoryEntity`。
   - 任何修改 `custom_title`、`pinned`、`pinned_at_ms` 的写操作必须走与 `refreshLocked()` **同一把 `lock(sessionKey)` 分段锁**，且 `refreshLocked()` 在保存 `SessionHistoryEntity` 时必须**保留数据库最新已存在的 `customTitle`、`titleSource`、`pinned`、`pinnedAtMs`**，严禁覆盖。
6. **不污染引擎底层存储**：
   - 不修改 `.jsonl` / `.log.jsonl` 转录文件格式，不修改 `session_registry` 既有主键与 `gateKey` 规则。

---

## 3. 数据库与 JPA 数据模型设计

### 3.1 扩展既有实体：`SessionHistoryEntity`
文件：`src/main/java/io/agentscope/dataagent/web/persistence/jpa/SessionHistoryEntity.java`（表名：`session_history`）

新增 4 个可空列（保持全库存量行无痛迁移）：

| Java 字段 | 列名 | 类型与长度 | 说明 |
| :--- | :--- | :--- | :--- |
| `customTitle` | `custom_title` | `VARCHAR(160)` (nullable) | 用户手动重命名的标题；仅由用户更新接口写入，后台索引永不覆盖 |
| `titleSource` | `title_source` | `VARCHAR(16)` (nullable) | 标题来源标识字符串：`FIRST_TURN` / `BUSINESS` / `MANUAL`（预留 `AUTO_LLM`） |
| `pinned` | `pinned` | `BOOLEAN` (nullable) | 是否置顶；`null` 等价于 `false`。建议新增辅助方法 `public boolean isPinned() { return Boolean.TRUE.equals(pinned); }` |
| `pinnedAtMs` | `pinned_at_ms` | `BIGINT` (nullable) | 置顶时间戳（毫秒），置顶区按 `pinnedAtMs DESC` 排序；取消置顶置 `null` |

新增辅助方法（纯实体方法，不引入外部依赖）：
```java
public String effectiveTitle() {
    if (customTitle != null && !customTitle.isBlank()) {
        return customTitle;
    }
    return title;
}

public boolean isPinned() {
    return Boolean.TRUE.equals(pinned);
}
```

> **索引建议**：在 `@Table(name = "session_history", indexes = ...)` 增加 `@Index(name = "ix_session_history_pinned", columnList = "pinned,pinned_at_ms")`。

### 3.2 新增实体：`SavedQueryEntity`
新建文件：`src/main/java/io/agentscope/dataagent/web/persistence/jpa/SavedQueryEntity.java`（表名：`saved_query`）

| Java 字段 | 列名 | 类型与长度 | 约束 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| `id` | `id` | `VARCHAR(64)` | PK, NOT NULL | UUID |
| `userId` | `user_id` | `VARCHAR(128)` | NOT NULL | 归属用户 ID（来自 `Authentication.getPrincipal()`） |
| `agentId` | `agent_id` | `VARCHAR(64)` | NOT NULL | 归属 Agent ID（默认 `data-agent`） |
| `title` | `title` | `VARCHAR(160)` | NOT NULL | 卡片展示名称（收藏时默认取清洗后的 `question` 前 160 字，后续可编辑） |
| `question` | `question` | `TEXT` (`length = 4000`) | NOT NULL | 完整原始提问文本（点击卡片回填输入框） |
| `groupId` | `group_id` | `VARCHAR(128)` | NULL | 收藏时对应的分析主题 ID（纯对话无主题时为 `null`） |
| `groupName` | `group_name` | `VARCHAR(160)` | NULL | 分析主题名称快照（用于主题删除/取消共享后展示降级提示） |
| `sourceSessionKey` | `source_session_key` | `VARCHAR(255)` | NULL | 来源会话的 `conversationId` 或 `sessionKey`（弱引用，会话删除不级联删收藏） |
| `sourceAnswerId` | `source_answer_id` | `VARCHAR(128)` | NULL | 来源助手消息的 `answerId`（用于前端跨页面/刷新准确回显 `★`） |
| `createdAtMs` | `created_at_ms` | `BIGINT` | NOT NULL | 创建时间（毫秒） |
| `updatedAtMs` | `updated_at_ms` | `BIGINT` | NOT NULL | 更新时间（毫秒） |

**索引定义**：
```java
@Table(
    name = "saved_query",
    indexes = {
        @Index(name = "ix_saved_query_user_agent_created", columnList = "user_id,agent_id,created_at_ms"),
        @Index(name = "ix_saved_query_user_answer", columnList = "user_id,source_answer_id")
    }
)
```
*(说明：使用普通联合索引 `ix_saved_query_user_answer` + 服务层按 `userId + agentId + sourceAnswerId` 幂等查重，规避 MySQL 与 H2 对含 `NULL` 唯一约束的差异。)*

### 3.3 新增 Repository：`SavedQueryRepository`
新建文件：`src/main/java/io/agentscope/dataagent/web/persistence/jpa/SavedQueryRepository.java`

所需查询方法：
- `List<SavedQueryEntity> findByUserIdAndAgentIdOrderByCreatedAtMsDesc(String userId, String agentId, Pageable pageable);`
- `long countByUserIdAndAgentId(String userId, String agentId);`
- `Optional<SavedQueryEntity> findFirstByUserIdAndAgentIdAndSourceAnswerId(String userId, String agentId, String sourceAnswerId);`
- `Optional<SavedQueryEntity> findByIdAndUserId(String id, String userId);`

---

## 4. 后端服务与 REST API 契约设计

### 4.1 改造 `SessionHistoryRepository`
文件：`src/main/java/io/agentscope/dataagent/web/persistence/jpa/SessionHistoryRepository.java`

1. **新增置顶区查询 `pinnedInbox(...)`**（不走游标分页，上限 10 条）：
```java
@Query("""
    select s, h, r from SessionRegistryEntity s
    join SessionHistoryEntity h on h.sessionKey = s.sessionKey
    left join SessionReadStateEntity r on r.sessionKey = s.sessionKey and r.userId = s.userId
    where s.userId = :owner and s.kind = 'main'
      and locate(concat(concat('|x:agentId=', :agent), '|'), concat(s.gateKey, '|')) > 0
      and h.pinned = true
      and (:unread = false or coalesce(h.activityMs, s.lastActivityMs) > coalesce(r.lastReadAtMs, 0))
      and (:q = '' or locate(:q, lower(coalesce(h.customTitle, h.title, s.label, ''))) > 0)
    order by coalesce(h.pinnedAtMs, h.activityMs, s.lastActivityMs) desc, s.sessionKey desc
    """)
List<Object[]> pinnedInbox(
        @Param("owner") String owner,
        @Param("agent") String agent,
        @Param("unread") boolean unread,
        @Param("q") String q,
        Pageable page);
```

2. **改造普通流分页查询 `inbox(...)`**（排除置顶项，新增 `:q` 标题过滤，保持 Keyset Cursor 稳定）：
```java
@Query("""
    select s, h, r from SessionRegistryEntity s
    left join SessionHistoryEntity h on h.sessionKey = s.sessionKey
    left join SessionReadStateEntity r on r.sessionKey = s.sessionKey and r.userId = s.userId
    where s.userId = :owner and s.kind = 'main'
      and locate(concat(concat('|x:agentId=', :agent), '|'), concat(s.gateKey, '|')) > 0
      and (h is null or h.pinned is null or h.pinned = false)
      and (:unread = false or coalesce(h.activityMs, s.lastActivityMs) > coalesce(r.lastReadAtMs, 0))
      and (:q = '' or locate(:q, lower(coalesce(h.customTitle, h.title, s.label, ''))) > 0)
      and (coalesce(h.activityMs, s.lastActivityMs) < :before
        or (coalesce(h.activityMs, s.lastActivityMs) = :before and s.sessionKey < :key))
    order by coalesce(h.activityMs, s.lastActivityMs) desc, s.sessionKey desc
    """)
List<Object[]> inbox(
        @Param("owner") String owner,
        @Param("agent") String agent,
        @Param("unread") boolean unread,
        @Param("q") String q,
        @Param("before") long before,
        @Param("key") String key,
        Pageable page);
```

3. **新增统计用户当前置顶数 `countPinned(...)`**：
```java
@Query("""
    select count(s) from SessionRegistryEntity s
    join SessionHistoryEntity h on h.sessionKey = s.sessionKey
    where s.userId = :owner and s.kind = 'main'
      and locate(concat(concat('|x:agentId=', :agent), '|'), concat(s.gateKey, '|')) > 0
      and h.pinned = true
    """)
long countPinned(@Param("owner") String owner, @Param("agent") String agent);
```

4. **同步更新 `adminHistory(...)`**：将两处 `coalesce(h.title, s.label)` 改为 `coalesce(h.customTitle, h.title, s.label)`，使管理员审计页也能看到用户重命名后的标题。

### 4.2 改造 `SessionRegistryRepository`（90 天保留期豁免）
文件：`src/main/java/io/agentscope/dataagent/web/persistence/jpa/SessionRegistryRepository.java`

修改 `findRetentionCandidates`：
```java
@Query("""
    select s from SessionRegistryEntity s
    left join SessionHistoryEntity h on h.sessionKey = s.sessionKey
    where s.kind = 'main'
      and s.lastActivityMs < :cutoff
      and (h is null or h.pinned is null or h.pinned = false)
    order by s.lastActivityMs asc, s.sessionKey asc
    """)
List<SessionRegistryEntity> findRetentionCandidates(
        @Param("cutoff") long cutoff, Pageable pageable);
```

### 4.3 改造 `SessionHistoryService`（写入保护 + 元数据更新）
文件：`src/main/java/io/agentscope/dataagent/web/session/SessionHistoryService.java`

1. **在 `refreshLocked(String key)` 中保护用户元数据**：
   - 在 `tx.executeWithoutResult` 内部重新 `var current = histories.findById(key).orElse(null);`（或基于锁内最新读取对象），确保**绝不清空或覆写** `h.customTitle`、`h.pinned`、`h.pinnedAtMs`；若 `h.customTitle != null && !h.customTitle.isBlank()`，保持 `h.titleSource = "MANUAL"`，只更新自动字段 `h.title`（供清空自定义标题时兜底）、`h.preview`、`h.activityMs`、`h.messageCount` 等。
   - 当无 `customTitle` 且命中 `businessTitle != null` 时设 `h.titleSource = "BUSINESS"`；否则设 `h.titleSource = "FIRST_TURN"`。
2. **新增线程安全的元数据更新方法**（共用 `synchronized (lock(entry.sessionKey()))` 锁，避免与 `refreshLocked` 竞态丢写）：
   ```java
   public SessionHistoryEntity updateMetadata(
           SessionEntry entry,
           String gatewayAgentId,
           boolean updateTitle,
           String newTitle,
           Boolean pinned,
           int maxPinnedLimit)
   ```
   - 校验逻辑：
     - `updateTitle == true`：若 `newTitle == null || newTitle.isBlank()`，则清空 `customTitle = null` 并回退 `titleSource = (h.title != null ? "FIRST_TURN" : null)`；否则 `trim` 并校验长度 `<= 160`（超长抛 `ResponseStatusException(BAD_REQUEST, "标题长度不能超过 160 个字符")`），写入 `h.customTitle = trimmed`，`h.titleSource = "MANUAL"`。
     - `pinned != null`：
       - 若从非置顶改为 `true`，先查 `histories.countPinned(entry.userId(), gatewayAgentId)`；若 `>= maxPinnedLimit`（默认 `10`），抛 `ResponseStatusException(BAD_REQUEST, "最多置顶 " + maxPinnedLimit + " 个会话，请先取消其他置顶")`。
       - 置顶设 `h.pinned = true; h.pinnedAtMs = System.currentTimeMillis();`；取消置顶设 `h.pinned = false; h.pinnedAtMs = null;`。
     - 若 `histories.findById(entry.sessionKey())` 尚不存在（极早期的刚发消息会话），自动新建 `SessionHistoryEntity` 并填充 `sessionKey`、`sessionId`、`activityMs = entry.lastActivityMs()`、`fileStamp = 0`、`fileSize = 0`、`messageCount = 0`。
   - **重要**：本方法**不检查 `isSessionActive`**，允许在流式回答期间重命名和置顶。

### 4.4 扩展 `SessionController` REST API
文件：`src/main/java/io/agentscope/dataagent/web/api/SessionController.java`

#### ① 扩展 DTO
```java
@JsonInclude(JsonInclude.Include.NON_NULL)
public record InboxEntry(
        String sessionKey,
        String sessionId,
        String agentId,
        String conversationId,
        String title,            // 返回 effectiveTitle（优先 customTitle，回退 title）
        String label,
        long lastActivityMs,
        String lastMessage,
        boolean unread,
        boolean pinned,
        Long pinnedAtMs,
        boolean customTitled) {} // 标识是否用户手动命名

@JsonInclude(JsonInclude.Include.NON_NULL)
public record InboxPage(
        List<InboxEntry> items,
        List<InboxEntry> pinnedItems, // 仅首页 (cursor == null) 返回；翻页时为 null
        String nextCursor,
        boolean hasMore) {}

public record UpdateSessionRequest(String title, Boolean pinned) {}

public record BatchDeleteRequest(List<String> keys) {}

public record BatchDeleteFailure(String key, String reason) {}

public record BatchDeleteResult(List<String> deleted, List<BatchDeleteFailure> failed) {}
```

> **向后兼容注意**：旧接口 `GET /api/agents/{agentId}/sessions/inbox`（`legacyInbox`）若返回 `List<InboxEntry>`，可将 `pinnedItems` 与 `items` 合并后返回，保持老客户端兼容。

#### ② 接口清单

| Method & Path | 参数 / 请求体 | 响应 | 业务规则与错误码 |
| :--- | :--- | :--- | :--- |
| `GET /api/agents/{agentId}/sessions/inbox-page` | `limit` (默认 20, max 100)<br>`unreadOnly` (默认 false)<br>`cursor` (可选)<br>`q` (可选，搜索关键词) | `200 InboxPage` | `q` 规范化为 `q == null ? "" : q.trim().toLowerCase(Locale.ROOT)`。<br>当 `cursor == null` 时同时查 `pinnedInbox(..., PageRequest.of(0, 20))` 放入 `pinnedItems`；翻页（`cursor != null`）时不再查置顶区，`pinnedItems = null`。 |
| `PATCH /api/agents/{agentId}/sessions/{key}` | `{ "title"?: string, "pinned"?: boolean }` | `200 InboxEntry` | 需通过 `requireOwnedSession`。若 `title` 和 `pinned` 均为 `null` 返回 `400`。`title` 仅含空白时返回 `400 "标题不能为空"`（前端重命名不允许空标题；如需重置可扩展，当前交互禁止空提交）。置顶超 10 条返回 `400`。允许流式回答期间调用。 |
| `POST /api/agents/{agentId}/sessions/batch-delete` | `{ "keys": string[] }` | `200 BatchDeleteResult` | `keys` 去重后为空或超过 100 条返回 `400`。<br>在单次请求、单个 `boundedElastic` 线程内顺序遍历处理每条 `key`：<br>- 归属校验失败记入 `failed`（`"会话不存在或无权删除"`）<br>- `SessionBusyException` 记入 `failed`（`"会话正在回答中，请先停止后再删除"`）<br>- 其他异常记入 `failed`（`"删除失败，请重试"`）<br>- 成功删除记入 `deleted`。<br>严禁因单条失败中断整批删除。 |

### 4.5 新增 `SavedQueryController` REST API
新建文件：`src/main/java/io/agentscope/dataagent/web/api/SavedQueryController.java`（前缀 `/api/saved-queries`）

所有接口均通过 `Authentication auth` 提取 `userId = (String) auth.getPrincipal()`，并在 `Schedulers.boundedElastic()` 执行。

```java
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SavedQueryVO(
        String id,
        String agentId,
        String title,
        String question,
        String groupId,
        String groupName,
        String sourceSessionKey,
        String sourceAnswerId,
        long createdAtMs,
        long updatedAtMs) {}

public record CreateSavedQueryRequest(
        String agentId,
        String title,            // 可选；为空时自动取清洗后 question 前 160 字
        String question,         // 必填，1..4000 字
        String groupId,          // 可选
        String groupName,        // 可选
        String sourceSessionKey, // 可选
        String sourceAnswerId) {}// 可选（从回答底部点星时必填）

public record UpdateSavedQueryRequest(String title) {} // 必填，1..160 字
```

| Method & Path | 逻辑与约束 | 错误码 |
| :--- | :--- | :--- |
| `GET /api/saved-queries?agentId=data-agent` | `agentId` 缺省为 `"data-agent"`；返回当前用户该 agent 下最多 200 条收藏，按 `createdAtMs DESC` 排序 | `200 List<SavedQueryVO>` |
| `POST /api/saved-queries` | 1. 校验 `question` 非空且 `<= 4000` 字。<br>2. 若 `sourceAnswerId` 非空，先查 `findFirstByUserIdAndAgentIdAndSourceAnswerId`：若已存在，**幂等直接返回 200 及已有记录**（防连点重复收藏）。<br>3. 检查 `countByUserIdAndAgentId >= 200`，超限抛 `400 "最多收藏 200 条常用查询，请先清理部分收藏"`。<br>4. 若 `title` 为空，将 `question.replaceAll("\\s+", " ").strip()` 截断至 160 字作为 `title`。<br>5. 保存并返回 `201 Created`。 | `200` / `201` / `400` |
| `PATCH /api/saved-queries/{id}` | 按 `findByIdAndUserId(id, userId)` 查记录，不存在返回 `404`；校验 `title` 非空且 `<= 160` 字，更新 `title` 和 `updatedAtMs` | `200 SavedQueryVO` / `400` / `404` |
| `DELETE /api/saved-queries/{id}` | 按 `findByIdAndUserId(id, userId)` 查记录，存在则删除；不存在也幂等返回 `204`（或 `404`，推荐幂等 `204`） | `204 No Content` |

---

## 5. 前端技术方案与组件改造清单

视觉细节与动效以 [20261215-session-history-and-saved-queries-ui.html](./20261215-session-history-and-saved-queries-ui.html) 为准。

### 5.1 API 层改动
1. **修改 `frontend/src/api/sessions.ts`**：
   - `InboxEntry` 新增 `pinned: boolean; pinnedAtMs?: number | null; customTitled?: boolean;`
   - `InboxPage` 新增 `pinnedItems?: InboxEntry[];`
   - `InboxOptions` 新增 `q?: string;`（传给 `/inbox-page?q=...`）
   - 新增方法：
     - `updateSession(agentId: string, sessionKey: string, patch: { title?: string; pinned?: boolean }): Promise<InboxEntry>`
     - `batchDeleteSessions(agentId: string, keys: string[]): Promise<{ deleted: string[]; failed: { key: string; reason: string }[] }>`
2. **新建 `frontend/src/api/savedQueries.ts`**：
   - 导出 `SavedQuery` 类型及 `listSavedQueries(agentId, signal?)`、`createSavedQuery(req)`、`renameSavedQuery(id, title)`、`deleteSavedQuery(id)`。

### 5.2 图标补充 (`frontend/src/components/Icon.tsx`)
在 `IconName` 与 `PATHS` 中新增：
- `'pin'`（图钉图标，支持 `variant="solid" | "outline"`）
- `'star'`（星星图标，支持 `variant="solid" | "outline"`）
- `'checkSquare'`（用于 `···` 菜单中的「批量管理」）

### 5.3 全局状态联动（`AppShell.tsx` & `EditTierGate.tsx`）
**核心目标**：实现 ① 侧边栏与 `ChatHeader` 的标题/置顶状态单一数据源；② 回答底部星星与新建对话页「我的收藏」全局 0 额外 SQL 同步；③ 批量管理抽屉与主侧栏收起态联动。

在 `ShellOutletContext`（`frontend/src/components/EditTierGate.tsx`）扩展以下字段与方法：
```ts
export interface SessionMetaSnapshot {
  title: string;
  pinned: boolean;
  customTitled?: boolean;
}

export interface ShellOutletContext {
  agent: AgentDefinition | null;
  agentLoading: boolean;
  agentError: string | null;
  bumpSidebar: () => void;

  // 会话元数据单一数据源（按 conversationId/sessionKey 索引）
  sessionMetaByKey: Record<string, SessionMetaSnapshot>;
  registerSessionEntries: (entries: InboxEntry[]) => void;
  renameSessionMeta: (sessionKey: string, title: string) => Promise<void>;
  togglePinSessionMeta: (sessionKey: string, pinned: boolean) => Promise<void>;
  deleteSessionMeta: (sessionKey: string) => Promise<void>;
  openBatchManage: (triggerKey?: string) => void;

  // 全局收藏缓存（AppShell 启动拉取一次，全站 O(1) 回显）
  savedQueries: SavedQuery[];
  savedQueriesLoading: boolean;
  savedByAnswerId: Map<string, SavedQuery>;
  toggleSaveAnswer: (payload: {
    answerId: string;
    sessionKey: string;
    question: string;
    groupId?: string | null;
    groupName?: string | null;
  }) => Promise<boolean>; // 返回最终是否已收藏
  renameSavedQueryItem: (id: string, title: string) => Promise<void>;
  removeSavedQueryItem: (id: string) => Promise<SavedQuery | null>;
  restoreSavedQueryItem: (item: SavedQuery) => Promise<void>;
}
```
- **乐观更新原则**：`renameSessionMeta`、`togglePinSessionMeta`、`toggleSaveAnswer` 均先立即更新本地 state，接口失败时自动回滚并调用 `toast(...)` 提示后端错误信息。
- **批量管理联动**：`AppShell` 维护 `batchOpen: boolean` 与 `batchTriggerKey: string | null`：
  - `effectiveCollapsed = batchOpen ? true : collapsed`（进入批量管理时主侧栏自动切到 `60px` 图标态，关闭后自动恢复用户之前的 `sidebarPreference`）。
  - 在 `<aside className="shell-navigation">` 紧邻右侧渲染 `<SessionBatchDrawer open={batchOpen} initialKey={batchTriggerKey} ... />`。

### 5.4 左侧边栏改造（`SessionsSidebar.tsx` & `AppShell.css`）
1. **布局与视觉**（`AppShell.css`）：
   - 桌面端 `.shell-navigation` 宽度从 `224px` 调整为 `252px`（`max-width: 1100px` 断点 `228px`）。
   - 移除 `.rail-history-head`（不再显示「历史会话」文字、不再显示独立放大镜开关和批量管理按钮）。
   - `.rail-history` 顶部直接渲染常驻搜索框 `.rail-search-box`（placeholder: `搜索会话…`），带清空按钮。
   - **快捷键**：监听 `keydown`（`(e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k'`），若侧边栏收起则先展开，然后聚焦搜索框（若在批量管理抽屉打开时，改为聚焦抽屉内的搜索框）。
   - **后端防抖搜索**：搜索框输入防抖 `300ms`，携带 `AbortController` 请求 `inboxPage(ACTIVE_AGENT_ID, { limit: 20, q })`，同时刷新 `pinnedItems` 与 `items` 并重置 `nextCursor`。
2. **分组与行内展示**：
   - 分组顺序：**置顶**（当 `pinnedItems.length > 0` 时展示，带小图钉图标）→ **今天** → **昨天** → **近 7 天** → **更早**。
   - 移除 `.rail-session-time`（右侧常驻日期）；`.rail-session-title` 使用 `mask-image: linear-gradient(to right, #000 84%, transparent 100%)` 渐变淡出。
   - 保留 `title` 属性（或延迟 400ms 的轻量 Portal Tooltip）展示完整标题与相对时间。
3. **单行交互与 `···` 菜单**：
   - Hover / `focus-within` 行右侧显示 `···` 按钮（不再裸露删除图标）。
   - 点击 `···` 使用 `createPortal(..., document.body)` 弹出菜单（避免被侧边栏 `overflow-y: auto` 裁切），自动根据视口高度决定向上或向下展开，菜单项严格限定为 4 项：
     1. `置顶会话` / `取消置顶`
     2. `重命名`（也可直接双击行标题触发）→ 切换为行内 `<input>`（自动聚焦全选，Enter 提交、Esc 取消、blur 提交，空字符串则取消回退）
     3. `批量管理` → 调用 `openBatchManage(entryNavKey(entry))`
     4. 分隔线 + `删除`（红色）→ 弹出自定义确认 Modal（**严禁使用 `window.confirm` / `alert`**）
   - 删除当前正在查看的会话时，自动 `navigate('/chat')`。

### 5.5 新增批量管理抽屉（`frontend/src/components/SessionBatchDrawer.tsx`）
- **交互形态**：主侧栏收敛为 `60px` 图标栏后，紧贴右侧平滑滑出 `312px` 宽、100% 屏高的独立面板（`Esc` 或点击顶部 `✕` / 底部「取消」退出）。
- **内容结构**：
  - 头部：「批量管理会话」+ 当前列表数 Badge + 关闭按钮 `✕`。
  - 工具区：防抖后端标题搜索框（`300ms`）+「全选未置顶会话」复选框（右附「防误删保护」提示；注：置顶会话仍允许用户手动单独勾选，仅一键全选默认跳过）。
  - 列表区：纯标题 + 复选框（置顶项右侧带极轻「置顶」小标签），按「置顶 / 今天 / 昨天 / 近 7 天 / 更早」分组，支持触底自动 `loadMore()`。打开时若由某非置顶会话触发，默认预选该条。
  - 底部固定栏：`已选 N 项` + `取消` + `删除`（红色主按钮，无选中时禁用）。
- **删除逻辑**：
  - 弹自定义确认 Modal（若勾选中包含置顶会话，文案显式提示“其中包含 X 个置顶会话”；并明确告知“已收藏的常用查询卡片不受影响”）。
  - 调用单次 `batchDeleteSessions(ACTIVE_AGENT_ID, keys)`：
    - 从侧边栏与抽屉列表移除 `res.deleted`；若当前路由会话在 `deleted` 中，跳转 `/chat`。
    - 若 `res.failed.length > 0`，保留失败项的勾选态并通过 Toast 清晰展示失败原因（如正在回答中）；全部成功则 Toast 提示并可保持或按空列表关闭抽屉。

### 5.6 顶部 `ChatHeader` 与 `ChatPage` 同步改造
文件：`frontend/src/components/ChatHeader.tsx`、`frontend/src/pages/ChatPage.tsx`、`frontend/src/components/ChatPanel.tsx`

- **`ChatHeader.tsx`**：
  - 现有对话（有 `sessionKey`）时：
    - 标题支持点击直接进入就地编辑态（Enter/blur 提交，Esc 取消），调用 `ctx.renameSessionMeta(sessionKey, nextTitle)`。
    - 右侧增加快捷 `置顶 / 已置顶` 按钮（调用 `ctx.togglePinSessionMeta`）与 `···` 菜单触发器（复用重命名、批量管理、删除）。
  - 新对话（无 `sessionKey`）时保持清爽的 `新对话`，右侧无多余按钮。
- **`ChatPanel.tsx` 标题优先级修复**：
  - 当 `ctx.sessionMetaByKey[curKey]?.title` 已有值时，优先以服务端元数据为准；仅当新会话刚发出首句、服务端元数据尚未同步回侧边栏时，用第一条用户消息前 40 字作为临时展示标题（避免切换回已重命名的老会话时被 `messages[0]` 覆盖回旧标题）。

### 5.7 回答底部一键静默收藏（`AnswerFeedback.tsx` & `ChatPanel.tsx`）
文件：`frontend/src/components/AnswerFeedback.tsx`、`frontend/src/components/AnswerFeedback.css`、`frontend/src/components/ChatPanel.tsx`

- **按钮位置与样式**：
  - 在 `AnswerFeedback` 工具栏中（`复制 | 赞 踩` 右侧、紧邻评价说明前）新增收藏按钮（或通过可选 `starAction` prop / 内置集成），图标为 `Icon name="star"`：
    - 未收藏：空心 `outline`，tooltip：`收藏为常用查询`
    - 已收藏：实心 `solid` + 琥珀金色 `#e59a16` + 浅黄底 `#fef7e6`，tooltip：`取消收藏`
  - **支持范围**：注意 `ChatPanel.tsx` 中某些非反馈型回答（如普通对话或没有 `AnswerFeedback` 的兜底回答）也应能在 `.da-answer-tools` 复制按钮旁渲染该收藏按钮，只要该轮有对应的 `question` 与有效的 `answerId`。
- **数据提取与静默收藏逻辑**：
  - 在 `ChatPanel.tsx` 渲染消息列表时，每条助手消息 `m` 均能找到紧邻的前一条用户消息 `prevUser`（取 `prevUser.text` 作为 `question`，取 `prevUser.knowledgeScope` 的第一个 `groupId` 及 `groupNames[groupId]` 作为 `groupId`/`groupName`）。
  - `answerId` 来源：优先 `m.answerId`；若 `AnswerFeedback` 通过 `messagePage` 回查解析出了 `resolved` ID，传给收藏按钮启用。
  - 点击 `☆ -> ★`：**不弹任何输入框或弹窗**，立即乐观切为实心 `★` 并调用 `ctx.toggleSaveAnswer(...)`，轻 Toast 提示 `已收藏为常用查询，可在「新建对话 → 我的收藏」一键复用`；再次点击静默取消收藏。

### 5.8 新建对话页双 Tab：「★ 我的收藏 | 推荐问题」
新建组件：`frontend/src/components/LandingSavedTabs.tsx`（在 `ChatPanel.tsx` Landing 视图中替代原有的 `<StarterQuestions />` 渲染位置）

- **Tab 规则**：
  - 两个 Tab：`★ 我的收藏 (N)` | `推荐问题`。
  - 默认选中逻辑：初始化加载完成后，若 `savedQueries.length > 0` 默认展示「我的收藏」；否则默认展示「推荐问题」（用户手动切换后在当次停留期间尊重用户选择）。
  - 兼容冷启动无可用知识库状态：当 `savedQueries.length === 0 && !onboarding.queryable && starters.length === 0` 时，继续展示原有的 `<NoKnowledgeBaseNotice />`；若用户已有收藏，仍展示双 Tab 以便复用或管理收藏。
- **紧凑双行卡片布局（「我的收藏」与「推荐问题」统一采用，消除原 3 行卡片中间空白过多问题）**：
  - 3 列响应式网格（`gap: 10px`），卡片高度压缩至紧凑态（`min-height: 76px`，`padding: 11px 13px 10px`，`border-radius: 12px`），由上下两行构成：
    - **上行（标题行）**：`fav.title` / 推荐问题文本（`13px`，`font-weight: 600`，最多 2 行截断，`title` 属性放完整问题），全宽无遮挡。
    - **下行（元信息 + 动作同行）**：`display: flex; align-items: center; justify-content: space-between; gap: 8px;`
      - **左侧**：分析主题图标 + 主题名（`flex: 1; min-width: 0; text-overflow: ellipsis;` 单行省略防挤压）+ 可选标签（`同事共享` 或失效降级标签 **`原分析主题已不可用`**）。
      - **右侧**（`flex-shrink: 0;`）：始终保持 **`填入 ›`**（常态浅灰，Hover 卡片时高亮主色 `#6654ce` 且箭头轻移 2px），**绝不在 Hover 时被其他按钮替换**，确保鼠标移向「填入」时点击目标稳定。
    - **收藏卡片 Hover 操作（右上角悬浮胶囊）**：仅在「我的收藏」卡片 Hover / `focus-within` 时，在卡片**右上角**（`top: 6px; right: 6px;`）浮现轻底白胶囊，包含 **编辑名称**、**取消收藏** 2 个小图标按钮（`stopPropagation` 防触发卡片点击），与右下角「填入 ›」完全隔离、互不干扰。
- **「我的收藏」交互规则**：
  - 默认展示前 **3 张**；当总数 `> 3` 时，Tab 栏右侧显示 `展开全部 (N) ⌄` / `收起 ⌃` 切换按钮。
  - **编辑名称**（铅笔图标）：弹轻量 Modal 修改 `fav.title`，保存调用 `ctx.renameSavedQueryItem`。
  - **取消收藏**（实心星图标）：调用 `ctx.removeSavedQueryItem`，Toast 提示「已取消收藏」并附带「撤销」按钮（点击撤销调用 `ctx.restoreSavedQueryItem` 重新创建）。
  - **点击卡片行为**：
    - 主题可用时（比对 `ChatPanel` 已加载的 `groups`）：自动选中 `fav.groupId`（复用 `pickStarter` 同款逻辑）+ 将 `fav.question` 填入输入框 + 聚焦输入框（**不自动发送**，方便用户改日期后发送）。
    - 主题不可用时：不强行切换不存在的 `groupId`，但仍将 `fav.question` 填入输入框并聚焦，Toast 提示 `原分析主题已不可用，请重新选择分析主题后发送`。
- **「推荐问题」Tab**：
  - 复用 `StarterQuestions` 数据与 `STARTER_FILLERS`，卡片样式统一升级为上述紧凑双行布局，保持两栏视觉高度与质感完全一致。

---

## 6. 变更文件清单总览

### 后端（`agentscope-dataagent-standalone/src/main/java/io/agentscope/dataagent/`）
| 动作 | 文件路径 | 核心改动 |
| :--- | :--- | :--- |
| 修改 | `web/persistence/jpa/SessionHistoryEntity.java` | 新增 `customTitle`、`titleSource`、`pinned`、`pinnedAtMs` 及索引、helper |
| 修改 | `web/persistence/jpa/SessionHistoryRepository.java` | 新增 `pinnedInbox`、`countPinned`；`inbox` 排除置顶并支持 `q`；`adminHistory` 兼容 `customTitle` |
| 修改 | `web/persistence/jpa/SessionRegistryRepository.java` | `findRetentionCandidates` 关联 `session_history` 豁免 `pinned = true` |
| 新增 | `web/persistence/jpa/SavedQueryEntity.java` | 个人常用查询收藏表 `saved_query` |
| 新增 | `web/persistence/jpa/SavedQueryRepository.java` | 单用户有界查询与 `sourceAnswerId` 幂等查重 |
| 修改 | `web/session/SessionHistoryService.java` | `refreshLocked` 保留用户元数据防覆盖；新增带分段锁的 `updateMetadata` |
| 修改 | `web/api/SessionController.java` | 扩展 `inbox-page`（`q` + `pinnedItems` + 新字段）、新增 `PATCH /{key}` 与 `POST /batch-delete` |
| 新增 | `web/api/SavedQueryController.java` | `/api/saved-queries` 的 `GET / POST / PATCH / DELETE` 与权限/上限校验 |

### 前端（`agentscope-dataagent-standalone/frontend/src/`）
| 动作 | 文件路径 | 核心改动 |
| :--- | :--- | :--- |
| 修改 | `api/sessions.ts` | 扩展 `InboxEntry` / `InboxPage` / `InboxOptions`；新增 `updateSession`、`batchDeleteSessions` |
| 新增 | `api/savedQueries.ts` | 常用查询收藏 CRUD API |
| 修改 | `components/Icon.tsx` | 新增 `pin`、`star`、`checkSquare` 图标 |
| 修改 | `components/EditTierGate.tsx` | 扩展 `ShellOutletContext` 类型定义 |
| 修改 | `components/AppShell.tsx` | 管理全局收藏缓存、会话元数据同步状态、双栏批量管理抽屉开关与主栏收起联动 |
| 修改 | `components/AppShell.css` | 侧边栏扩宽 `252px`、搜索分割框、渐变淡出、行内编辑、`···` 菜单、批量抽屉样式 |
| 修改 | `components/SessionsSidebar.tsx` | 去文字头、常驻后端防抖搜索框、`Ctrl/Cmd+K`、置顶区+4档时间分组、`···` Portal 菜单、Inline 重命名、自定义删除确认 Modal |
| 新增 | `components/SessionBatchDrawer.tsx` | 全高双栏批量管理抽屉（搜索、全选未置顶、单接口批量删除） |
| 修改 | `components/ChatHeader.tsx` | 支持点击标题就地重命名 + 右侧置顶快捷按钮与更多菜单 |
| 修改 | `pages/ChatPage.tsx` | 串联 `AppShell` 会话元数据到 `ChatHeader` 与 `ChatPanel` |
| 修改 | `components/AnswerFeedback.tsx` & `.css` | 工具栏新增 `☆ / ★` 一键静默收藏按钮 |
| 新增 | `components/LandingSavedTabs.tsx` | 新建对话页 `★ 我的收藏 | 推荐问题` 双 Tab、展开/收起、编辑别名 Modal、失效主题降级 |
| 修改 | `components/ChatPanel.tsx` | 接入 `LandingSavedTabs`、回答收藏按钮与 `answerId`/问题/主题采集、修复标题不覆写服务端重命名 |

---

## 7. 必须通过的测试与验收标准

Codex 实施完成后，必须逐项跑通以下测试并满足全部验收项：

### 7.1 后端自动化测试（Maven `mvn test`）
1. **架构合规测试必须通过**：`ArchitectureDependencyTest` 全绿（验证新 Entity/Repository 无越界依赖）。
2. **重命名防覆写单测**：模拟用户重命名后再次触发 `SessionHistoryService.refresh(key)`，断言 `effectiveTitle()` 仍为用户自定义标题，绝不被第一条消息覆盖。
3. **置顶与分页/上限单测**：
   - 验证首页 `inbox-page` 返回 `pinnedItems` 与非置顶 `items` 不重复；第二页（带 `cursor`）不重复出现置顶项且游标连续无遗漏。
   - 验证置顶第 11 个会话返回 `400`。
   - 验证后端搜索 `q` 能命中第 20 条之后的会话（包括按 `custom_title` 命中）。
4. **90 天清理豁免单测**：构造 2 条超过 90 天未活跃会话（1 条置顶、1 条未置顶），执行 `findRetentionCandidates` / `SessionRetentionJob`，断言置顶会话被豁免、未置顶会话被选中。
5. **批量删除单测**：验证 `POST /batch-delete` 混入正常会话、正在活跃（busy）会话、越权会话时，正常会话成功删除、异常项准确返回在 `failed` 列表中，不抛 500。
6. **收藏接口单测**：验证 `SavedQueryController` 的创建、重复 `sourceAnswerId` 幂等不重复插入、单用户 200 条上限拦截、改名、删除、以及用户 B 无法改/删用户 A 收藏的隔离性。

### 7.2 前端构建与交互验收
1. `cd frontend && npm run build`（含 TypeScript 类型检查）零报错，前端单测全通。
2. **网络与性能核查（Chrome DevTools Network）**：
   - 打开任意含 10 轮以上对话的历史会话，收藏状态回显产生 **0 次** 额外请求。
   - 批量勾选 10 个会话点删除，仅发出 **1 次** `POST .../batch-delete` 请求。
   - 搜索框快速连续打字，仅在停顿 300ms 后发出 1 次请求，且前序未完成请求被 abort。
3. **全链路功能走查**：
   - 侧边栏重命名 ↔ `ChatHeader` 标题实时同步，刷新页面后不变回首句提问；重命名后继续发新消息追问，标题依然不被覆盖。
   - 在多轮跨主题会话的第 2 轮点击 `☆` → 瞬间变 `★` 且无弹窗阻断 → 点「新建对话」立刻在「★ 我的收藏」首张卡片可见 → 卡片编辑改名 → 刷新页面后「我的收藏」与会话内 `★` 状态均保持一致 → 点击卡片自动切换至第 2 轮对应的分析主题并填入问题。
   - 点击任一会话 `···` → 「批量管理」→ 主侧栏收起为 60px 图标栏、右侧滑出全高管理面板 → 全选跳过置顶 → 退出后主侧栏恢复原状。
   - 界面全程无浏览器原生 `window.confirm` / `window.alert` 弹窗，无未实现的导出/例行任务按钮。
