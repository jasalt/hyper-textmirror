// Bytes travel separately; only the resulting URL enters the collab document.
export const maxBytes = 10 * 1024 * 1024;
export async function upload(file) {
  if (!file.size || file.size > maxBytes) throw new Error('Files must be between 1 byte and 10 MiB');
  const response = await fetch('/uploads', {
    method: 'POST', headers: {'Content-Type': 'application/octet-stream', 'X-File-Upload': '1'}, body: file,
  });
  if (!response.ok) throw new Error(`Upload failed (${response.status})`);
  return {...await response.json(), name: file.name};
}
export function markdownFile({url, image, name}) {
  const label = name.replace(/[\\\[\]`*_<>]/g, '\\$&').replace(/[\r\n]/g, ' ');
  return `${image ? '!' : ''}[${label}](${url})`;
}

// Track pending insertion points through local and remote transactions. Cancel
// insertions on remount/recovery rather than inserting into a different document.
export function fileDrops(element, {position, insert, ready, epoch}) {
  const pending = new Set();
  let disposed = false;
  const dragover = event => {
    if (Array.from(event.dataTransfer?.types || []).includes('Files')) event.preventDefault();
  };
  const drop = async event => {
    const files = Array.from(event.dataTransfer?.files || []);
    if (!files.length) return;
    event.preventDefault(); event.stopPropagation();
    if (!ready()) return;
    const point = {pos: position(event), epoch: epoch()};
    if (point.pos == null) return;
    pending.add(point);
    try {
      // Upload all first: no partial document insertion if an upload fails.
      const results = await Promise.all(files.map(upload));
      if (!disposed && ready() && point.epoch === epoch()) insert(point.pos, results);
    } catch (error) {
      if (!disposed) window.alert(error.message);
    } finally { pending.delete(point); }
  };
  element.addEventListener('dragover', dragover, true);
  element.addEventListener('drop', drop, true);
  return {
    map(fn) { for (const point of pending) point.pos = fn(point.pos); },
    dispose() {
      disposed = true;
      element.removeEventListener('dragover', dragover, true);
      element.removeEventListener('drop', drop, true);
    },
  };
}
