// Dev-only browser REPL for hyper-prosemirror.
//
// Hyper owns the page (it renders the HTML and compiles `h/defc` with Squint on
// the JVM), so there is no Vite index.html. Instead Vite proxies the running
// Hyper app and pipes each HTML page through `transformIndexHtml`, which lets the
// squint plugin inject its REPL client (and the :main helper ns) into the real
// page. The squint nREPL (port 7891) then evaluates forms in that page.
import { defineConfig } from 'vite';
import { compileFile, readConfig, depsPaths } from 'squint-cljs/node-api.js';
import { startServer, handleBrowserMessage, evalString } from 'squint-cljs/lib/node.nrepl_server.js';
import { makeVitePlugin } from 'squint-cljs/vite-common.js';

// Same as `squint-cljs/vite`, but the stock plugin doesn't forward a host to the
// nREPL server (it defaults to 127.0.0.1). Bind it to SQUINT_NREPL_HOST instead.
const nreplHost = process.env.SQUINT_NREPL_HOST || '0.0.0.0';
const squint = makeVitePlugin({
  name: 'squint',
  coreImport: 'squint-cljs/core.js',
  compileFile,
  readConfig,
  depsPaths,
  startServer: (opts) => startServer({ ...opts, host: nreplHost }),
  handleBrowserMessage,
  evalString,
});

const hyper = process.env.HYPER_URL || 'http://localhost:3010';

// Vite-owned URL prefixes; everything else belongs to Hyper.
const VITE_PATHS = /^\/(@vite|@id|@fs|@resolve-deps|node_modules|js\/|src\/|__vite)/;

// Don't run Vite's full HTML pipeline over Hyper's page: it would hoist Hyper's
// inline `window.hyper_sc` bootstrap into a proxied module and break ordering.
// Instead collect only the tags Vite/squint inject into an empty document.
async function replTags(server, url) {
  const html = await server.transformIndexHtml(url, '<html><head></head><body></body></html>');
  const grab = (tag) => html.match(new RegExp(`<${tag}>([\\s\\S]*)</${tag}>`))[1]
    // :main is injected with a relative src; make it work on nested routes too.
    .replace(/src="(?!\/|https?:)/g, 'src="/');
  return { head: grab('head'), body: grab('body') };
}

function injectReplTags(page, { head, body }) {
  return page.replace('</head>', head + '</head>').replace('</body>', body + '</body>');
}

function hyperPages() {
  return {
    name: 'hyper-pages',
    configureServer(server) {
      // Registered before Vite's internal middlewares (no returned fn).
      server.middlewares.use(async (req, res, next) => {
        const html = req.method === 'GET' && (req.headers.accept || '').includes('text/html');
        if (!html || VITE_PATHS.test(req.url)) return next();
        try {
          const upstream = await fetch(hyper + req.url, {
            headers: { cookie: req.headers.cookie || '', accept: 'text/html' },
            redirect: 'manual',
          });
          const type = upstream.headers.get('content-type') || '';
          if (!type.includes('text/html')) return next(); // e.g. a download link
          const body = injectReplTags(await upstream.text(), await replTags(server, req.url));
          res.statusCode = upstream.status;
          for (const cookie of upstream.headers.getSetCookie()) res.appendHeader('set-cookie', cookie);
          const location = upstream.headers.get('location');
          if (location) res.setHeader('location', location);
          res.setHeader('content-type', 'text/html; charset=utf-8');
          res.end(body);
        } catch (e) {
          res.statusCode = 502;
          res.end(`Hyper app not reachable at ${hyper} (start it: (web/start!)).\n${e.message}`);
        }
      });
    },
  };
}

export default defineConfig({
  server: {
    port: 3011,
    strictPort: true,
    proxy: {
      // Hyper assets, SSE (/hyper/events), actions and uploads.
      '^/(?!@vite|@id|@fs|@resolve-deps|node_modules|js/|src/|__vite).*': {
        target: hyper,
        changeOrigin: false,
      },
    },
  },
  optimizeDeps: { include: ['squint-cljs/core.js'] },
  plugins: [hyperPages(), squint()],
});
