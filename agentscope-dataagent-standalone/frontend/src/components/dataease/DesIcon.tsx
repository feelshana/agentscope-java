const PATHS = {
  back: 'M15 18l-6-6 6-6', history: 'M3 12a9 9 0 1 0 3-6.7M3 4v5h5M12 7v5l3 2', plus: 'M12 5v14M5 12h14', undo: 'M9 14L4 9l5-5M4 9h11a5 5 0 0 1 0 10h-3',
  eye: 'M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12zM12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6z', edit: 'M12 20h9M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4z',
  search: 'M11 19a8 8 0 1 0 0-16 8 8 0 0 0 0 16zM21 21l-4.3-4.3', check: 'M20 6L9 17l-5-5', send: 'M5 12h14M13 6l6 6-6 6',
  spark: 'M12 3l1.8 5.4L19 10l-5.2 1.6L12 17l-1.8-5.4L5 10l5.2-1.6z', close: 'M6 6l12 12M18 6L6 18', grid: 'M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z',
  up: 'M12 19V5M6 11l6-6 6 6', down: 'M12 5v14M6 13l6 6 6-6', trash: 'M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13',
  warn: 'M12 4L2.5 20h19zM12 10v4M12 17v.5', calendar: 'M4 6h16v14H4zM4 10h16M8 3v4M16 3v4', unlinked: 'M4 6h16v14H4zM4 10h16M8 3v4M16 3v4M3 3l18 18',
  number: 'M4 6h16v12H4zM8 10v4M12 9v6M16 11v3', trend: 'M3 17l6-6 4 4 8-8M15 7h6v6', bars: 'M5 20V10M12 20V4M19 20v-7', rank: 'M4 6h16M4 12h10M4 18h6',
  dual: 'M5 21v-6M12 21v-8M19 21v-5M3 9l6-4 5 3 7-5', bulb: 'M9 18h6M10 21h4M12 3a6 6 0 0 0-3.6 10.8c.7.6 1.1 1.3 1.1 2.2h5c0-.9.4-1.6 1.1-2.2A6 6 0 0 0 12 3z',
  drop: 'M12 3s6.500 7 6.500 11.500a6.500 6.500 0 0 1-13 0C5.500 10 12 3 12 3z', mark: 'M4 20h16M4 14h16M7 14V9M12 14V5M17 14v-3M10 5h4', more: 'M5 12h.01M12 12h.01M19 12h.01',
  cells: 'M4 5h6M4 9h3M14 5h6M14 9h3M3 19l5-5 4 3 9-6',
  chevron: 'M6 9l6 6 6-6', copy: 'M9 9h11v11H9zM5 15H4V4h11v1',
  area: 'M3 20V13l6-5 4 4 8-7v15zM3 13l6-5 4 4 8-7', ring: 'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 16a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM12 3v5M16 12h5', list: 'M8 6h13M8 12h13M8 18h13M3.5 6v.01M3.5 12v.01M3.5 18v.01',
  data: 'M12 8c4.4 0 8-1.1 8-2.5S16.4 3 12 3 4 4.1 4 5.5 7.6 8 12 8zM4 5.5v13C4 19.9 7.6 21 12 21s8-1.1 8-2.5v-13M4 12c0 1.4 3.6 2.5 8 2.5s8-1.1 8-2.5',
  pie: 'M12 3v9h9A9 9 0 1 1 12 3z', table: 'M3 5h18v14H3zM3 10h18M9 10v9',
} as const;

export type DesIconName = keyof typeof PATHS;

export default function DesIcon({ name, size = 16 }: { name: DesIconName; size?: number }) {
  return <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d={PATHS[name]} /></svg>;
}
