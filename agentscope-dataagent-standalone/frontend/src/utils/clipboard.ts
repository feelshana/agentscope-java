/**
 * Copies text to the clipboard. The async Clipboard API exists only in secure contexts (https or
 * localhost), so a deployment served over plain http (such as an intranet address) falls back to
 * a hidden textarea and the legacy copy command. Rejects when neither works, so callers can tell
 * the user to select the text by hand.
 */
export async function copyText(text: string): Promise<void> {
  if (typeof navigator !== 'undefined' && navigator.clipboard && window.isSecureContext) {
    try {
      await navigator.clipboard.writeText(text);
      return;
    } catch {
      // Permission denied or document not focused: try the legacy path below.
    }
  }
  const area = document.createElement('textarea');
  area.value = text;
  area.setAttribute('readonly', '');
  area.style.position = 'fixed';
  area.style.top = '-1000px';
  area.style.left = '0';
  area.style.opacity = '0';
  document.body.appendChild(area);
  const active = document.activeElement;
  const previous = typeof HTMLElement !== 'undefined' && active instanceof HTMLElement ? active : null;
  area.select();
  area.setSelectionRange(0, text.length);
  let copied = false;
  try {
    copied = document.execCommand('copy');
  } finally {
    document.body.removeChild(area);
    previous?.focus();
  }
  if (!copied) throw new Error('copy failed');
}
