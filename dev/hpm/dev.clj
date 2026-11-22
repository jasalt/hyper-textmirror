(ns hpm.dev
  "Dev entry point for `devenv up`: nREPL plus the running app in one JVM,
  so the REPL on :7890 can inspect and reload the live server."
  (:require [clojure.java.io :as io]))

(defonce css-watcher* (atom nil))

(defn stop-css-watcher! []
  (when-let [watcher @css-watcher*]
    (future-cancel watcher)
    (reset! css-watcher* nil)))

(defn- read-css [previous]
  (try
    (if-let [resource (io/resource "public/app.css")]
      (slurp resource)
      previous)
    ;; Atomic editor saves may briefly remove the file. Retry next poll.
    (catch java.io.IOException _ previous)))

(defn start-css-watcher!
  "Push changed CSS to connected clients, without reloading their pages."
  []
  (stop-css-watcher!)
  ;; One small file: content polling avoids dependencies and platform-specific
  ;; events. If this grows, alternatives are Java NIO WatchService (no deps;
  ;; debounce and atomic-save handling needed) or babashka/filewatcher (built-in
  ;; debounce/atomic saves; experimental, JDK 22+ and native access required).
  (let [version* @(requiring-resolve 'hpm.web/code-version*)
        initial (read-css nil)]
    (reset! css-watcher*
      (future
        (loop [previous initial]
          (Thread/sleep 500)
          (let [current (read-css previous)]
            (when (not= previous current)
              (swap! version* inc))
            (recur current)))))))

(defn- start-app!
  "Start hpm.web in the background. A failure is printed rather than thrown
  so the nREPL stays up to fix it and call (hpm.web/start!) again."
  []
  (future
    (try
      ((requiring-resolve 'hpm.web/-main))
      (start-css-watcher!)
      (catch Throwable t
        (binding [*out* *err*]
          (println "hpm.dev: app failed to start; nREPL is still up."
                   "Fix it, then run (hpm.web/start!) from the REPL.")
          (println (str t)))))))

(defn -main
  "Start the app, then the nREPL server; args go to nrepl.cmdline."
  [& args]
  (start-app!)
  (apply (requiring-resolve 'nrepl.cmdline/-main) args))
