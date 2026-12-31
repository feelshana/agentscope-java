export interface ConnectField { label: string; value: string; secret?: boolean; note?: string }

/** MobileWork gives up after 30 seconds by default, sooner than most questions take. */
export const TIMEOUT_MS = 300_000;

/** Shared by the tool and its skill, so users look for one name in both menus. */
export const connectName = (topicId: string) => `askdata-${topicId.slice(0, 4)}`;

export const headerValue = (token: string) => `Bearer ${token}`;

/** What to copy into MobileWork's 创建工具 form, in the order of that form. */
export function connectFields(origin: string, base: string, topicId: string, token: string | null): ConnectField[] {
  return [
    // Tools need distinct names when several topics are added.
    { label: '连接器名称', value: connectName(topicId) },
    { label: 'API 地址', value: `${origin}${base}/api/mcp/${encodeURIComponent(topicId)}` },
    { label: '请求头名称', value: 'Authorization' },
    { label: '请求头的值', value: token ? headerValue(token) : '', secret: true, note: 'Bearer 和令牌之间有一个空格，请整段复制。' },
    { label: '超时（毫秒）', value: String(TIMEOUT_MS), note: '一定要填，默认的 30 秒不够一次问数。' },
  ];
}

/** Whole days left, rounded up; 0 once expired. */
export function daysLeft(expiresAt: string, now: number): number {
  return Math.max(0, Math.ceil((new Date(expiresAt).getTime() - now) / 86_400_000));
}
