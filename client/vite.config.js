import {defineConfig} from 'vite';
import {fileURLToPath} from 'node:url';

export default defineConfig({
  build: {
    outDir: '../resources/public/pm',
    emptyOutDir: true,
    lib: {entry: {
      editor: fileURLToPath(new URL('./src/editor.js', import.meta.url)),
      'prosemirror-markdown': fileURLToPath(new URL('./src/prosemirror-markdown/editor.js', import.meta.url)),
      'markdown-richtext': fileURLToPath(new URL('./src/markdown-richtext/editor.js', import.meta.url)),
      markdown: fileURLToPath(new URL('./src/markdown/editor.js', import.meta.url)),
    }, formats: ['es'], fileName: (_format, name) => `${name}.js`},
    sourcemap: true,
    // Keep one copy of model/state across every module in this bundle.
    rollupOptions: {output: {chunkFileNames: 'shared-[hash].js'}},
    cssCodeSplit: false,
  },
  resolve: {dedupe: ['prosemirror-model', 'prosemirror-state', 'prosemirror-transform', 'prosemirror-view']},
});
