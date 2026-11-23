(ns hpm.web
  "Minimal Hyper application; restart with (start!) after changing handler options."
  (:require [clojure.java.io :as io]
            [hyper.core :as h]
            [hpm.editor :refer [pm-editor]]
            [hpm.collab.authority :as authority]
            [hpm.collab.http :as collab-http]
            [hpm.collab.cursors :as cursors]))

(defonce server* (atom nil))
(defonce code-version* (atom 0))
(defonce hyper-state* (atom {}))

(defonce document*
  (authority/new-document
   {:doc {:type "doc" :content [{:type "paragraph" :content [{:type "text" :text "Edit together. "}]}]}}))

(defonce cursor-store (cursors/create-store document*))

(defonce cursor-sweeper
  (let [executor (java.util.concurrent.Executors/newSingleThreadScheduledExecutor
                  (reify java.util.concurrent.ThreadFactory
                    (newThread [_ runnable] (doto (Thread. runnable "cursor-expiry") (.setDaemon true)))))]
    (.scheduleAtFixedRate executor ^Runnable #(cursors/expire! cursor-store)
                          5 5 java.util.concurrent.TimeUnit/SECONDS)
    executor))

(defn home [_]
  (let [counter* (h/tab-cursor :counter 0)]
    [:main
     [:h1 "Collaborative ProseMirror"]
     [:p "Open this page in another tab. Edits are validated by native Clojure; Hyper announces new versions and editors pull steps over HTTP."]
     [:button {:data-on:click (h/action (swap! counter* inc))} "Unrelated render"]
     [:span {:id "counter"} " Count: " @counter*]
     ;; Let Hyper generate a tab-scoped region ID. In v0.3.0 a shared
     ;; explicit ID also shares the document watch key across tabs.
     ;; Only {epoch version} is rendered: coalesced renders lose nothing.
     (h/reactive [document* (:state cursor-store)]
                 [:section
                  (pm-editor {:id "demo-editor"
                              :endpoint "/collab/demo"
                              :head (authority/head document*)
                              :cursors (cursors/snapshot cursor-store)})])]))

(def routes [["/" {:name :home :title "hyper-prosemirror" :get #'home}]])

(defn page-head [_]
  (let [css (slurp (io/resource "public/app.css"))
        digest (.digest (java.security.MessageDigest/getInstance "SHA-256")
                        (.getBytes css java.nio.charset.StandardCharsets/UTF_8))
        version (.formatHex (java.util.HexFormat/of) digest)]
    [[:link {:rel "stylesheet" :href "/pm/hyper-prosemirror-client.css"}]
     [:link {:rel "stylesheet" :href (str "/app.css?v=" version)}]]))

(defn watch-code!
  "Re-evaluating view functions refreshes connected clients."
  []
  (doseq [v (vals (ns-interns 'hpm.web)) :when (fn? @v)]
    (add-watch v ::reload (fn [& _] (swap! code-version* inc)))))

(defn make-handler []
  (h/create-handler #'routes
    :static-resources "public"
    :app-state hyper-state*
    :watches [code-version*]
    :source-map? (= "true" (System/getenv "SOURCE_MAPS"))
    :head #'page-head
    :middleware [#(collab-http/wrap-collab % {:document (fn [id] (when (= id "demo") document*))
                                              :user (constantly "Anonymous")
                                              :cursors (fn [id] (when (= id "demo") cursor-store))})]))

(defn stop! []
  (when-let [server @server*]
    (h/stop! server)
    (reset! server* nil)))

(defn start!
  ([] (start! {}))
  ([{:keys [port] :or {port 3010}}]
   (stop!)
   (watch-code!)
   (reset! server* (h/start! (make-handler) {:port port}))
   (println (str "hyper-prosemirror: http://localhost:" port))
   @server*))

(defn -main [& _]
  (start! {:port (Integer/parseInt (or (System/getenv "PORT") "3010"))}))
