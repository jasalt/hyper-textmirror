import {defineConfig} from 'vite';
import {fileURLToPath} from 'node:url';

export default defineConfig({
  build: {
    outDir: '../resources/public/pm',
    emptyOutDir: true,
    lib: {entry: fileURLToPath(new URL('./src/editor.js', import.meta.url)),
      formats: ['es'], fileName: () => 'editor.js'},
    sourcemap: true,
    // Keep one copy of model/state across every module in this bundle.
    rollupOptions: {output: {inlineDynamicImports: true}},
  },
  resolve: {dedupe: ['prosemirror-model', 'prosemirror-state', 'prosemirror-transform', 'prosemirror-view']},
});
