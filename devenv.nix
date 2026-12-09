{ pkgs, lib, config, ... }:

{
  languages.java = {
    enable = true;
    jdk.package = pkgs.temurin-bin-27;
    lsp.enable = false;
  };
  languages.clojure = { enable = true; lsp.enable = true; };
  packages = [ pkgs.clj-kondo pkgs.neil ];

  # Native libraries for Hyper and FlowStorm's JavaFX window.
  env.LD_LIBRARY_PATH = lib.makeLibraryPath (with pkgs; [
    stdenv.cc.cc.lib
    xorg.libX11 xorg.libXtst xorg.libXxf86vm xorg.libXi
    gtk3 glib pango cairo gdk-pixbuf freetype fontconfig libGL
  ]);
  # Separate display from hyper-pim's :1.
  # processes.xwayland.exec = "PATH=${pkgs.xwayland}/bin:$PATH exec ${pkgs.xwayland-satellite}/bin/xwayland-satellite :2";

  languages.javascript = {
    enable = true;
    directory = "browser-repl";
    npm.enable = true;
    npm.install.enable = true;
    lsp.enable = false;
  };

  # nREPL and the application share a JVM for live inspection and reloads.
  processes.nrepl = {
    exec = "cd client && npm ci --no-audit --no-fund && npm run build && cd .. && PORT=${toString config.processes.nrepl.ports.http.value} SOURCE_MAPS=true DISPLAY=:2 exec clojure -M:dev:flowstorm:repl:serve";
    ports.http.allocate = 3010;
    ports.nrepl.allocate = 7890; # fixed in deps.edn
    ready.http.get = { port = config.processes.nrepl.ports.http.value; path = "/"; };
    ready.period = 2;
  };
  processes.squint-repl = {
    exec = "cd browser-repl && HYPER_URL=http://localhost:${toString config.processes.nrepl.ports.http.value} exec npm run dev -- --host 0.0.0.0 --port ${toString config.processes.squint-repl.ports.http.value}";
    ports.http.allocate = 3011;
    ports.nrepl.allocate = 7891; # fixed in squint.edn
    ready.http.get = { port = config.processes.squint-repl.ports.http.value; path = "/@vite/client"; };
    ready.period = 2;
  };

  tasks."hpm:test" = {
    exec = "cd client && npm ci --no-audit --no-fund && npm test && npm run build && cd .. && clojure -X:test";
    before = [ "devenv:enterTest" ];
  };

  env.CLOJURE_CONFIG_DIR = "${config.devenv.root}/.devenv/clojure";
  env.GITLIBS = "${config.devenv.root}/.devenv/gitlibs";
  enterShell = ''
    echo "hyper-prosemirror: devenv up → http://localhost:3011"
  '';
}
