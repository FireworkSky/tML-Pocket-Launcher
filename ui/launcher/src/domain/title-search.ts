export function searchText(text: string): string {
  return text.normalize('NFKC').toLowerCase().trim().replace(/\s+/g, ' ');
}

const compact = (text: string) => text.replace(/[\p{P}\p{Z}\s]+/gu, '');

function pairs(text: string) {
  const result = new Set<string>();
  const chars = Array.from(text);
  for (let i = 1; i < chars.length; i++) result.add(chars[i - 1] + chars[i]);
  return result;
}

// Preserve the input order for equally relevant names (including duplicate titles).
export function rankTitles<T>(items: T[], query: string, titleOf: (item: T) => string, localText?: (item: T) => string): T[] {
  const term = searchText(query);
  if (!term) return items;
  const key = compact(term);
  const queryPairs = pairs(key);
  const words = term.split(' ');
  return items.map(item => {
    const title = searchText(titleOf(item));
    const name = compact(title);
    let group = 6;
    let score = 0;
    if (title === term) group = 0;
    else if (key && name === key) group = 1;
    else if (key && name.startsWith(key)) group = 2;
    else if (key && name.includes(key)) group = 3;
    else if (words.length > 1 && words.every(word => title.includes(word))) group = 4;
    else if (key.length >= 3) {
      const candidates = pairs(name);
      let shared = 0;
      for (const pair of queryPairs) if (candidates.has(pair)) shared++;
      score = 2 * shared / (queryPairs.size + candidates.size || 1);
      if (score >= 0.4) group = 5;
    }
    if (group >= 2 && group <= 4) score = key.length / Math.max(1, name.length);
    return { item, group, score };
  }).filter(entry => !localText || entry.group < 6 || searchText(localText(entry.item)).includes(term))
    .sort((a, b) => a.group - b.group || b.score - a.score)
    .map(entry => entry.item);
}
