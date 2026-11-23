(ns hpm.web
  "Minimal Hyper application; restart with (start!) after changing handler options."
  (:require [clojure.java.io :as io]
            [hyper.core :as h]
            [hpm.editor :refer [pm-editor]]
            [hpm.collab.authority :as authority]
            [hpm.collab.http :as collab-http]
            [hpm.collab.cursors :as cursors]
            [hpm.markdown.authority :as markdown]
            [hpm.markdown.editor :refer [markdown-editor]]
            [hpm.markdown.preview :as preview]))

(defonce server* (atom nil))
(defonce code-version* (atom 0))
(defonce hyper-state* (atom {}))

(defonce document*
  (authority/new-document
   {:doc {:type "doc" :content [{:type "paragraph" :content [{:type "text" :text "Edit together. "}]}]}}))

(defonce cursor-store (cursors/create-store document*))

(defonce markdown-document*
  (markdown/new-document {:text "# Collaborative Markdown\n\nEdit **together** in another tab.\n\n- CodeMirror owns typing and selections.\n- Hyper renders this preview from accepted text.\n"}))

(defonce markdown-cursor-store
  (cursors/create-store markdown-document* {:advance-cursor markdown/advance-cursor}))

(defonce markdown-preview*
  (atom (let [{:keys [epoch version text]} (markdown/snapshot markdown-document*)]
          {:epoch epoch :version version :hiccup (delay (preview/render text))})))

(defn publish-markdown-preview! [_ _ old new]
  (when (not= (select-keys old [:epoch :version]) (select-keys new [:epoch :version]))
    (reset! markdown-preview* {:epoch (:epoch new) :version (:version new)
                               :hiccup (delay (preview/render (:text new)))})))

(add-watch markdown-document* ::preview publish-markdown-preview!)

(defonce cursor-sweeper
  (let [executor (java.util.concurrent.Executors/newSingleThreadScheduledExecutor
                  (reify java.util.concurrent.ThreadFactory
                    (newThread [_ runnable] (doto (Thread. runnable "cursor-expiry") (.setDaemon true)))))]
    (.scheduleAtFixedRate executor ^Runnable #(doseq [store [cursor-store markdown-cursor-store]] (cursors/expire! store))
                          5 5 java.util.concurrent.TimeUnit/SECONDS)
    executor))

(defn home [_]
  [:main [:h1 "Collaborative editors"]
   [:p "Two independent documents; one Hyper application and shared synchronization transport."]
   [:ul
    [:li [:a {:href "/prosemirror"} "ProseMirror — rich text"]]
    [:li [:a {:href "/markdown"} "CodeMirror — Markdown source and server preview"]]]])

(defn prosemirror-page [_]
  (let [counter* (h/tab-cursor :counter 0)]
    [:main
     [:a {:href "/"} "← Editors"]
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

(defn markdown-page [_]
  [:main.markdown-page
   [:a {:href "/"} "← Editors"]
   [:h1 "Collaborative Markdown"]
   [:p "Open this page in another tab to edit together and see remote selections. Preview shows accepted server text."]
   [:div.markdown-workspace
    (h/reactive [markdown-document* (:state markdown-cursor-store)]
                [:section [:h2 "Source"]
                 (markdown-editor {:id "markdown-demo" :endpoint "/collab/markdown/demo"
                                   :head (markdown/head markdown-document*)
                                   :cursors (cursors/snapshot markdown-cursor-store)})])
    (h/reactive [markdown-preview*]
                (let [{:keys [epoch version hiccup]} @markdown-preview*]
                  [:section.markdown-preview {:data-epoch epoch :data-version version}
                   [:h2 "Preview"] [:p.preview-version (str "Accepted version " version)]
                   @hiccup]))]])

(def routes
  [["/" {:name :home :title "Collaborative editors" :get #'home}]
   ["/prosemirror" {:name :prosemirror :title "ProseMirror" :get #'prosemirror-page}]
   ["/markdown" {:name :markdown :title "Markdown" :get #'markdown-page}]])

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
                                                              :cursors (fn [id] (when (= id "demo") cursor-store))})
                                 #(collab-http/wrap-collab % {:prefix "/collab/markdown"
                                                              :document (fn [id] (when (= id "demo") markdown-document*))
                                                              :user (constantly "Anonymous")
                                                              :snapshot markdown/snapshot :head markdown/head
                                                              :changes markdown/updates-since :submit markdown/submit!
                                                              :changes-path "updates"
                                                              :cursors (fn [id] (when (= id "demo") markdown-cursor-store))})]))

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
