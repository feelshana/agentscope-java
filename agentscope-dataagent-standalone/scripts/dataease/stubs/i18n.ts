import zh from '@/locales/zh-CN'
export const useI18n = () => ({ t: (k: string) => { let v: any = zh; for (const p of String(k).split('.')) { v = v?.[p] } return typeof v === 'string' ? v : k } })
