import {test} from 'node:test';
import assert from 'node:assert/strict';
import {fileDrops, markdownFile, upload, maxBytes} from '../src/uploads.js';

test('Markdown file references escape filenames', () => {
  assert.equal(markdownFile({url: '/uploads/a.png', image: true, name: '[x].png'}), '![' + '\\[x\\].png](/uploads/a.png)');
  assert.equal(markdownFile({url: '/uploads/a.bin', image: false, name: 'notes.pdf'}), '[notes.pdf](/uploads/a.bin)');
});

test('oversized files are rejected before uploading', async () => {
  await assert.rejects(upload({size: maxBytes + 1}), /10 MiB/);
});

test('pending drops map positions and do not insert after disposal or epoch change', async () => {
  const previous = globalThis.fetch;
  let finish;
  globalThis.fetch = () => new Promise(resolve => { finish = () => resolve({ok: true,
    json: async () => ({url: '/uploads/a.bin', image: false})}); });
  try {
    for (const cancel of ['none', 'dispose', 'epoch']) {
      const handlers = new Map(), inserted = [];
      const element = {addEventListener: (key, fn) => handlers.set(key, fn),
        removeEventListener: key => handlers.delete(key)};
      let epoch = 'a';
      const drops = fileDrops(element, {position: () => 3, ready: () => true, epoch: () => epoch,
        insert: (pos, files) => inserted.push({pos, files})});
      const pending = handlers.get('drop')({dataTransfer: {files: [{name: 'a', size: 1}]},
        preventDefault() {}, stopPropagation() {}});
      drops.map(pos => pos + 5);
      if (cancel === 'dispose') drops.dispose();
      if (cancel === 'epoch') epoch = 'b';
      finish(); await pending;
      assert.equal(inserted.length, cancel === 'none' ? 1 : 0);
      if (inserted.length) assert.equal(inserted[0].pos, 8);
      drops.dispose();
    }
  } finally { globalThis.fetch = previous; }
});
