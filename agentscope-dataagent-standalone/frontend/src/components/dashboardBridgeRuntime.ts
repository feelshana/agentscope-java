/** Injected into the opaque generated frame; keep every dependency inside this function. */
export function dashboardBridgeRuntime(channel: string, editable: boolean) {
  let sequence = 0;
  const pending = new Map<number, { resolve: (value: unknown) => void; reject: (error: Error) => void; timer: ReturnType<typeof setTimeout> }>();
  const post = (data: object) => parent.postMessage({ ...data, channel }, '*');
  const validId = (id: string) => /^[a-zA-Z0-9_-]{1,80}$/.test(id);
  const registry = new Map<string, { title: string; state: string; generation?: number; timer?: ReturnType<typeof setTimeout> }>();
  const panelState = (id: string, title: string, state: string, error = '', warning = '') => { registry.set(id, { ...registry.get(id), title, state }); post({ kind: 'panel-state', panelId: id, title: title.slice(0, 120), state, error: error.slice(0, 300), warning }); };
  function query(sql: string, options?: { panelId?: string }): Promise<unknown> {
    if (typeof sql !== 'string' || !sql.trim() || sql.length > 20000) return Promise.reject(new Error('查询SQL无效'));
    const id = ++sequence;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => { pending.delete(id); reject(new Error('查询超时，请刷新重试')); }, 180000);
      pending.set(id, { resolve, reject, timer });
      post({ kind: 'query', id, sql, panelId: options?.panelId });
    });
  }
  function registerPanels(panels: { id: string; title: string }[]) {
    for (const item of panels.slice(0, 40)) {
      if (!validId(item.id) || registry.has(item.id)) continue;
      panelState(item.id, item.title, 'pending');
      const timer = setTimeout(() => { if (registry.get(item.id)?.state === 'pending') panelState(item.id, item.title, 'error', '面板未开始加载，请检查面板与渲染函数的绑定'); }, 15000);
      registry.set(item.id, { ...registry.get(item.id)!, timer });
    }
  }
  type Chart = { resize(): void; getOption(): { dataZoom?: unknown[] }; isDisposed(): boolean };
  function charts(element: HTMLElement) {
    const engine = (window as unknown as { echarts?: { getInstanceByDom(el: Element): Chart | undefined } }).echarts;
    return [element, ...Array.from(element.querySelectorAll('[_echarts_instance_]'))]
      .map(node => engine?.getInstanceByDom(node)).filter((chart): chart is Chart => !!chart && !chart.isDisposed());
  }
  function review(data: any, element: HTMLElement, title: string, chart: boolean) {
    if (!Array.isArray(data?.rows)) return '';
    const notes: string[] = [];
    const names: string[] = (Array.isArray(data.columns) ? data.columns : []).map((c: any) => String(c?.name ?? c));
    const rate = (label: string) => /占比|留存率|转化率/.test(label) && !/完成率|达成率|增长率|同比|环比/.test(label);
    const nameColumns = names.flatMap((name, i) => /^(caliber|caliber_name|item|口径|指标名称|指标)$/.test(name) ? [i] : []);
    const suspected = data.rows.some((row: unknown[]) => Array.isArray(row) && row.some((value, i) => {
      const field = names[i] || '';
      const label = nameColumns.map(index => row[index]).join(' ').trim() || title;
      if (!rate(field) && !(rate(label) && (/^(actual_value|unit_value|caliber_value|value|完成值|指标值|数值|占比)$/i.test(field) || row.length === 1))) return false;
      const amount = Number(String(value).replace(/[,％%]/g, ''));
      return Number.isFinite(amount) && (amount > 100 || amount < 0);
    }));
    if (suspected) notes.push('比例超出 0–100%，请核对单位是否重复换算');
    if (chart && data.rows.length > 25 && element.clientHeight < 360 && !charts(element).some(c => c.getOption()?.dataZoom?.length)) notes.push('数据项较多，建议放大查看或改用滚动条形图');
    return notes.join(' · ');
  }
  function addZoom(element: HTMLElement, title: string) {
    element.querySelector('[data-dataagent-zoom]')?.remove();
    const button = document.createElement('button');
    button.dataset.dataagentZoom = 'true'; button.type = 'button'; button.textContent = '↗ 放大';
    button.setAttribute('aria-label', '放大面板：' + title);
    Object.assign(button.style, { position: 'absolute', right: editable && element.dataset.panelId ? '86px' : '6px', top: '6px', zIndex: '9', padding: '4px 7px', border: '1px solid #ded8f3', borderRadius: '7px', background: '#ffffffec', color: '#5545b0', font: '11px system-ui', cursor: 'pointer' });
    button.onclick = event => {
      event.preventDefault(); event.stopPropagation();
      const dialog = document.createElement('dialog');
      const close = document.createElement('button');
      close.type = 'button'; close.textContent = '关闭放大 ×'; close.onclick = () => dialog.close();
      Object.assign(dialog.style, { width: '94vw', height: '92vh', padding: '12px', boxSizing: 'border-box', border: '1px solid #ddd8ee', borderRadius: '14px', boxShadow: '0 8px 80px #15112c55', overflow: 'auto' });
      Object.assign(close.style, { display: 'block', margin: '0 0 10px auto', padding: '6px 12px', cursor: 'pointer', background: '#edeafa', color: '#5545b0', border: '0', borderRadius: '6px' });
      const placeholder = document.createComment('panel');
      const style = element.style.cssText;
      const resize = () => requestAnimationFrame(() => charts(element).forEach(c => c.resize()));
      element.before(placeholder); dialog.append(close, element); document.body.append(dialog);
      element.style.cssText += ';width:100%!important;height:calc(100% - 46px)!important;max-height:none!important;max-width:none!important;box-sizing:border-box;overflow:auto';
      button.hidden = true;
      dialog.onclose = () => {
        element.style.cssText = style; placeholder.replaceWith(element); dialog.remove();
        button.hidden = false; resize(); button.focus({ preventScroll: true });
      };
      dialog.showModal(); resize();
    };
    element.append(button);
  }
  // Older pages initialize ECharts directly without dataagent.panel.
  const legacy = new MutationObserver(changes => {
    for (const change of changes) {
      const node = change.target;
      if (!(node instanceof HTMLElement) || node.closest('[data-panel-id]')) continue;
      if (!node.hasAttribute('_echarts_instance_')) {
        node.querySelector('[data-dataagent-zoom]')?.remove();
        continue;
      }
      if (getComputedStyle(node).position === 'static') node.style.position = 'relative';
      addZoom(node, node.getAttribute('aria-label') || node.id || '图表');
    }
  });
  legacy.observe(document.documentElement, { subtree: true, attributes: true, attributeFilter: ['_echarts_instance_'] });

  // Static card headings in older dashboards can live outside the editable panel object.
  // Bind to a text node, never to a title string elsewhere in the document.
  function bindHeading(id: string, title: string, element: HTMLElement) {
    const uncertain = () => '未能确认对应的静态标题，已保留原文，请核对面板标题。';
    const cardSelector = '.card,.panel,.chart-card,.panel-card,.chart-panel,article,figure,section[aria-labelledby]';
    const excluded = 'button,a,label,select,[role="button"],[aria-live],[contenteditable],.subtitle,.sub-title,.hint,.filters,.toolbar,[hidden],[aria-hidden="true"],h1,script,style';
    const card = element.closest(cardSelector);
    const marked = document.querySelectorAll<HTMLElement>(`[data-panel-title-for="${id}"]`);
    const explicit = marked.length > 0;
    if (marked.length > 1) return uncertain;
    let heading = marked.item(0);
    if (!explicit) {
      if (!card) return () => '';
      const find = (selector: string) => Array.from(card.querySelectorAll<HTMLElement>(selector))
        .filter(node => node.closest(cardSelector) === card && !node.closest(excluded)
          && (element === card || !element.contains(node)));
      let candidates = find('h2,h3,h4,h5,h6,figcaption,.panel-title,.card-title,.chart-title,.title');
      if (!candidates.length) candidates = find('header,.panel-head,.card-head,.panel-header,.card-header,.chart-header');
      if (!candidates.length) return () => '';
      if (candidates.length !== 1) return uncertain;
      heading = candidates[0];
      if (heading.hasAttribute('data-panel-title-for') ||
          (element !== card && !(heading.compareDocumentPosition(element) & Node.DOCUMENT_POSITION_FOLLOWING))) return uncertain;
    }
    if (heading.closest(cardSelector) !== card || heading.contains(element) || heading.closest(excluded)) return uncertain;
    const nodes = Array.from(heading.childNodes).filter((node): node is Text => node.nodeType === Node.TEXT_NODE && !!node.textContent?.trim());
    if (nodes.length !== 1 || !title.trim()) return uncertain;
    const text = nodes[0], original = text.data;
    // A shared card, an ambiguous old label or an app-managed dynamic title must stay untouched.
    return () => {
      if (text.data.trim() === title.trim() && heading.contains(text)) return '';
      if (text.data !== original || !heading.contains(text) || !heading.isConnected
          || heading.closest(cardSelector) !== card || element.closest(cardSelector) !== card) return uncertain();
      if (!explicit && card) {
        if (Array.from(card.querySelectorAll('[data-panel-id]')).some(panel => panel !== element)) return uncertain();
        for (const [key, other] of registry) {
          if (key !== id && (card.contains(document.getElementById(key)) || other.title.trim() === original.trim())) return uncertain();
        }
      }
      text.data = original.replace(/\S[\s\S]*\S|\S/, () => title.trim());
      return '';
    };
  }

  async function panel(options: { id: string; title: string; element: HTMLElement; kind?: 'chart' | 'metric' | 'table'; load: (context: { query: (sql: string) => Promise<unknown> }) => Promise<unknown>; render: (data: any, element: HTMLElement) => unknown }) {
    const { id, title, element } = options;
    if (!validId(id)) throw new Error('面板ID仅支持80位以内的字母、数字、下划线及短横线');
    clearTimeout(registry.get(id)?.timer);
    if (!(element instanceof HTMLElement)) { panelState(id, title, 'error', '找不到面板容器'); return; }
    const generation = (registry.get(id)?.generation || 0) + 1;
    registry.set(id, { ...registry.get(id), title, state: 'loading', generation });
    const current = () => registry.get(id)?.generation === generation;
    element.querySelector('[data-dataagent-status]')?.remove();
    element.dataset.panelId = id;
    const syncHeading = bindHeading(id, title, element);
    if (getComputedStyle(element).position === 'static') element.style.position = 'relative';
    let overlay: HTMLDivElement | null = null;
    let select: HTMLButtonElement | null = null;
    const status = (message: string, retry = false) => {
      overlay?.remove(); overlay = document.createElement('div'); overlay.dataset.dataagentStatus = 'true';
      Object.assign(overlay.style, { position: 'absolute', inset: '0', zIndex: '8', display: 'flex', alignItems: 'center', justifyContent: 'center', flexDirection: 'column', gap: '10px', padding: '14px', boxSizing: 'border-box', background: '#fafbfeee', color: '#657086', font: '13px system-ui', textAlign: 'center', borderRadius: 'inherit' });
      const label = document.createElement('span'); label.textContent = message; overlay.append(label);
      if (retry) { const button = document.createElement('button'); button.type = 'button'; button.textContent = '重新取数'; Object.assign(button.style, { padding: '6px 12px', border: '1px solid #ddd8ee', borderRadius: '8px', background: 'white', color: '#6551c7', cursor: 'pointer' }); button.onclick = () => { void run(); }; overlay.append(button); }
      element.append(overlay);
    };
    let running = false;
    const run = async () => {
      if (running || !current()) return; running = true; panelState(id, title, 'loading'); status('正在加载…');
      try {
        const data = await options.load({ query: sql => query(sql, { panelId: id }) });
        if (!current()) return;
        if (data && typeof data === 'object' && Array.isArray((data as { rows?: unknown[] }).rows) && !(data as { rows: unknown[] }).rows.length) { status('当前条件下暂无数据'); panelState(id, title, 'empty', '', syncHeading()); return; }
        overlay?.remove(); await options.render(data, element);
        await new Promise<void>(resolve => requestAnimationFrame(() => resolve()));
        if (!current()) return;
        if (options.kind === 'chart' && (!element.clientWidth || !element.clientHeight || !element.querySelector('canvas,svg'))) throw new Error('图表未完成渲染，请检查容器尺寸与ECharts初始化');
        let warning = '';
        try {
          if (options.kind === 'chart' || element.querySelector('canvas,svg')) addZoom(element, title);
          warning = review(data, element, title, options.kind === 'chart');
        } catch { /* Optional display aids cannot invalidate a successful panel. */ }
        panelState(id, title, 'ready', '', [syncHeading(), warning].filter(Boolean).join(' · '));
      } catch (error) { if (current()) { const message = error instanceof Error ? error.message : String(error); status(message, true); panelState(id, title, 'error', message); } }
      finally { running = false; if (current() && select) element.append(select); }
    };
    if (editable) {
      element.querySelector('[data-dataagent-select]')?.remove();
      select = document.createElement('button'); select.dataset.dataagentSelect = 'true'; select.type = 'button'; select.textContent = '修改此面板'; select.setAttribute('aria-label', `修改面板：${title}`);
      Object.assign(select.style, { position: 'absolute', right: '6px', top: '6px', zIndex: '9', padding: '4px 7px', border: '1px solid #ded8f3', borderRadius: '7px', background: '#ffffffec', color: '#6d55c8', font: '11px system-ui', cursor: 'pointer' });
      select.onclick = event => { event.stopPropagation(); post({ kind: 'panel-select', panelId: id, title: title.slice(0, 120) }); };
      element.append(select);
    }
    await run();
  }
  Object.defineProperty(window, 'dataagent', { value: Object.freeze({ query, panel, registerPanels }), writable: false, configurable: false });
  addEventListener('message', event => {
    if (event.source !== parent || event.data?.channel !== channel) return;
    if (event.data.kind === 'capture') { void capture(); return; }
    if (event.data.kind !== 'result') return;
    const task = pending.get(event.data.id as number); if (!task) return;
    pending.delete(event.data.id as number); clearTimeout(task.timer);
    if (event.data.error) task.reject(new Error(String(event.data.error))); else task.resolve(event.data.data);
  });
  let captured = false;
  async function capture() {
    if (captured || pending.size) return;
    const engine = (window as unknown as { echarts?: { getInstanceByDom: (element: Element) => { renderToCanvas: (options: object) => HTMLCanvasElement } | undefined } }).echarts;
    if (!engine) return;
    const elements = Array.from(document.querySelectorAll('[_echarts_instance_]')).filter(el => el.clientWidth && el.clientHeight).slice(0, 3);
    if (!elements.length) return;
    captured = true;
    try {
      const images = elements.map(el => engine.getInstanceByDom(el)?.renderToCanvas({ pixelRatio: .8, backgroundColor: '#ffffff' })).filter((image): image is HTMLCanvasElement => Boolean(image));
      if (!images.length) return;
      const canvas = document.createElement('canvas'); canvas.width = 760; canvas.height = 430;
      const context = canvas.getContext('2d'); if (!context) return;
      context.fillStyle = '#f5f7fa'; context.fillRect(0, 0, 760, 430);
      images.forEach((image, index) => {
        const box = images.length === 1 ? [12, 12, 736, 406] : index === 0 ? [12, 12, 736, 226] : images.length === 2 ? [12, 250, 736, 168] : [12 + (index - 1) * 374, 250, 362, 168];
        const scale = Math.min(box[2] / image.width, box[3] / image.height);
        context.fillStyle = '#ffffff'; context.fillRect(...box as [number, number, number, number]);
        context.drawImage(image, box[0] + (box[2] - image.width * scale) / 2, box[1] + (box[3] - image.height * scale) / 2, image.width * scale, image.height * scale);
      });
      post({ kind: 'thumbnail', image: canvas.toDataURL('image/png') });
    } catch { /* An unexportable chart has no cover. */ }
  }
  const fail = (error: unknown) => post({ kind: 'runtime-error', error: String(error).slice(0, 300) });
  addEventListener('error', event => fail(event.message));
  addEventListener('unhandledrejection', event => fail(event.reason));
}
