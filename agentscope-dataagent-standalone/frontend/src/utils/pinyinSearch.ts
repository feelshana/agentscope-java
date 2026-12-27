/**
 * Finding names by typing: the characters themselves, their pinyin in full or by initials, or any
 * mix of these ("yonghuliucun", "yhlc", "用户lc"). The library knows how characters are read,
 * several ways if there are; how much of a name a query covers is decided here, as the library
 * does not take characters and pinyin in one query.
 */
import PinyinMatch from 'pinyin-match';

/** Where a name matches, for marking it; exact: by the very characters, not by how they are read. */
export interface Found { start: number; end: number; exact: boolean }

const CHINESE = /[㐀-鿿]/;
const SKIP = /[\s_\-—·（）()【】[\]《》/]/;
/** What can stand for a character inside a query: its initial, or a whole syllable. */
const PART = /^(?:[zcs]h?|[bpmfdtnlgkhjqxryw]|(?:[zcs]h|[bpmfdtnlgkhjqxrzcsyw])?(?:a|ai|an|ang|ao|e|ei|en|eng|er|i|ia|ian|iang|iao|ie|in|ing|iong|iu|o|ong|ou|u|ua|uai|uan|uang|ue|ui|un|uo|v|ve))$/;
const LONGEST = 6;

const heard = new Map<string, boolean>();
/** Whether some reading of a character begins with these letters. */
function reads(char: string, letters: string): boolean {
  const key = char + letters;
  let yes = heard.get(key);
  if (yes === undefined) heard.set(key, yes = !!PinyinMatch.match(char, letters));
  return yes;
}

/** Where a match that begins at i ends when it uses up the rest of the query; -1 when it does not. */
function cover(text: string, i: number, query: string): number {
  if (!query) return i;
  if (i >= text.length) return -1;
  const char = text[i];
  let end = -1;
  if (char === query[0] && (end = cover(text, i + 1, query.slice(1))) >= 0) return end;
  if (SKIP.test(char)) return cover(text, i + 1, query);
  if (!CHINESE.test(char)) return -1;
  for (let n = Math.min(LONGEST, query.length); n > 0; n--) {
    const letters = query.slice(0, n);
    // The last character may still be being typed; those before it are written out or abbreviated.
    if (!/^[a-z]+$/.test(letters) || (n < query.length && !PART.test(letters)) || !reads(char, letters)) continue;
    if ((end = cover(text, i + 1, query.slice(n))) >= 0) return end;
  }
  return -1;
}

export function findName(name: string, query: string): Found | null {
  const typed = query.trim().toLowerCase();
  if (!typed) return { start: 0, end: 0, exact: true };
  const text = name.toLowerCase();
  const at = text.indexOf(typed);
  if (at >= 0) return { start: at, end: at + typed.length, exact: true };
  const q = typed.replace(/[\s'’]+/g, '').replace(/ü/g, 'v');
  for (let i = 0; i < text.length; i++) {
    if (SKIP.test(text[i])) continue;
    const end = cover(text, i, q);
    if (end >= 0) return { start: i, end, exact: false };
  }
  return null;
}

/** Those whose name matches: by the very characters first, otherwise in the order given. */
export function searchNames<T extends { name: string }>(list: T[], query: string): { item: T; found: Found }[] {
  const hits = list.flatMap(item => { const found = findName(item.name, query); return found ? [{ item, found }] : []; });
  return [...hits.filter(h => h.found.exact), ...hits.filter(h => !h.found.exact)];
}
