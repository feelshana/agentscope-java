/** Read literal metadata only. Never mount a second preview or evaluate generated scripts. */
export function dashboardOutline(html: string) {
  const heading = (tag: string) => new RegExp(`<${tag}\\b[^>]*>([\\s\\S]{0,512}?)</${tag}>`, 'i').exec(html)?.[1]
    .replace(/<[^>]*>/g, '').trim().slice(0, 120);
  const panels = new Map<string, string>();
  const collect = (block: string) => {
    const id = /(?:^|,)\s*['"]?id['"]?\s*:\s*['"`]([\w-]{1,80})['"`]/.exec(block)?.[1];
    const title = /(?:^|,)\s*['"]?title['"]?\s*:\s*(['"`])([^\n]{1,120}?)\1/.exec(block)?.[2];
    if (id && !panels.has(id)) panels.set(id, title || id);
  };
  for (const m of html.matchAll(/\bdataagent\s*\.\s*registerPanels\s*\(\s*\[([^\]]{0,20000})\]/gi)) {
    for (const item of m[1].matchAll(/\{([^{}]+)\}/g)) collect(item[1]);
  }
  for (const m of html.matchAll(/\bdataagent\s*\.\s*panel\s*\(\s*\{([^{}]{1,2048})/gi)) collect(m[1]);
  return { title: heading('h1') || heading('title') || '', panels };
}

export function compareDashboards(before: string, after: string) {
  const old = dashboardOutline(before), current = dashboardOutline(after);
  const removed = [...old.panels].filter(([id]) => !current.panels.has(id)).map(([, name]) => name);
  const added = [...current.panels].filter(([id]) => !old.panels.has(id)).map(([, name]) => name);
  const renamed = [...current.panels].filter(([id, name]) => old.panels.has(id) && old.panels.get(id) !== name)
    .map(([id, name]) => old.panels.get(id) + ' → ' + name);
  return { old, current, removed, added, renamed };
}
