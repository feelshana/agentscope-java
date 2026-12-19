export const guid = () => 'guid'
export const parseJson = (v: any) => (typeof v === 'string' ? JSON.parse(v) : v)
