export function deepCopy(o: any) { return o === undefined ? o : JSON.parse(JSON.stringify(o)) }
export const getLocale = () => 'zh-CN'
