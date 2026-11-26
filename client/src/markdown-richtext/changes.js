// A minimal contiguous edit preserves source selections outside the change.
export function textChange(before, after) {
  let from = 0, endBefore = before.length, endAfter = after.length;
  while (from < endBefore && from < endAfter && before[from] === after[from]) from++;
  while (endBefore > from && endAfter > from && before[endBefore - 1] === after[endAfter - 1]) {
    endBefore--; endAfter--;
  }
  return {from, to: endBefore, insert: after.slice(from, endAfter)};
}

export function updateRichDocument(state, doc) {
  const start = state.doc.content.findDiffStart(doc.content);
  if (start == null) return null;
  const end = state.doc.content.findDiffEnd(doc.content);
  let a = end.a, b = end.b;
  const overlap = start - Math.min(a, b);
  if (overlap > 0) { a += overlap; b += overlap; }
  return state.tr.replace(start, a, doc.slice(start, b)).setMeta('addToHistory', false);
}
